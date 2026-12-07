# Knowledge base for ticketing and chat & voice: design

A new domain `knowledge` owns a **Knowledge Base**: bilingual (English and German) articles written as OKF v0.3 Markdown files in a Git folder of this repo. An adapter publishes one full-state record per article on a compacted public topic; a thin Python service chunks the articles by section, embeds them with `bge-m3` on a native Ollama, adds BM25 sparse vectors with FastEmbed and stores both in Qdrant. The same service answers search queries on a REST **Output Port** (OAuth2, rules in OPA) and as an MCP tool. The chat & voice bot calls the REST port with its `voicebot` client and sees only `public` articles; ticket assignees reach the articles through the MCP tool and a small search page. No RAG framework is used; LlamaIndex is the close alternative.

Written from the grilling session `20261207-122856`. Every answer was an accept of the recommendation except q16, where the user chose option B.

## Terms

Already in [domains/knowledge/GLOSSARY.md](../domains/knowledge/GLOSSARY.md) and [GLOSSARY-MAP.md](../GLOSSARY-MAP.md), plus the platform terms in [GLOSSARY.md](../GLOSSARY.md).

* **Knowledge Article**: one Markdown document in OKF that describes how to recognise and solve one kind of problem; written and reviewed by people, and it says how far it has been verified. _Avoid_: Wiki page, FAQ, document.
* **Knowledge Base**: the set of Knowledge Articles, published as a Data Product of the Knowledge Domain and searchable by meaning as well as by words. _Avoid_: Wiki, library, help center.
* **Knowledge Domain**: the Domain that owns the Knowledge Base; it draws on no Legacy System, because its articles are authored directly as files. _Avoid_: Knowledge service, documentation team.
* **Audience**: whom an article may be told to, internal (people working tickets) or public (customers, through the bot); an article that says nothing is internal. _Avoid_: Visibility, confidentiality level, classification.

## Why

In the user's words: add a knowledge base to the ticketing system that both the ticket assignee and chat & voice can use to find relevant articles for a problem; knowledge held as Markdown, preferably OKF, searchable by semantic search; use Platys services where possible and say whether another open-source framework outside Platys is worth using as the base.

## Locked decisions

Ratings are the ones shown to the user for each option; a dash means the axis was not rated.

### q1: The knowledge base is a new domain `knowledge` with its own Data Product

Decision: a new domain `knowledge` with a Data Product `knowledge-article`: articles on a compacted public topic, plus a search port (REST and an MCP tool) under data contracts. Neither consumer owns the knowledge, and the mesh already treats domains as peers (ticketing, chatvoice, devices) that share nothing but identifiers and public ports. Cost: one more domain folder, glossary and ADR, two contracts.

| Option | User experience | Correctness | Risk | Cost |
|---|---|---|---|---|
| **A: new domain `knowledge`** | good | good | good | mixed |
| B: a data product inside the ticketing domain | good | mixed | mixed | good |
| C: a plain service beside the mesh, no data product | mixed | poor | mixed | good |

Rejected: B makes ticketing own knowledge that chat & voice also depends on and puts a cross-domain read at the centre; C breaks the rule that consumers see a product's contract, not its store.

### q2: Source of truth is an OKF bundle in Git

Decision: the folder `domains/knowledge/articles/` of this repo. Changes by pull request; `verified` and `status` in the front matter record review. This is the counterpart of the Legacy System other domains wrap. Weakest axis is user experience (editors must use Git); a wiki can be added later because the input port only reads files.

| Option | User experience | Correctness | Risk | Cost |
|---|---|---|---|---|
| **A: OKF bundle in Git** | mixed | good | good | good |
| B: an authoring tool outside Platys (Outline, BookStack) exporting OKF | good | mixed | mixed | poor |
| C: Markdown files in MinIO uploaded by people | mixed | mixed | poor | mixed |

Rejected: B adds a service Platys does not provide and an export step that can lag or fail; C has no review, no history and no way to roll back a bad article.

### q3: Qdrant does the semantic search

Decision: Qdrant (Platys service), one light container with dense and sparse vectors in one query (hybrid), payload filters on tags, status, audience and language, REST and gRPC. Articles mention device tags, error codes and product names where pure meaning-based search is weak, so keyword plus semantic search is required. Weakest axis: the articles live in a second store beside Kafka, so the index must be rebuildable from the topic (see q6).

| Option | User experience | Correctness | Risk | Cost |
|---|---|---|---|---|
| **A: Qdrant** | good | good | good | good |
| B: OpenSearch (BM25 and k-NN) | good | good | mixed | mixed |
| C: pgvector in the existing PostgreSQL | mixed | mixed | poor | good |
| D: Weaviate or Milvus | mixed | good | mixed | poor |

Rejected: B is the close alternative but a heavy JVM service plus dashboards; C needs a different PostgreSQL image for the whole platform (the main PostgreSQL has no `vector` extension); D has more features than a few hundred articles need.

### q6: Articles reach the index through a compacted topic and a second consumer

Decision: an adapter reads the OKF folder and publishes one full-state record per article on the compacted public topic `pub.knowledge.article.state.v1` (naming per ADR 0011); a second consumer chunks, embeds and upserts into Qdrant, so the index is rebuilt by replaying the topic. Same shape as ticket-state (ADR 0002, ADR 0003). Weakest axis: cost, a topic and a consumer more than a direct loader.

| Option | User experience | Correctness | Risk | Cost |
|---|---|---|---|---|
| **A: adapter to compacted topic, consumer to Qdrant** | good | good | good | mixed |
| B: one loader writes straight to Qdrant, no topic | good | mixed | mixed | good |
| C: topic carries metadata and a file pointer, not the body | mixed | mixed | mixed | mixed |

Rejected: B gives other consumers nothing to read and makes the index the only copy of the derived state; C forces every consumer to reach back into the Git folder.

### q8: A thin Python service on `qdrant-client` and FastEmbed, no RAG framework

Decision: one Python service reads OKF Markdown with YAML front matter, chunks it, embeds through Ollama (dense), produces BM25 sparse vectors with FastEmbed, writes to Qdrant and answers search queries. About 300 lines; the hard parts (BM25 vectors, rank fusion) are library calls in Python that Java lacks. This answers the user's question about a base framework outside Platys: none needed beyond these two libraries. Weakest axis: cost of ownership, because the parser and chunker are ours and the mesh gets a second Python adapter next to the chat & voice one.

| Option | User experience | Correctness | Risk | Cost |
|---|---|---|---|---|
| **A: thin Python service, `qdrant-client` and FastEmbed** | good | good | good | good |
| B: Python with LlamaIndex (Markdown node parser, Qdrant hybrid mode) | good | mixed | mixed | mixed |
| C: Java with Spring AI, like the ticketing services | mixed | mixed | mixed | good |

Rejected: B hides the pipeline the demo wants to show behind a large dependency tree and abstractions (it remains the close alternative if the team prefers not to own the chunking code); C is dense-only out of the box as far as the session could establish, so BM25 and fusion would be hand-written against the Java client.

### q9: Search is a REST Output Port plus an MCP tool

Decision: `POST /api/articles/search` (query, optional tags, limit) returning articles with snippet, status and trust tier, under an ODCS contract and the same OAuth2 and OPA setup as the ticket-state ports (ADR 0008, 0009, 0010); plus a `searchKnowledge` MCP tool. Weakest axis: cost, a second contract, an OPA policy file and one more service.

| Option | User experience | Correctness | Risk | Cost |
|---|---|---|---|---|
| **A: REST search port and MCP tool** | good | good | good | mixed |
| B: only an MCP tool | mixed | mixed | mixed | good |
| C: expose Qdrant directly and document the collection | mixed | poor | poor | good |

Rejected: B leaves bots and scripts without a plain HTTP interface; C breaks the rule that consumers see the product's shape, never its store.

### q10: The bot calls the REST search port itself

Decision: the chat & voice bot calls the REST port with its existing OAuth client `voicebot` and a new realm role `knowledge-read`, and answers the person from the article. Weakest axis: risk, because the repo does not show whether the bot product can call an HTTP tool in the middle of a conversation. If it cannot, option B is the fallback.

| Option | User experience | Correctness | Risk | Cost |
|---|---|---|---|---|
| **A: the bot calls the REST port** | good | good | mixed | good |
| B: the chat & voice adapter looks up articles after the conversation and publishes ids with the Conversation Event | mixed | good | good | mixed |
| C: a knowledge-aware assistant built in the chat & voice domain | good | mixed | poor | poor |

Rejected: B does not help the caller during the conversation and changes the Conversation Event contract (kept as the fallback); C builds a second conversational application and needs a language model Platys would also have to provide, and replaces the product chat & voice is meant to wrap (ADR 0001).

### q12: Articles carry an `audience`; OPA enforces it

Decision: every article states `audience: internal` or `audience: public` in its front matter (missing means internal). OPA lets `voicebot` see only `public` articles; assignee callers see both. The filter is applied in the Qdrant query, so a hidden article never reaches the caller. Same pattern as the PII masking (ADR 0012). Weakest axis: a mistaken `public` tag leaks an article; review of the pull request is the only guard.

| Option | User experience | Correctness | Risk | Cost |
|---|---|---|---|---|
| **A: `audience` field enforced by OPA** | good | good | good | good |
| B: no difference, authors told not to write secrets | good | poor | poor | good |
| C: two bundles and two Qdrant collections | mixed | good | good | poor |

Rejected: B depends on discipline for something a customer-facing bot can leak; C doubles folders, collections and indexing for one boolean.

### q15: The article id is its path; withdrawal goes through `deprecated`

Decision: the id is the path inside the bundle without `.md` (`en/printers/paper-jam`), the same thing OKF links use. Deleting a file publishes a record with `status: deprecated` first and a tombstone later, so consumers and the index drop it. A rename looks like a delete plus a new article; OKF's `superseded_by` points from the old path to the new one. Weakest axis: risk, old links break on rename.

| Option | User experience | Correctness | Risk | Cost |
|---|---|---|---|---|
| **A: path as id, deprecated then tombstone** | good | good | good | good |
| B: explicit `id` in the front matter | mixed | good | mixed | mixed |
| C: hash of the file content | poor | poor | mixed | mixed |

Rejected: B adds a field authors forget and a second identity beside the path OKF already uses; C makes every edit a new article and leaves stale versions on the topic until compaction.

## Routine choices

* **q4, OKF version and front matter:** target OKF v0.3. Every article has `type: Article`, `title`, `description`, `tags`, `status` and `verified`; `stale_after` is optional; only `status: stable` articles are searchable. Our added keys: `audience` (q12), `language` (q18), and `superseded_by` (q15, an OKF key). Rejected: v0.2 (deprecated repo), plain Markdown with our own front matter.
* **q5, embedding model:** Ollama with `bge-m3` (multilingual, 1024 dimensions, long chunks). Dense vectors only; the keyword side comes from FastEmbed (q8). Rejected: `nomic-embed-text` (mostly English), a hosted embedding API (text leaves the platform, per-call bill).
* **q7, chunking:** one piece per section (split at second-level headings, long sections split further), each prefixed with the article title and tags before embedding; search groups pieces by article and shows the best-matching section as the snippet. An article without headings falls back to splitting by length. Rejected: whole article as one vector, fixed token windows.
* **q11, assignee access (multi-select):** a `searchKnowledge` MCP tool for an assignee's AI agent, and a small search page served by the knowledge service. The Ticket Advisor suggestion comment (option C) is not part of this design.
* **q13, Ollama placement:** Ollama installed natively on the host; `deploy.sh` checks it is reachable and pulls `bge-m3`; Platys runs only Qdrant. The Platys config already contains `OLLAMA_url: http://${PUBLIC_IP:-127.0.0.1}:11434`. Rejected: the Platys Ollama container without GPU (slow on a Mac).
* **q14, MCP placement:** the knowledge service speaks MCP itself (streamable HTTP, Python MCP SDK) beside its REST port: one container, one token check. Rejected: a separate Spring AI MCP server in the knowledge domain, adding the tool to the ticketing MCP server.
* **q16, seed articles (the user's choice, B):** about twelve articles in English and in German, written to match the simulator's ticket topics (VPN login, offline printer, flickering monitor, password reset, expired licence) and the printer problems of the devices domain; a few `audience: public`, one deprecated and one stale so every behaviour can be demonstrated; shows that a German question finds an English article and the other way round. The recommendation was A (English only).
* **q17, quality tests:** a golden set in the repo of about twenty questions, each with the article that must appear in the top three; the e2e script runs them against the real stack and fails below a set hit rate; unit tests cover the OKF parser and the chunker. Each new article adds its own question. Rejected: relevance judged by a language model, smoke tests only.
* **q18, translations:** every language version is its own article in its own folder (`en/printers/paper-jam`, `de/printers/paper-jam`) with `language` in the front matter; search covers both and the caller may filter by `language`; results are never merged. Rejected: a `translation_of` key with per-language results (can be added later without changing files), one file with both languages.

## Verified facts

* Platys offers Ollama, Qdrant, Weaviate, Milvus, Chroma, OpenSearch, Elasticsearch, Redis Stack, Tika, MinIO, LiteLLM, n8n, Flowise and RAGFlow (`platys list-services`). In this stack only Kafka, Schema Registry, Redpanda Connect, OPA, PostgreSQL, Keycloak and a few tools are enabled.
* The main PostgreSQL container has no `vector` extension. The only pgvector image in the stack belongs to the Data Contract Manager's private database.
* Platys Ollama note: on a Mac the container has no GPU and is slow; install natively. The config already points at a native Ollama.
* The repo has three peer domains (ticketing, chatvoice, devices). The Ticket Advisor exists only as ADR 0013, not as code. The existing MCP server is a Spring AI application (`spring-ai-starter-mcp-server-webmvc`). The Keycloak realm already has the client `voicebot`, which has no roles.
* OKF is Google Cloud's Open Knowledge Format. The v0.2 repository (GoogleCloudPlatform/open-knowledge-format) is marked deprecated; the current spec is v0.3 in the `open-knowledge-format` organisation. In v0.3 only `type` is required; `title`, `description`, `resource` and `tags` are recommended; `status`, `verified`, `stale_after`, `superseded_by`, `generated` and `sources` are optional; `index.md` and `log.md` are reserved names. The spec says nothing about search, embeddings or chunking. Only the first part of the v0.3 text was read verbatim, section 13 (changes from v0.2) was not.
* Qdrant documents BM25 sparse vectors generated client side with FastEmbed (Python) and hybrid search through the Query API with fusion; a server-side BM25 inference model exists but its availability in the open-source build was not confirmed. Sources: [Qdrant sparse vector search](https://qdrant.tech/documentation/search/text-search/sparse-vector-search/), [LlamaIndex Qdrant hybrid](https://developers.llamaindex.ai/python/framework/integrations/vector_stores/qdrant_hybrid/).
* Ollama returns dense vectors only. During the session q5 first claimed otherwise (bge-m3 sparse vectors through Qdrant); that was corrected in its thread.

## Risks

* **Bot cannot call the search** (q10): the repo does not show whether the external bot product can call an HTTP tool during a conversation. Fallback: the chat & voice adapter looks articles up after the conversation (option B) and publishes ids with the Conversation Event.
* **Wrong `audience: public`** leaks an internal article to customers through the bot (q12). The only guard is review of the pull request; a missing field defaults to internal.
* **A wrong or stale article is spoken to a customer** with nobody in between (q10). `status: stable` filtering and `stale_after` limit this; nothing checks that an article is still true.
* **Spring AI hybrid search was not confirmed** (q8); the Java route was rejected partly on that basis, so a better-informed reading could change the cost comparison.
* **Young spec** (q4): OKF v0.3 may still change; the front matter is a handful of keys, cheap to migrate.
* **Rename breaks links** (q15): a rename is a delete plus a new article until `superseded_by` is added to the old file.
* **Setup burden** (q13): a person cloning the repo must install Ollama first; `deploy.sh` must say so clearly or fall back to the container on Linux.
* **Search latency** (q10): embedding the query through Ollama and then querying Qdrant adds to the bot's response time.
* **Golden set drift** (q17): twenty questions say little about new articles; each new article must add its own question.
* **Qdrant is a second store** (q3): it is a derived copy and must be rebuildable by replaying the topic.

## Deferred

No question was deferred. Ideas set aside during the session, with what would bring them back:

* **Ticket Advisor adds a comment with the best articles to a new ticket** (q11 option C): when the Ticket Advisor of ADR 0013 is built.
* **A wiki or other authoring tool as a second input port** (q2): if editors cannot work with Git.
* **`translation_of` and one result per language** (q18 option B): if callers see both versions of an article as clutter.
* **Fallback lookup in the chat & voice adapter** (q10 option B): if the bot cannot call the search port.

## Open threads

* The correction of q5 (Ollama is dense only, keyword side decided in q8) was recorded in the thread of q5 and in the note; it ended without a change of the accepted answer.
* Not discussed, so not decided: the exact `knowledge-read` role mapping beyond `voicebot`, the retention of deprecated articles before the tombstone, the hit-rate threshold of the golden set, and the number of results a search returns by default.

## Build notes

Where the first build differs from, or adds to, the decisions above:

* **Two roles, not one:** `knowledge-read` shows public articles only (the bot), `knowledge-read-internal` shows public and internal ones (`demo-client`, `mcp-server`). The decision speaks of one role `knowledge-read`; a second role was needed to express "both audiences" in the policy.
* **Stale articles stay searchable** and come back with `stale: true`; only DRAFT and DEPRECATED articles are left out of the index.
* **Port 28803** serves REST, the MCP tool (`/mcp`, which also refuses requests without a token with 401) and the search page (`/`). The adapter and the service are two containers of one image.
* **The deploy needs Ollama:** `deploy.sh` stops when no Ollama answers on `localhost:11434`, and pulls `bge-m3` once.
* **Hit-rate threshold** of the golden set: 85 %, with 24 questions. All 24 are found in the top three.
* **`mcp` is pinned below 2.0:** version 2 renamed the FastMCP API this code uses.
