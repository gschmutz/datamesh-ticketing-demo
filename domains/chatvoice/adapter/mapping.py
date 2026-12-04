"""Maps the Raw Payload of the bot (German field names) to the English ConversationEvent.

This module is the single place that knows the bot's payload format. When the real payload turns out different,
only the table below (and the tests) change; the contract stays as it is.

| bot field (Raw Payload)  | ConversationEvent field | note                                              |
|--------------------------|-------------------------|---------------------------------------------------|
| callID                   | conversationId          | generated UUID when placeholder; original kept in |
|                          | sourceConversationId    |   sourceConversationId                            |
| isAuthenticated          | authenticated           |                                                   |
| isIdentified             | identified              |                                                   |
| userData.anliegen        | reason                  |                                                   |
| userData.anfrage         | request                 |                                                   |
| userData.bedrohung       | threat                  |                                                   |
| userData.kundennummer    | customerNumber          | PII                                               |
| userData.plz             | postalCode              | PII                                               |
| userData.prio            | priority                | string -> int                                     |
| userData.socL            | socL                    | meaning unknown, passed through                   |
| ticketId (optional)      | ticketId                | reference to the ticketing domain, by id only     |
| (adapter)                | channel                 | always VOICE: only a voice bot exists             |
| (Kafka message time)     | receivedAt              | the bot sends no timestamp                        |
"""
from __future__ import annotations

import re
import uuid
from typing import Any

# Values the bot is known to send instead of a real conversation id.
PLACEHOLDER_IDS = {"", "Aristech AI-Suite"}
_REAL_ID = re.compile(r"^\S{8,}$")  # a usable id: no whitespace, reasonably long


def is_real_id(call_id: Any) -> bool:
    return isinstance(call_id, str) and call_id not in PLACEHOLDER_IDS and bool(_REAL_ID.match(call_id))


def map_payload(raw: dict, received_at_ms: int, new_id=lambda: str(uuid.uuid4())) -> dict:
    """Return a dict with the ConversationEvent field names, ready for schema_conform.conform()."""
    user = raw.get("userData") or {}
    call_id = raw.get("callID")

    if is_real_id(call_id):
        conversation_id, source_id = call_id, None
    else:
        conversation_id, source_id = new_id(), (None if call_id in (None, "") else str(call_id))

    mapped = {
        "conversationId": conversation_id,
        "sourceConversationId": source_id,
        "channel": "VOICE",
        "receivedAt": received_at_ms,
        "authenticated": raw.get("isAuthenticated", False),
        "identified": raw.get("isIdentified", False),
        "reason": user.get("anliegen"),
        "request": user.get("anfrage"),
        "threat": user.get("bedrohung", False),
        "customerNumber": user.get("kundennummer"),
        "postalCode": user.get("plz"),
        "priority": user.get("prio"),
        "socL": user.get("socL", False),
        "ticketId": raw.get("ticketId"),
    }
    # absent optional values fall back to the schema defaults in conform()
    return {k: v for k, v in mapped.items() if v is not None}
