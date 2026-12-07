"""Settings of the knowledge service, all from environment variables with defaults for running next to the stack."""
import os


def env(name, default):
    return os.environ.get(name, default)


KAFKA_BOOTSTRAP = env("KAFKA_BOOTSTRAP", "localhost:9092")
SCHEMA_REGISTRY_URL = env("SCHEMA_REGISTRY_URL", "http://localhost:8081")
TOPIC = env("ARTICLE_TOPIC", "pub.knowledge.article.state.v1")
AVRO_SCHEMA = env("AVRO_SCHEMA", "/contracts/article.avsc")

ARTICLES_DIR = env("ARTICLES_DIR", "/articles")
POLL_SECONDS = float(env("POLL_SECONDS", "5"))
TOMBSTONE_AFTER_SECONDS = float(env("TOMBSTONE_AFTER_SECONDS", "86400"))

OLLAMA_URL = env("OLLAMA_URL", "http://host.docker.internal:11434")
EMBEDDING_MODEL = env("EMBEDDING_MODEL", "bge-m3")
EMBEDDING_DIMENSIONS = int(env("EMBEDDING_DIMENSIONS", "1024"))

QDRANT_URL = env("QDRANT_URL", "http://localhost:6333")
COLLECTION = env("QDRANT_COLLECTION", "knowledge-articles")

OPA_URL = env("OPA_URL", "http://localhost:8181")
AUTH_ISSUER_URI = env("AUTH_ISSUER_URI", "http://keycloak.platysplatform.io:28204/realms/ticketing")
AUTH_AUDIENCE = env("AUTH_AUDIENCE", "ticketing")
