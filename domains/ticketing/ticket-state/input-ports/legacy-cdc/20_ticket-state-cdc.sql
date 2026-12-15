-- Input port of ticket-state: the access the adapter needs to the legacy database (change data capture).
-- Copied into the Platys PostgreSQL init folder by deploy.sh; runs after the legacy schema (10_*).
\connect ticketing

-- ===================== Debezium (CDC) =====================
DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'debezium') THEN
    CREATE ROLE debezium WITH LOGIN REPLICATION PASSWORD 'debezium';
  END IF;
END $$;
GRANT CONNECT ON DATABASE ticketing TO debezium;
GRANT USAGE ON SCHEMA legacy TO debezium;
-- the tables the adapter needs: tickets, comments, the people they refer to, and the request keys.
-- The code tables (tkt_stat, tkt_prio) are not captured: their codes are fixed and decoded by the adapter.
GRANT SELECT ON legacy.tkt, legacy.tkt_cmt, legacy.tkt_req, legacy.usr TO debezium;
CREATE PUBLICATION ticketing_pub FOR TABLE legacy.tkt, legacy.tkt_cmt, legacy.tkt_req, legacy.usr;
