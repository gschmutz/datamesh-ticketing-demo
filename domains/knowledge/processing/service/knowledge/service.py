"""Entry point of the search service: python -m knowledge.service (indexer thread plus REST and MCP port)."""
import uvicorn

from .api import build

if __name__ == "__main__":
    uvicorn.run(build(), host="0.0.0.0", port=8080, log_level="info")
