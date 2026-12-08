# Using the ticket-state data product

The **ticket-state** data product (domain `ticketing`) publishes the latest
state of every ticket, with its comments, as one denormalized record. It is
fed from the legacy ticketing database and is eventually consistent with it.

It has four output ports. They all show the same tickets in the same shape.

| Port | Use it to | Access | Personal data (PII) |
|------|-----------|--------|---------------------|
| **Kafka** `pub.ticketing.ticket.state.v1` | Rebuild the state, react to changes | Open topic | **Unmasked** |
| **REST API** `/api/tickets` | Fetch or list tickets | OAuth2 token and Access Policy | Masked by policy |
| **GraphQL** `/graphql` | Same, with field selection | OAuth2 token and Access Policy | Masked by policy |
| **PostgreSQL** schema `readmodel` | Join with SQL | Read-only database role | Masked (view `person_masked`) |

Contracts live in `domains/ticketing/ticket-state/output-ports/`. Background:
[ADR 0009](../docs/adr/0009-oauth2-tokens-checked-in-the-services.md) (tokens),
[0010](../docs/adr/0010-ticket-access-policy-in-opa-for-a-trusted-subject.md) (access policy),
[0012](../docs/adr/0012-personal-data-masked-by-the-access-policy.md) (PII).
Addresses are those of the local demo stack (`./deploy.sh`).

## The ticket

| Field | Type | Meaning |
|-------|------|---------|
| `id` | long | Ticket id (the Kafka key, as a string) |
| `title` | string | |
| `description` | string, nullable | |
| `priority` | `LOW` `MEDIUM` `HIGH` `CRITICAL` | |
| `status` | `OPEN` `IN_PROGRESS` `RESOLVED` `CLOSED` | |
| `reporter` | string | Username of the reporter |
| `assignee` | string, nullable | Username of the assignee |
| `reporterDetails`, `assigneeDetails` | person, nullable | Personal data, see below |
| `deviceTag` | string, nullable | Tag of the device the ticket is about, for example `PRT-3F-02`. Free text, not validated, may name no known device. Join key to the devices domain |
| `requestId` | string, nullable | Idempotency key the ticket was created with |
| `createdAt`, `updatedAt` | timestamp | `updatedAt` also moves when a comment is added |
| `comments` | list | Append-only, ordered by `id`: `id`, `author`, `authorDetails`, `text`, `createdAt` |

A **person** has `firstName`, `lastName`, `email`, `phone`, each optional.
The legacy system may hold none, then the whole object is null.

Timestamps are epoch milliseconds in Kafka and ISO-8601 UTC strings in REST
and GraphQL.

---

## 1. Kafka port

| | |
|---|---|
| Topic | `pub.ticketing.ticket.state.v1` (compacted, 1 partition) |
| Key | ticket id as a **string** (not Avro) |
| Value | Avro `TicketState`, subject `pub.ticketing.ticket.state.v1-value` (BACKWARD) |
| Delivery | at least once, ordered per ticket |

Rules:

- **Every record is the full state** of the ticket. The last record per key
  wins. Replay from the beginning to rebuild the current state.
- **A null value is a tombstone**; drop the key.
- Duplicates are harmless because every record is complete. To learn *what
  changed*, compare two consecutive states yourself.
- **The records carry PII unmasked.** Masking is applied by the other three
  ports only. Be sure a reader of the topic is allowed to see personal data.
- Enum values are upper case.

### From the shell

The repo has a small consumer that prints key and value:

```sh
domains/ticketing/ticket-state/tests/consume-ticket-state.sh               # from the beginning
domains/ticketing/ticket-state/tests/consume-ticket-state.sh --from-beginning --max-messages 3
```

It runs `kafka-avro-console-consumer` in the Schema Registry container. The
key must be read with the String deserializer; without it the tool fails
with "Unknown magic byte". Avro JSON wraps nullable values
(`{"string": "..."}`).

### From Python

`pip install confluent-kafka[avro]`. Inside the stack use `kafka-1:19092`
and `http://schema-registry-1:8081`; from the host `localhost:9092` and
`http://localhost:8081`.

```python
from confluent_kafka import Consumer
from confluent_kafka.schema_registry import SchemaRegistryClient
from confluent_kafka.schema_registry.avro import AvroDeserializer
from confluent_kafka.serialization import MessageField, SerializationContext

deserialize = AvroDeserializer(SchemaRegistryClient({"url": "http://localhost:8081"}))
consumer = Consumer({
    "bootstrap.servers": "localhost:9092",
    "group.id": "my-ticket-reader",
    "auto.offset.reset": "earliest",
})
consumer.subscribe(["pub.ticketing.ticket.state.v1"])

tickets = {}                       # ticket id -> latest TicketState
idle = 0
while idle < 3:                    # stop when caught up; a service keeps looping
    msg = consumer.poll(2.0)
    if msg is None:
        idle += 1
        continue
    idle = 0
    if msg.error():
        continue
    key = msg.key().decode()
    if msg.value() is None:
        tickets.pop(key, None)     # tombstone
    else:
        tickets[key] = deserialize(
            msg.value(), SerializationContext(msg.topic(), MessageField.VALUE))
consumer.close()

open_tickets = [t for t in tickets.values() if t["status"] == "OPEN"]
```

---

## 2. REST API and GraphQL ports

Both are served by `ticket-state-api` on `http://localhost:28802` and apply
the same Access Policy and the same masking.

Contracts: `rest-api/ticket-state.openapi.yaml`,
`graphql/ticket-state.graphqls`.

### Token

Every call needs an OAuth2 access token from the `ticketing` realm (client
credentials, audience `ticketing`):

```sh
TOKEN=$(curl -s -X POST localhost:28204/realms/ticketing/protocol/openid-connect/token \
  -d grant_type=client_credentials \
  -d client_id=demo-client -d client_secret=demo-client-secret \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
```

A second token, `ACT_TOKEN`, is for a caller that acts on behalf of a person
(the client `mcp-server`, role `ticketing-act-on-behalf`). Send it together
with the header `X-On-Behalf-Of: <username>`:

```sh
ACT_TOKEN=$(curl -s -X POST localhost:28204/realms/ticketing/protocol/openid-connect/token \
  -d grant_type=client_credentials \
  -d client_id=mcp-server -d client_secret=mcp-server-secret \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
```

### Which tickets you see

Decided by the Access Policy (OPA, `policy/ticket-access.rego`) from the
roles in your token:

| Role | Effect |
|------|--------|
| `ticketing-read-all` | You see every ticket. Held by `demo-client` |
| `ticketing-act-on-behalf` | You name a person in the header `X-On-Behalf-Of` and see the tickets that person reported or is assigned to. Held by `mcp-server` |
| neither | You see no tickets |

- Naming a person without `ticketing-act-on-behalf` is answered **403**
  (`demo-client` gets 403 if it sends `X-On-Behalf-Of`).
- A ticket you may not see is answered **404** and left out of lists, so its
  existence is not revealed.

### Which personal data you see

Decided by `policy/pii-masking.rego`, per person and field:

| Caller | firstName, lastName | email | phone |
|--------|--------------------|-------|-------|
| Role `ticketing-read-pii`, or the person they act for is this person | as is | as is | as is |
| Sees tickets otherwise (`ticketing-read-all` or acting on behalf) | `F***` | `f***@example.com` | `[REDACTED]` |
| Sees no tickets | `[REDACTED]` | `[REDACTED]` | `[REDACTED]` |

In the demo realm no client holds `ticketing-read-pii`.

### REST

`GET /api/tickets` (newest first). Filters: `status`, `reporter`,
`assignee`, `requestId`; paging: `limit` (1 to 200, default 50), `offset`.

```sh
curl -s "localhost:28802/api/tickets?status=OPEN&limit=1" -H "Authorization: Bearer $TOKEN"
```

```json
[{
  "id": 54, "title": "e2e advisor: unknown device", "description": null,
  "priority": "MEDIUM", "status": "OPEN",
  "reporter": "frank", "assignee": null,
  "reporterDetails": {"firstName": "F***", "lastName": "M***",
                      "email": "f***@example.com", "phone": "[REDACTED]"},
  "assigneeDetails": null,
  "deviceTag": "PRT-9F-99", "requestId": null,
  "createdAt": "2026-12-08T06:26:28.845Z", "updatedAt": "2026-12-08T06:26:29.912Z",
  "comments": [{"id": 29, "author": "device-advisor", "authorDetails": null,
                "text": "Automatic check: the device tag ...",
                "createdAt": "2026-12-08T06:26:29.912Z"}]
}]
```

`GET /api/tickets/{id}` returns one ticket with its comments.

Acting on behalf of a person:

```sh
curl -s localhost:28802/api/tickets -H "Authorization: Bearer $ACT_TOKEN" -H "X-On-Behalf-Of: frank"
```

(`ACT_TOKEN` is the token from the section Token above.)

### GraphQL

`POST /graphql`, queries `ticket(id)` and `tickets(filter, limit, offset)`.
The filter takes `status`, `reporter`, `assignee`, `requestId`. Ids are
strings in GraphQL.

```sh
curl -s -X POST localhost:28802/graphql -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"query":"{ tickets(filter:{status:OPEN}, limit:1){ id title reporterDetails{ email phone } comments{ author text } } }"}'
```

Use GraphQL when you want only some fields; use REST for simple lists.

#### Try it in GraphiQL

GraphiQL is a browser page for writing and running queries, with the schema
and field docs on the side. Open <http://localhost:28802/graphiql>
(it redirects to `/graphiql?path=/graphql`).

The page itself needs no token, but **every query does**, so add the token
once:

1. Get a token as shown above and print it: `echo $TOKEN`.
2. In GraphiQL open the **Headers** tab at the bottom of the editor and enter

   ```json
   {"Authorization": "Bearer <paste the token here>"}
   ```

   To see what a person sees, use the token of `mcp-server` and add
   `"X-On-Behalf-Of": "frank"`.
3. Write a query and press the play button (or Ctrl+Enter):

   ```graphql
   {
     tickets(filter: {status: OPEN}, limit: 5) {
       id
       title
       deviceTag
       reporterDetails { firstName email phone }
       comments { author text }
     }
   }
   ```

Press Ctrl+Space in the editor for field suggestions, and open the
**Documentation** (book icon) to browse the types. Tokens expire after a
few minutes: if every query suddenly answers 401, paste a fresh one.

### Errors

| Status | Meaning |
|--------|---------|
| 400 | A bad filter or paging value |
| 401 | No token, or an invalid one |
| 403 | You named a person in `X-On-Behalf-Of` without being allowed to |
| 404 | No such ticket, or you may not see it |
| 503 | The policy service (OPA) is not reachable |

---

## 3. PostgreSQL port

A read-only relational copy, schema `readmodel`, database `ticketing`.

| | |
|---|---|
| Host | `localhost:5432` (inside the stack `postgresql:5432`) |
| User, password | `readmodel_reader` / `readmodel_reader` |
| Tables | `ticket`, `comment`, `status`, `priority` |
| View | `person_masked` (usernames with masked personal data) |

```sh
psql -h localhost -U readmodel_reader -d ticketing \
  -c "select t.id, t.title, t.status_code, p.username, p.email
        from readmodel.ticket t join readmodel.person_masked p on p.id = t.reporter_id
       order by t.id desc limit 3"
```

The table with the unmasked data (`readmodel.person`) is not readable with
this role. Never read the `legacy` schema; it is not part of the product.
Join `ticket.device_tag` to the devices domain to find the device.

---

## 4. Which port for what

| You want to... | Use |
|----------------|-----|
| Show a ticket or a list to a person | REST or GraphQL (masking and access are enforced) |
| Act for an end user so they see only their tickets | REST or GraphQL with `X-On-Behalf-Of` |
| Build a read model, react to changes | Kafka (and handle PII yourself) |
| Join tickets with other data in SQL | PostgreSQL |
