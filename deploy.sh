#!/bin/bash
# Deploys the ticketing demo: (re)generates nothing, but copies all project files into the Platys stack,
# builds the application images and starts everything.
set -euo pipefail
cd "$(dirname "$0")"

export DATAPLATFORM_HOME=${PWD}/infra/platys
DEBEZIUM_VERSION=3.7.1.Final
CONNECT_URL=http://localhost:8083
SR_URL=http://localhost:8081

# ---- 0. generate the Platys stack from config.yml if it does not exist yet (fresh clone) ----
if [ ! -f "${DATAPLATFORM_HOME}/docker-compose.yml" ]; then
  echo ">> Generating the Platys stack (platys gen)"
  (cd "${DATAPLATFORM_HOME}" && platys gen)
fi

# ---- 1. Debezium connector plugin (downloaded once) ----
PLUGIN_DIR=${DATAPLATFORM_HOME}/plugins/kafka-connect/connectors
mkdir -p "${PLUGIN_DIR}"
if [ ! -d "${PLUGIN_DIR}/debezium-connector-postgres" ]; then
  echo ">> Downloading Debezium PostgreSQL connector ${DEBEZIUM_VERSION}"
  curl -fsSL "https://repo1.maven.org/maven2/io/debezium/debezium-connector-postgres/${DEBEZIUM_VERSION}/debezium-connector-postgres-${DEBEZIUM_VERSION}-plugin.tar.gz" \
    | tar -xz -C "${PLUGIN_DIR}"
fi

# ---- 2. copy project files into the generated Platys structure ----
echo ">> Copying project files into ${DATAPLATFORM_HOME}"
cp scripts/docker/docker-compose.override.yml "${DATAPLATFORM_HOME}/"
cp scripts/sql/*.sql "${DATAPLATFORM_HOME}/init/postgresql/"
mkdir -p "${DATAPLATFORM_HOME}/scripts/jikkou" "${DATAPLATFORM_HOME}/artefacts/ticketing" "${DATAPLATFORM_HOME}/artefacts/chatvoice"
mkdir -p "${DATAPLATFORM_HOME}/artefacts/ticketing/commands"
cp scripts/jikkou/*.yml "${DATAPLATFORM_HOME}/scripts/jikkou/"
cp scripts/connect/*.json domains/ticketing/contracts/* "${DATAPLATFORM_HOME}/artefacts/ticketing/"
cp domains/ticketing/commands/* "${DATAPLATFORM_HOME}/artefacts/ticketing/commands/"
cp domains/chatvoice/contracts/* "${DATAPLATFORM_HOME}/artefacts/chatvoice/"
RPC="${DATAPLATFORM_HOME}/custom-conf/redpanda-connect"
mkdir -p "${RPC}/streams"
cp domains/chatvoice/adapter/redpanda-connect/streams/*.yaml domains/ticketing/front-door/streams/*.yaml "${RPC}/streams/"
cp domains/chatvoice/adapter/redpanda-connect/connect.yaml domains/chatvoice/adapter/redpanda-connect/resources.yaml "${RPC}/"

# ---- 3. build applications and images ----
echo ">> Building applications"
mvn -q -DskipTests package
for m in legacy-app adapter command-handler mcp-server; do
  docker build -q -t "ticketing/${m}:latest" "domains/ticketing/${m}" > /dev/null
done
# chatvoice adapter: build context is the domain folder so the Avro schema from contracts/ is included
docker build -q -t ticketing/chatvoice-adapter:latest -f domains/chatvoice/adapter/Dockerfile domains/chatvoice > /dev/null

# ---- 4. start infrastructure, then everything ----
cd "${DATAPLATFORM_HOME}"
echo ">> Starting the stack"
docker compose up -d

echo ">> Waiting for Kafka Connect and Schema Registry"
until curl -fsS "${CONNECT_URL}/connectors" > /dev/null 2>&1; do sleep 3; done
until curl -fsS "${SR_URL}/subjects" > /dev/null 2>&1; do sleep 3; done

# ---- 5. Schema Registry compatibility and Debezium connector ----
curl -fsS -X PUT -H 'Content-Type: application/vnd.schemaregistry.v1+json' \
  --data '{"compatibility":"BACKWARD"}' "${SR_URL}/config/ticket-state-value" > /dev/null

# the front door Avro-encodes commands against this subject, so it must exist before the first request
echo ">> Registering the command schema"
python3 - "${SR_URL}" "${DATAPLATFORM_HOME}/artefacts/ticketing/commands/create-ticket-command.avsc" <<'PY'
import json, sys, urllib.request
sr, path = sys.argv[1], sys.argv[2]
req = urllib.request.Request(f"{sr}/subjects/create-ticket-command-value/versions", method="POST",
    data=json.dumps({"schema": json.dumps(json.load(open(path)))}).encode(),
    headers={"Content-Type": "application/vnd.schemaregistry.v1+json"})
urllib.request.urlopen(req).read()
PY
curl -fsS -X PUT -H 'Content-Type: application/vnd.schemaregistry.v1+json' \
  --data '{"compatibility":"BACKWARD"}' "${SR_URL}/config/create-ticket-command-value" > /dev/null

echo ">> Registering the Debezium connector"
CONNECTOR_JSON="${DATAPLATFORM_HOME}/artefacts/ticketing/ticketing-debezium.json"
NAME=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['name'])" "${CONNECTOR_JSON}")
CONFIG=$(python3 -c "import json,sys; print(json.dumps(json.load(open(sys.argv[1]))['config']))" "${CONNECTOR_JSON}")
curl -fsS -X PUT -H 'Content-Type: application/json' --data "${CONFIG}" "${CONNECT_URL}/connectors/${NAME}/config" > /dev/null

cat <<MSG

Ticketing demo is up:
  Legacy UI        http://localhost:8085
  Legacy REST API  http://localhost:8085/api/tickets
  MCP server       http://localhost:8086/mcp   (Streamable HTTP, no authentication)
  Bot webhook      POST http://localhost:28741/aristech   (Redpanda Connect, no authentication)
  Create-ticket front door  POST http://localhost:28740/create-ticket   (-> create-ticket-command, no authentication)
  AKHQ             http://localhost:28107      (user: admin / password: abc123!)
  Data Contract Mgr http://localhost:28382     (sign up on first visit)
  Kafka Connect UI http://localhost:28103
  Schema Registry  http://localhost:8081
  Read model       psql -h localhost -U readmodel_reader -d ticketing   (password: readmodel_reader)
MSG
