# Using the Knowledge Article data product

The **knowledge-article** data product (domain `knowledge`) publishes the
help articles of the knowledge base. It has two output ports:

| Port | Use it to | Access |
|------|-----------|--------|
| **Kafka** (`pub.knowledge.article.state.v1`) | Hold a full copy of all articles, build your own index or read model | Open topic, no filtering |
| **REST API** (`knowledge-search`) | Ask a question and get the best matching articles | OAuth2 token, filtered by audience |

Pick **REST** when you want an answer for a person (an assignee, a bot).
Pick **Kafka** when you need the articles themselves, in bulk, and you
apply your own rules.

Background: [ADR 0014](../docs/adr/0014-knowledge-base-as-okf-bundle-in-a-knowledge-domain.md),
[design](../docs/knowledge-base-design.md). Contracts live in
`domains/knowledge/output-ports/`.

Addresses below are those of the local demo stack (`./deploy.sh`).

---

## 1. Kafka port

### What is on the topic

| | |
|---|---|
| Topic | `pub.knowledge.article.state.v1` (compacted, 1 partition) |
| Key | article id as a string, for example `en/printers/paper-jam` |
| Value | Avro record `ArticleState`, subject `pub.knowledge.article.state.v1-value` in Schema Registry (BACKWARD) |
| Delivery | at least once |

Fields of `ArticleState` (schema: `output-ports/kafka/article.avsc`):

| Field | Type | Meaning |
|-------|------|---------|
| `id` | string | Same as the key |
| `type` | string | OKF type, always `Article` today |
| `title`, `description` | string, nullable | |
| `language` | `EN` / `DE` | One record per language version |
| `audience` | `PUBLIC` / `INTERNAL` | Who may read it |
| `status` | `DRAFT` / `STABLE` / `DEPRECATED` | Lifecycle |
| `tags` | array of string | |
| `verified` | array of `{by, at}` | Who confirmed the article, and when |
| `staleAfter` | timestamp, nullable | After this time the article counts as stale |
| `supersededBy` | string, nullable | Id of the replacing article |
| `body` | string | The Markdown text |
| `contentHash` | string | Changes whenever the content changes |

### Rules you must know

- **Last record per key wins.** The topic is compacted, but compaction
  runs late. Older records of a key (for example a `DEPRECATED` one
  before the current `STABLE` one) can still be present. Replay the
  topic and keep the latest value per key.
- **A null value is a tombstone**: the article is gone. Drop the key.
- **The topic is not filtered.** It also carries `INTERNAL` articles,
  `DRAFT` and `DEPRECATED` ones. If you show articles to anyone, apply
  the audience and status yourself: only `STABLE` is meant for search,
  and `INTERNAL` is for staff only.
- Enum values are upper case (`STABLE`), unlike the lower-case front
  matter in the Markdown files.
- Delivery is at least once, so handle repeats (the last-wins rule does).

### Look at it from the shell

```sh
docker exec -it schema-registry-1 kafka-avro-console-consumer \
  --bootstrap-server kafka-1:19092 \
  --topic pub.knowledge.article.state.v1 \
  --from-beginning --property print.key=true \
  --property schema.registry.url=http://schema-registry-1:8081 \
  --formatter-property schema.registry.url=http://schema-registry-1:8081 \
  --max-messages 3
```

Avro JSON wraps nullable values (`{"string": "..."}`) and shows enums in
capitals. The output also contains INFO lines from the tool.

### Read it from Python

`pip install confluent-kafka[avro]`. This builds the current set of
articles (the snippet ran against the demo topic; inside the stack use
`kafka-1:19092` and `http://schema-registry-1:8081`, from the host
`localhost:9092` and `http://localhost:8081`).

```python
from confluent_kafka import Consumer
from confluent_kafka.schema_registry import SchemaRegistryClient
from confluent_kafka.schema_registry.avro import AvroDeserializer
from confluent_kafka.serialization import MessageField, SerializationContext

registry = SchemaRegistryClient({"url": "http://localhost:8081"})
deserialize = AvroDeserializer(registry)
consumer = Consumer({
    "bootstrap.servers": "localhost:9092",
    "group.id": "my-article-reader",
    "auto.offset.reset": "earliest",
})
consumer.subscribe(["pub.knowledge.article.state.v1"])

articles = {}                      # key -> latest ArticleState
idle = 0
while idle < 3:                    # stop when the topic is caught up
    msg = consumer.poll(2.0)
    if msg is None:
        idle += 1
        continue
    idle = 0
    if msg.error():
        continue
    key = msg.key().decode()
    if msg.value() is None:        # tombstone: the article is withdrawn
        articles.pop(key, None)
    else:
        articles[key] = deserialize(
            msg.value(), SerializationContext(msg.topic(), MessageField.VALUE))
consumer.close()

readable = {k: a for k, a in articles.items()
            if a["status"] == "STABLE" and a["audience"] == "PUBLIC"}
```

A long-running consumer keeps the same loop and never stops; it then
sees changes (edits, withdrawals) within seconds of the article file
changing.

### When does an article appear, change or vanish?

The knowledge adapter watches `domains/knowledge/articles/` and publishes
a record whenever a file's content or status changes. A deleted file is
first published as `DEPRECATED`, and after a grace period (default 24 h)
as a tombstone.

---

## 2. REST API port

Contract: `output-ports/rest-api/knowledge-search.openapi.yaml`, served
live at `http://localhost:28803/knowledge-search.openapi.yaml`.

### Get a token

Every call needs an OAuth2 access token from the `ticketing` realm
(client credentials, audience `ticketing`). The roles in the token
decide what you see:

| Role | Sees |
|------|------|
| `knowledge-read` | `public` articles |
| `knowledge-read-internal` | `public` and `internal` articles |
| neither | 403 |

In the demo realm:

| Client (secret) | Knowledge role | Sees |
|-----------------|----------------|------|
| `demo-client` (`demo-client-secret`) | `knowledge-read-internal` | public and internal |
| `mcp-server` (`mcp-server-secret`) | `knowledge-read-internal` | public and internal |
| `voicebot` (`voicebot-secret`) | `knowledge-read` | public only |

The roles of every client are in `deploy/keycloak/ticketing-realm.json`.
Get a token by naming the client; this example uses `mcp-server`, change
`client_id` and `client_secret` for another one:

```sh
TOKEN=$(curl -s -X POST localhost:28204/realms/ticketing/protocol/openid-connect/token \
  -d grant_type=client_credentials \
  -d client_id=mcp-server -d client_secret=mcp-server-secret \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
echo $TOKEN
```

The guides for the other products call the same `mcp-server` token
`ACT_TOKEN`: it is the token of a caller that acts on behalf of a person
(role `ticketing-act-on-behalf`):

```sh
ACT_TOKEN=$(curl -s -X POST localhost:28204/realms/ticketing/protocol/openid-connect/token \
  -d grant_type=client_credentials \
  -d client_id=mcp-server -d client_secret=mcp-server-secret \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
```

The knowledge search takes no `X-On-Behalf-Of` header: what you see depends
only on the knowledge role of the token.

Send it as `Authorization: Bearer $TOKEN`. With the `voicebot` token the
internal articles answer 404, as the bot is meant to see customer-safe
articles only.

### Search

`POST /api/articles/search`

| Body field | Type | |
|------------|------|---|
| `query` | string, 1–500 chars | required, a question or a symptom in plain words |
| `language` | `en` or `de` | optional filter |
| `tags` | array of string | optional filter |
| `limit` | 1–20, default 5 | |

```sh
curl -s -X POST localhost:28803/api/articles/search \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"query":"printer says paper jam but nothing is inside","limit":2}'
```

```json
{
  "results": [
    {
      "id": "en/printers/paper-jam",
      "title": "Paper jam",
      "description": "How to clear a paper jam and what to do if the message stays.",
      "language": "en",
      "audience": "public",
      "tags": ["printer", "hardware", "paper"],
      "section": "Symptoms",
      "snippet": "- The display shows \"Paper jam in tray 2\" or a similar message. ...",
      "score": 0.875,
      "trust": "human-reviewed",
      "stale": false
    }
  ]
}
```

Notes on the answer:

- Search is **hybrid**: meaning (embeddings) and exact words (BM25) are
  combined. Ask in natural language; the question language does not have
  to match the article language (a German article can answer an English
  question), so use `language` if you want only one.
- One result per article, with the best matching **section** and a
  **snippet** of it.
- `score` ranks results within one answer; do not compare it across
  calls or use it as a threshold.
- `trust` says how much to rely on the article. `stale: true` means its
  `staleAfter` date has passed: tell the reader to double-check.
- Drafts and deprecated articles never appear.

### Read a whole article

`GET /api/articles/{id}`. The id contains slashes and is used as is.

```sh
curl -s -H "Authorization: Bearer $TOKEN" \
  localhost:28803/api/articles/en/printers/paper-jam
```

It returns the same fields as a search hit plus `body` (the Markdown).

### Errors

| Status | Meaning |
|--------|---------|
| 401 | No token, or an invalid or expired one |
| 403 | The token has no knowledge role |
| 404 | No such article, **or** its audience is not allowed for you (the API does not reveal internal articles) |
| 503 | The access policy service (OPA) is not reachable |

### Other ways in

- **Search page:** open `http://localhost:28803/` in a browser, paste a
  token and search.
- **MCP:** `http://localhost:28803/mcp` (streamable HTTP, bearer token
  required) offers the tool `searchKnowledge` for agents that speak MCP.
  It follows the same audience rules.
- **Health:** `GET /health` (no token).

---

## 3. Which port for what

| You want to... | Use |
|----------------|-----|
| Answer "how do I fix X?" for an assignee or a bot | REST search |
| Show a full article | REST `GET /api/articles/{id}` |
| Keep your own search index or analytics | Kafka |
| React when an article changes or is withdrawn | Kafka |
| Be sure internal articles never reach a customer | REST (audience is enforced there); with Kafka you must filter yourself |

Both ports show the same articles, because both are fed from the same
Markdown files in `domains/knowledge/articles/`.
