#!/bin/bash
# End-to-end test of the API output ports against the RUNNING stack (after ./deploy.sh): a ticket requested
# through the front door is found by its request id through the REST API and the GraphQL API, and both agree with
# the record on the Kafka topic. Also checks that the APIs are read-only.
set -euo pipefail

# every call needs an access token of a caller (OAuth2 client-credentials flow, realm "ticketing")
TOKEN=$(curl -fsS -X POST "${TOKEN_URL:-http://localhost:28204/realms/ticketing/protocol/openid-connect/token}" \
  -d grant_type=client_credentials -d client_id=demo-client -d client_secret=demo-client-secret \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
AUTH=(-H "Authorization: Bearer $TOKEN")
FRONT_DOOR=${FRONT_DOOR:-http://localhost:28740/create-ticket}
API=${API:-http://localhost:28802}
TITLE="e2e-api-$(date +%s)"

RID=$(curl -fsS -X POST "$FRONT_DOOR" "${AUTH[@]}" -H 'Content-Type: application/json' \
  -d "{\"title\":\"$TITLE\",\"description\":\"api test\",\"priority\":\"CRITICAL\",\"reporter\":\"e2e\"}" \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["requestId"])')
echo "requested ticket, requestId $RID"

echo -n "waiting for the REST API to show it "
REST=""
for i in $(seq 1 40); do
  REST=$(curl -fsS "${AUTH[@]}" "$API/api/tickets?requestId=$RID" | python3 -c 'import sys,json; d=json.load(sys.stdin); print(json.dumps(d[0]) if d else "")')
  [ -n "$REST" ] && break
  echo -n "."; sleep 2
done
echo
[ -n "$REST" ] || { echo "FAIL: REST API has no ticket with requestId $RID"; exit 1; }
echo "OK  REST: $REST"
ID=$(echo "$REST" | python3 -c 'import sys,json; print(json.load(sys.stdin)["id"])')

GQL=$(curl -fsS -X POST "$API/graphql" "${AUTH[@]}" -H 'Content-Type: application/json' \
  -d "{\"query\":\"{ tickets(filter: {requestId: \\\"$RID\\\"}) { id title description priority status reporter assignee requestId } }\"}")
echo "$GQL" | python3 -c '
import sys,json
d=json.load(sys.stdin); assert "errors" not in d, d
t=d["data"]["tickets"]; assert len(t)==1, d
print("OK  GraphQL:", json.dumps(t[0]))'

KAFKA=""
for i in $(seq 1 10); do
  KAFKA=$(docker exec schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka-1:19092 --topic pub.ticketing.ticket.state.v1 \
    --from-beginning --timeout-ms 4000 --property schema.registry.url=http://schema-registry-1:8081 2>/dev/null \
    | grep "\"requestId\":{\"string\":\"$RID\"}" | tail -1 || true)
  [ -n "$KAFKA" ] && break
done
[ -n "$KAFKA" ] || { echo "FAIL: no ticket-state record with requestId $RID"; exit 1; }

python3 - "$REST" "$GQL" "$KAFKA" <<'PY'
import sys, json
rest, gql, kafka = (json.loads(a) for a in sys.argv[1:4])
g = gql["data"]["tickets"][0]
for field in ("title", "priority", "status", "reporter"):
    assert str(rest[field]) == str(g[field]) == str(kafka[field]), (field, rest[field], g[field], kafka[field])
assert str(rest["id"]) == str(g["id"]) == str(kafka["id"])
assert rest["requestId"] == g["requestId"] == kafka["requestId"]["string"]
print("OK  REST, GraphQL and the Kafka record agree on id, title, priority, status, reporter, requestId")
PY

CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/tickets" "${AUTH[@]}" -H 'Content-Type: application/json' -d '{"title":"x"}')
[ "$CODE" = "405" ] || { echo "FAIL: POST to the REST API answered $CODE, expected 405"; exit 1; }
echo "OK  the REST API is read-only (POST -> 405)"
for URL in "$API/api/tickets" "$API/graphql"; do
  CODE=$(curl -s -o /dev/null -w '%{http_code}' -H 'Authorization: Bearer forged' "$URL")
  [ "$CODE" = "401" ] || { echo "FAIL: $URL with a forged token answered $CODE, expected 401"; exit 1; }
done
echo "OK  REST and GraphQL refuse requests without a valid token (401)"

# Access Policy (ADR 0010): a caller with the role ticketing-act-on-behalf (mcp-server) reads the tickets of the
# Subject it names in X-On-Behalf-Of; demo-client may read everything but may not name a Subject.
ACT_TOKEN=$(curl -fsS -X POST "${TOKEN_URL:-http://localhost:28204/realms/ticketing/protocol/openid-connect/token}" \
  -d grant_type=client_credentials -d client_id=mcp-server -d client_secret=mcp-server-secret \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
count() { python3 -c 'import sys,json; print(len(json.load(sys.stdin)))'; }
as() { curl -fsS -H "Authorization: Bearer $ACT_TOKEN" "$@"; }

[ "$(as -H 'X-On-Behalf-Of: E2E' "$API/api/tickets?requestId=$RID" | count)" = 1 ] \
  || { echo "FAIL: subject e2e (the reporter) does not see its ticket"; exit 1; }
[ "$(as -H 'X-On-Behalf-Of: somebody-else' "$API/api/tickets?requestId=$RID" | count)" = 0 ] \
  || { echo "FAIL: another subject sees the ticket"; exit 1; }
[ "$(as "$API/api/tickets?requestId=$RID" | count)" = 0 ] \
  || { echo "FAIL: a caller without a subject sees the ticket"; exit 1; }
CODE=$(curl -s -o /dev/null -w '%{http_code}' -H "Authorization: Bearer $ACT_TOKEN" -H 'X-On-Behalf-Of: somebody-else' "$API/api/tickets/$ID")
[ "$CODE" = "404" ] || { echo "FAIL: a ticket of someone else answered $CODE, expected 404"; exit 1; }
CODE=$(curl -s -o /dev/null -w '%{http_code}' "${AUTH[@]}" -H 'X-On-Behalf-Of: e2e' "$API/api/tickets")
[ "$CODE" = "403" ] || { echo "FAIL: demo-client naming a subject answered $CODE, expected 403"; exit 1; }
GQL=$(as -X POST -H 'X-On-Behalf-Of: somebody-else' -H 'Content-Type: application/json' "$API/graphql" \
  -d "{\"query\":\"{ tickets(filter: {requestId: \\\"$RID\\\"}) { id } }\"}")
[ "$(echo "$GQL" | python3 -c 'import sys,json; print(len(json.load(sys.stdin)["data"]["tickets"]))')" = 0 ] \
  || { echo "FAIL: GraphQL shows the ticket to another subject"; exit 1; }
echo "OK  access policy: only the reporter's subject sees the ticket (REST and GraphQL), others get nothing or 404, demo-client may not name a subject (403)"
