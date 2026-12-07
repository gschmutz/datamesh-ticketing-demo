"""The search: embeds the query, runs the hybrid query and shapes the answer a caller gets (ADR 0014)."""
import time

from . import okf


class Search:
    def __init__(self, store, dense, sparse):
        self.store, self.dense, self.sparse = store, dense, sparse

    def run(self, query, audiences, language=None, tags=(), limit=5):
        now = int(time.time() * 1000)
        vector = self.dense.embed([query])[0]
        # the query is matched by words in both languages; the dense vector crosses languages on its own
        sparse = [self.sparse.query(lang, query) for lang in ([language] if language else ["en", "de"])]
        hits = self.store.search(vector, sparse, audiences, language, tags, limit)
        return [{
            "id": p["article_id"], "title": p["title"], "description": p.get("description"), "language": p["language"],
            "audience": p["audience"].lower(), "tags": p.get("tags", []), "section": p["section"],
            "snippet": _snippet(p["text"]), "score": round(score, 4), "trust": p["trust"],
            "stale": okf.is_stale(p.get("stale_after"), now)} for score, p in hits]

    def article(self, article_id, audiences):
        p = self.store.body(article_id, audiences)
        if p is None:
            return None
        return {"id": p["article_id"], "title": p["title"], "description": p.get("description"),
                "language": p["language"], "audience": p["audience"].lower(), "tags": p.get("tags", []),
                "trust": p["trust"], "stale": okf.is_stale(p.get("stale_after"), int(time.time() * 1000)),
                "body": p["body"]}


def _snippet(text, limit=300):
    text = " ".join(text.split())
    return text if len(text) <= limit else text[:limit].rsplit(" ", 1)[0] + " ..."
