# Build context: domains/knowledge  (docker build -f processing/service/Dockerfile .)
# One image, two containers: the adapter (python -m knowledge.adapter) and the search service (python -m knowledge.service).
FROM python:3.12-slim
WORKDIR /app
COPY processing/service/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY processing/service/knowledge /app/knowledge
# the BM25 models are downloaded once, at build time, so the containers start without internet access
RUN python -c "from knowledge.embeddings import preload; preload()"
COPY output-ports/kafka/article.avsc /contracts/article.avsc
COPY output-ports/rest-api/knowledge-search.openapi.yaml /app/knowledge/static/knowledge-search.openapi.yaml
ENV AVRO_SCHEMA=/contracts/article.avsc ARTICLES_DIR=/articles PYTHONUNBUFFERED=1
EXPOSE 8080
CMD ["python", "-m", "knowledge.service"]
