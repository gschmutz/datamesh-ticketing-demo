"""Consumes the article topic and keeps the Qdrant index in step: chunk, embed, upsert (ADR 0014).

Only STABLE articles are indexed. A DRAFT or DEPRECATED record or a tombstone removes the article from the index.
The index is rebuilt by replaying the topic: delete the collection and the consumer group, restart.
"""
import logging
import threading

from confluent_kafka import Consumer
from confluent_kafka.schema_registry import SchemaRegistryClient
from confluent_kafka.schema_registry.avro import AvroDeserializer
from confluent_kafka.serialization import MessageField, SerializationContext

from . import chunker, config, okf

log = logging.getLogger("indexer")


def article_from_record(r) -> okf.Article:
    return okf.Article(
        id=r["id"], type=r["type"], title=r["title"], description=r.get("description"), language=r["language"],
        audience=r["audience"], status=r["status"], tags=tuple(r.get("tags") or ()),
        verified=tuple((v["by"], _ms(v["at"])) for v in r.get("verified") or ()),
        stale_after=_ms(r["staleAfter"]) if r.get("staleAfter") is not None else None,
        superseded_by=r.get("supersededBy"), body=r["body"], content_hash=r["contentHash"])


def _ms(v):
    return v if isinstance(v, int) else int(v.timestamp() * 1000)


class Indexer:
    def __init__(self, store, dense, sparse):
        self.store, self.dense, self.sparse = store, dense, sparse

    def apply(self, key, article):
        """Brings the index to the state of one record; article is None for a tombstone."""
        if article is None or not article.searchable:
            self.store.delete_article(key)
            log.info("removed %s from the index", key)
            return
        if self.store.indexed_hash(article.id) == article.content_hash:
            return                                            # a duplicate or a replay of what is already indexed
        chunks = chunker.chunk(article)
        dense = self.dense.embed([c.embed_text for c in chunks])
        sparse = self.sparse.documents(article.language, [c.embed_text for c in chunks])
        self.store.upsert_article(article, chunks, dense, sparse)
        log.info("indexed %s (%d sections)", article.id, len(chunks))

    def run(self, stop: threading.Event):
        registry = SchemaRegistryClient({"url": config.SCHEMA_REGISTRY_URL})
        deserializer = AvroDeserializer(registry)
        consumer = Consumer({"bootstrap.servers": config.KAFKA_BOOTSTRAP, "group.id": "knowledge-indexer",
                             "auto.offset.reset": "earliest", "enable.auto.commit": False})
        consumer.subscribe([config.TOPIC])
        log.info("indexer started on %s", config.TOPIC)
        try:
            while not stop.is_set():
                msg = consumer.poll(1.0)
                if msg is None:
                    continue
                if msg.error():
                    log.warning("consumer error: %s", msg.error())
                    continue
                key = msg.key().decode()
                while not stop.is_set():                    # retry the same record until Ollama and Qdrant take it
                    try:
                        value = deserializer(msg.value(), SerializationContext(msg.topic(), MessageField.VALUE)) \
                            if msg.value() is not None else None
                        self.apply(key, article_from_record(value) if value else None)
                        consumer.commit(msg)
                        break
                    except Exception:                       # noqa: BLE001 - keep the indexer alive, try again
                        log.exception("indexing %s failed, retrying in 5 s", key)
                        stop.wait(5)
        finally:
            consumer.close()
