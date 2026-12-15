#!/bin/bash
# Deploys the ticketing demo: (re)generates nothing, but copies all project files into the Platys stack,
# builds the application images and starts everything.
set -euo pipefail
cd "$(dirname "$0")"
ROOT=${PWD}

export DATAPLATFORM_HOME=${PWD}/infra/platys
DEBEZIUM_VERSION=3.7.1.Final
CONNECT_URL=http://localhost:8083
SR_URL=http://localhost:8081

# ---- 0. generate the Platys stack from config.yml if it does not exist yet (fresh clone) ----
if [ ! -f "${DATAPLATFORM_HOME}/docker-compose.yml" ] || [ "${DATAPLATFORM_HOME}/config.yml" -nt "${DATAPLATFORM_HOME}/docker-compose.yml" ]; then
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
# Everything a data product owns lives in its folder under domains/; the platform glue lives in deploy/.
# Product files are found by convention, so a new product needs no change here.
cp deploy/docker-compose.override.yml "${DATAPLATFORM_HOME}/"

# PostgreSQL init scripts run in file-name order (<nn>_*.sql): legacy schema 10, CDC access 20, read model 30
INIT="${DATAPLATFORM_HOME}/init/postgresql"
rm -f "${INIT}/10_ticketing.sql"   # single file used before the scripts moved into the products
rm -f "${INIT}/00_test-db.sql"   # a test helper of the employee product that an earlier version copied here by mistake: it makes the PostgreSQL init fail
find legacy-systems domains -name '*.sql' -not -path '*/src/test/*' -not -path '*/target/*' -exec cp {} "${INIT}/" \;

# Jikkou topic definitions (topics.yml of input ports, output ports and commands); Jikkou applies the folder recursively.
# The flat files of the old layout are removed, they would define the same topics twice.
JIKKOU="${DATAPLATFORM_HOME}/scripts/jikkou"
rm -f "${JIKKOU}"/*.yml
rm -rf "${JIKKOU}/domains"
rsync -am --include='*/' --include='topics.yml' --exclude='*' domains "${JIKKOU}/"

# Topic naming convention (ADR 0011): the name pattern is validated by Jikkou itself (nothing is applied), the rules
# about domain, visibility and compaction by a small script. Both fail the deploy before anything is started.
echo ">> Checking the topic naming convention"
python3 deploy/check-topics.py domains || exit 1
# the regex is defined once, in infra/platys/config.yml (JIKKOU_validation_default_topic_name_regex), and reaches the
# platform's Jikkou container through the generated docker-compose.yml: read it from there, so both validate the same
VALIDATION_DEFAULT_TOPIC_NAME_REGEX=$(python3 -c "import sys,yaml; print(yaml.safe_load(open(sys.argv[1]))['services']['jikkou']['environment']['VALIDATION_DEFAULT_TOPIC_NAME_REGEX'])" "${DATAPLATFORM_HOME}/docker-compose.yml")
export VALIDATION_DEFAULT_TOPIC_NAME_REGEX
docker run --rm -e JIKKOU_KAFKA_BROKERS_WAIT_FOR_ENABLED=false -e VALIDATION_DEFAULT_TOPIC_NAME_REGEX \
  -v "${JIKKOU}:/jikkou:ro" \
  -v "${DATAPLATFORM_HOME}/conf/jikkou/application.conf:/appuser/.jikkou/application.conf:ro" \
  -v "${DATAPLATFORM_HOME}/conf/jikkou/config:/etc/jikkou/config:ro" \
  docker.io/streamthoughts/jikkou:latest validate --files /jikkou/ --file-name '**/*.{yaml,yml}' > /dev/null \
  || { echo "FAIL: a topic name does not follow <pub|priv>.<domain>.<name>.<state|event|cdc|command>.v<n> (run: docker run ... jikkou validate for details)"; exit 1; }
echo "   Jikkou: all topic names valid"

# contracts and descriptors, for reference inside the stack: artefacts/<domain>/<product>/...
for d in domains/*/; do
  rsync -am --delete --exclude=target --exclude=processing --exclude=handler --exclude=tests \
    --exclude=__pycache__ "${d}" "${DATAPLATFORM_HOME}/artefacts/$(basename "${d}")/"
done

# Access Policy (Rego) of the output ports: tested first, then loaded by the platform's OPA (it watches the folder)
POLICY_SRC=$(find domains -path '*/output-ports/policy' -type d)
for d in ${POLICY_SRC}; do
  docker run --rm -v "${ROOT}/${d}:/policy:ro" openpolicyagent/opa:latest test /policy
done
mkdir -p "${DATAPLATFORM_HOME}/security/opa/policies"
find ${POLICY_SRC} -name '*.rego' ! -name '*_test.rego' -exec cp {} "${DATAPLATFORM_HOME}/security/opa/policies/" \;

# Keycloak: the realm of the ticketing domain (clients of the callers) is imported on first start
mkdir -p "${DATAPLATFORM_HOME}/security/keycloak/realm"
cp deploy/keycloak/*.json "${DATAPLATFORM_HOME}/security/keycloak/realm/"

# Redpanda Connect: shared config from deploy/, one stream per *.stream.yaml (input ports, front door)
RPC="${DATAPLATFORM_HOME}/custom-conf/redpanda-connect"
mkdir -p "${RPC}/streams"
rm -f "${RPC}/streams"/*.yaml
for f in $(find domains -name '*.stream.yaml'); do cp "$f" "${RPC}/streams/$(basename "$f" .stream.yaml).yaml"; done
cp deploy/redpanda-connect/connect.yaml deploy/redpanda-connect/resources.yaml "${RPC}/"

# ---- 3. build applications and images ----
echo ">> Building applications"
mvn -q -DskipTests package
for entry in legacy-systems/ticketing/app:legacy-app \
             domains/ticketing/mcp-server:mcp-server \
             domains/ticketing/ticket-state/processing/adapter:adapter \
             domains/ticketing/ticket-state/processing/api:ticket-state-api \
             domains/ticketing/commands/create-ticket/handler:command-handler \
             domains/ticketing/ticket-advisor:ticket-advisor \
             domains/devices/device/processing/api:device-api \
             domains/employees/employee/processing/master-app:employee-master \
             domains/employees/employee/processing/api:employee-api; do
  docker build -q -t "ticketing/${entry#*:}:latest" "${entry%%:*}" > /dev/null
done
# chatvoice adapter: build context is the product folder so the Avro schema of the output port is included
docker build -q -t ticketing/chatvoice-adapter:latest \
  -f domains/chatvoice/conversation-event/processing/adapter/Dockerfile domains/chatvoice/conversation-event > /dev/null
# knowledge: one image for the adapter and the search service; the build context is the domain folder
docker build -q -t ticketing/knowledge:latest -f domains/knowledge/processing/service/Dockerfile domains/knowledge > /dev/null

# knowledge embeddings come from a natively installed Ollama (ADR 0014); the model is pulled once
if ! curl -fsS -m 3 http://localhost:11434/api/tags > /dev/null 2>&1; then
  echo "FAIL: Ollama is not running on localhost:11434 (the knowledge base needs it; install it from https://ollama.com and start it)"; exit 1
fi
curl -fsS http://localhost:11434/api/tags | grep -q '"bge-m3' || { echo ">> Pulling the embedding model bge-m3 (about 1.2 GB, once)"; ollama pull bge-m3; }

# ---- 4. start infrastructure, then everything ----
# one-time clean reset when the topics still exist under their old names (ADR 0011)
CONNECT_URL=${CONNECT_URL} SR_URL=${SR_URL} deploy/migrate-topic-names.sh
cd "${DATAPLATFORM_HOME}"
echo ">> Starting the stack"
docker compose up -d

echo ">> Waiting for Kafka Connect and Schema Registry"
until curl -fsS "${CONNECT_URL}/connectors" > /dev/null 2>&1; do sleep 3; done
until curl -fsS "${SR_URL}/subjects" > /dev/null 2>&1; do sleep 3; done
cd "${ROOT}"

# The init scripts run only on a fresh PostgreSQL volume: an existing stack gets the database devices (read model of the device
# product, and the legacy print management system as its schema pm) applied here
until docker exec postgresql pg_isready -U postgres > /dev/null 2>&1; do sleep 2; done
PSQL="docker exec postgresql psql -U postgres -tA"
apply() { for F in "$@"; do docker exec -i postgresql psql -U postgres -v ON_ERROR_STOP=1 -q < "${F}" > /dev/null; done; }
# The ticketing database is created by the PostgreSQL init (legacy schema 10, CDC access 20, read model 30). If that init
# stopped half way on an earlier start, the database exists without its schemas: apply the three scripts here.
if [ -n "$(${PSQL} -c "select 1 from pg_database where datname='ticketing'")" ] \
   && [ -z "$(${PSQL} -d ticketing -c "select 1 from information_schema.schemata where schema_name='legacy'")" ]; then
  echo ">> Creating the legacy ticketing system and the read model of ticket-state (the PostgreSQL init did not complete)"
  apply $(find legacy-systems domains -name '[123][0-9]_*.sql' -not -path '*/target/*' -not -path '*/src/test/*' | awk -F/ '{print $NF"\t"$0}' | sort | cut -f2)
fi
if [ -z "$(${PSQL} -c "select 1 from pg_database where datname='devices'")" ]; then
  echo ">> Creating the database devices"
  ${PSQL} -v ON_ERROR_STOP=1 -q -c "CREATE DATABASE devices" > /dev/null
fi
# Platys creates the owner of the database, the user devices (config.yml: POSTGRESQL_multiple_users), on a fresh volume only
if [ -z "$(${PSQL} -c "select 1 from pg_roles where rolname='devices'")" ]; then
  ${PSQL} -v ON_ERROR_STOP=1 -q -c "CREATE USER devices WITH SUPERUSER PASSWORD 'devices'" > /dev/null
fi
${PSQL} -q -c "GRANT ALL PRIVILEGES ON DATABASE devices TO devices" > /dev/null
if [ -z "$(${PSQL} -d devices -c "select 1 from information_schema.schemata where schema_name='readmodel'")" ]; then
  echo ">> Creating the read model of the device product"
  apply domains/devices/device/output-ports/graphql/50_device-readmodel.sql
fi
if [ -z "$(${PSQL} -d devices -c "select 1 from information_schema.schemata where schema_name='pm'")" ]; then
  echo ">> Creating the legacy print management system and its CDC access"
  apply $(find legacy-systems domains -name '4[0-9]_*.sql' -not -path '*/target/*' | awk -F/ '{print $NF"\t"$0}' | sort | cut -f2)
fi
# The database employees (the employee master in the schema hr, the read model of the employee product): same procedure
if [ -z "$(${PSQL} -c "select 1 from pg_database where datname='employees'")" ]; then
  echo ">> Creating the database employees"
  ${PSQL} -v ON_ERROR_STOP=1 -q -c "CREATE DATABASE employees" > /dev/null
fi
if [ -z "$(${PSQL} -c "select 1 from pg_roles where rolname='employees'")" ]; then
  ${PSQL} -v ON_ERROR_STOP=1 -q -c "CREATE USER employees WITH SUPERUSER PASSWORD 'employees'" > /dev/null
fi
${PSQL} -q -c "GRANT ALL PRIVILEGES ON DATABASE employees TO employees" > /dev/null
if [ -z "$(${PSQL} -d employees -c "select 1 from information_schema.schemata where schema_name='hr'")" ]; then
  echo ">> Creating the employee master and the read model of the employee product"
  apply $(find domains -name '6[0-9]_*.sql' -not -path '*/target/*' | awk -F/ '{print $NF"\t"$0}' | sort | cut -f2)
fi
# one-time: the print management system used to live in its own database printmgmt
CONNECT_URL=${CONNECT_URL} deploy/migrate-printmgmt-into-devices.sh

# The device tag of a ticket was added later: an existing database gets the columns here (the init scripts have them for a fresh one)
docker exec postgresql psql -U postgres -d ticketing -q -c "ALTER TABLE legacy.tkt ADD COLUMN IF NOT EXISTS dvc_tg VARCHAR(40)" \
  -c "ALTER TABLE readmodel.ticket ADD COLUMN IF NOT EXISTS device_tag VARCHAR(40)" \
  -c "CREATE UNIQUE INDEX IF NOT EXISTS usr_nm_lower_idx ON legacy.usr (lower(usr_nm))" > /dev/null   # the employee feed upserts by it (ADR 0016)

# ---- 5. Schema Registry settings declared by the products, and the Debezium connectors of the input ports ----
echo ">> Applying Schema Registry settings"
python3 deploy/register-schemas.py "${SR_URL}" domains

for CONNECTOR_JSON in $(find domains -path '*/input-ports/*/connector.json'); do
  NAME=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['name'])" "${CONNECTOR_JSON}")
  echo ">> Registering the Debezium connector ${NAME}"
  CONFIG=$(python3 -c "import json,sys; print(json.dumps(json.load(open(sys.argv[1]))['config']))" "${CONNECTOR_JSON}")
  curl -fsS -X PUT -H 'Content-Type: application/json' --data "${CONFIG}" "${CONNECT_URL}/connectors/${NAME}/config" > /dev/null
done

# ---- 5b. the employee master publishes its employees; they feed the table usr of the legacy ticketing system ----
# Debezium reads the outbox from a replication slot that exists once the connector runs: ask the master to publish every
# employee only then (idempotent: the topic is compacted, the sync upserts by username).
echo ">> Waiting for the employee outbox connector"
for i in $(seq 1 60); do
  [ "$(curl -fsS "${CONNECT_URL}/connectors/employees-outbox-cdc/status" 2>/dev/null | python3 -c 'import sys,json; print(json.load(sys.stdin)["tasks"][0]["state"])' 2>/dev/null)" = "RUNNING" ] && break
  sleep 2
done
echo ">> Publishing the employees"
for i in $(seq 1 60); do
  curl -fsS -X POST http://localhost:28806/api/employees/republish > /dev/null 2>&1 && break
  sleep 2
done
echo ">> Waiting until the employees have reached the legacy system (table usr)"
SYNCED=""
for i in $(seq 1 60); do
  [ "$(docker exec postgresql psql -U postgres -d ticketing -tA -c "select count(*) from legacy.usr where usr_eml is not null")" -ge 10 ] 2>/dev/null && { SYNCED=yes; break; }
  sleep 2
done
[ -n "${SYNCED}" ] || echo "   the employees have not reached the legacy system yet (check the stream employee-to-legacy-usr in Redpanda Connect)"

# ---- 6. register teams, contracts and products in the Data Contract Manager (optional) ----
# Needs an organization API key (create it in the manager under Settings): export DCM_API_KEY or put it
# into the git-ignored file .dcm-api-key. With DCM_GIT_TOKEN set as well (a GitHub token that can read the
# repository), the entries are also linked to their files in Git. Without a key this step is skipped.
if [ -n "${DCM_API_KEY:-}" ] || [ -s .dcm-api-key ]; then
  echo ">> Registering contracts and products in the Data Contract Manager"
  ARGS=()
  [ -n "${DCM_GIT_TOKEN:-}" ] && ARGS+=(--link-git)
  python3 deploy/register-contracts.py ${ARGS[@]+"${ARGS[@]}"} || echo "   registration failed, the demo itself is up (re-run deploy/register-contracts.py)"
else
  echo ">> Skipping Data Contract Manager registration (no DCM_API_KEY or .dcm-api-key)"
fi

cat <<MSG

Ticketing demo is up:
  Keycloak         http://localhost:28204      (admin / abc123!, realm "ticketing")
  Token for callers  curl -s -X POST localhost:28204/realms/ticketing/protocol/openid-connect/token \\
                       -d grant_type=client_credentials -d client_id=demo-client -d client_secret=demo-client-secret
  (the front door, the product APIs and the MCP server need "Authorization: Bearer <access_token>")
  Legacy UI        http://localhost:28800
  Legacy REST API  http://localhost:28800/api/tickets
  MCP server       http://localhost:28801/mcp   (Streamable HTTP, bearer token required)
  Product REST API http://localhost:28802/api/tickets   (ticket-state, read-only)
  Product GraphQL  http://localhost:28802/graphql       (GraphiQL UI: http://localhost:28802/graphiql)
  Print mgmt (legacy)  psql -h localhost -U printmgmt -d devices  (password: printmgmt, schema pm); traffic: legacy-systems/printmgmt/simulator/simulate.py
  Device GraphQL   http://localhost:28804/graphql        (GraphiQL UI: http://localhost:28804/graphiql, bearer token required)
  Employee GraphQL http://localhost:28805/graphql        (GraphiQL UI: http://localhost:28805/graphiql, bearer token required)
  Employee master  http://localhost:28806/api/employees  (REST, no authentication; PUT /api/employees/<username>)
  Bot webhook      POST http://localhost:28741/aristech   (Redpanda Connect, no authentication)
  Create-ticket front door  POST http://localhost:28740/create-ticket   (-> priv.ticketing.create-ticket.command.v1, bearer token required)
  Add-comment front door    POST http://localhost:28742/add-comment     (-> priv.ticketing.add-comment.command.v1, bearer token required)
  AKHQ             http://localhost:28107      (user: admin / password: abc123!)
  Data Contract Mgr http://localhost:28382     (sign up on first visit)
  Kafka Connect UI http://localhost:28103
  Schema Registry  http://localhost:8081
  Read model       psql -h localhost -U readmodel_reader -d ticketing   (password: readmodel_reader)
MSG
