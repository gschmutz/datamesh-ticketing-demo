"""The Qdrant side: one collection with a dense and a sparse (BM25) vector per section of an article.

Point id = uuid5(article id, section index), so indexing an article again overwrites its points. The payload of
section 0 also holds the whole Markdown body, which is what GET /api/articles/{id} returns.
"""
import uuid

from qdrant_client import QdrantClient, models

DENSE, SPARSE = "dense", "bm25"
_NS = uuid.UUID("6f1f7c0e-5b0a-4a53-9a3e-0d3d6a1d2f10")


def point_id(article_id, index):
    return str(uuid.uuid5(_NS, f"{article_id}#{index}"))


def _eq(key, value):
    return models.FieldCondition(key=key, match=models.MatchValue(value=value))


class Store:
    def __init__(self, url, collection, dimensions):
        self.client = QdrantClient(url=url, timeout=60)
        self.collection = collection
        self.dimensions = dimensions

    def ensure_collection(self):
        if not self.client.collection_exists(self.collection):
            self.client.create_collection(
                self.collection,
                vectors_config={DENSE: models.VectorParams(size=self.dimensions, distance=models.Distance.COSINE)},
                sparse_vectors_config={SPARSE: models.SparseVectorParams(modifier=models.Modifier.IDF)})
        for field in ("article_id", "audience", "language", "tags", "status"):
            self.client.create_payload_index(self.collection, field, models.PayloadSchemaType.KEYWORD)
        self.client.create_payload_index(self.collection, "index", models.PayloadSchemaType.INTEGER)

    def upsert_article(self, article, chunks, dense, sparse):
        points = []
        for c, d, (si, sv) in zip(chunks, dense, sparse):
            payload = {"article_id": article.id, "index": c.index, "section": c.section, "text": c.text,
                       "title": article.title, "description": article.description, "language": article.language,
                       "audience": article.audience, "status": article.status, "tags": list(article.tags),
                       "trust": article.trust, "stale_after": article.stale_after,
                       "content_hash": article.content_hash}
            if c.index == 0:
                payload["body"] = article.body
            points.append(models.PointStruct(
                id=point_id(article.id, c.index),
                vector={DENSE: d, SPARSE: models.SparseVector(indices=si, values=sv)}, payload=payload))
        self.client.upsert(self.collection, points, wait=True)
        # an article that shrank leaves points of sections that no longer exist
        self.client.delete(self.collection, models.FilterSelector(filter=models.Filter(must=[
            _eq("article_id", article.id), models.FieldCondition(key="index", range=models.Range(gte=len(chunks)))])),
            wait=True)

    def delete_article(self, article_id):
        self.client.delete(self.collection, models.FilterSelector(filter=models.Filter(must=[_eq("article_id", article_id)])),
                           wait=True)

    def indexed_hash(self, article_id):
        """content_hash of the article as indexed, or None."""
        points, _ = self.client.scroll(self.collection, scroll_filter=models.Filter(must=[
            _eq("article_id", article_id), _eq("index", 0)]), limit=1, with_payload=["content_hash"])
        return points[0].payload.get("content_hash") if points else None

    @staticmethod
    def _filter(audiences, language=None, tags=()):
        must = [models.FieldCondition(key="audience", match=models.MatchAny(any=list(audiences))), _eq("status", "STABLE")]
        if language:
            must.append(_eq("language", language))
        must += [_eq("tags", t) for t in tags]
        return models.Filter(must=must)

    def search(self, dense, sparse_queries, audiences, language, tags, limit):
        """Hybrid search: one dense and one sparse prefetch per query language, fused by rank, one hit per article."""
        flt = self._filter(audiences, language, tags)
        depth = max(limit * 4, 20)
        prefetch = [models.Prefetch(query=dense, using=DENSE, filter=flt, limit=depth)]
        for idx, val in sparse_queries:
            if idx:
                prefetch.append(models.Prefetch(query=models.SparseVector(indices=idx, values=val), using=SPARSE,
                                                filter=flt, limit=depth))
        groups = self.client.query_points_groups(
            self.collection, prefetch=prefetch, query=models.FusionQuery(fusion=models.Fusion.RRF),
            group_by="article_id", group_size=1, limit=limit, with_payload=True).groups
        return [(g.hits[0].score, g.hits[0].payload) for g in groups if g.hits]

    def body(self, article_id, audiences):
        points, _ = self.client.scroll(self.collection, scroll_filter=models.Filter(must=[
            _eq("article_id", article_id), _eq("index", 0),
            models.FieldCondition(key="audience", match=models.MatchAny(any=list(audiences))), _eq("status", "STABLE")]),
            limit=1, with_payload=True)
        return points[0].payload if points else None
