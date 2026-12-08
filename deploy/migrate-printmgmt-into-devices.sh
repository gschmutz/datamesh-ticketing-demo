#!/bin/bash
# One-time move of the legacy print management system from its own database printmgmt into the schema pm of the
# database devices (ADR 0015). Does nothing when the database printmgmt is not there (fresh stack, or already done).
# The rows are copied, sequences included: job ids that restarted at 1 would collide with the jobs already in the read
# model, which stores each job once. Debezium then takes a new snapshot from the new place (the two connectors, their
# offsets and their replication slots are removed first); the device and print job events are published once more, which
# the idempotent read model writer and the de-duplicating advisor absorb.
# Called by deploy.sh after the schema pm exists in devices. Needs CONNECT_URL.
set -uo pipefail
cd "$(dirname "$0")/.."
PSQL="docker exec postgresql psql -U postgres -tA"
[ -n "$($PSQL -c "select 1 from pg_database where datname='printmgmt'")" ] || exit 0

echo ">> Moving the print management system from the database printmgmt into the schema pm of devices"

# 1. the connectors that read the old database: stopped, offsets and connectors deleted
for CONNECTOR_JSON in $(find domains/devices -path '*/input-ports/*/connector.json'); do
  NAME=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['name'])" "${CONNECTOR_JSON}")
  curl -s -X PUT "${CONNECT_URL}/connectors/${NAME}/stop" > /dev/null
  sleep 2
  curl -s -X DELETE "${CONNECT_URL}/connectors/${NAME}/offsets" > /dev/null
  curl -s -X DELETE "${CONNECT_URL}/connectors/${NAME}" > /dev/null
done

# 2. copy the rows and the sequence positions
$PSQL -d devices -v ON_ERROR_STOP=1 -q -c "TRUNCATE pm.dvc, pm.prn_job RESTART IDENTITY" > /dev/null || exit 1
docker exec postgresql pg_dump -U postgres -d printmgmt --data-only -t pm.dvc -t pm.prn_job -t pm.dvc_dvc_id_seq -t pm.prn_job_jb_id_seq \
  | docker exec -i postgresql psql -U postgres -d devices -v ON_ERROR_STOP=1 -q > /dev/null || { echo "   copying the rows failed, printmgmt is left as it is"; exit 1; }

# 3. the replication slots of the old database (they must be inactive, the connectors have just stopped), then the database
for i in 1 2 3 4 5 6 7 8 9 10; do
  LEFT=$($PSQL -c "select count(*) from pg_replication_slots where database='printmgmt'")
  [ "${LEFT}" = "0" ] && break
  $PSQL -c "select pg_drop_replication_slot(slot_name) from pg_replication_slots where database='printmgmt' and not active" > /dev/null 2>&1
  sleep 3
done
$PSQL -c "DROP DATABASE printmgmt WITH (FORCE)" > /dev/null || { echo "   could not drop printmgmt"; exit 1; }
echo "   done: $($PSQL -d devices -c "select (select count(*) from pm.dvc)||' devices, '||(select count(*) from pm.prn_job)||' print jobs copied'")"
