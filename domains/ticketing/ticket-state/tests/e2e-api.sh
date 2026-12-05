#!/bin/bash
# End-to-end test of the API output ports against the RUNNING stack (after ./deploy.sh): a ticket requested
# through the front door is found by its request id through the REST API and the GraphQL API, and both agree with
# the record on the Kafka topic. Also checks that the APIs are read-only.
set -euo pipefail
FRONT_DOOR=${FRONT_DOOR:-http://localhost:28740/create-ticket}
API=${API:-http://localhost:28802}
TITLE="e2e-api-$(date +%s)"

RID=$(curl -fsS -X POST "$FRONT_DOOR" -H 'Content-Type: application/json' \
  -d "{\"title\":\"$TITLE\",\"description\":\"api test\",\"priority\":\"CRITICAL\",\"reporter\":\"e2e\"}" \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["requestId"])')
echo "requested ticket, requestId $RID"

echo -n "waiting for the REST API to show it "
REST=""
for i in $(seq 1 40); do
  REST=$(curl -fsS "$API/api/tickets?requestId=$RID" | python3 -c 'import sys,json; d=json.load(sys.stdin); print(json.dumps(d[0]) if d else "")')
  [ -n "$REST" ] && break
  echo -n "."; sleep 2
done
echo
[ -n "$REST" ] || { echo "FAIL: REST API has no ticket with requestId $RID"; exit 1; }
echo "OK  REST: $REST"
ID=$(echo "$REST" | python3 -c 'import sys,json; print(json.load(sys.stdin)["id"])')

GQL=$(curl -fsS -X POST "$API/graphql" -H 'Content-Type: application/json' \
  -d "{\"query\":\"{ tickets(filter: {requestId: \\\"$RID\\\"}) { id title description priority status reporter assignee requestId } }\"}")
echo "$GQL" | python3 -c '
import sys,json
d=json.load(sys.stdin); assert "errors" not in d, d
t=d["data"]["tickets"]; assert len(t)==1, d
print("OK  GraphQL:", json.dumps(t[0]))'

KAFKA=""
for i in $(seq 1 10); do
  KAFKA=$(docker exec schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka-1:19092 --topic ticket-state \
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

CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$API/api/tickets" -H 'Content-Type: application/json' -d '{"title":"x"}')
[ "$CODE" = "405" ] || { echo "FAIL: POST to the REST API answered $CODE, expected 405"; exit 1; }
echo "OK  the REST API is read-only (POST -> 405)"
