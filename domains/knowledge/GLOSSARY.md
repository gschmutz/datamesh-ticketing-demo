# Knowledge

The vocabulary of the domain that holds what is known about solving problems, so that people and bots in other domains can find it.

## Language

**Knowledge Article**:
One Markdown document in the Open Knowledge Format (OKF) that describes how to recognise and solve one kind of problem; it is written and reviewed by people and says how far it has been verified.
_Avoid_: Wiki page, FAQ, document

**Knowledge Base**:
The set of **Knowledge Articles**, published as a **Data Product** of the **Knowledge Domain** and searchable by meaning as well as by words.
_Avoid_: Wiki, library, help center

**Knowledge Domain**:
The **Domain** that owns the **Knowledge Base**; it draws on no **Legacy System**, because its articles are authored directly as files, and both the ticketing domain and the chat & voice domain read from it.
_Avoid_: Knowledge service, documentation team

**Audience**:
Whom a **Knowledge Article** may be told to: internal (people working tickets) or public (customers, through the bot); an article that says nothing is internal. The **Access Policy** shows a **Caller** only the articles of its audience.
_Avoid_: Visibility, confidentiality level, classification
