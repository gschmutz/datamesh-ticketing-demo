-- Input port of ticket-state: the access the adapter needs to the legacy database (change data capture).
-- Copied into the Platys PostgreSQL init folder by deploy.sh; runs after the legacy schema (10_*).
\connect ticketing

-- ===================== Debezium (CDC) =====================
CREATE ROLE debezium WITH LOGIN REPLICATION PASSWORD 'debezium';
GRANT USAGE ON SCHEMA legacy TO debezium;
GRANT SELECT ON legacy.ticket, legacy.comment, legacy.idempotency_key TO debezium;
CREATE PUBLICATION ticketing_pub FOR TABLE legacy.ticket, legacy.comment, legacy.idempotency_key;
