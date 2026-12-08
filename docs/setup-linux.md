# Setting up the demo on a fresh Linux machine

This walks through a clean Ubuntu/Debian-style machine (commands for other distributions differ only in the package
manager) up to a running demo with all tests passing.

## 1. Size the machine

| Resource | Minimum | Comfortable |
|---|---|---|
| CPU | 4 cores | 8 cores |
| RAM | 12 GB | 16 GB (the containers use about 9 GB, Ollama and its model about 1.5 GB more) |
| Disk | 30 GB free | 50 GB (images, Kafka and Postgres volumes, Maven cache) |

The first `./deploy.sh` also downloads the container images and Maven dependencies, so allow 15 to 30 minutes
depending on the connection.

## 2. Install the prerequisites

```bash
sudo apt-get update
sudo apt-get install -y git curl rsync tar ca-certificates openjdk-17-jdk maven python3 python3-pip python3-yaml
```

Check `java -version` reports 17 and `python3 -c "import yaml"` runs without an error.

### Docker Engine with Compose v2

Install Docker from Docker's own repository (see https://docs.docker.com/engine/install/) or with the convenience
script, then let your user run it without `sudo`:

```bash
curl -fsSL https://get.docker.com | sudo sh
sudo usermod -aG docker "$USER"
newgrp docker            # or log out and in again
docker compose version   # must be v2.x
```

### Platys

[Platys](https://github.com/TrivadisPF/platys) generates the Docker Compose stack from `infra/platys/config.yml`.
Install the CLI as described in its README and check it with `platys --version`. `deploy.sh` runs `platys gen` by
itself the first time and whenever `config.yml` changed.

### Ollama (runs on the host, not in a container)

The knowledge domain creates embeddings with the model `bge-m3`, served by a natively installed
[Ollama](https://ollama.com):

```bash
curl -fsSL https://ollama.com/install.sh | sh
```

**Linux specific:** the containers reach Ollama through `host.docker.internal`, which Compose maps to the Docker host
gateway. Ollama listens only on `127.0.0.1` by default, and then the containers cannot connect. Make it listen on all
interfaces:

```bash
sudo systemctl edit ollama
#   [Service]
#   Environment="OLLAMA_HOST=0.0.0.0"
sudo systemctl restart ollama
curl http://localhost:11434/api/tags      # must answer
```

The port is then open on the machine's network interfaces; restrict it with a firewall if the machine is not private.
`deploy.sh` pulls `bge-m3` (about 1.2 GB) on the first run, or do it up front with `ollama pull bge-m3`.

## 3. Make the Keycloak host name resolvable

The access tokens are issued for the URL `http://keycloak.platysplatform.io:28204/realms/ticketing`. Inside the Docker
network this name is an alias of the Keycloak container. For the browser and for `curl` on the host, point it to the
machine itself:

```bash
echo "127.0.0.1 keycloak.platysplatform.io" | sudo tee -a /etc/hosts
```

If you work on the machine through SSH from a laptop, add the same line to the laptop's hosts file with the machine's
address instead of `127.0.0.1`, and replace `localhost` in the URLs below with that address.

## 4. Get the code and start the demo

```bash
git clone https://github.com/gschmutz/datamesh-ticketing-demo.git
cd datamesh-ticketing-demo
./deploy.sh
```

`deploy.sh` is safe to run again. It:

1. generates the Platys stack and downloads the Debezium Postgres connector plugin,
2. copies the project files (SQL, policies, Keycloak realm, Redpanda Connect streams, contracts) into the stack,
3. builds the Java applications with Maven and their container images,
4. checks Ollama and pulls `bge-m3` if needed,
5. starts the infrastructure, creates the databases `ticketing` and `devices`, topics, schemas and Debezium connectors,
6. starts all remaining containers and prints a banner with the URLs.

The Keycloak realm `ticketing` is only imported on the very first start of Keycloak. If you change
`deploy/keycloak/ticketing-realm.json` later, remove the Keycloak container (and its volume) and run `./deploy.sh`
again.

### Optional: register the contracts in the Data Contract Manager

Open http://localhost:28382, create an account, create an organization API key under Settings and save it:

```bash
echo "<the key>" > .dcm-api-key          # git-ignored
export DCM_GIT_TOKEN=<GitHub token>       # optional: links the contracts to their files in Git
./deploy.sh
```

Without the key `deploy.sh` skips the registration.

## 5. Check that it works

Wait until `docker ps` shows no container as `unhealthy` or restarting (a few minutes after `deploy.sh` finishes),
then:

```bash
curl -s http://localhost:28800/api/tickets | head      # legacy application
domains/ticketing/ticket-state/tests/e2e.sh            # ticket CDC -> adapter -> ticket-state product
domains/devices/device/tests/e2e.sh                    # device domain, Kafka output ports
domains/devices/device/tests/e2e-graphql.sh            # device GraphQL port with access policy
domains/employees/employee/tests/e2e.sh                # employee master -> Kafka -> legacy usr table, GraphQL port
```

The other scripts under `domains/*/**/tests/` cover the front doors, PII masking, the knowledge base, the MCP server
and the ticket advisor; the README lists them. The unit and integration tests (Testcontainers needs the Docker access
from step 2) run with `mvn verify`, the OPA policies with `opa test domains -v` if you have the `opa` binary.

## 6. Open the UIs

| What | URL |
|---|---|
| Legacy ticketing UI | http://localhost:28800 |
| ticket-state REST / GraphiQL | http://localhost:28802/api/tickets, http://localhost:28802/graphiql |
| Knowledge search | http://localhost:28803 |
| Device GraphQL | http://localhost:28804/graphql |
| Employee GraphQL / master REST | http://localhost:28805/graphql, http://localhost:28806 (web page and REST) |
| AKHQ (Kafka) | http://localhost:28107 (`admin` / `abc123!`) |
| Kafka Connect UI | http://localhost:28103 |
| Keycloak | http://keycloak.platysplatform.io:28204 (`admin` / `abc123!`) |
| Data Contract Manager | http://localhost:28382 |
| Schema Registry | http://localhost:8081 |

## 7. Troubleshooting

| Symptom | Cause and fix |
|---|---|
| `permission denied` on `/var/run/docker.sock` | The user is not in the `docker` group yet (step 2). |
| `deploy.sh` stops with "Ollama is not running" | Start it: `sudo systemctl start ollama`. |
| Knowledge service errors with connection refused to `host.docker.internal:11434` | Ollama listens only on loopback; set `OLLAMA_HOST=0.0.0.0` (step 2). |
| `401` from the APIs, token issuer mismatch | The host name `keycloak.platysplatform.io` is missing in `/etc/hosts` (step 3), or the token was fetched through `localhost`. |
| Containers are killed or restart in a loop | Out of memory; check `docker stats` and `dmesg | grep -i oom`, then give the machine more RAM. |
| Port already in use | Another service uses one of the demo ports (28xxx, 5432, 8081); stop it or change the port in `infra/platys/config.yml`. |
| Start over completely | `cd infra/platys && docker compose down -v`, then `./deploy.sh`. This deletes all data. |
