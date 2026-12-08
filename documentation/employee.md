# Using the employee data product

The **employee** data product (domain `employees`) is the master of the
personal data of the people of the company, and of where they work: name,
email, phone numbers, addresses, department, job title and location. The data
is entered in the employee master (a small application with a web page, see
section 4) and reaches the output ports a few seconds later. The ticketing
system gets the names, emails and phone numbers of its people from this
product, so a correction made in the master shows up on tickets too.

It has two output ports:

| Port | Holds | Use it to | Access | Personal data (PII) |
|------|-------|-----------|--------|---------------------|
| **Kafka** `pub.employees.employee.state.v1` | latest state of every employee | Keep a copy, react to a change of a person | Open topic | **names, email, phones, addresses unmasked** |
| **GraphQL** `/graphql` | the same, as a read model | Look a person up, list a department | OAuth2 token and Access Policy | masked by policy |

Contracts and policy live in `domains/employees/employee/output-ports/`.
Background: [ADR 0016](../docs/adr/0016-employee-master-feeds-the-legacy-usr-table.md).
Addresses are those of the local demo stack (`./deploy.sh`).

**Key idea:** the **username** (lower case, unique, never changes) is the
identifier every system uses for a person: ticketing persons and print jobs
carry it, so it is the join key to the other products. The Kafka key is the
stable **employee id** (a UUID), which also never changes.

---

## 1. Kafka port: employee state

| | |
|---|---|
| Topic | `pub.employees.employee.state.v1` (compacted, 1 partition) |
| Key | employee id, a **string** (not Avro) |
| Value | Avro `EmployeeState`, one full record per employee (schema: `employee-state.avsc`, subject `pub.employees.employee.state.v1-value`) |

| Field | Type | Meaning |
|-------|------|---------|
| `id` | string | Employee id (UUID), same as the key |
| `username` | string | The name the person is known by everywhere |
| `firstName`, `lastName` | string | **Personal data** |
| `email` | string, nullable | **Personal data** |
| `department`, `jobTitle`, `location` | string, nullable | Work data, for example `IT Support`, `Support Engineer`, `Bern Office` |
| `active` | boolean | `false` once the person has left; the record is kept |
| `phones` | array of `{number, type}` | **Personal data**; `type` is `WORK`, `MOBILE` or null |
| `addresses` | array of `{street, zipCode, city, country, type}` | **Personal data**; `type` is `WORK`, `HOME` or null; `country` is a two-letter code |
| `updatedAt` | timestamp | Latest change to the employee record |

Rules:

- **The last record per key wins**: every record is the full state, not a
  change. To know what changed, compare consecutive records.
- Employees are never deleted, so there are no tombstones in practice; treat a
  null value as a deletion anyway.
- The topic is compacted late, so older states of a person stay visible for a
  while. The order is guaranteed per employee only.
- Delivery is at least once: a record can arrive twice. That is harmless.
- **The topic carries personal data unmasked.** Masking is applied only by the
  GraphQL port, so only authorized readers should be given access to the topic.
- Every `./deploy.sh` run (and `POST /api/employees/republish`) publishes every
  employee again; this is the same state, not a change.

### From the shell

```sh
docker exec schema-registry-1 kafka-avro-console-consumer \
  --bootstrap-server kafka-1:19092 \
  --topic pub.employees.employee.state.v1 \
  --from-beginning --max-messages 3 \
  --property print.key=true \
  --property key.deserializer=org.apache.kafka.common.serialization.StringDeserializer \
  --property schema.registry.url=http://schema-registry-1:8081
```

The key must be read with the String deserializer, otherwise the tool fails
with "Unknown magic byte". Avro JSON wraps nullable values
(`"email":{"string":"alice.baumann@example.com"}`).

### From Python

`pip install confluent-kafka[avro]`. From the host use `localhost:9092` and
`http://localhost:8081`. This builds the current employees and groups the
active ones by department:

```python
from confluent_kafka import Consumer
from confluent_kafka.schema_registry import SchemaRegistryClient
from confluent_kafka.schema_registry.avro import AvroDeserializer
from confluent_kafka.serialization import MessageField, SerializationContext

deserialize = AvroDeserializer(SchemaRegistryClient({"url": "http://localhost:8081"}))

def read(topic, group):
    """Yield (key, value) until the topic is caught up. value is None for a tombstone."""
    consumer = Consumer({"bootstrap.servers": "localhost:9092",
                         "group.id": group, "auto.offset.reset": "earliest"})
    consumer.subscribe([topic])
    idle = 0
    while idle < 3:
        msg = consumer.poll(2.0)
        if msg is None:
            idle += 1
            continue
        idle = 0
        if msg.error():
            continue
        value = None if msg.value() is None else deserialize(
            msg.value(), SerializationContext(msg.topic(), MessageField.VALUE))
        yield msg.key().decode(), value
    consumer.close()

# the last record per employee wins
employees = {}
for employee_id, state in read("pub.employees.employee.state.v1", "my-employee-reader"):
    if state is None:
        employees.pop(employee_id, None)
    else:
        employees[employee_id] = state

by_department = {}
for e in employees.values():
    if e["active"]:
        by_department.setdefault(e["department"], []).append(e["username"])
print(by_department)
```

---

## 2. GraphQL port

One endpoint, `POST http://localhost:28805/graphql`, served by `employee-api`.
Contract: `graphql/employee.graphqls`. Timestamps are ISO-8601 UTC strings,
ids are strings. The API reads a PostgreSQL read model that it fills from the
topic, so it lags the master by a few seconds.

| Query | Returns |
|-------|---------|
| `employee(username)` | One employee by username (not case sensitive), or null |
| `employees(filter, limit, offset)` | Employees ordered by username. Filter: `department`, `location`, `active` (exact match) |

`limit` defaults to 50 and is at most 200; use `offset` to page.

### Token

The same Keycloak realm as the other products (client credentials, audience
`ticketing`):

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

Tokens live 1 hour.

### What you see

**Work data** (username, department, job title, location, `active`, and the
city, country and type of an address) is shown to every caller with a valid
token. **Personal data** is shown as the Access Policy
(`policy/employee-access.rego`, OPA) decides from the roles in your token and
the header `X-On-Behalf-Of`:

| Caller | Personal data of | Shown as |
|--------|------------------|----------|
| Any valid token (`demo-client`, `voicebot`) | everybody | masked (see below) |
| Role `employees-read-pii` (no demo client holds it) | everybody | as is |
| Role `ticketing-act-on-behalf` (`mcp-server`) plus `X-On-Behalf-Of: frank` | frank only | as is; everybody else stays masked |

Masked means:

| Field | Shown as |
|-------|----------|
| `firstName`, `lastName` | initial and `***`: `F***` |
| `email` | `f***@example.com` |
| `phones[].number` | `[REDACTED]` (the `type` stays) |
| `addresses[].street`, `zipCode` | `[REDACTED]` (`city`, `country`, `type` stay) |

Further rules:

- Naming a person in `X-On-Behalf-Of` without `ticketing-act-on-behalf` gives
  a `FORBIDDEN` error (`demo-client` with the header is refused).
- A subject wins over a role: with both, only the subject's own data is
  unmasked.
- If the policy cannot be evaluated, personal data is masked.
- There is no filter on a personal field, so a masked value cannot be probed.

### Examples

One employee, as `demo-client` sees them:

```sh
curl -s -X POST localhost:28805/graphql -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"query":"{ employee(username:\"frank\"){ username firstName lastName email department jobTitle location active phones{number type} addresses{street city country} } }"}'
```

```json
{"data":{"employee":{"username":"frank","firstName":"F***","lastName":"M***","email":"f***@example.com",
  "department":"Sales","jobTitle":"Account Manager","location":"Zurich HQ","active":true,
  "phones":[{"number":"[REDACTED]","type":"MOBILE"}],
  "addresses":[{"street":"[REDACTED]","city":"Zurich","country":"CH"}]}}}
```

The active people of a department:

```graphql
{ employees(filter: {department: "IT Support", active: true}, limit: 20) {
    username jobTitle location } }
```

What a person sees of their own data (`ACT_TOKEN`, header
`X-On-Behalf-Of: frank`):

```sh
curl -s -X POST localhost:28805/graphql -H "Authorization: Bearer $ACT_TOKEN" \
  -H "X-On-Behalf-Of: frank" -H 'Content-Type: application/json' \
  -d '{"query":"{ employee(username:\"frank\"){ firstName email phones{number} } }"}'
```

```json
{"data":{"employee":{"firstName":"Frank","email":"frank.meier@example.com","phones":[{"number":"+41 79 555 01 11"}]}}}
```

### Try it in GraphiQL

Open <http://localhost:28805/graphiql>. The page needs no token but every
query does: open the **Headers** tab at the bottom of the editor and enter

```json
{"Authorization": "Bearer <paste the token here>"}
```

Add `"X-On-Behalf-Of": "frank"` to see what a person sees. Press Ctrl+Space
for suggestions and open the documentation (book icon) to browse the types.

### Errors

GraphQL answers HTTP 200 with an `errors` list. A missing or invalid token is
answered with HTTP 401 before GraphQL runs. A refused request has
`extensions.classification: FORBIDDEN`:

```json
{"errors":[{"message":"This caller may not act on behalf of a subject (X-On-Behalf-Of)","extensions":{"classification":"FORBIDDEN"}}],"data":null}
```

---

## 3. Which port for what

| You want to... | Use |
|----------------|-----|
| Show who someone is next to their ticket or print job | GraphQL `employee(username)`, or the ticketing REST/GraphQL API, which already carries the name |
| List the people of a department or location | GraphQL `employees(filter)` |
| Show a person only their own personal data | GraphQL with `X-On-Behalf-Of` |
| Keep a copy of the people in your own system | Kafka employee state (handle it as personal data) |
| React when someone joins, moves or leaves | Kafka employee state (compare consecutive states; a leaver has `active=false`) |
| Join with tickets or print jobs | The `username`: the ticket's reporter or assignee, the print job's username |

## 4. Changing employees (the master)

The employee master is not an output port but the source: the only place where
employees are created or changed. It has a web page on
`http://localhost:28806` to list, filter, add and edit employees (a person who
left is unticked as active, never deleted), and a REST API under
`/api/employees`. Both have no authentication (demo only).

```bash
curl http://localhost:28806/api/employees
curl -X PUT http://localhost:28806/api/employees/erika.muster -H 'Content-Type: application/json' \
  -d '{"firstName":"Erika","lastName":"Muster","email":"erika.muster@example.com","department":"Sales","active":true,
       "phones":[{"number":"+41 79 000 11 22","type":"MOBILE"}]}'
```

`PUT` creates the employee (201) or replaces everything of the existing one
(200); the username in the path never changes. A few seconds later the person
is on the topic and in the GraphQL API, and the ticketing system shows the
name and email for that username. `POST /api/employees/republish` publishes
every employee again.
