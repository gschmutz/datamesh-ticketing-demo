# Publish ticket state, not business events

The ticketing Data Product is a single log-compacted topic keyed by ticket id, with each record carrying the full Ticket including its comments; the Adapter joins the `ticket` and `comment` CDC streams to build it. We rejected business events (`TicketCreated`, `TicketStatusChanged`) because state records make duplicates harmless and give late consumers the latest state without replaying history, at the cost that consumers must diff states to learn what changed.
