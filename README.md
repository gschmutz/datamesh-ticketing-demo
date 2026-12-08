# Data Mesh Ticketing Demo

A showcase of **event-driven systems and operational data products (data mesh)**. A deliberately traditional
ticketing system (CRUD app on a relational database, no events, no idea Kafka exists) is wrapped by a modern
**adapter** that publishes its data as a **data product**, `ticket-state`, with four output ports:

* a log-compacted **Kafka topic** (Avro, one full ticket state per record),
* a read-only **PostgreSQL read model** in third normal form,
* a read-only **REST API**, and
* a read-only **GraphQL API**.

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
    APP["legacy-app<br/>Spring Boot"] --> DB[("PostgreSQL<br/>schema legacy")]
  end
  DB -- "logical decoding" --> DBZ["Debezium<br/>Kafka Connect"]
  DBZ --> RAW[["priv.ticketing.*.cdc.v1<br/>(tkt, tkt-cmt, tkt-req, usr)"]]
  subgraph adapter["Adapter"]
    KS["Kafka Streams<br/>join tickets, comments and users,<br/>decode the codes"]
    RM["Read model writer"]
  end
  RAW --> KS --> STATE[["pub.ticketing.ticket.state.v1<br/>compacted, Avro"]]
  STATE --> RM --> RMDB[("PostgreSQL<br/>schema readmodel (3NF)")]
  STATE -. "output port 1" .-> C1["consumers"]
  RMDB -. "output port 2" .-> C2["consumers"]
  RMDB --> PAPI["ticket-state-api<br/>Spring Boot"]
  PAPI -. "output ports 3 + 4<br/>REST, GraphQL" .-> C3["consumers"]
  MCP["MCP server"] -- "reads" --> PAPI
  MCP -- "update, comment" --> API
  GEN["generator.py<br/>simulated workers"] --> API
```

### Legacy data model vs. product model

The legacy database is deliberately legacy: third normal form, numeric codes and abbreviated column names (schema
[10_legacy-schema.sql](legacy-systems/ticketing/db/10_legacy-schema.sql)). The data product hides all of it. The adapter joins
the tables back together and decodes the codes, so consumers get one self-explanatory record per ticket.

| Legacy (`legacy.*`) | Data product `ticket-state` |
|---|---|
| `tkt` (`tkt_id`, `tkt_ttl`, `tkt_dsc`, `crt_ts`, `upd_ts`) | `id`, `title`, `description`, `createdAt`, `updatedAt` |
| `stat_cd` 1, 2, 3, 4 (`tkt_stat`) | `status` OPEN, IN_PROGRESS, RESOLVED, CLOSED |
| `prio_cd` 1, 2, 3, 4 (`tkt_prio`), **1 is the most urgent** | `priority` CRITICAL, HIGH, MEDIUM, LOW |
| `rptr_usr_id`, `asgn_usr_id` → `usr` (`usr_nm`) | `reporter`, `assignee` as names |
| `tkt_cmt` (`cmt_id`, `usr_id`, `cmt_txt`) → `usr` | `comments[]` embedded in the ticket, authors as names |
| `tkt_req` (`req_key`, `tkt_id`) | `requestId` on the ticket |

The product model is a different shape on purpose (one denormalized record instead of six joined tables), and the
read model re-normalizes it into its own, readable third normal form.

The data product is described by [ODPS](domains/ticketing/ticket-state/control-ports/ticket-state.odps.yaml) and one
ODCS contract per output port ([Kafka](domains/ticketing/ticket-state/output-ports/kafka/ticket-state.kafka.odcs.yaml), [PostgreSQL](domains/ticketing/ticket-state/output-ports/postgres/ticket-state.postgres.odcs.yaml)). The Avro schema
[ticket-state.avsc](domains/ticketing/ticket-state/output-ports/kafka/ticket-state.avsc) is the source of truth for the registered schema.

## Run it

Requirements: Docker with Compose, JDK 17, Maven, Python 3, [Platys](https://github.com/TrivadisPF/platys). On a fresh Linux machine, follow [docs/setup-linux.md](docs/setup-linux.md).

```bash
./deploy.sh
```

`deploy.sh` copies the project files into the Platys-generated stack, builds the three Java applications and their
images, starts everything with `docker compose up -d`, and registers the Debezium connector.

| What | URL |
|---|---|
| Ticketing UI (legacy) | http://localhost:28800 |
| REST API | http://localhost:28800/api/tickets |
| MCP server (Streamable HTTP) | http://localhost:28801/mcp |
| Product REST API (`ticket-state`, bearer token) | http://localhost:28802/api/tickets, OpenAPI at http://localhost:28802/ticket-state.openapi.yaml |
| Product GraphQL API (`ticket-state`) | http://localhost:28802/graphql, GraphiQL UI at http://localhost:28802/graphiql |
| Knowledge search (`knowledge-article`: REST, MCP at `/mcp`, search page at `/`) | http://localhost:28803, OpenAPI at http://localhost:28803/knowledge-search.openapi.yaml |
| Device GraphQL (`device`, bearer token) | http://localhost:28804/graphql, GraphiQL at http://localhost:28804/graphiql |
| Employee GraphQL (`employee`, bearer token) | http://localhost:28805/graphql, GraphiQL at http://localhost:28805/graphiql |
| Employee master (web page to manage employees; REST, no authentication) | http://localhost:28806 (REST: /api/employees) |
| AKHQ (Kafka UI) | http://localhost:28107 (`admin` / `abc123!`) |
| Kafka Connect UI | http://localhost:28103 |
| Keycloak (admin / `abc123!`) | http://localhost:28204 (realm `ticketing`) |
| Data Contract Manager | http://localhost:28382 (create an account on first visit) |
| Schema Registry | http://localhost:8081 |
| Create-ticket front door | `POST http://localhost:28740/create-ticket` (Redpanda Connect, bearer token required) |
| Read model | `psql -h localhost -U readmodel_reader -d ticketing` (password `readmodel_reader`) |

> **Authentication.** The front door, the product's REST and GraphQL APIs and the MCP endpoint need an OAuth2 access token from Keycloak (realm `ticketing`); the legacy UI and its REST API still have none. Everything is a local demo with demo secrets in the repository: do not expose it.
>
> ```bash
> TOKEN=$(curl -s -X POST localhost:28204/realms/ticketing/protocol/openid-connect/token \
>   -d grant_type=client_credentials -d client_id=demo-client -d client_secret=demo-client-secret | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
> curl -H "Authorization: Bearer $TOKEN" localhost:28802/api/tickets
> ```
>
> Clients: `demo-client` (curl, tests), `voicebot`, `mcp-server`, `device-advisor`; the secret of each is `<client>-secret`. Tokens live 1 hour. In GraphiQL add `{"Authorization": "Bearer <token>"}` on the Headers tab. See [ADR 0009](docs/adr/0009-oauth2-tokens-checked-in-the-services.md).
>
> **Which tickets a caller sees** ([ADR 0010](docs/adr/0010-ticket-access-policy-in-opa-for-a-trusted-subject.md)): the REST and GraphQL APIs ask the platform's Open Policy Agent (policy: [ticket-access.rego](domains/ticketing/ticket-state/output-ports/policy/ticket-access.rego)). `demo-client` has the role `ticketing-read-all` and sees every ticket. `mcp-server` has `ticketing-act-on-behalf`: it names the person it acts for in the header `X-On-Behalf-Of` and sees only the tickets that person reported or is assigned to (no header: no tickets). `voicebot` has no role. Naming a person without the role answers 403; a ticket of someone else answers 404. Try it with the token of `mcp-server`: `curl -H "Authorization: Bearer $TOKEN" -H 'X-On-Behalf-Of: frank' localhost:28802/api/tickets`. The MCP server forwards the `X-On-Behalf-Of` header of its own caller. Test the policy alone: `docker run --rm -v $PWD/domains/ticketing/ticket-state/output-ports/policy:/policy openpolicyagent/opa test /policy`.

> **Knowledge base** ([ADR 0014](docs/adr/0014-knowledge-base-as-okf-bundle-in-a-knowledge-domain.md), [design](docs/knowledge-base-design.md)): the domain `knowledge` holds articles as OKF Markdown in [domains/knowledge/articles](domains/knowledge/articles) (English and German). `knowledge-adapter` publishes them to `pub.knowledge.article.state.v1`; `knowledge-service` embeds them with `bge-m3` on a **natively installed Ollama** (`deploy.sh` checks it and pulls the model), stores them in Qdrant (meaning and BM25 together) and serves the search. The role `knowledge-read` (the bot, `voicebot`) shows `audience: public` articles only, `knowledge-read-internal` (`demo-client`, `mcp-server`) shows both. Try it: `curl -X POST localhost:28803/api/articles/search -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"query":"printer says paper jam but nothing is inside"}'`, or open http://localhost:28803 and paste a token. Edit or add a file in the articles folder and it is searchable after a few seconds. Test: `python3 domains/knowledge/tests/e2e.py` (24 golden questions, audiences, withdrawal, MCP, tokens).

> **Personal data** ([ADR 0012](docs/adr/0012-personal-data-masked-by-the-access-policy.md)): a person has a username plus first name, last name, email and phone (`reporterDetails`, `assigneeDetails`, `authorDetails`). The same policy folder ([pii-masking.rego](domains/ticketing/ticket-state/output-ports/policy/pii-masking.rego)) decides per field whether the REST and GraphQL APIs show it unmasked, partially masked or redacted: `demo-client` (`read-all`) sees all masked (`f***@example.com`, phone `[REDACTED]`); `mcp-server` acting for `frank` sees only Frank's own data unmasked; the role `ticketing-read-pii` (held by no client by default) sees everything. In PostgreSQL `readmodel_reader` reads only the masked view `readmodel.person_masked`. The Kafka topic carries the personal data unmasked.

## Demo script

1. **The legacy system.** Open the UI, create a ticket as `frank`. Show it knows nothing about Kafka. **+ New person** adds a person (username, optional first and last name, email, phone; the username is stored in lower case and must not exist in any case); the reporter, assignee and comment author fields search the existing people as you type (`GET /api/persons?q=`, `POST /api/persons`). The web pages accept only existing people; the REST API still creates a person the first time it sees a valid new username. People cannot be edited or deleted.
2. **Automatic creation.** `curl -X POST localhost:28800/api/tickets -H 'Content-Type: application/json' -H 'Idempotency-Key: demo-1' -d '{"title":"VPN down","priority":"HIGH","reporter":"voicebot"}'`. Repeat the same call: HTTP 200 and the same ticket, no duplicate.
3. **The data product.** In AKHQ open topic `pub.ticketing.ticket.state.v1`: one record per ticket, keyed by ticket id. Open *Schema Registry* to see the Avro schema, and the `priv.ticketing.*` topics to show the private raw change records the adapter works from.
4. **Contracts.** Show `domains/ticketing/ticket-state`: the ODPS descriptor in `control-ports/` and the two ODCS contracts in `output-ports/`.
5. **State changes.** In the UI assign the ticket and move it through `IN_PROGRESS` → `RESOLVED`; add a comment. Each change re-emits the *full* ticket on `pub.ticketing.ticket.state.v1` (`domains/ticketing/ticket-state/tests/consume-ticket-state.sh` prints them live). Try an invalid move (`OPEN` → `CLOSED`): rejected by the legacy system.
6. **Compaction.** Make several changes to one ticket, wait ~30 s, and re-read the topic from the beginning: only the latest state per ticket remains. (Aggressive compaction settings, see below.)
7. **More output ports.** The same data again as a REST API (`curl -H "Authorization: Bearer $TOKEN" "localhost:28802/api/tickets?status=OPEN"`) and a GraphQL API (open GraphiQL and run `{ tickets(filter: {status: OPEN}) { id title reporter comments { author text } } }`), both read-only and in the shape of the Kafka record. And relationally: `psql -h localhost -U readmodel_reader -d ticketing -c 'select * from readmodel.ticket'`. Same data, normalized (`person`, `status`, `priority`). Show that the reader role cannot write.
8. **Simulated users.** `python3 legacy-systems/ticketing/simulator/generate.py --speed 5` makes workers pick up open tickets, comment and resolve them (reopening some). Add `--create-rate 6` to also create tickets, some as reporter `voicebot`.
9. **MCP.** Point an MCP client at `http://localhost:28801/mcp` (it must send a bearer token): tools `createTicket`, `listTickets`, `getTicket`, `updateTicket`, `addComment`. Reads go through the data product's REST API, `createTicket` sends a command through the front door (it answers a `requestId`; find the ticket with `listTickets(requestId=...)` a few seconds later), and only `updateTicket` and `addComment` still call the legacy application, because no command exists for them yet.

## Creating tickets by command

```mermaid
flowchart LR
  BOT["Voice bot / generator<br/>(HTTP only)"] -- "POST /create-ticket" --> FD["Front door<br/>Redpanda Connect"]
  FD -- "202 + requestId" --> BOT
  FD --> CMD[["priv.ticketing.create-ticket.command.v1<br/>Avro, header requestId"]]
  CMD --> H["command-handler"]
  H -- "POST /api/tickets<br/>Idempotency-Key = requestId" --> APP["legacy-app"]
  H -. "refused (400/409)" .-> REJ[["priv.ticketing.create-ticket-rejected.event.v1"]]
  APP -.-> STATE[["pub.ticketing.ticket.state.v1<br/>carries requestId"]]
```

* `curl -X POST localhost:28740/create-ticket -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{"title":"VPN down","priority":"HIGH","reporter":"voicebot"}'` answers `202 {"requestId":"..."}`; invalid input answers `400 {"error":"..."}` and never reaches Kafka.
* The ticket appears a moment later. Find it by request id: `select * from readmodel.ticket where request_id = '<requestId>'`, or watch `pub.ticketing.ticket.state.v1` for the `requestId` field.
* The topics belong to the ticketing domain, not to the legacy system, and are **not data products**: no data contract, the Avro schemas in [domains/ticketing/commands/create-ticket/schemas](domains/ticketing/commands/create-ticket/schemas) are the contract ([ADR 0007](docs/adr/0007-create-ticket-by-command-topic.md)).
* A command the legacy system refuses is published on `priv.ticketing.create-ticket-rejected.event.v1`; an unreachable legacy system is retried with backoff. A retry by the caller creates a second ticket (a new request id).
* The UI and manual entry keep using the synchronous legacy REST API; the MCP server uses the front door and the data product's APIs (see demo step 9). The generator creates `voicebot` tickets through the front door; `python3 legacy-systems/aristech-voicebot/simulator/send.py --new-ticket-share 0.5` makes the fake bot ask for a ticket first and reference it in the conversation.

## Chat & voice domain: `conversation-event`

```mermaid
flowchart LR
  BOT["Voice bot<br/>(external, unchanged)"] -- "webhook POST /aristech<br/>German JSON" --> RPC["Redpanda Connect"]
  RPC --> RAW[["priv.chatvoice.bot-webhook.event.v1<br/>(private topic)"]]
  RAW --> AD["chatvoice-adapter (Python)<br/>map + conform to Avro"]
  AD --> EV[["pub.chatvoice.conversation.event.v1<br/>Avro, 7 days retention"]]
  EV -.-> TICK["join with ticket-state<br/>via optional ticketId"]
```

The bot is treated like the ticketing system: a legacy-style system that is never changed. Redpanda Connect only
receives its webhook and keeps the **raw payload** on a private topic (replayable). The Python adapter
(`domains/chatvoice/conversation-event/processing/adapter`, taken over from the `datamesh-demo` project) maps the German field names to the English
contract ([mapping table](domains/chatvoice/conversation-event/processing/adapter/mapping.py)), adds `receivedAt` and a generated `conversationId`
when the bot sends a placeholder id, sets `channel=VOICE`, and publishes to `pub.chatvoice.conversation.event.v1`.

* The data product is an **immutable event stream** (7 days retention), unlike the compacted `pub.ticketing.ticket.state.v1` ([ADR 0005](docs/adr/0005-conversation-events-are-an-event-stream.md)). Contracts: [ODPS](domains/chatvoice/contracts/conversation-event.odps.yaml), [ODCS](domains/chatvoice/contracts/conversation-event.kafka.odcs.yaml), [Avro](domains/chatvoice/contracts/conversation-event.avsc).
* `customerNumber` and `postalCode` are **personal data** and classified as PII in the contract. **No masking is applied yet**; that is the next step.
* `receivedAt` is when the adapter received the message, not the time of the conversation (the bot sends none). A retried bot message with a placeholder id becomes a second event.
* **Fake bot** for the demo: `python3 legacy-systems/aristech-voicebot/simulator/send.py --count 10 --ticket-share 0.3` posts bot-style payloads to the webhook; some reference real tickets through `ticketId`.
* **Connecting the real bot:** point its webhook at `http://<host>:28741/aristech`. If its payload differs from the sample (`domains/chatvoice/conversation-event/input-ports/bot-webhook/samples`), only `mapping.py` and its tests change.
* Offline test of the mapping: `cd domains/chatvoice/conversation-event/processing/adapter && python3 -m unittest discover -s tests`. End-to-end against the running stack: `domains/chatvoice/conversation-event/tests/e2e.sh`.

## Devices domain

The `devices` domain draws on a legacy **print management system** (the schema `pm` of the PostgreSQL database `devices`, next to the `readmodel` schema of the product, as `ticketing` holds `legacy` and `readmodel`; abbreviated names and numeric codes, like the print server and device inventory of a real organisation). It offers **one data product, `device`** ([ADR 0015](docs/adr/0015-one-device-product-with-a-graphql-port-over-a-read-model.md), which refines [ADR 0013](docs/adr/0013-device-feedback-on-tickets-from-a-device-domain.md)), filled by change data capture and a Redpanda Connect stream per dataset, with three output ports:

* Kafka `pub.devices.device.state.v1`: compacted, keyed by the device tag. Status and error codes are decoded (`ERROR`, `PAPER_JAM`, ...).
* Kafka `pub.devices.print-job.event.v1`: 7 days, keyed by printer; the username is personal data and unmasked on the topic.
* **GraphQL** `http://localhost:28804/graphql` (GraphiQL at `/graphiql`, bearer token needed): a device with its print jobs in one query, `{ device(tag:"PRT-2F-01") { status lastError printJobs(outcome: FAILED) { username error } } }`, also `devices(filter)` and `printJobs(filter)`. It reads a PostgreSQL read model (database `devices`) that the same application fills from the two topics. The usernames of print jobs follow an Access Policy ([device-access.rego](domains/devices/device/output-ports/policy/device-access.rego)): `demo-client` has `devices-read-jobs` and sees every job with the username masked (`f***k`); `devices-read-pii` (held by no client) sees it unmasked; `mcp-server`, naming a person in `X-On-Behalf-Of`, sees only that person's jobs unmasked; a caller without a role sees no jobs. Devices carry no personal data and are open to every caller with a token.
* **Traffic:** `python3 legacy-systems/printmgmt/simulator/simulate.py` (random jobs and faults), `... jam --printer PRT-2F-01 --user frank`, `... reset`.
* **Ticket advisor** ([ADR 0013](docs/adr/0013-device-feedback-on-tickets-from-a-device-domain.md)): the application `domains/ticketing/ticket-advisor` reads `ticket-state`, `device-state` and `print-job-event`, and comments on open tickets that carry a device tag (or mention a printer, when the reporter has recent print jobs) with the device's status and last error, the reporter's own failed jobs on it, the number of other recent tickets naming it and a likely cause, as `device-advisor`. It comments once per ticket and sends the comment through the add-comment front door with its own Keycloak client. Try it: `python3 legacy-systems/printmgmt/simulator/simulate.py jam --printer PRT-2F-01 --user frank`, then create a ticket with device tag `PRT-2F-01` at `http://localhost:28800/tickets/new?device=PRT-2F-01` and open it a few seconds later. Rules test: `cd domains/ticketing/ticket-advisor && mvn test`; end to end: `domains/ticketing/ticket-advisor/tests/e2e.sh`. An existing stack needs the new Keycloak client: recreate the keycloak container (the realm is imported only on its first start).
* Offline test of the mappings: `docker run --rm -v "$PWD/domains/devices/device/processing:/c:ro" docker.redpanda.com/redpandadata/connect:4 test /c/...`. The policy: `docker run --rm -v $PWD/domains/devices/device/output-ports/policy:/policy openpolicyagent/opa test /policy`. The GraphQL API and its access rules: `cd domains/devices/device/processing/api && mvn test` (Testcontainers). Against the running stack: `domains/devices/device/tests/e2e.sh` (Kafka) and `domains/devices/device/tests/e2e-graphql.sh` (GraphQL). An existing stack needs the new Keycloak roles: recreate the keycloak container.

## Employees domain

The `employees` domain is the **master of the personal data** of the people of the company ([ADR 0016](docs/adr/0016-employee-master-feeds-the-legacy-usr-table.md)). Unlike the other domains it has no legacy system to wrap: its own application, the **employee master** (`domains/employees/employee/processing/master-app`, brought over from the customer data product of `datamesh-demo`), keeps the employees in the schema `hr` of the PostgreSQL database `employees`, and publishes every change through a **transactional outbox** that Debezium sends to Kafka. It offers **one data product, `employee`**, with two output ports:

* Kafka `pub.employees.employee.state.v1`: compacted, keyed by the employee id, one full Avro record per employee (name, email, phones, addresses, department, job title, location, `active`). The username is the identifier the other systems know a person by. The topic carries personal data unmasked.
* **GraphQL** `http://localhost:28805/graphql` (GraphiQL at `/graphiql`, bearer token needed): `employee(username)` and `employees(filter)`. Work data is open to every caller with a token; personal data follows an Access Policy ([employee-access.rego](domains/employees/employee/output-ports/policy/employee-access.rego)): masked (`F***`, `f***@example.com`, `[REDACTED]`) unless the caller holds `employees-read-pii` (held by no client) or names the employee in `X-On-Behalf-Of` (`mcp-server`), who then sees their own data unmasked.

The employee is the **master of the table `usr`** of the ticketing legacy application: the stream `employee-to-legacy-usr` upserts the first name, last name, email and first phone number by username, never deleting a person, and the legacy application accepts no personal data of its own (adding a person there takes a username only). The legacy seed no longer contains names; the ten seeded employees (`frank` ... `erin`) reach it when `deploy.sh` has the master publish them, and the change flows on to ticket-state through the existing change data capture of `usr`.

* The master has a small web page, `http://localhost:28806`, to list, filter, add and edit employees (and set one inactive). Its REST API has no authentication (demo): `curl http://localhost:28806/api/employees`, `PUT /api/employees/{username}` creates or replaces an employee (never deleted: set `"active": false`), `POST /api/employees/republish` publishes every employee again.
* Tests: `cd domains/employees/employee/processing/master-app && mvn test` and `.../processing/api && mvn test` (Testcontainers); the policy `docker run --rm -v $PWD/domains/employees/employee/output-ports/policy:/policy openpolicyagent/opa test /policy`; the mapping into `usr` `docker run --rm -v "$PWD/domains/employees/employee/processing:/c:ro" docker.redpanda.com/redpandadata/connect:4 test /c/employee-to-legacy-usr.stream_test.yaml`. Against the running stack: `domains/employees/employee/tests/e2e.sh`. An existing stack needs the new Keycloak role `employees-read-pii` (recreate the keycloak container) and a restart of the Redpanda Connect container for the new stream, both done by `deploy.sh` / compose as usual.

## Data Contract Manager

The platform includes the Data Contract Manager (Entropy Data community edition, enabled with `DATA_CONTRACT_MANAGER_enable` in the Platys `config.yml`, with its own PostgreSQL container). It is the catalogue for the data products (ODPS) and data contracts (ODCS) in `domains/`.

Register everything with [deploy/register-contracts.py](deploy/register-contracts.py): it creates one owning team per domain, then every `*.odcs.yaml`, then every `*.odps.yaml`, using the `id` inside each file, so running it again updates in place.

1. Sign up at http://localhost:28382, create an organization, and create an **organization-scoped** API key in its settings (a user-scoped key cannot create teams).
2. `pip install pyyaml`, then `DCM_API_KEY=<key> python3 deploy/register-contracts.py` (or put the key in the git-ignored file `.dcm-api-key`). `--dry-run` lists what would be sent.

`./deploy.sh` runs this registration as its last step when `DCM_API_KEY` is set or `.dcm-api-key` exists, and adds `--link-git` when `DCM_GIT_TOKEN` is set too. Without a key the step is skipped. A failed registration does not stop the deployment.

**Linked to Git.** With `--link-git` the script also connects every contract and product to its YAML file in this repository (branch `main`), so the manager shows the sync status and can pull and push. The manager reads GitHub with an organization credential that the script creates from `DCM_GIT_TOKEN` (a fine-grained token for this repository, *Contents: read*; add *write* to push from the manager). Only files identical to `origin/main` are linked, so push before you run it. The repository is the source of truth: after linking, pull each item once (`POST /api/datacontracts/{id}/gitconnection/pull`, same for `dataproducts`) to set the sync baseline. Contracts name their owning team in `team.name`, because a pull from Git reads the owner from the file.

Platys already generates the manager's bootstrap settings (organization, owner and API key created on first start), but the newest published Community Edition image (2.1.13) does not read them yet, so the sign-up above is still manual.

## Generator

```
python3 legacy-systems/ticketing/simulator/generate.py [--url URL] [--create-rate PER_MIN] [--workers N] [--speed X]
```

Ticket creation is **off** by default (`--create-rate 0`); workers are on, so tickets entered by hand (or by a
voice-bot) are worked on too. `--speed` multiplies all worker delays away.

## Guarantees of the data product

* **Kafka port:** at-least-once, ordered per ticket (key = ticket id), duplicates possible but harmless because each record is a full state. Schema compatibility: `BACKWARD`.
* **PostgreSQL port:** read-only, eventually consistent with the legacy system (no lag promised).
* **Demo-only:** the topic uses aggressive compaction (`segment.ms=10000`, `min.cleanable.dirty.ratio=0.01`, ...) so compaction is visible within seconds ([topics.yml](domains/ticketing/ticket-state/output-ports/kafka/topics.yml)). Never use these settings in production.

## Repository layout

Everything a data product needs lives in its own folder, split by the role of the part. Legacy systems are not part of
any product or domain: one domain may draw on several of them and one may feed several domains, so each has its own
folder at the top level.

```
legacy-systems/<application>/ one folder per traditional application: its code, DB schema and demo simulator
domains/<domain>/
  <data-product>/
    input-ports/<port>/       how the product receives its data: CDC connector and DB access, webhook stream, private topics
    processing/               the inside of the product: the adapter (Maven module or Python app)
    output-ports/<port>/      what consumers get: Avro schema, ODCS contract, topic definition, read-model DDL
    control-ports/            ODPS descriptor and governance settings (Schema Registry compatibility)
    tests/                    end-to-end checks and demo viewers
  commands/<command>/         command interface of a domain (front door, handler, schemas, topics); not a data product

legacy-systems/ticketing/     app, db (legacy schema), simulator (generator)
legacy-systems/printmgmt/     legacy print management: db (schema), simulator
legacy-systems/aristech-voicebot/  the external voice bot: only its simulator (fake bot) is ours
domains/ticketing/            ticket-state (CDC -> adapter -> Kafka + PostgreSQL), commands/create-ticket and add-comment, mcp-server (AI agent interface), ticket-advisor
domains/chatvoice/            conversation-event (webhook -> adapter -> Kafka)
domains/devices/              device (CDC of the legacy print management -> Redpanda Connect -> Kafka, GraphQL over a read model)
domains/employees/            employee (employee master with a transactional outbox -> Kafka, GraphQL over a read model; feeds legacy.usr)
deploy.sh                     entry point: copies project files into infra/platys by convention, builds, starts, registers
deploy/                       platform glue: docker-compose.override.yml, Keycloak realm, shared Redpanda Connect config, schema registration
infra/platys/                 Platys config.yml (the generated stack is not versioned)
docs/adr/                     architecture decision records
```

`deploy.sh` finds product files by name, so a new product needs no change to it: `*.sql` (numbered, run in order: legacy
schema 10, CDC access 20, read model 30), `topics.yml` (Jikkou), `connector.json` (Debezium), `*.stream.yaml`
(Redpanda Connect) and `schema-registry.json` (compatibility rules).

The Platys stack follows `develop` because the Redpanda Connect service only exists there ([ADR 0006](docs/adr/0006-platys-develop-stack-for-redpanda-connect.md)).

`infra/platys` is generated by Platys (`platys gen`) from `config.yml`, created once with `platys init`; only `config.yml` is versioned and `deploy.sh` runs `platys gen` on a fresh clone, so every other
Platys service can be enabled later by flipping its flag. Project files are never edited inside it; `deploy.sh` copies
them in (those copies are git-ignored).

## Kafka topic names

Every topic of a domain is named `<pub|priv>.<domain>.<name>.<state|event|cdc|command>.v<n>`, for example `pub.ticketing.ticket.state.v1` or `priv.ticketing.create-ticket.command.v1` ([ADR 0011](docs/adr/0011-kafka-topic-naming-convention.md)). `pub` topics are output ports of a data product, `priv` topics are not; `state` and `cdc` topics are compacted; `n` goes up only for a breaking schema change. `deploy.sh` checks the names before it starts anything (Jikkou for the pattern, `deploy/check-topics.py` for domain, visibility and compaction) and does a one-time clean reset when it finds the topics under their old names.

## Tests

* `mvn test` runs the legacy API and the product API (REST and GraphQL) integration tests against a real PostgreSQL and a real OPA loaded with the Access Policy (Testcontainers, needs Docker), and the command handler tests. The Rego unit tests of the policy run with `opa test` (also from `deploy.sh`).
* `domains/ticketing/ticket-state/tests/e2e-api.sh` requests a ticket through the front door and checks that the REST API, the GraphQL API and the Kafka record agree on it, and that the Access Policy shows it only to the reporter's Subject.
* `domains/ticketing/mcp-server/tests/e2e.py` drives the MCP tools over Streamable HTTP, including the read-through-the-product behaviour.
* `domains/ticketing/commands/create-ticket/tests/e2e.sh` tests the command path: front door, handler, ticket carrying the request id, a 400 for an invalid command, and a rejection.
* `domains/ticketing/commands/add-comment/tests/e2e.sh` tests the add-comment command: front door (`POST :28742/add-comment`, bearer token), the comment on the ticket, a 400 for a blank text and a rejection event for an unknown ticket. The legacy API has no idempotency key for comments, so delivery is at least once.
* `domains/ticketing/ticket-state/tests/e2e-device-tag.sh` creates a ticket with a device tag in the legacy system and checks it on the Kafka topic, in the read model and in the product REST API. In the legacy UI the tag is an optional field of the new-ticket form, pre-filled from a link such as `/tickets/new?device=PRT-3F-02` ([ADR 0013](docs/adr/0013-device-feedback-on-tickets-from-a-device-domain.md)).
* `domains/ticketing/ticket-state/tests/e2e.sh` (against the running stack) creates a ticket and a comment via the API and asserts the expected record on `pub.ticketing.ticket.state.v1` and in the read model.
