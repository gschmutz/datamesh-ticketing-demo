-- Input port of the employee product: the access Debezium needs to the outbox of the employee master (change data capture).
-- Copied into the Platys PostgreSQL init folder by deploy.sh; runs after the schema (60_*).
\connect employees

DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'debezium') THEN
    CREATE ROLE debezium WITH LOGIN REPLICATION PASSWORD 'debezium';
  END IF;
END $$;
GRANT CONNECT ON DATABASE employees TO debezium;
GRANT USAGE ON SCHEMA hr TO debezium;
GRANT SELECT ON hr.outbox TO debezium;
CREATE PUBLICATION employees_outbox_pub FOR TABLE hr.outbox;
