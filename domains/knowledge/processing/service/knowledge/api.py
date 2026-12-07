"""The search Output Port of knowledge-article: REST and MCP over the same search (ADR 0014)."""
import contextlib
import logging
import threading
from pathlib import Path

from fastapi import Depends, FastAPI, Header, HTTPException
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse
from mcp.server.fastmcp import Context, FastMCP
from pydantic import BaseModel, Field

from . import auth, config, embeddings, indexer, search, store

log = logging.getLogger("service")
STATIC = Path(__file__).parent / "static"


class SearchRequest(BaseModel):
    query: str = Field(min_length=1, max_length=500)
    tags: list[str] = []
    language: str | None = Field(default=None, pattern="^(en|de)$")
    limit: int = Field(default=5, ge=1, le=20)


class Service:
    def __init__(self, store_, dense, sparse, tokens, policy):
        self.search = search.Search(store_, dense, sparse)
        self.store, self.dense, self.sparse = store_, dense, sparse
        self.tokens, self.policy = tokens, policy

    def audiences(self, authorization):
        """The audiences the caller of this request may see, or an HTTP error."""
        try:
            return self.policy.audiences(self.tokens.caller(authorization))
        except auth.Unauthorized as e:
            raise HTTPException(401, str(e), headers={"WWW-Authenticate": "Bearer"}) from e
        except auth.Forbidden as e:
            raise HTTPException(403, str(e)) from e
        except auth.PolicyUnavailable as e:
            log.error("access policy unavailable: %s", e)
            raise HTTPException(503, "The access policy cannot be evaluated, no articles are returned") from e


def create_app(service: Service, run_indexer=True) -> FastAPI:
    mcp = FastMCP("knowledge", stateless_http=True, json_response=True)

    @mcp.tool(name="searchKnowledge", description=(
        "Search the knowledge base for articles that explain how to solve a problem. Describe the problem in "
        "natural language, in English or German. Returns the best matching articles with a snippet, language, "
        "audience, trust tier and whether the article is stale (check it before relying on it)."))
    def search_knowledge(query: str, language: str | None = None, tags: list[str] | None = None, limit: int = 5,
                         ctx: Context = None):
        header = ctx.request_context.request.headers.get("authorization")   # same token check as the REST port
        audiences = service.audiences(header)
        return {"results": service.search.run(query, audiences, language, tuple(tags or ()), max(1, min(limit, 20)))}

    mcp_app = mcp.streamable_http_app()
    stop = threading.Event()

    @contextlib.asynccontextmanager
    async def lifespan(_app):
        service.store.ensure_collection()
        if run_indexer:
            threading.Thread(target=indexer.Indexer(service.store, service.dense, service.sparse).run, args=(stop,),
                             daemon=True, name="indexer").start()
        async with mcp.session_manager.run():
            yield
        stop.set()

    app = FastAPI(title="knowledge-article search", lifespan=lifespan)

    @app.middleware("http")
    async def mcp_needs_a_token(request, call_next):
        """The MCP port, like the REST port, is closed to requests without a valid token (ADR 0009); the policy runs in the tool."""
        if request.url.path.startswith("/mcp"):
            try:
                service.tokens.caller(request.headers.get("authorization"))
            except auth.Unauthorized as e:
                return JSONResponse({"detail": str(e)}, status_code=401, headers={"WWW-Authenticate": "Bearer"})
        return await call_next(request)

    @app.get("/health")
    def health():
        return {"status": "ok"}

    @app.post("/api/articles/search")
    def search_articles(body: SearchRequest, authorization: str | None = Header(default=None)):
        audiences = service.audiences(authorization)
        return {"results": service.search.run(body.query, audiences, body.language, tuple(body.tags), body.limit)}

    @app.get("/api/articles/{article_id:path}")
    def get_article(article_id: str, authorization: str | None = Header(default=None)):
        audiences = service.audiences(authorization)
        found = service.search.article(article_id, audiences)
        if found is None:                  # also when the caller may not see it: no hint that it exists
            return JSONResponse({"error": f"Article {article_id} not found"}, status_code=404)
        return found

    @app.get("/knowledge-search.openapi.yaml", include_in_schema=False)
    def openapi_document():
        return FileResponse(STATIC / "knowledge-search.openapi.yaml", media_type="application/yaml")

    @app.get("/", response_class=HTMLResponse, include_in_schema=False)
    def page():
        return (STATIC / "search.html").read_text()

    app.mount("/", mcp_app)                # serves /mcp
    return app


def build() -> FastAPI:
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(name)s: %(message)s")
    dense = embeddings.Dense(config.OLLAMA_URL, config.EMBEDDING_MODEL)
    service = Service(store.Store(config.QDRANT_URL, config.COLLECTION, config.EMBEDDING_DIMENSIONS), dense,
                      embeddings.Sparse(), auth.TokenChecker(), auth.Policy())
    return create_app(service)
