#!/bin/bash
# End-to-end test of the employee product against the RUNNING stack (after ./deploy.sh):
#   employee master (REST) -> outbox -> Debezium -> Kafka -> read model -> GraphQL, and Kafka -> stream -> legacy table usr
# 1. a new employee reaches the legacy system (table usr, REST API of the legacy application) with name, email and phone,
# 2. a change of the employee (email, new phone) reaches it too; the legacy application refuses personal data of its own,
# 3. GraphQL: demo-client sees the personal data masked and the work data as it is, a caller naming the employee as the
#    Subject sees it unmasked, and a caller that may not name a Subject is refused.
set -euo pipefail
MASTER=${MASTER:-http://localhost:28806}
GQL=${GQL:-http://localhost:28805/graphql}
LEGACY=${LEGACY:-http://localhost:28800}
KC=${KC:-http://localhost:28204/realms/ticketing/protocol/openid-connect/token}
NAME="e2e$(date +%s)"
py() { python3 -c "import sys,json; d=json.load(sys.stdin); $1"; }
token() { curl -fsS -X POST "$KC" -d grant_type=client_credentials -d client_id="$1" -d client_secret="$1-secret" | py 'print(d["access_token"])'; }
gql() {  # token, subject ("" for none), query -> response body
  curl -sS -X POST "$GQL" -H "Authorization: Bearer $1" ${2:+-H "X-On-Behalf-Of: $2"} -H 'Content-Type: application/json' \
    -d "$(python3 -c 'import json,sys; print(json.dumps({"query": sys.argv[1]}))' "$3")"
}
usr() { docker exec postgresql psql -U postgres -d ticketing -tA -F'|' -c "select usr_fnm, usr_lnm, usr_eml, usr_tel from legacy.usr where usr_nm = '$NAME'"; }
wait_for() {  # description, expected usr row
  for i in $(seq 1 45); do [ "$(usr)" = "$2" ] && { echo "OK  $1: $2"; return; }; sleep 2; done
  echo "FAIL: $1: legacy.usr has '$(usr)', expected '$2'"; exit 1
}

# --- 1. a new employee reaches the legacy system
curl -fsS -X PUT "$MASTER/api/employees/$NAME" -H 'Content-Type: application/json' \
  -d '{"firstName":"Erika","lastName":"Muster","email":"erika.muster@example.com","department":"Sales","jobTitle":"Tester","location":"Zurich HQ","active":true,
       "phones":[{"number":"+41 79 000 11 22","type":"MOBILE"}],"addresses":[{"street":"Teststrasse 1","zipCode":"8000","city":"Zurich","country":"CH","type":"HOME"}]}' > /dev/null
wait_for "the employee became a person of the legacy system" "Erika|Muster|erika.muster@example.com|+41 79 000 11 22"
curl -fsS "$LEGACY/api/persons?q=$NAME" | py "assert d and d[0]['email']=='erika.muster@example.com', d"
echo "OK  the legacy REST API finds the person with the email from the employee"

# --- 2. a change reaches it; the legacy application accepts no personal data
curl -fsS -X PUT "$MASTER/api/employees/$NAME" -H 'Content-Type: application/json' \
  -d '{"firstName":"Erika","lastName":"Muster-Meier","email":"erika.mm@example.com","department":"Sales","active":true,"phones":[{"number":"+41 79 999 88 77","type":"WORK"}]}' > /dev/null
wait_for "the change reached the legacy system" "Erika|Muster-Meier|erika.mm@example.com|+41 79 999 88 77"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$LEGACY/api/persons" -H 'Content-Type: application/json' -d '{"username":"'$NAME'-x","email":"x@example.com"}')
[ "$CODE" = 400 ] && echo "OK  the legacy application refuses personal data of its own (400)" || { echo "FAIL: expected 400, got $CODE"; exit 1; }

# --- 3. GraphQL and the Access Policy
DEMO=$(token demo-client); MCP=$(token mcp-server)
Q="{ employee(username: \"$NAME\") { username firstName lastName email department jobTitle phones { number type } addresses { street city } } }"
R=""
for i in $(seq 1 30); do
  R=$(gql "$DEMO" "" "$Q")
  echo "$R" | py "e=d['data']['employee']; sys.exit(0 if e and e['lastName']=='M***' else 1)" 2>/dev/null && break
  R=""; sleep 2
done
[ -n "$R" ] || { echo "FAIL: the employee never showed up in the GraphQL API"; exit 1; }
echo "$R" | py "e=d['data']['employee']
assert e['firstName']=='E***' and e['email']=='e***@example.com', e
assert e['department']=='Sales', e
assert e['phones']==[{'number':'[REDACTED]','type':'WORK'}], e"
echo "OK  demo-client sees the work data and the personal data masked"
gql "$MCP" "$NAME" "$Q" | py "e=d['data']['employee']; assert e['lastName']=='Muster-Meier' and e['email']=='erika.mm@example.com' and e['phones'][0]['number']=='+41 79 999 88 77', e"
echo "OK  a Subject sees their own personal data unmasked (mcp-server on behalf of $NAME)"
gql "$MCP" "frank" "{ employees(filter:{department:\"Sales\"}) { username lastName } }" | py "
by={e['username']:e['lastName'] for e in d['data']['employees']}
assert by.get('frank')=='Meier' and by.get('$NAME')=='M***', by"
echo "OK  and only their own: other employees stay masked for them"
gql "$DEMO" "frank" "$Q" | py "assert d['errors'][0]['extensions']['classification']=='FORBIDDEN', d"
echo "OK  a caller that may not act on behalf of a subject is refused (FORBIDDEN)"
CODE=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$GQL" -H 'Content-Type: application/json' -d '{"query":"{ employees { username } }"}')
[ "$CODE" = 401 ] && echo "OK  no token, no data (401)" || { echo "FAIL: expected 401, got $CODE"; exit 1; }
echo "All employee checks passed."
