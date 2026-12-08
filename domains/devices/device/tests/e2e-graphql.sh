#!/bin/bash
# End-to-end test of the GraphQL port of the device product against the RUNNING stack (after ./deploy.sh):
#   legacy print management -> CDC -> Kafka -> read model writer -> GraphQL API
# 1. a paper jam and a failed job written to the legacy database show up as a device with its print jobs in ONE query,
# 2. demo-client (devices-read-jobs) sees the username masked, a caller without a token is refused,
# 3. mcp-server naming a Subject sees only that person's jobs, unmasked,
# 4. demo-client naming a Subject is refused, and so is filtering by a masked username.
set -euo pipefail
GQL=${GQL:-http://localhost:28804/graphql}
KC=${KC:-http://localhost:28204/realms/ticketing/protocol/openid-connect/token}
SIM="$(dirname "$0")/../../../../legacy-systems/printmgmt/simulator/simulate.py"
PRINTER=PRT-2F-01
USER_NAME="e2e$(date +%s)"
EXPECT="${USER_NAME:0:1}***${USER_NAME: -1}"   # how demo-client sees that username

token() { curl -fsS -X POST "$KC" -d grant_type=client_credentials -d client_id="$1" -d client_secret="$1-secret" \
  | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])'; }
gql() {  # token, subject ("" for none), query -> response body
  curl -sS -X POST "$GQL" -H "Authorization: Bearer $1" ${2:+-H "X-On-Behalf-Of: $2"} -H 'Content-Type: application/json' \
    -d "$(python3 -c 'import json,sys; print(json.dumps({"query": sys.argv[1]}))' "$3")"
}
py() { python3 -c "import sys,json; d=json.load(sys.stdin); $1"; }

DEMO=$(token demo-client); MCP=$(token mcp-server)
python3 "$SIM" reset >/dev/null
python3 "$SIM" jam --printer "$PRINTER" --user "$USER_NAME" >/dev/null
echo "a paper jam on $PRINTER and a failed job of $USER_NAME; waiting for the read model"

LOWER=$(echo "$PRINTER" | tr A-Z a-z)
Q="{ device(tag: \"$LOWER\") { tag status lastError printJobs(outcome: FAILED, limit: 5) { username error device { tag } } } }"
R=""
for i in $(seq 1 40); do
  R=$(gql "$DEMO" "" "$Q")
  echo "$R" | py "d=d['data']['device']; sys.exit(0 if d and d['status']=='ERROR' and any(j['error']=='PAPER_JAM' and j['username']=='$EXPECT' for j in d['printJobs']) else 1)" 2>/dev/null && break
  R=""; sleep 2
done
[ -n "$R" ] || { echo "FAIL: the device never showed the jam with its failed job"; exit 1; }
echo "OK  one query: $(echo "$R" | py "d=d['data']['device']; print(d['tag'], d['status'], d['lastError'], [j for j in d['printJobs'] if j['username']=='$EXPECT'][0])")"

# --- 2. masked for demo-client, no token refused
MASKED=$EXPECT   # the wait above only succeeds on a job whose username came back as exactly this
CODE=$(curl -sS -o /dev/null -w '%{http_code}' -X POST "$GQL" -H 'Content-Type: application/json' -d '{"query":"{ devices { tag } }"}')
[ "$CODE" = "401" ] || { echo "FAIL: no token answered $CODE"; exit 1; }
echo "OK  demo-client sees the username masked ($MASKED); a request without a token gets 401"

# --- 3. a Subject sees only their own jobs, unmasked
python3 "$SIM" jam --printer PRT-1F-01 --user someone-else >/dev/null
sleep 8
OWN=$(gql "$MCP" "$USER_NAME" "{ printJobs { username printer } }")
echo "$OWN" | py "j=d['data']['printJobs']; sys.exit(0 if j and all(x['username']=='$USER_NAME' for x in j) else 1)" \
  || { echo "FAIL: the Subject did not get exactly their own jobs: $OWN"; exit 1; }
echo "OK  mcp-server acting for $USER_NAME sees only that person's jobs, unmasked"

# --- 4. refusals
echo "$(gql "$DEMO" "$USER_NAME" "{ printJobs { jobId } }")" | grep -q FORBIDDEN || { echo "FAIL: demo-client naming a Subject was not refused"; exit 1; }
echo "$(gql "$DEMO" "" "{ printJobs(filter: {username: \"$USER_NAME\"}) { jobId } }")" | grep -q FORBIDDEN || { echo "FAIL: a filter by a masked username was not refused"; exit 1; }
echo "OK  naming a Subject without the role, and filtering by a masked username, are refused"

python3 "$SIM" reset >/dev/null
