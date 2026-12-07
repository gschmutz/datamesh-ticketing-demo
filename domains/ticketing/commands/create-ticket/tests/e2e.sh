#!/bin/bash
# End-to-end test of the command path against the RUNNING stack (after ./deploy.sh):
#   front door -> priv.ticketing.create-ticket.command.v1 -> command-handler -> legacy API -> CDC -> ticket-state / read model
# 1. a valid command is accepted (202) and the returned request id shows up on the created ticket
#    (ticket-state record and read model),
# 2. an invalid command is refused synchronously (400),
# 3. a command the legacy system refuses (blank title, which bypasses the front door because it is written
#    straight to Kafka) is published on priv.ticketing.create-ticket-rejected.event.v1.
set -euo pipefail

# every call needs an access token of a caller (OAuth2 client-credentials flow, realm "ticketing")
TOKEN=$(curl -fsS -X POST "${TOKEN_URL:-http://localhost:28204/realms/ticketing/protocol/openid-connect/token}" \
  -d grant_type=client_credentials -d client_id=demo-client -d client_secret=demo-client-secret \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
AUTH=(-H "Authorization: Bearer $TOKEN")
FRONT_DOOR=${FRONT_DOOR:-http://localhost:28740/create-ticket}
SCHEMA="$(cd "$(dirname "$0")/../schemas" && pwd)/create-ticket-command.avsc"
TITLE="e2e-cmd-$(date +%s)"

consume() { # topic
  docker exec schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka-1:19092 --topic "$1" \
    --from-beginning --timeout-ms 4000 --property schema.registry.url=http://schema-registry-1:8081 2>/dev/null || true
}

# --- 1. happy path
RESP=$(curl -sS -w '\n%{http_code}' -X POST "$FRONT_DOOR" "${AUTH[@]}" -H 'Content-Type: application/json' \
  -d "{\"title\":\"$TITLE\",\"description\":\"via front door\",\"priority\":\"HIGH\",\"reporter\":\"e2e\"}")
CODE=${RESP##*$'\n'}; BODY=${RESP%$'\n'*}
[ "$CODE" = "202" ] || { echo "FAIL: front door answered $CODE: $BODY"; exit 1; }
RID=$(echo "$BODY" | python3 -c 'import sys,json; print(json.load(sys.stdin)["requestId"])')
echo "OK  front door: 202, requestId $RID"

echo -n "waiting for the ticket "
ROW=""
for i in $(seq 1 40); do
  ROW=$(docker exec postgresql psql -U readmodel_reader -d ticketing -tA -c \
    "select t.id||'|'||t.title||'|'||t.priority_code||'|'||p.username from readmodel.ticket t join readmodel.person_masked p on p.id=t.reporter_id where t.request_id='$RID'")
  [ -n "$ROW" ] && break
  echo -n "."; sleep 2
done
echo
[ -n "$ROW" ] || { echo "FAIL: no ticket with request_id $RID in the read model"; exit 1; }
[ "${ROW#*|}" = "$TITLE|HIGH|e2e" ] || { echo "FAIL: read model row was '$ROW'"; exit 1; }
echo "OK  read model: $ROW"
REC=$(consume pub.ticketing.ticket.state.v1 | grep "\"requestId\":{\"string\":\"$RID\"}" | tail -1)
[ -n "$REC" ] || { echo "FAIL: no ticket-state record carries requestId $RID"; exit 1; }
echo "OK  ticket-state record carries the requestId"

# a redelivered command must not create a second ticket: the legacy API answers the same key with the same ticket
N=$(docker exec postgresql psql -U readmodel_reader -d ticketing -tA -c "select count(*) from readmodel.ticket where title='$TITLE'")
[ "$N" = "1" ] || { echo "FAIL: expected one ticket titled $TITLE, found $N"; exit 1; }

# --- 2. invalid command
CODE=$(curl -sS -o /tmp/e2e-cmd-400.json -w '%{http_code}' -X POST "$FRONT_DOOR" "${AUTH[@]}" -H 'Content-Type: application/json' \
  -d '{"description":"no title","reporter":"e2e"}')
[ "$CODE" = "400" ] || { echo "FAIL: invalid command answered $CODE"; exit 1; }
echo "OK  invalid command refused: $(cat /tmp/e2e-cmd-400.json)"

# --- 2b. no token, forged token
for H in "X-No-Token: 1" "Authorization: Bearer forged"; do
  CODE=$(curl -sS -o /dev/null -w '%{http_code}' -X POST "$FRONT_DOOR" -H "$H" -H 'Content-Type: application/json' -d '{"title":"x","reporter":"e2e"}')
  [ "$CODE" = "401" ] || { echo "FAIL: request without a valid token answered $CODE, expected 401"; exit 1; }
done
echo "OK  front door refuses requests without a valid token (401)"

# --- 3. command refused by the legacy system -> priv.ticketing.create-ticket-rejected.event.v1
BAD_RID="e2e-rejected-$(date +%s)"
printf 'requestId:%s\t%s\t{"title":"   ","description":null,"priority":"LOW","reporter":"e2e"}\n' "$BAD_RID" "$BAD_RID" | \
  docker exec -i schema-registry-1 kafka-avro-console-producer --bootstrap-server kafka-1:19092 --topic priv.ticketing.create-ticket.command.v1 \
    --property schema.registry.url=http://schema-registry-1:8081 \
    --property value.schema="$(python3 -c 'import json,sys;print(json.dumps(json.load(open(sys.argv[1]))))' "$SCHEMA")" \
    --property parse.headers=true --property parse.key=true --property key.separator=$'\t' \
    --property key.serializer=org.apache.kafka.common.serialization.StringSerializer > /dev/null
echo -n "waiting for the rejection "
for i in $(seq 1 20); do
  REJ=$(consume priv.ticketing.create-ticket-rejected.event.v1 | grep "\"requestId\":\"$BAD_RID\"" | tail -1)
  [ -n "$REJ" ] && break
  echo -n "."
done
echo
[ -n "${REJ:-}" ] || { echo "FAIL: no rejection for $BAD_RID on priv.ticketing.create-ticket-rejected.event.v1"; exit 1; }
echo "OK  rejected: $REJ"
