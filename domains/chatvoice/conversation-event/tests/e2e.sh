#!/bin/bash
# End-to-end test of the chatvoice domain against the RUNNING stack: posts a bot payload to the webhook and
# asserts the mapped ConversationEvent on the conversation-event topic.
set -euo pipefail
URL=${URL:-http://localhost:28741/aristech}
MARK="e2e-$(date +%s)"

curl -fsS -X POST "$URL" -H 'Content-Type: application/json' -d "{
  \"callID\": \"Aristech AI-Suite\", \"isAuthenticated\": false, \"isIdentified\": true,
  \"userData\": {\"anliegen\": \"$MARK\", \"anfrage\": \"hallo\", \"bedrohung\": false,
                 \"kundennummer\": \"777A456789\", \"plz\": \"69115\", \"prio\": \"5\", \"socL\": false}}" > /dev/null
echo "posted payload with reason $MARK"

echo -n "waiting for conversation-event record "
for i in $(seq 1 30); do
  REC=$(docker exec schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka-1:19092 \
    --topic pub.chatvoice.conversation.event.v1 --from-beginning --timeout-ms 4000 \
    --property schema.registry.url=http://schema-registry-1:8081 2>/dev/null | grep "\"reason\":\"$MARK\"" | tail -1 || true)
  [ -n "$REC" ] && break
  echo -n "."
done
echo
[ -n "${REC:-}" ] || { echo "FAIL: no conversation-event record found"; exit 1; }
for expected in '"channel":"VOICE"' '"customerNumber":{"string":"777A456789"}' '"priority":{"int":5}' '"sourceConversationId":{"string":"Aristech AI-Suite"}'; do
  echo "$REC" | grep -qF "$expected" || { echo "FAIL: expected $expected in $REC"; exit 1; }
done
echo "OK  $REC"
