-- Read model behind the GraphQL output port of the device product: its own database, filled from the two Kafka output ports.
-- The database devices (and its owner, the user devices) is created by Platys from POSTGRESQL_multiple_databases in config.yml;
-- this script runs after it, copied into the Platys PostgreSQL init folder by deploy.sh. An existing stack, whose init scripts
-- do not run again, gets the database and this script from deploy.sh.
-- Personal data: print_job.username. The API masks it according to the Access Policy (policy/device-access.rego).
DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'devices_app') THEN
    CREATE ROLE devices_app WITH LOGIN PASSWORD 'devices_app';
  END IF;
END $$;
\connect devices

CREATE SCHEMA readmodel;

-- one row per device: the latest record of pub.devices.device.state.v1
CREATE TABLE readmodel.device (
    tag              VARCHAR(40)  PRIMARY KEY,
    type             VARCHAR(10)  NOT NULL,
    model            VARCHAR(80),
    building         VARCHAR(20),
    floor            SMALLINT,
    room             VARCHAR(20),
    firmware_version VARCHAR(20),
    status           VARCHAR(12)  NOT NULL,
    last_error       VARCHAR(40),
    toner_percent    SMALLINT,
    last_seen_at     TIMESTAMPTZ,
    updated_at       TIMESTAMPTZ  NOT NULL
);
CREATE UNIQUE INDEX device_tag_upper_idx ON readmodel.device (upper(tag));

-- one row per print job: pub.devices.print-job.event.v1. printer is not a foreign key: a job may name a printer
-- that is not (yet) in the inventory.
CREATE TABLE readmodel.print_job (
    job_id     BIGINT       PRIMARY KEY,
    printer    VARCHAR(40)  NOT NULL,
    username   VARCHAR(100) NOT NULL,
    pages      INTEGER      NOT NULL,
    outcome    VARCHAR(10)  NOT NULL,
    error      VARCHAR(40),
    printed_at TIMESTAMPTZ  NOT NULL
);
CREATE INDEX print_job_printer_idx ON readmodel.print_job (upper(printer), printed_at DESC);
CREATE INDEX print_job_user_idx    ON readmodel.print_job (lower(username), printed_at DESC);

-- the application both fills the read model (writer) and reads it (API)
GRANT CONNECT ON DATABASE devices TO devices_app;
GRANT USAGE ON SCHEMA readmodel TO devices_app;
GRANT SELECT, INSERT, UPDATE ON readmodel.device, readmodel.print_job TO devices_app;
