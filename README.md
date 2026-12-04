# Data Mesh Ticketing Demo

A showcase of **event-driven systems and operational data products (data mesh)**. A deliberately traditional
ticketing system (CRUD app on a relational database, no events, no idea Kafka exists) is wrapped by a modern
**adapter** that publishes its data as a **data product**, `ticket-state`, with two output ports:

* a log-compacted **Kafka topic** (Avro, one full ticket state per record), and
* a read-only **PostgreSQL read model** in third normal form.

Tickets can also be created asynchronously by **command**: callers such as the voice bot post to a front door, and a
command handler creates the ticket in the legacy system (see *Creating tickets by command* below).

A second domain, **chat & voice**, does the same for an external voice bot that pushes JSON by webhook and publishes
the immutable data product `conversation-event` (see below).

Vocabulary: [GLOSSARY-MAP.md](GLOSSARY-MAP.md). Key decisions: [docs/adr](docs/adr).

```mermaid
flowchart LR
  subgraph legacy["Legacy system (ticketing domain)"]
    UI["HTML UI"] --> APP
    API["REST API"] --> APP
    MCP["MCP server"] --> API
    APP["legacy-app<br/>Spring Boot"] --> DB[("PostgreSQL<br/>schema legacy")]
  end
  DB -- "logical decoding" --> DBZ["Debezium<br/>Kafka Connect"]
  DBZ --> RAW[["ticketing.internal.legacy.ticket / comment<br/>(internal topics)"]]
  subgraph adapter["Adapter"]
    KS["Kafka Streams<br/>join ticket + comment"]
    RM["Read model writer"]
  end
  RAW --> KS --> STATE[["ticket-state<br/>compacted, Avro"]]
  STATE --> RM --> RMDB[("PostgreSQL<br/>schema readmodel (3NF)")]
  STATE -. "output port 1" .-> C1["consumers"]
  RMDB -. "output port 2" .-> C2["consumers"]
  GEN["generator.py<br/>simulated workers"] --> API
```

The data product is described by [ODPS](domains/ticketing/contracts/ticket-state.odps.yaml) and one
[ODCS contract per output port](domains/ticketing/contracts) (Kafka, PostgreSQL). The Avro schema
[ticket-state.avsc](domains/ticketing/contracts/ticket-state.avsc) is the source of truth for the registered schema.

## Run it

Requirements: Docker with Compose, JDK 17, Maven, Python 3, [Platys](https://github.com/TrivadisPF/platys).

```bash
./deploy.sh
```

`deploy.sh` copies the project files into the Platys-generated stack, builds the three Java applications and their
images, starts everything with `docker compose up -d`, and registers the Debezium connector.

| What | URL |
|---|---|
| Ticketing UI (legacy) | http://localhost:8085 |
| REST API | http://localhost:8085/api/tickets |
| MCP server (Streamable HTTP) | http://localhost:8086/mcp |
| AKHQ (Kafka UI) | http://localhost:28107 (`admin` / `abc123!`) |
| Kafka Connect UI | http://localhost:28103 |
| Data Contract Manager | http://localhost:28382 (create an account on first visit) |
| Schema Registry | http://localhost:8081 |
| Create-ticket front door | `POST http://localhost:28740/create-ticket` (Redpanda Connect, no authentication) |
| Read model | `psql -h localhost -U readmodel_reader -d ticketing` (password `readmodel_reader`) |

> **No authentication** on the UI, the REST API or the MCP server. This is a local demo; do not expose it.

## Demo script

1. **The legacy system.** Open the UI, create a ticket as `frank`. Show it knows nothing about Kafka.
2. **Automatic creation.** `curl -X POST localhost:8085/api/tickets -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-1' -d '{"title":"VPN down","priority":"HIGH","reporter":"voicebot"}'`. Repeat the same call: HTTP 200 and the same ticket, no duplicate.
3. **The data product.** In AKHQ open topic `ticket-state`: one record per ticket, keyed by ticket id. Open *Schema Registry* to see the Avro schema, and `ticketing.internal.*` to show the private raw change records the adapter works from.
4. **Contracts.** Show `domains/ticketing/contracts`: the ODPS descriptor and its two ODCS contracts.
5. **State changes.** In the UI assign the ticket and move it through `IN_PROGRESS` → `RESOLVED`; add a comment. Each change re-emits the *full* ticket on `ticket-state` (`./scripts/consume-ticket-state.sh` prints them live). Try an invalid move (`OPEN` → `CLOSED`): rejected by the legacy system.
6. **Compaction.** Make several changes to one ticket, wait ~30 s, and re-read the topic from the beginning: only the latest state per ticket remains. (Aggressive compaction settings, see below.)
7. **Second output port.** `psql -h localhost -U readmodel_reader -d ticketing -c 'select * from readmodel.ticket'`. Same data, normalized (`person`, `status`, `priority`). Show that the reader role cannot write.
8. **Simulated users.** `python3 scripts/generator/generate.py --speed 5` makes workers pick up open tickets, comment and resolve them (reopening some). Add `--create-rate 6` to also create tickets, some as reporter `voicebot`.
9. **MCP.** Point an MCP client at `http://localhost:8086/mcp`: tools `createTicket`, `listTickets`, `getTicket`, `updateTicket`, `addComment`, all calling the same REST API.

## Creating tickets by command

```mermaid
flowchart LR
  BOT["Voice bot / generator<br/>(HTTP only)"] -- "POST /create-ticket" --> FD["Front door<br/>Redpanda Connect"]
  FD -- "202 + requestId" --> BOT
  FD --> CMD[["create-ticket-command<br/>Avro, header requestId"]]
  CMD --> H["command-handler"]
  H -- "POST /api/tickets<br/>Idempotency-Key = requestId" --> APP["legacy-app"]
  H -. "refused (400/409)" .-> REJ[["create-ticket-rejected"]]
  APP -.-> STATE[["ticket-state<br/>carries requestId"]]
```

* `curl -X POST localhost:28740/create-ticket -H 'Content-Type: application/json' -d '{"title":"VPN down","priority":"HIGH","reporter":"voicebot"}'` answers `202 {"requestId":"..."}`; invalid input answers `400 {"error":"..."}` and never reaches Kafka.
* The ticket appears a moment later. Find it by request id: `select * from readmodel.ticket where request_id = '<requestId>'`, or watch `ticket-state` for the `requestId` field.
* The topics belong to the ticketing domain, not to the legacy system, and are **not data products**: no data contract, the Avro schemas in [domains/ticketing/commands](domains/ticketing/commands) are the contract ([ADR 0007](docs/adr/0007-create-ticket-by-command-topic.md)).
* A command the legacy system refuses is published on `create-ticket-rejected`; an unreachable legacy system is retried with backoff. A retry by the caller creates a second ticket (a new request id).
* The UI, the MCP server and manual entry keep using the synchronous REST API. The generator creates `voicebot` tickets through the front door; `python3 scripts/fake-bot/send.py --new-ticket-share 0.5` makes the fake bot ask for a ticket first and reference it in the conversation.

## Chat & voice domain: `conversation-event`

```mermaid
flowchart LR
  BOT["Voice bot<br/>(external, unchanged)"] -- "webhook POST /aristech<br/>German JSON" --> RPC["Redpanda Connect"]
  RPC --> RAW[["chatvoice.internal.bot.raw<br/>(internal topic)"]]
  RAW --> AD["chatvoice-adapter (Python)<br/>map + conform to Avro"]
  AD --> EV[["conversation-event<br/>Avro, 7 days retention"]]
  EV -.-> TICK["join with ticket-state<br/>via optional ticketId"]
```

The bot is treated like the ticketing system: a legacy-style system that is never changed. Redpanda Connect only
receives its webhook and keeps the **raw payload** on an internal topic (replayable). The Python adapter
(`domains/chatvoice/adapter`, taken over from the `datamesh-demo` project) maps the German field names to the English
contract ([mapping table](domains/chatvoice/adapter/mapping.py)), adds `receivedAt` and a generated `conversationId`
when the bot sends a placeholder id, sets `channel=VOICE`, and publishes to `conversation-event`.

* The data product is an **immutable event stream** (7 days retention), unlike the compacted `ticket-state` ([ADR 0005](docs/adr/0005-conversation-events-are-an-event-stream.md)). Contracts: [ODPS](domains/chatvoice/contracts/conversation-event.odps.yaml), [ODCS](domains/chatvoice/contracts/conversation-event.kafka.odcs.yaml), [Avro](domains/chatvoice/contracts/conversation-event.avsc).
* `customerNumber` and `postalCode` are **personal data** and classified as PII in the contract. **No masking is applied yet**; that is the next step.
* `receivedAt` is when the adapter received the message, not the time of the conversation (the bot sends none). A retried bot message with a placeholder id becomes a second event.
* **Fake bot** for the demo: `python3 scripts/fake-bot/send.py --count 10 --ticket-share 0.3` posts bot-style payloads to the webhook; some reference real tickets through `ticketId`.
* **Connecting the real bot:** point its webhook at `http://<host>:28741/aristech`. If its payload differs from the sample (`domains/chatvoice/adapter/samples`), only `mapping.py` and its tests change.
* Offline test of the mapping: `cd domains/chatvoice/adapter && python3 -m unittest discover -s tests`. End-to-end against the running stack: `./scripts/e2e-chatvoice.sh`.

## Data Contract Manager

The platform includes the Data Contract Manager (Entropy Data community edition, enabled with `DATA_CONTRACT_MANAGER_enable` in the Platys `config.yml`, with its own PostgreSQL container). It is a catalogue for the ODPS descriptors and ODCS contracts in `domains/*/contracts`. After creating an account, import them through *Data Contracts* → *Import* (paste the YAML files). Automatic registration of the contracts is not set up.

## Generator

```
python3 scripts/generator/generate.py [--url URL] [--create-rate PER_MIN] [--workers N] [--speed X]
```

Ticket creation is **off** by default (`--create-rate 0`); workers are on, so tickets entered by hand (or by a
voice-bot) are worked on too. `--speed` multiplies all worker delays away.

## Guarantees of the data product

* **Kafka port:** at-least-once, ordered per ticket (key = ticket id), duplicates possible but harmless because each record is a full state. Schema compatibility: `BACKWARD`.
* **PostgreSQL port:** read-only, eventually consistent with the legacy system (no lag promised).
* **Demo-only:** the topic uses aggressive compaction (`segment.ms=10000`, `min.cleanable.dirty.ratio=0.01`, ...) so compaction is visible within seconds ([scripts/jikkou](scripts/jikkou)). Never use these settings in production.

## Repository layout

```
infra/platys/            Platys config.yml + generated stack (Kafka, Schema Registry, Connect, AKHQ, PostgreSQL, Jikkou, Data Contract Manager)
deploy.sh                copies project files into infra/platys, builds, starts, registers the connector
scripts/docker/          docker-compose.override.yml: all application containers
scripts/sql/             DDL of the legacy schema, CDC role and the read model
scripts/connect/         Debezium connector configuration
scripts/jikkou/          topic definitions (compacted ticket-state topic)
scripts/generator/       traffic generator
domains/ticketing/       legacy-app, adapter, command-handler, front-door, mcp-server, contracts, commands
domains/chatvoice/       adapter (Redpanda Connect stream + Python mapper), contracts
docs/adr/                architecture decision records
```

The Platys stack follows `develop` because the Redpanda Connect service only exists there ([ADR 0006](docs/adr/0006-platys-develop-stack-for-redpanda-connect.md)).

`infra/platys` is generated by Platys (`platys gen`) from `config.yml`, created once with `platys init`; only `config.yml` is versioned and `deploy.sh` runs `platys gen` on a fresh clone, so every other
Platys service can be enabled later by flipping its flag. Project files are never edited inside it; `deploy.sh` copies
them in (those copies are git-ignored).

## Tests

* `mvn test` runs the legacy API integration tests against a real PostgreSQL (Testcontainers, needs Docker): idempotency, lifecycle rules, comments.
* `./scripts/e2e-command.sh` tests the command path: front door, handler, ticket carrying the request id, a 400 for an invalid command, and a rejection.
* `./scripts/e2e-test.sh` (against the running stack) creates a ticket and a comment via the API and asserts the expected record on `ticket-state` and in the read model.
