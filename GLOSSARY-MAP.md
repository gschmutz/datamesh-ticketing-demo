# Glossary Map

## Contexts

- [Data Mesh Platform](./GLOSSARY.md): the shared vocabulary of domains, adapters and data products
- [Ticketing](./domains/ticketing/GLOSSARY.md): the legacy ticketing system and its **Ticket State** data product
- [Chat & Voice](./domains/chatvoice/GLOSSARY.md): bot conversations and the **Conversation Event** data product
- [Knowledge](./domains/knowledge/GLOSSARY.md): the **Knowledge Articles** that say how to solve problems, and the **Knowledge Base** they form
- [Device Management](./domains/devices/GLOSSARY.md): the **Devices** people use, such as printers, and how they are doing
- [Employee Management](./domains/employees/GLOSSARY.md): the **Employees** and the **Employee Master**, where their personal data is kept

## Relationships

- **Platform → Ticketing, Chat & Voice**: both domains use the shared terms and publish their data products the same way
- **Ticketing → Device Management**: the **Ticket Advisor** matches a ticket's reporter to their **Print Jobs** by username, and a **Device Tag** to a **Device**; the username is a deliberately shared identifier, neither domain owns the other's data
- **Employee Management → Ticketing**: the **Employee Data Product** feeds the **Personal Data** of a ticketing **Person** who is an **Employee**, matched by **Username**; the ticketing **Legacy System** no longer holds that data of its own, and a **Person** who is no **Employee** keeps only the username
- **Employee Management → Device Management**: a **Print Job** names its user by **Username**, which is the **Employee**'s; neither domain owns the other's data
- **Chat & Voice → Ticketing**: a **Conversation Event** may reference the id of the ticket created from the conversation; neither domain owns the other's data
- **Knowledge → Ticketing, Chat & Voice**: the **Knowledge Base** is read by whoever works a ticket and by the bot; neither reader owns the articles
