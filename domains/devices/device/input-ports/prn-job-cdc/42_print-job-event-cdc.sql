-- Input port of print-job-event: the access the stream needs to the legacy print management system, the schema pm of the database devices (change data capture).
-- Copied into the Platys PostgreSQL init folder by deploy.sh; runs after the schema (40_*).
\connect devices

DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'debezium') THEN
    CREATE ROLE debezium WITH LOGIN REPLICATION PASSWORD 'debezium';
  END IF;
END $$;
GRANT CONNECT ON DATABASE devices TO debezium;
GRANT USAGE ON SCHEMA pm TO debezium;
GRANT SELECT ON pm.prn_job TO debezium;
CREATE PUBLICATION devices_prn_job_pub FOR TABLE pm.prn_job;
