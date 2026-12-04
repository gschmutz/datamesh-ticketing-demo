# Chat & Voice

The bots that talk to people by voice or chat, and the **Data Product** that publishes what each conversation was about. For now only a voice bot exists, an external product that pushes its results out by webhook.

## Language

**Bot**:
An automated agent that conducts **Conversations** with people; to the mesh it is a **Legacy System** that publishes no events.
_Avoid_: Assistant, agent

**Conversation**:
One exchange between a person and a **Bot**, by voice or chat, handled from start to finish.
_Avoid_: Call, interaction, session

**Channel**:
The medium of a **Conversation**: voice or chat.
_Avoid_: Medium, mode

**Raw Payload**:
The JSON exactly as the **Bot** sends it, kept on an **Internal Topic** before the **Adapter** maps it.
_Avoid_: Bot message, source event

**Conversation Event**:
The **Data Product** publishing one immutable fact per handled **Conversation**: its reason, request, priority and whether the person was identified.
_Avoid_: Call event, interaction event
