# Glossary Map

## Contexts

- [Data Mesh Platform](./GLOSSARY.md): the shared vocabulary of domains, adapters and data products
- [Ticketing](./domains/ticketing/GLOSSARY.md): the legacy ticketing system and its **Ticket State** data product
- [Chat & Voice](./domains/chatvoice/GLOSSARY.md): bot conversations and the **Conversation Event** data product
- [Knowledge](./domains/knowledge/GLOSSARY.md): the **Knowledge Articles** that say how to solve problems, and the **Knowledge Base** they form
- [Device Management](./domains/devices/GLOSSARY.md): the **Devices** people use, such as printers, and how they are doing

## Relationships

- **Platform → Ticketing, Chat & Voice**: both domains use the shared terms and publish their data products the same way
- **Ticketing → Device Management**: the **Ticket Advisor** matches a ticket's reporter to their **Print Jobs** by username, and a **Device Tag** to a **Device**; the username is a deliberately shared identifier, neither domain owns the other's data
- **Chat & Voice → Ticketing**: a **Conversation Event** may reference the id of the ticket created from the conversation; neither domain owns the other's data
- **Knowledge → Ticketing, Chat & Voice**: the **Knowledge Base** is read by whoever works a ticket and by the bot; neither reader owns the articles
