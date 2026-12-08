# Ticketing

The traditional ticketing **Legacy System**, a CRUD application with an HTML UI and a REST API, and the **Data Product** its **Adapter** publishes.

## Language

**Ticket**:
A tracked request or incident recorded in the ticketing **Legacy System**.
_Avoid_: Issue, case

**Person**:
Someone who reports, is assigned to or comments on a **Ticket**, known by a username that is unique regardless of case; the legacy system also holds the first name, last name, email and phone of a person who is an **Employee**, which are **Personal Data**; the **Employee Master** is the master of it and the legacy system receives it, so nobody enters or edits it there. People are added to the **Legacy System** by username, on purpose or implicitly the first time its REST API meets a new username, and are never edited or removed there; one who is no employee keeps only the username. A person is not a **Caller**, and a **Subject** is the username of a person.
_Avoid_: User, customer, account

**Comment**:
An append-only note added to a **Ticket** by an author.
_Avoid_: Note, reply

**Ticket State**:
The **Data Product** publishing the complete latest state of each **Ticket**, including its **Comments**, as one record per ticket.
_Avoid_: Ticket events, ticket snapshot, ticket current state

**MCP Server**:
The **Ticketing Domain**'s application that lets AI agents work with **Tickets**; it reads through the output ports of **Ticket State** and sends **Commands** through the **Front Door**. It is neither a **Data Product** nor part of the **Legacy System**.
_Avoid_: Agent gateway, bot

**Command**:
A request sent to the **Ticketing Domain** to do something, such as create a **Ticket**; unlike an event it can be rejected. It is not a **Data Product**.
_Avoid_: Request message, job

**Command Topic**:
The Kafka topic through which a **Command** is delivered to the **Ticketing Domain**; it is owned by the domain, not by the **Legacy System**, and is described by its Avro schema alone, without a **Data Contract**.
_Avoid_: Input port, inbox, queue

**Front Door**:
The HTTP endpoint of the **Ticketing Domain** through which callers that cannot write to Kafka submit a **Command**; it assigns the **Request Id** and answers before the command is processed.
_Avoid_: Gateway, webhook

**Request Id**:
The identifier the **Front Door** assigns to a submitted **Command** and returns to the caller; it travels as a Kafka header, makes processing idempotent, and lets the caller find the resulting **Ticket**.
_Avoid_: Command id, correlation id

**Device Tag**:
The label of a **Device**, such as the one stuck on a printer, that a **Ticket** may carry to say which device the problem is about.
_Avoid_: Asset tag, asset id

**Ticket Advisor**:
The **Ticketing Domain**'s application that adds one comment to a **Ticket** about a **Device** with what is known about that device and the reporter's recent use of it. It decides by fixed rules, acts once per ticket and is neither a **Data Product** nor part of the **Legacy System**.
_Avoid_: Bot, assistant, auto-responder
