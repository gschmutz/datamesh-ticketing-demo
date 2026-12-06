# REST and GraphQL APIs are read-only output ports over the read model

The `ticket-state` data product gets two more output ports, a REST API and a GraphQL API, each with its own ODCS contract (server type `api`) and an entry in the ODPS descriptor. One service (`processing/api`) serves both, reads the PostgreSQL read model through the read-only `readmodel_reader` role, and returns the product's own denormalized shape (one ticket with its comments, the same as the Kafka record), not the normalized tables. The OpenAPI file and the GraphQL schema live with their output ports and are the source of truth for the service.

The MCP server now reads through the product instead of calling the legacy application. Writes cannot go through a read-only port, so `createTicket` sends a command through the front door (ADR 0007) and returns the `requestId`, which `GET /api/tickets?requestId=` resolves to the ticket once it exists. `updateTicket` and `addComment` still call the legacy REST API, because no command exists for them.

* **Why the read model, not Kafka or the legacy database:** filtering and paging are what a relational store does well, and it keeps the legacy system untouched. The cost is that the APIs trail the legacy system by a few seconds, which the contracts state.
* **Why read-only:** an output port publishes data; changing data is the legacy system's job, reached through its own API or through commands. Letting a product API write would make it a second front door to the legacy system.
* **Consequence for callers:** a ticket created through the MCP server or the front door is not visible immediately, and an update made through the legacy API takes a few seconds to appear in reads.
* **Open end:** the MCP server still depends on the legacy application for two tools. Removing that needs `UpdateTicket` and `AddComment` commands.
* **Placement:** the MCP server is an application of the ticketing domain (`domains/ticketing/mcp-server`), not part of the legacy system: it consumes the product's output ports and the front door, and calls the legacy API only for the two tools above.
