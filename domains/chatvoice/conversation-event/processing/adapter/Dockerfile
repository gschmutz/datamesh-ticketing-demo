# Build context: domains/chatvoice/conversation-event  (docker build -f processing/adapter/Dockerfile .)
FROM python:3.12-slim
WORKDIR /app
COPY processing/adapter/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY processing/adapter/*.py /app/
COPY output-ports/kafka/conversation-event.avsc /contracts/conversation-event.avsc
ENV AVRO_SCHEMA=/contracts/conversation-event.avsc PYTHONUNBUFFERED=1
CMD ["python", "conversation_adapter.py"]
