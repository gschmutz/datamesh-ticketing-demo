# Kafka topics are named `<pub|priv>.<domain>.<name>.<state|event|cdc|command>.v<n>`

Every topic that a domain owns follows one pattern: whether it is **public** or **private**, the **domain**, what the records are about, their **kind** (`state`: the latest state per key on a compacted topic; `event`: an immutable stream; `cdc`: raw change records of a legacy table; `command`: a request for the domain to do something), and the **major version** of the schema. `pub` means the topic is an Output Port of a Data Product, so it has a Data Contract and outside consumers may read it; everything else is `priv`. `n` counts breaking schema changes: compatible changes (BACKWARD in Schema Registry) stay on `v1`, a breaking change creates `v2` as a new topic that runs next to `v1` until the consumers have moved. `state` and `cdc` topics are compacted, `event` and `command` topics are not.

| was | is |
|---|---|
| `ticketing.internal.legacy.tkt`, `.tkt_cmt`, `.tkt_req`, `.usr` | `priv.ticketing.tkt.cdc.v1`, `priv.ticketing.tkt-cmt.cdc.v1`, `priv.ticketing.tkt-req.cdc.v1`, `priv.ticketing.usr.cdc.v1` |
| `ticket-state` | `pub.ticketing.ticket.state.v1` |
| `create-ticket-command` | `priv.ticketing.create-ticket.command.v1` |
| `create-ticket-rejected` | `priv.ticketing.create-ticket-rejected.event.v1` (a refusal is something that happened, not a request) |
| `chatvoice.internal.bot.raw` | `priv.chatvoice.bot-webhook.event.v1` |
| `conversation-event` | `pub.chatvoice.conversation.event.v1` |

The convention is checked twice, before anything is started. Jikkou checks the name pattern: `JIKKOU_validation_default_topic_name_regex` in `infra/platys/config.yml` holds the one regex (without `^` and `$`, which Jikkou does not need and compose would try to interpolate), Platys puts it into the Jikkou container, and `deploy.sh` reads it from the generated `docker-compose.yml` to run `jikkou validate` before anything is started. `deploy/check-topics.py` checks what Jikkou cannot express: the domain segment is the domain folder the `topics.yml` lives in, `pub` topics are in `output-ports/` and every topic there is `pub`, and `state` and `cdc` are compacted while `event` and `command` are not. Debezium names topics `<prefix>.<schema>.<table>`, so the connector routes each table to its name with one `RegexRouter` per table.

The change was made as a **clean reset**, not a migration. `deploy/migrate-topic-names.sh` runs once from `deploy.sh` when the old topics still exist: it stops the services that use them, removes the Debezium connector with its offsets and replication slot (else it would not take a new snapshot), the old topics, the Kafka Streams topics and consumer groups of the adapter, and the old Schema Registry subjects. The CDC and state topics are rebuilt from the legacy database; the conversation events older than the reset are dropped.

* **Considered, keeping the plain names and recording visibility only in the contracts:** no churn, but nothing in a topic list says who may read a topic, which domain owns it or whether it is compacted, and a breaking schema change has no place to go.
* **Considered, keeping the old topics running next to the new ones:** the safe route for a production system. For a demo that rebuilds from its own source it would double the topics and the services for no gain.
* **Cost:** the schema subjects follow the topic names (TopicNameStrategy), so every consumer, test, contract and document that names a topic had to change, and `v1` is in every name even where no `v2` is ever planned. Naming a source table after its legacy name (`tkt-cmt`) keeps the trace to the source but leaves cryptic names in the topic list.
* **Not covered:** the topics that frameworks and the platform create themselves (Kafka Streams `ticketing-adapter-*`, Kafka Connect and Schema Registry system topics, `jikkou-resource-change-event`) and the consumer group ids.
* **Related:** the glossary terms **Public Topic** and **Private Topic** replace *Internal Topic*. The earlier ADRs keep the topic names of their time.
