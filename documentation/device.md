# Using the device data product

The **device** data product (domain `devices`) tells you what the company's
devices are, in what condition they are, and who printed what on them. Only
printers are simulated so far. The data is derived from the legacy print
management system and lags it by a few seconds.

It has three output ports:

| Port | Holds | Use it to | Access | Personal data (PII) |
|------|-------|-----------|--------|---------------------|
| **Kafka** `pub.devices.device.state.v1` | latest state of every device | Keep a copy, react to a device fault | Open topic | none |
| **Kafka** `pub.devices.print-job.event.v1` | one event per print job | Analyse or react to print jobs | Open topic | **username unmasked** |
| **GraphQL** `/graphql` | both, joined | Look up a device with its recent print jobs | OAuth2 token and Access Policy | username masked by policy |

Contracts and policy live in `domains/devices/device/output-ports/`.
Background: [ADR 0015](../docs/adr/0015-one-device-product-with-a-graphql-port-over-a-read-model.md).
Addresses are those of the local demo stack (`./deploy.sh`).

**Key idea:** the **device tag** (for example `PRT-3F-02`) is the label on the
device and the name of its print queue. It is the key of both topics and the
join key to tickets (`deviceTag` of a ticket, see
[ticket-state](ticket-state.md)). Print jobs carry the same `username` as the
ticketing persons.

---

## 1. Kafka port: device state

| | |
|---|---|
| Topic | `pub.devices.device.state.v1` (compacted, 1 partition) |
| Key | device tag, a **string** (not Avro) |
| Value | Avro `DeviceState`, one full record per device |

| Field | Type | Meaning |
|-------|------|---------|
| `tag` | string | Same as the key |
| `type` | `PRINTER` / `OTHER` | |
| `model`, `building`, `room`, `firmwareVersion` | string, nullable | |
| `floor` | int, nullable | |
| `status` | `ONLINE` `OFFLINE` `ERROR` `MAINTENANCE` | |
| `lastError` | string, nullable | `PAPER_JAM`, `TONER_LOW`, `TONER_EMPTY`, `COVER_OPEN`, `NETWORK_UNREACHABLE` or `UNKNOWN_<code>`; null when there is none |
| `tonerPercent` | int, nullable | |
| `lastSeenAt` | timestamp, nullable | |
| `updatedAt` | timestamp | Latest change to the device record |

Rules: the **last record per key wins** (every record is the full state), a
null value is a tombstone, and compaction runs late, so older states of a
device stay visible for a while. A device record carries no personal data.

## 2. Kafka port: print job events

| | |
|---|---|
| Topic | `pub.devices.print-job.event.v1` (not compacted, kept **7 days**) |
| Key | device tag of the printer, a string |
| Value | Avro `PrintJobEvent`, one record per print job |

| Field | Type | Meaning |
|-------|------|---------|
| `jobId` | long | Job id in the print management system |
| `printer` | string | Device tag, same as the key |
| `username` | string | Who printed (**personal data, unmasked**) |
| `pages` | int | |
| `outcome` | `PRINTED` / `FAILED` | |
| `error` | string, nullable | Why it failed, same values as `lastError`; null when it printed |
| `printedAt` | timestamp | |

Rules: this is an event stream, not a state. Read from the beginning to see
the whole retention period. Delivery is at least once, so **de-duplicate on
`jobId`**. A record says who printed and when, never what. Only authorized
readers of this topic should be given access, because of the username.

### From the shell

```sh
docker exec schema-registry-1 kafka-avro-console-consumer \
  --bootstrap-server kafka-1:19092 \
  --topic pub.devices.device.state.v1 \
  --from-beginning --max-messages 3 \
  --property print.key=true \
  --property key.deserializer=org.apache.kafka.common.serialization.StringDeserializer \
  --property schema.registry.url=http://schema-registry-1:8081
```

Change the topic for the print job events. The key must be read with the
String deserializer, otherwise the tool fails with "Unknown magic byte".
Avro JSON wraps nullable values (`{"string": "PAPER_JAM"}`).

### From Python

`pip install confluent-kafka[avro]`. From the host use `localhost:9092` and
`http://localhost:8081`. The first part builds the current devices; the
second counts failed print jobs per printer.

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

# 1. current state of every device: the last record per key wins
devices = {}
for tag, state in read("pub.devices.device.state.v1", "my-device-reader"):
    if state is None:
        devices.pop(tag, None)
    else:
        devices[tag] = state
broken = [t for t, d in devices.items() if d["status"] == "ERROR"]

# 2. failed print jobs per printer, each job counted once
jobs = {}
for tag, job in read("pub.devices.print-job.event.v1", "my-job-reader"):
    jobs[job["jobId"]] = job
failed = {}
for job in jobs.values():
    if job["outcome"] == "FAILED":
        failed[job["printer"]] = failed.get(job["printer"], 0) + 1
```

---

## 3. GraphQL port

One endpoint, `POST http://localhost:28804/graphql`, served by `device-api`. Contract:
`graphql/device.graphqls`. Timestamps are ISO-8601 UTC strings, ids are
strings.

| Query | Returns |
|-------|---------|
| `device(tag)` | One device by tag (case-insensitive), or null |
| `devices(filter, limit, offset)` | Devices ordered by tag. Filter: `status`, `building`, `floor`, `hasError` |
| `printJobs(filter, limit, offset)` | Print jobs, newest first. Filter: `printer`, `username`, `outcome`, `since` |

`limit` is at most 200. A `Device` has a nested `printJobs(outcome, limit)`
(default 20, newest first) and a `PrintJob` has a nested `device`, so you
get a device with its jobs in one query.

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

### What you see

**Devices carry no personal data**: any caller with a valid token reads them
all. **Print jobs name a person**, so the Access Policy
(`policy/device-access.rego`, OPA) decides from the roles in your token and
the header `X-On-Behalf-Of`:

| Caller | Print jobs seen | Username shown |
|--------|-----------------|----------------|
| Role `devices-read-jobs` (`demo-client`) | all | masked: `f***k` (first and last letter) |
| Role `devices-read-pii` (no demo client holds it) | all | as is |
| Role `ticketing-act-on-behalf` (`mcp-server`) plus `X-On-Behalf-Of: frank` | only frank's own | as is |
| No role (`voicebot`), or `mcp-server` without a subject | none (empty list) | |

Further rules:

- Naming a person in `X-On-Behalf-Of` without `ticketing-act-on-behalf` gives
  a `FORBIDDEN` error (`demo-client` with the header is refused).
- Filtering by `username` needs `devices-read-pii` or a subject, because a
  filter on a masked name would reveal it. Others get a `FORBIDDEN` error.
- If the policy cannot be evaluated, no print jobs are returned.

### Examples

A device with its recent print jobs:

```sh
curl -s -X POST localhost:28804/graphql -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"query":"{ device(tag:\"PRT-3F-02\"){ tag status lastError tonerPercent printJobs(limit:2){ jobId username pages outcome error } } }"}'
```

```json
{"data":{"device":{"tag":"PRT-3F-02","status":"ERROR","lastError":"PAPER_JAM","tonerPercent":80,
  "printJobs":[{"jobId":"19","username":"f***k","pages":5,"outcome":"FAILED","error":"PAPER_JAM"}]}}}
```

All devices with a fault:

```graphql
{ devices(filter: {hasError: true}) { tag building floor status lastError } }
```

Failed jobs of the last day, with the device they went to:

```graphql
{ printJobs(filter: {outcome: FAILED, since: "2026-12-07T00:00:00Z"}, limit: 20) {
    jobId username error printedAt device { tag room status } } }
```

What a person sees of their own jobs (`ACT_TOKEN`, header
`X-On-Behalf-Of: frank`):

```sh
curl -s -X POST localhost:28204/realms/ticketing/protocol/openid-connect/token \
  -d grant_type=client_credentials -d client_id=mcp-server -d client_secret=mcp-server-secret \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
curl -s -X POST localhost:28804/graphql -H "Authorization: Bearer $ACT_TOKEN" \
  -H "X-On-Behalf-Of: frank" -H 'Content-Type: application/json' \
  -d '{"query":"{ printJobs(limit:5){ jobId username printer outcome } }"}'
```

### Try it in GraphiQL

Open <http://localhost:28804/graphiql> (it redirects to
`/graphiql?path=/graphql`). The page needs no token but every query does:
open the **Headers** tab at the bottom of the editor and enter

```json
{"Authorization": "Bearer <paste the token here>"}
```

Add `"X-On-Behalf-Of": "frank"` to see what a person sees. Press Ctrl+Space
for suggestions and open the documentation (book icon) to browse the types.

### Errors

GraphQL answers HTTP 200 with an `errors` list. A missing or invalid token is
answered with HTTP 401 before GraphQL runs. A refused request has
`extensions.classification: FORBIDDEN`.

---

## 4. Which port for what

| You want to... | Use |
|----------------|-----|
| Show a device and its latest print jobs to a person | GraphQL |
| Find all devices with a fault | GraphQL `hasError`, or Kafka device state |
| React when a printer breaks | Kafka device state (compare consecutive states) |
| Analyse print jobs over the last week | Kafka print job events (handle the username as personal data) |
| Show a person only their own print jobs | GraphQL with `X-On-Behalf-Of` |
| Link a ticket to its printer | Join the ticket's `deviceTag` to the device `tag` |
