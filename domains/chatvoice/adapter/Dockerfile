# Build context: domains/chatvoice  (docker build -f adapter/Dockerfile .)
FROM python:3.12-slim
WORKDIR /app
COPY adapter/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY adapter/*.py /app/
COPY contracts/conversation-event.avsc /contracts/conversation-event.avsc
ENV AVRO_SCHEMA=/contracts/conversation-event.avsc PYTHONUNBUFFERED=1
CMD ["python", "conversation_adapter.py"]
