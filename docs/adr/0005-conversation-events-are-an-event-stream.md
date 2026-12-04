# Conversation events are an event stream, not state

The `conversation-event` data product is a plain Kafka topic with time-based retention, keyed by conversation id, because a conversation is a one-off fact that never changes. This deliberately differs from ADR 0002, which publishes ticket state on a compacted topic because a ticket evolves over time.
