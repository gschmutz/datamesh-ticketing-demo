#!/bin/bash
# End-to-end test of the add-comment command path against the RUNNING stack (after ./deploy.sh):
#   front door -> priv.ticketing.add-comment.command.v1 -> command-handler -> legacy API -> CDC -> ticket-state
# 1. a valid command is accepted (202) and the comment shows up on the ticket (legacy API and read model),
# 2. an invalid command is refused synchronously (400), and a request without a valid token gets 401,
# 3. a command for a ticket that does not exist is published on priv.ticketing.add-comment-rejected.event.v1.
set -euo pipefail

TOKEN=$(curl -fsS -X POST "${TOKEN_URL:-http://localhost:28204/realms/ticketing/protocol/openid-connect/token}" \
  -d grant_type=client_credentials -d client_id=demo-client -d client_secret=demo-client-secret \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
AUTH=(-H "Authorization: Bearer $TOKEN")
FRONT_DOOR=${FRONT_DOOR:-http://localhost:28742/add-comment}
LEGACY=${LEGACY:-http://localhost:28800}
SCHEMA="$(cd "$(dirname "$0")/../schemas" && pwd)/add-comment-command.avsc"
TEXT="e2e-comment-$(date +%s)"

consume() { # topic
  docker exec schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka-1:19092 --topic "$1" \
    --from-beginning --timeout-ms 4000 --property schema.registry.url=http://schema-registry-1:8081 2>/dev/null || true
}

ID=$(curl -fsS -X POST "$LEGACY/api/tickets" -H 'Content-Type: application/json' \
  -d '{"title":"e2e add-comment","priority":"LOW","reporter":"e2e"}' | python3 -c 'import sys,json; print(json.load(sys.stdin)["id"])')

# --- 1. happy path
RESP=$(curl -sS -w '\n%{http_code}' -X POST "$FRONT_DOOR" "${AUTH[@]}" -H 'Content-Type: application/json' \
  -d "{\"ticketId\":$ID,\"author\":\"e2e-bot\",\"text\":\"$TEXT\"}")
CODE=${RESP##*$'\n'}; BODY=${RESP%$'\n'*}
[ "$CODE" = "202" ] || { echo "FAIL: front door answered $CODE: $BODY"; exit 1; }
echo "OK  front door: 202 for ticket $ID"

echo -n "waiting for the comment "
for i in $(seq 1 40); do
  N=$(docker exec postgresql psql -U readmodel_reader -d ticketing -tA -c \
    "select count(*) from readmodel.comment where ticket_id=$ID and text='$TEXT'")
  [ "$N" != "0" ] && break
  echo -n "."; sleep 2
done
echo
[ "$N" = "1" ] || { echo "FAIL: expected one comment '$TEXT' in the read model, found $N"; exit 1; }
curl -fsS "$LEGACY/api/tickets/$ID" | grep -q "$TEXT" || { echo "FAIL: the legacy ticket has no such comment"; exit 1; }
echo "OK  the comment is on the ticket (legacy API and read model)"

# --- 2. invalid command, no token, forged token
CODE=$(curl -sS -o /dev/null -w '%{http_code}' -X POST "$FRONT_DOOR" "${AUTH[@]}" -H 'Content-Type: application/json' \
  -d "{\"ticketId\":$ID,\"author\":\"e2e-bot\",\"text\":\"  \"}")
[ "$CODE" = "400" ] || { echo "FAIL: a blank text answered $CODE"; exit 1; }
for H in "X-No-Token: 1" "Authorization: Bearer forged"; do
  CODE=$(curl -sS -o /dev/null -w '%{http_code}' -X POST "$FRONT_DOOR" -H "$H" -H 'Content-Type: application/json' -d "{\"ticketId\":$ID,\"author\":\"x\",\"text\":\"x\"}")
  [ "$CODE" = "401" ] || { echo "FAIL: request without a valid token answered $CODE, expected 401"; exit 1; }
done
echo "OK  a blank text is refused (400), requests without a valid token get 401"

# --- 3. ticket that does not exist -> rejected topic
RESP=$(curl -sS -w '\n%{http_code}' -X POST "$FRONT_DOOR" "${AUTH[@]}" -H 'Content-Type: application/json' \
  -d '{"ticketId":999999999,"author":"e2e-bot","text":"nobody reads this"}')
CODE=${RESP##*$'\n'}; BODY=${RESP%$'\n'*}
[ "$CODE" = "202" ] || { echo "FAIL: front door answered $CODE: $BODY"; exit 1; }
RID=$(echo "$BODY" | python3 -c 'import sys,json; print(json.load(sys.stdin)["requestId"])')
echo -n "waiting for the rejection "
for i in $(seq 1 20); do
  REJ=$(consume priv.ticketing.add-comment-rejected.event.v1 | grep "\"requestId\":\"$RID\"" | tail -1)
  [ -n "$REJ" ] && break
  echo -n "."
done
echo
[ -n "${REJ:-}" ] || { echo "FAIL: no rejection for $RID"; exit 1; }
echo "OK  rejected: $REJ"
