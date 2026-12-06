#!/bin/bash
# One-time clean reset for the topic naming convention (ADR 0011): removes everything that belongs to the topics
# under their OLD names, so the stack starts again on the new ones. Nothing is migrated: the CDC topics and the
# state topic are rebuilt from the legacy database (Debezium takes a new snapshot), the conversation events
# older than the reset are dropped. Does nothing when the old topics are not there (fresh stack, or already done).
# Called by deploy.sh before the stack is (re)started. Needs DATAPLATFORM_HOME, CONNECT_URL and SR_URL.
set -uo pipefail
cd "$(dirname "$0")/.."

KAFKA="docker exec kafka-1 kafka-topics --bootstrap-server kafka-1:19092"
OLD_TOPICS="ticket-state conversation-event create-ticket-command create-ticket-rejected chatvoice.internal.bot.raw
ticketing.internal.legacy.tkt ticketing.internal.legacy.tkt_cmt ticketing.internal.legacy.tkt_req ticketing.internal.legacy.usr"
OLD_SUBJECTS="ticket-state-value create-ticket-command-value create-ticket-rejected-value conversation-event-value"
GROUPS_TO_RESET="ticketing-adapter ticketing-readmodel ticketing-command-handler chatvoice-adapter"

EXISTING=$($KAFKA --list 2>/dev/null) || exit 0          # Kafka not running: nothing to clean up
FOUND=""
for t in ${OLD_TOPICS}; do echo "${EXISTING}" | grep -qx "${t}" && FOUND="${FOUND} ${t}"; done
[ -n "${FOUND}" ] || exit 0

echo ">> Topic naming convention: removing the topics, subjects and offsets under the old names:${FOUND}"

# 1. everything that reads or writes the old topics stops
(cd "${DATAPLATFORM_HOME}" && docker compose stop mcp-server ticket-state-api ticketing-adapter command-handler \
  chatvoice-adapter redpanda-connect > /dev/null 2>&1)

# 2. Debezium: the connector, its stored offsets (else it would not snapshot again) and its replication slot
for CONNECTOR_JSON in $(find domains -path '*/input-ports/*/connector.json'); do
  NAME=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['name'])" "${CONNECTOR_JSON}")
  SLOT=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['config'].get('slot.name',''))" "${CONNECTOR_JSON}")
  curl -s -X PUT "${CONNECT_URL}/connectors/${NAME}/stop" > /dev/null
  sleep 2
  curl -s -X DELETE "${CONNECT_URL}/connectors/${NAME}/offsets" > /dev/null
  curl -s -X DELETE "${CONNECT_URL}/connectors/${NAME}" > /dev/null
  sleep 3
  [ -n "${SLOT}" ] && docker exec postgresql psql -U postgres -d ticketing -tA \
    -c "select pg_drop_replication_slot(slot_name) from pg_replication_slots where slot_name='${SLOT}'" > /dev/null 2>&1
done

# 3. the topics, the Kafka Streams topics of the adapter (their state belongs to the old topology input), the groups
for t in ${FOUND}; do $KAFKA --delete --topic "${t}" > /dev/null 2>&1; done
$KAFKA --delete --topic '^ticketing-adapter-.*' > /dev/null 2>&1
for g in ${GROUPS_TO_RESET}; do
  docker exec kafka-1 kafka-consumer-groups --bootstrap-server kafka-1:19092 --delete --group "${g}" > /dev/null 2>&1
done

# 4. the Schema Registry subjects of the old topic names (soft and permanent delete)
for s in ${OLD_SUBJECTS}; do
  curl -s -X DELETE "${SR_URL}/subjects/${s}" > /dev/null
  curl -s -X DELETE "${SR_URL}/subjects/${s}?permanent=true" > /dev/null
done
echo "   done"
