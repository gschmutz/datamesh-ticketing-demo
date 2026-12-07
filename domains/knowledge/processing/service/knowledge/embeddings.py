"""Turns text into vectors: dense vectors from Ollama (bge-m3) and BM25 sparse vectors from FastEmbed.

Both sides are needed for hybrid search (ADR 0014): the dense vector finds an article by meaning, also across
languages; the sparse vector finds device tags, error codes and product names by their words. Ollama returns dense
vectors only, so the sparse side is computed here, per language (stemming and stop words differ).
"""
import httpx

_LANGUAGE_NAMES = {"en": "english", "de": "german"}


class Dense:
    def __init__(self, url, model):
        self._client = httpx.Client(base_url=url.rstrip("/"), timeout=120)
        self._model = model

    def embed(self, texts):
        if not texts:
            return []
        r = self._client.post("/api/embed", json={"model": self._model, "input": list(texts)})
        r.raise_for_status()
        return r.json()["embeddings"]

    def check(self):
        """Raises when Ollama is unreachable or the model is not pulled."""
        self.embed(["ping"])


class Sparse:
    """BM25 sparse vectors; the FastEmbed models load on first use and are cached by the image build."""

    def __init__(self):
        self._models = {}

    def _model(self, language):
        if language not in self._models:
            from fastembed import SparseTextEmbedding
            self._models[language] = SparseTextEmbedding("Qdrant/bm25", language=_LANGUAGE_NAMES[language])
        return self._models[language]

    @staticmethod
    def _pair(e):
        return e.indices.tolist(), e.values.tolist()

    def documents(self, language, texts):
        return [self._pair(e) for e in self._model(language).embed(list(texts))]

    def query(self, language, text):
        return self._pair(next(iter(self._model(language).query_embed(text))))


def preload():
    """Downloads the sparse models (run at image build time)."""
    s = Sparse()
    for lang in _LANGUAGE_NAMES:
        s.query(lang, "warm up")
