#!/bin/bash
# End-to-end test against the RUNNING stack (after ./deploy.sh):
# creates a ticket via the REST API and asserts that the expected ticket-state record shows up on the
# Kafka topic and in the PostgreSQL read model.
set -euo pipefail
BASE=${BASE:-http://localhost:28800}
TITLE="e2e-$(date +%s)"

ID=$(curl -fsS -X POST "$BASE/api/tickets" -H 'Content-Type: application/json' \
  -d "{\"title\":\"$TITLE\",\"priority\":\"HIGH\",\"reporter\":\"e2e\"}" | python3 -c 'import sys,json; print(json.load(sys.stdin)["id"])')
curl -fsS -X POST "$BASE/api/tickets/$ID/comments" -H 'Content-Type: application/json' \
  -d '{"author":"e2e-bot","text":"hello"}' > /dev/null
echo "created ticket $ID ($TITLE) with one comment"

echo -n "waiting for ticket-state record "
for i in $(seq 1 40); do
  REC=$(docker exec schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka-1:19092 \
    --topic pub.ticketing.ticket.state.v1 --from-beginning --timeout-ms 4000 \
    --property schema.registry.url=http://schema-registry-1:8081 2>/dev/null | grep "\"title\":\"$TITLE\"" | grep '"text":"hello"' | tail -1 || true)
  [ -n "$REC" ] && break
  echo -n "."
done
echo
[ -n "${REC:-}" ] || { echo "FAIL: no ticket-state record with the comment found"; exit 1; }
echo "OK  kafka:  $REC"

ROW=$(docker exec postgresql psql -U readmodel_reader -d ticketing -tA -c \
  "select t.id||'|'||t.status_code||'|'||p.username||'|'||(select count(*) from readmodel.comment c where c.ticket_id=t.id) \
   from readmodel.ticket t join readmodel.person_masked p on p.id=t.reporter_id where t.id=$ID")
[ "$ROW" = "$ID|OPEN|e2e|1" ] || { echo "FAIL: read model row was '$ROW'"; exit 1; }
echo "OK  read model: $ROW"
