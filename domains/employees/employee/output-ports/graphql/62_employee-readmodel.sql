-- Read model behind the GraphQL output port of the employee product, in the database employees next to the master's schema hr:
-- filled from the Kafka output port pub.employees.employee.state.v1, never from the master's tables.
-- Personal data: first_name, last_name, email, phones, addresses. The API masks it according to the Access Policy
-- (policy/employee-access.rego).
DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'employees_app') THEN
    CREATE ROLE employees_app WITH LOGIN PASSWORD 'employees_app';
  END IF;
END $$;
\connect employees

CREATE SCHEMA readmodel;

-- one row per employee: the latest record of the topic (phones and addresses as JSON arrays)
CREATE TABLE readmodel.employee (
    id         UUID         PRIMARY KEY,
    username   VARCHAR(50)  NOT NULL,
    first_name VARCHAR(100),
    last_name  VARCHAR(100),
    email      VARCHAR(200),
    department VARCHAR(80),
    job_title  VARCHAR(80),
    location   VARCHAR(80),
    active     BOOLEAN      NOT NULL,
    phones     JSONB        NOT NULL DEFAULT '[]',
    addresses  JSONB        NOT NULL DEFAULT '[]',
    updated_at TIMESTAMPTZ  NOT NULL
);
CREATE UNIQUE INDEX employee_username_lower_idx ON readmodel.employee (lower(username));

-- the application both fills the read model (writer) and reads it (API)
GRANT CONNECT ON DATABASE employees TO employees_app;
GRANT USAGE ON SCHEMA readmodel TO employees_app;
GRANT SELECT, INSERT, UPDATE ON readmodel.employee TO employees_app;
