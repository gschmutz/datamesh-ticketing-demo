"""The Adapter of knowledge-article: publishes the OKF files of the bundle as full-state records (ADR 0014).

One record per article on the compacted topic, key = article id. It publishes only what changed (content hash), so a
restart republishes nothing. An article whose file disappears is published once more with status DEPRECATED and
becomes a tombstone after TOMBSTONE_AFTER_SECONDS. At start it reads the topic to learn what is already published,
so files deleted while it was down are noticed as well.
"""
import json
import logging
import time
from pathlib import Path

from confluent_kafka import Consumer, Producer, TopicPartition
from confluent_kafka.schema_registry import SchemaRegistryClient
from confluent_kafka.schema_registry.avro import AvroDeserializer, AvroSerializer
from confluent_kafka.serialization import MessageField, SerializationContext, StringSerializer

from . import config, okf

log = logging.getLogger("adapter")


def to_record(a: okf.Article) -> dict:
    return {"id": a.id, "type": a.type, "title": a.title, "description": a.description, "language": a.language,
            "audience": a.audience, "status": a.status, "tags": list(a.tags),
            "verified": [{"by": by, "at": at} for by, at in a.verified], "staleAfter": a.stale_after,
            "supersededBy": a.superseded_by, "body": a.body, "contentHash": a.content_hash}


class Adapter:
    def __init__(self, root: Path, producer, serialize, tombstone_after: float, clock=time.time):
        self.root, self.producer, self.serialize = root, producer, serialize
        self.tombstone_after, self.clock = tombstone_after, clock
        self.published = {}          # id -> record last published (None = tombstone)
        self.tombstone_due = {}      # id -> when the DEPRECATED record becomes a tombstone

    def _send(self, key, record):
        value = self.serialize(record, SerializationContext(config.TOPIC, MessageField.VALUE)) if record else None
        self.producer.produce(config.TOPIC, key=key.encode(), value=value)
        self.published[key] = record

    def sync(self):
        """One pass over the folder: publish new and changed articles, deprecate removed ones, tombstone old ones."""
        articles, errors = okf.scan(self.root)
        for e in errors:
            log.warning("skipped: %s", e)
        seen = set()
        for a in articles:
            seen.add(a.id)
            record = to_record(a)
            previous = self.published.get(a.id)
            # the DEPRECATED record published for a deleted file has the old hash: a file that comes back must still win
            if previous is None or previous["contentHash"] != a.content_hash or previous["status"] != a.status:
                self._send(a.id, record)
                self.tombstone_due.pop(a.id, None)
                log.info("published %s (%s)", a.id, a.status)
        now = self.clock()
        for key, record in list(self.published.items()):
            if key in seen or record is None:
                continue
            if record["status"] != "DEPRECATED":                # the file is gone: withdraw it, tombstone later
                self._send(key, {**record, "status": "DEPRECATED"})
                self.tombstone_due[key] = now + self.tombstone_after
                log.info("file of %s is gone: published as DEPRECATED", key)
            elif key not in self.tombstone_due:                 # found DEPRECATED at start, start the clock now
                self.tombstone_due[key] = now + self.tombstone_after
            elif now >= self.tombstone_due[key]:
                self._send(key, None)
                self.tombstone_due.pop(key)
                log.info("tombstone for %s", key)
        self.producer.flush()
        return len(articles), len(errors)


def read_topic(deserializer) -> dict:
    """Latest record per key of the topic (None for a tombstone); empty if the topic does not exist yet."""
    consumer = Consumer({"bootstrap.servers": config.KAFKA_BOOTSTRAP, "group.id": "knowledge-adapter-bootstrap",
                         "enable.auto.commit": False, "auto.offset.reset": "earliest"})
    latest = {}
    try:
        meta = consumer.list_topics(config.TOPIC, timeout=10).topics.get(config.TOPIC)
        if meta is None or meta.error is not None:
            return latest
        parts = [TopicPartition(config.TOPIC, p, 0) for p in meta.partitions]
        ends = {p.partition: consumer.get_watermark_offsets(p, timeout=10)[1] for p in parts}
        consumer.assign(parts)
        done = {p for p, end in ends.items() if end == 0}
        while len(done) < len(ends):
            msg = consumer.poll(2.0)
            if msg is None:
                break
            if msg.error():
                continue
            key = msg.key().decode()
            latest[key] = deserializer(msg.value(), SerializationContext(config.TOPIC, MessageField.VALUE)) \
                if msg.value() is not None else None
            if msg.offset() + 1 >= ends[msg.partition()]:
                done.add(msg.partition())
    finally:
        consumer.close()
    return latest


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    registry = SchemaRegistryClient({"url": config.SCHEMA_REGISTRY_URL})
    schema = json.dumps(json.load(open(config.AVRO_SCHEMA)))
    serializer = AvroSerializer(registry, schema, conf={"auto.register.schemas": True})
    adapter = Adapter(Path(config.ARTICLES_DIR), Producer({"bootstrap.servers": config.KAFKA_BOOTSTRAP}),
                      serializer, config.TOMBSTONE_AFTER_SECONDS)
    for _ in range(60):                                         # Kafka and the Schema Registry may still be starting
        try:
            adapter.published.update(read_topic(AvroDeserializer(registry)))
            break
        except Exception:                                       # noqa: BLE001
            log.warning("waiting for Kafka and the Schema Registry")
            time.sleep(5)
    log.info("adapter started: %s -> %s (%d already published)", config.ARTICLES_DIR, config.TOPIC, len(adapter.published))
    while True:
        try:
            adapter.sync()
        except Exception:                                       # noqa: BLE001 - never die on one bad pass
            log.exception("sync failed")
        time.sleep(config.POLL_SECONDS)


if __name__ == "__main__":
    main()
