#!/bin/bash
# End-to-end test of the personal-data masking (ADR 0012) against the RUNNING stack (after ./deploy.sh): a ticket
# reported by frank (comment by grace) travels legacy DB -> CDC -> adapter -> Kafka -> read model, and the APIs show
# first name, last name, email and phone unmasked, masked or redacted depending on the caller.
set -euo pipefail

TOKEN_URL=${TOKEN_URL:-http://localhost:28204/realms/ticketing/protocol/openid-connect/token}
token() {
  curl -fsS -X POST "$TOKEN_URL" -d grant_type=client_credentials -d client_id="$1" -d client_secret="$1-secret" \
    | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])'
}
ALL=$(token demo-client); BEHALF=$(token mcp-server)
FRONT_DOOR=${FRONT_DOOR:-http://localhost:28740/create-ticket}
API=${API:-http://localhost:28802}
LEGACY=${LEGACY:-http://localhost:28800}

RID=$(curl -fsS -X POST "$FRONT_DOOR" -H "Authorization: Bearer $ALL" -H 'Content-Type: application/json' \
  -d '{"title":"e2e-pii","priority":"LOW","reporter":"frank"}' | python3 -c 'import sys,json; print(json.load(sys.stdin)["requestId"])')
echo -n "waiting for the ticket "
ID=""
for i in $(seq 1 40); do
  ID=$(curl -fsS -H "Authorization: Bearer $ALL" "$API/api/tickets?requestId=$RID" | python3 -c 'import sys,json; d=json.load(sys.stdin); print(d[0]["id"] if d else "")')
  [ -n "$ID" ] && break; echo -n "."; sleep 2
done
echo; [ -n "$ID" ] || { echo "FAIL: no ticket for $RID"; exit 1; }
curl -fsS -X POST "$LEGACY/api/tickets/$ID/comments" -H 'Content-Type: application/json' \
  -d '{"author":"grace","text":"pii e2e"}' > /dev/null || { echo "FAIL: legacy comment (does the legacy API need a token?)"; exit 1; }
sleep 1

# the ticket with its comment, as the given caller sees it ($2 = Subject or empty), checked by the python snippet $3
check() {
  local who="$1" subject="$2" expect="$3" token="$4"
  for i in $(seq 1 30); do
    BODY=$(curl -fsS -H "Authorization: Bearer $token" ${subject:+-H "X-On-Behalf-Of: $subject"} "$API/api/tickets/$ID")
    echo "$BODY" | python3 -c 'import sys,json; t=json.load(sys.stdin); sys.exit(0 if t["comments"] else 1)' && break; sleep 2
  done
  echo "$BODY" | python3 -c "
import sys,json
t=json.load(sys.stdin); r=t['reporterDetails']; a=t['comments'][0]['authorDetails']
$expect
" && echo "OK  $who"  || { echo "FAIL: $who: $BODY"; exit 1; }
}
check "read-all caller sees everything masked" "" "
assert r=={'firstName':'F***','lastName':'M***','email':'f***@example.com','phone':'[REDACTED]'}, r
assert a['email']=='g***@example.com', a" "$ALL"
check "caller acting for frank sees frank unmasked and grace masked" "frank" "
assert r=={'firstName':'Frank','lastName':'Meier','email':'frank.meier@example.com','phone':'+41 79 555 01 11'}, r
assert a=={'firstName':'G***','lastName':'K***','email':'g***@example.com','phone':'[REDACTED]'}, a" "$BEHALF"

GQL=$(curl -fsS -X POST "$API/graphql" -H "Authorization: Bearer $ALL" -H 'Content-Type: application/json' \
  -d "{\"query\":\"{ ticket(id: $ID) { reporterDetails { email phone } } }\"}")
echo "$GQL" | grep -q 'f\*\*\*@example.com' && echo "OK  GraphQL masks the same way" || { echo "FAIL: GraphQL: $GQL"; exit 1; }

# the PostgreSQL read model: the plain reader sees only the masked view
reader() { docker exec -e PGPASSWORD=readmodel_reader postgresql psql -h localhost -U readmodel_reader -d ticketing -tAc "$1" 2>&1; }
OUT=$(reader 'select email from readmodel.person' || true)
[[ "$OUT" == *"permission denied"* ]] && echo "OK  readmodel_reader may not read readmodel.person" \
  || { echo "FAIL: readmodel_reader can read readmodel.person: $OUT"; exit 1; }
OUT=$(reader "select email, phone from readmodel.person_masked where username='frank'")
[[ "$OUT" == 'f***@example.com|[REDACTED]' ]] && echo "OK  readmodel.person_masked shows masked data" \
  || { echo "FAIL: person_masked: $OUT"; exit 1; }
