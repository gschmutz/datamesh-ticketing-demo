# Glossary Map

## Contexts

- [Data Mesh Platform](./GLOSSARY.md): the shared vocabulary of domains, adapters and data products
- [Ticketing](./domains/ticketing/GLOSSARY.md): the legacy ticketing system and its **Ticket State** data product
- [Chat & Voice](./domains/chatvoice/GLOSSARY.md): bot conversations and the **Conversation Event** data product

## Relationships

- **Platform → Ticketing, Chat & Voice**: both domains use the shared terms and publish their data products the same way
- **Chat & Voice → Ticketing**: a **Conversation Event** may reference the id of the ticket created from the conversation; neither domain owns the other's data
