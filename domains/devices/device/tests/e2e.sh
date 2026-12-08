#!/bin/bash
# End-to-end test of both devices data products against the RUNNING stack (after ./deploy.sh):
# a paper jam and a failed print job are written to the legacy print management database and must come out
# on pub.devices.device.state.v1 and pub.devices.print-job.event.v1 with decoded values.
set -euo pipefail
PRINTER=${PRINTER:-PRT-2F-01}
USER_NAME="e2e-$(date +%s)"
SIM="$(dirname "$0")/../../../../legacy-systems/printmgmt/simulator/simulate.py"

consume() {  # topic, grep pattern
  docker exec schema-registry-1 kafka-avro-console-consumer --bootstrap-server kafka-1:19092 \
    --topic "$1" --from-beginning --timeout-ms 4000 --property schema.registry.url=http://schema-registry-1:8081 2>/dev/null \
    | grep "$2" | tail -1 || true
}
wait_for() {  # topic, pattern
  local rec=""
  for i in $(seq 1 30); do rec=$(consume "$1" "$2"); [ -n "$rec" ] && break; echo -n "." >&2; done
  echo "$rec"
}

python3 "$SIM" reset > /dev/null
python3 "$SIM" jam --printer "$PRINTER" --user "$USER_NAME"

echo -n "waiting for the device state "
REC=$(wait_for pub.devices.device.state.v1 "\"tag\":\"$PRINTER\".*PAPER_JAM"); echo
[ -n "$REC" ] || { echo "FAIL: no ERROR/PAPER_JAM state for $PRINTER"; exit 1; }
echo "$REC" | grep -q '"status":"ERROR"' || { echo "FAIL: status is not ERROR: $REC"; exit 1; }
echo "OK  device-state: $REC"

echo -n "waiting for the print job event "
REC=$(wait_for pub.devices.print-job.event.v1 "\"username\":\"$USER_NAME\""); echo
[ -n "$REC" ] || { echo "FAIL: no print job event for $USER_NAME"; exit 1; }
echo "$REC" | grep -q "\"printer\":\"$PRINTER\"" && echo "$REC" | grep -q '"outcome":"FAILED"' && echo "$REC" | grep -q PAPER_JAM \
  || { echo "FAIL: unexpected record: $REC"; exit 1; }
echo "OK  print-job-event: $REC"

python3 "$SIM" reset > /dev/null
