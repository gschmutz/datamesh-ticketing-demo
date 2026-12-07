#!/bin/bash
# End-to-end test against the RUNNING stack (after ./deploy.sh): a ticket created with a device tag must carry it
# on the Kafka topic, in the read model and in the product REST API.
set -euo pipefail
BASE=${BASE:-http://localhost:28800}
PRODUCT=${PRODUCT:-http://localhost:28802}
KC=${KC:-http://localhost:28204}
TAG=PRT-2F-01
TITLE="e2e-device-$(date +%s)"

ID=$(curl -fsS -X POST "$BASE/api/tickets" -H 'Content-Type: application/json' \
  -d "{\"title\":\"$TITLE\",\"priority\":\"LOW\",\"reporter\":\"frank\",\"deviceTag\":\"$TAG\"}" | python3 -c 'import sys,json; print(json.load(sys.stdin)["id"])')
echo "created ticket $ID with device tag $TAG"

echo -n "waiting for the ticket-state record "
for i in $(seq 1 40); do
  REC=$(docker exec schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka-1:19092 \
    --topic pub.ticketing.ticket.state.v1 --from-beginning --timeout-ms 4000 \
    --property schema.registry.url=http://schema-registry-1:8081 2>/dev/null | grep "\"title\":\"$TITLE\"" | tail -1 || true)
  [ -n "$REC" ] && break
  echo -n "."
done
echo
echo "$REC" | grep -q "\"deviceTag\":{\"string\":\"$TAG\"}" || { echo "FAIL: no deviceTag on the topic: $REC"; exit 1; }
echo "OK  kafka"

ROW=$(docker exec postgresql psql -U readmodel_reader -d ticketing -tA -c "select device_tag from readmodel.ticket where id=$ID")
[ "$ROW" = "$TAG" ] || { echo "FAIL: read model device_tag was '$ROW'"; exit 1; }
echo "OK  read model"

TOKEN=$(curl -fsS -X POST "$KC/realms/ticketing/protocol/openid-connect/token" -d grant_type=client_credentials \
  -d client_id=demo-client -d client_secret=demo-client-secret | python3 -c 'import sys,json; print(json.load(sys.stdin)["access_token"])')
GOT=$(curl -fsS -H "Authorization: Bearer $TOKEN" "$PRODUCT/api/tickets/$ID" | python3 -c 'import sys,json; print(json.load(sys.stdin)["deviceTag"])')
[ "$GOT" = "$TAG" ] || { echo "FAIL: REST deviceTag was '$GOT'"; exit 1; }
echo "OK  product REST API"
