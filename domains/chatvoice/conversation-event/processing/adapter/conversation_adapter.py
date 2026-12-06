#!/usr/bin/env python3
"""Adapter of the chatvoice domain: Raw Payload (JSON, internal topic) -> ConversationEvent (Avro, data product).

Reads the bot's JSON from the internal topic, maps it (mapping.py), conforms it to the Avro schema
(schema_conform.py, taken over from the datamesh-demo project) and publishes it to the conversation-event topic.

Offline test without Kafka:
    python conversation_adapter.py --from-file ../../input-ports/bot-webhook/samples/aristech-sample.json
"""
from __future__ import annotations

import argparse
import json
import os
import signal
import sys
import time
from pathlib import Path

from mapping import map_payload
from schema_conform import ConformError, conform

def _default_schema() -> Path:
    """The output port's schema in the repository; in the container AVRO_SCHEMA points at the copy baked into the image."""
    if "AVRO_SCHEMA" in os.environ:
        return Path(os.environ["AVRO_SCHEMA"])
    return Path(__file__).resolve().parents[2] / "output-ports" / "kafka" / "conversation-event.avsc"


DEFAULT_SCHEMA = _default_schema()


def transform(raw_value, schema: dict, received_at_ms: int) -> dict:
    payload = json.loads(raw_value) if isinstance(raw_value, (str, bytes)) else dict(raw_value)
    return conform(map_payload(payload, received_at_ms), schema)


def run_file_mode(args, schema: dict) -> int:
    raw = json.loads(Path(args.from_file).read_text(encoding="utf-8"))
    records = raw if isinstance(raw, list) else [raw]
    for rec in records:
        print(json.dumps(transform(rec, schema, int(time.time() * 1000)), indent=2, ensure_ascii=False))
    return 0


def run_kafka_mode(args, schema: dict) -> int:
    from confluent_kafka import Consumer, KafkaError, Producer
    from confluent_kafka.schema_registry import SchemaRegistryClient
    from confluent_kafka.schema_registry.avro import AvroSerializer
    from confluent_kafka.serialization import MessageField, SerializationContext, StringSerializer

    consumer = Consumer({"bootstrap.servers": args.bootstrap_servers, "group.id": args.group_id,
                         "auto.offset.reset": "earliest", "enable.auto.commit": False})
    consumer.subscribe([args.input_topic])
    serializer = AvroSerializer(SchemaRegistryClient({"url": args.schema_registry_url}), json.dumps(schema),
                                conf={"auto.register.schemas": True})
    key_serializer = StringSerializer("utf_8")
    producer = Producer({"bootstrap.servers": args.bootstrap_servers})

    running = {"on": True}
    signal.signal(signal.SIGINT, lambda *_: running.update(on=False))
    signal.signal(signal.SIGTERM, lambda *_: running.update(on=False))

    ok = bad = 0
    print(f"Mapping '{args.input_topic}' -> '{args.output_topic}' (Ctrl-C to stop)", flush=True)
    try:
        while running["on"]:
            msg = consumer.poll(1.0)
            if msg is None:
                continue
            if msg.error():
                if msg.error().code() != KafkaError._PARTITION_EOF:
                    print(f"Consumer error: {msg.error()}", file=sys.stderr, flush=True)
                continue
            try:
                # the message timestamp is when Redpanda Connect received the bot's webhook call
                ts = msg.timestamp()[1] if msg.timestamp()[1] > 0 else int(time.time() * 1000)
                record = transform(msg.value(), schema, ts)
            except (json.JSONDecodeError, ConformError, TypeError) as exc:
                bad += 1
                print(f"Skipping bad message {msg.topic()}[{msg.partition()}]@{msg.offset()}: {exc}",
                      file=sys.stderr, flush=True)
                consumer.commit(msg)
                continue
            producer.produce(topic=args.output_topic, key=key_serializer(record["conversationId"]),
                             value=serializer(record, SerializationContext(args.output_topic, MessageField.VALUE)))
            producer.poll(0)
            producer.flush(10)  # at-least-once: publish before committing the input offset
            consumer.commit(msg)
            ok += 1
            print(f"conversation {record['conversationId']} published ({ok} total)", flush=True)
    finally:
        producer.flush(10)
        consumer.close()
        print(f"Done. published={ok} skipped={bad}")
    return 0


def main(argv) -> int:
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("--schema", type=Path, default=DEFAULT_SCHEMA)
    p.add_argument("--bootstrap-servers", default=os.environ.get("KAFKA_BOOTSTRAP", "localhost:9092"))
    p.add_argument("--schema-registry-url", default=os.environ.get("SCHEMA_REGISTRY_URL", "http://localhost:8081"))
    p.add_argument("--input-topic", default=os.environ.get("INPUT_TOPIC", "priv.chatvoice.bot-webhook.event.v1"))
    p.add_argument("--output-topic", default=os.environ.get("OUTPUT_TOPIC", "pub.chatvoice.conversation.event.v1"))
    p.add_argument("--group-id", default=os.environ.get("GROUP_ID", "chatvoice-adapter"))
    p.add_argument("--from-file", help="Offline mode: map a JSON file (object or array) and print the result.")
    args = p.parse_args(argv)
    schema = json.loads(args.schema.read_text(encoding="utf-8"))
    return run_file_mode(args, schema) if args.from_file else run_kafka_mode(args, schema)


if __name__ == "__main__":
    raise SystemExit(main(sys.argv[1:]))
