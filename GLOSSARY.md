# Data Mesh Platform

The shared vocabulary of the data mesh showcase: how domains wrap traditional systems with modern adapters and publish operational data products.

## Language

**Domain**:
A business area, such as ticketing or chat and voice, that owns its **Data Products** and the **Adapters** that publish them; it draws on one or more **Legacy Systems**, which do not belong to any domain.
_Avoid_: Module, service

**Legacy System**:
A traditional system that publishes no events and has no knowledge of the event platform; it may be an application we built or an external product, and it exists independently of any **Domain**: one domain may draw on several legacy systems and one legacy system may feed several domains.
_Avoid_: Source system, monolith

**Adapter**:
A modern component that turns the output of a **Legacy System** into events and exposes them as **Data Products**, without changing the legacy system.
_Avoid_: Connector, integration, wrapper

**Data Product**:
An operational dataset owned by a **Domain**, offered to consumers through one or more **Output Ports** under a **Data Contract**; it is one coherent subject, and its ports may carry different datasets of that subject (the device product offers the state of every device and the print jobs sent to them).
_Avoid_: Feed, topic, dataset

**Output Port**:
The interface through which consumers read a **Data Product**, such as a Kafka topic, a **Read Model**, a REST API or a GraphQL API.
_Avoid_: Endpoint, channel

**Input Port**:
The interface through which a **Data Product** receives its data from its source, such as change data capture on a **Legacy System** or a webhook.
_Avoid_: Source connector, ingest

**Processing**:
The inside of a **Data Product**: the **Adapter** logic that turns what its **Input Ports** receive into what its **Output Ports** deliver.
_Avoid_: Pipeline, transformation layer

**Control Port**:
The interface through which a **Data Product** is described and governed, such as its **Data Product Descriptor** and its schema compatibility rules.
_Avoid_: Management endpoint, admin port

**Read Model**:
A queryable relational **Output Port** in PostgreSQL, modelled in third normal form and kept up to date from a **Data Product**'s Kafka topic.
_Avoid_: Replica, reporting database

**Caller**:
A client that proves its identity with an access token before it uses a **Front Door**, an **Output Port** served over HTTP, or the **MCP Server**: an application, a bot or a person's tool, not a person. Authentication establishes who the caller is; which tickets it may see is decided by the **Access Policy**.
_Avoid_: User, consumer, client application

**Subject**:
The person a **Caller** acts for, identified only by the name the caller states: the platform never authenticates a subject, it trusts the statement only from callers allowed to make it. A ticket belongs to a subject when the subject is its reporter or its assignee.
_Avoid_: User, customer, end user

**Access Policy**:
The rules that decide which tickets a **Caller**, acting for a **Subject** or not, may read through the REST and GraphQL **Output Ports**, and how far the **Personal Data** in them is **Masked**; they are kept apart from the application code.
_Avoid_: Permissions, ACL, filter

**Personal Data**:
A field of a **Data Product** that identifies or can identify a person, such as a name, email address or phone number; the **Data Contract** tags it as PII. The **Access Policy** decides who sees it and how much of it.
_Avoid_: PII field, sensitive data, private data

**Masking**:
Showing a **Personal Data** field in reduced form (a hint of the value or nothing at all) for a **Caller** that may not see it as it is; the **Access Policy** decides, for each field and person, whether it is shown unmasked, partially masked or redacted.
_Avoid_: Anonymization, obfuscation, scrambling

**Public Topic**:
A Kafka topic that is an **Output Port** of a **Data Product**: it has a **Data Contract** and consumers outside the **Domain** may read it. Its name states that it is public, the domain, what the records are about, their kind (state, event, change data capture or command) and the major version of its schema.
_Avoid_: Output topic, shared topic

**Private Topic**:
A Kafka topic that belongs to one **Domain** and is not an **Output Port**, such as the raw output of a **Legacy System**, a command or the change data capture of a legacy database; it has no **Data Contract** and outside consumers must not read it. Its name follows the same pattern as a **Public Topic**, stating that it is private.
_Avoid_: Internal topic, raw topic, staging topic

**Data Product Descriptor**:
The machine-readable description of a **Data Product** (ODPS): its name, owner and **Output Ports**, each referencing a **Data Contract**.
_Avoid_: Product spec, metadata file

**Data Contract**:
The machine-readable agreement for what an **Output Port** delivers (ODCS): schema, quality and service levels.
_Avoid_: Schema, descriptor

**Platform**:
The shared infrastructure (event backbone and schema registry) used by all **Domains**.
_Avoid_: Infrastructure, backbone
