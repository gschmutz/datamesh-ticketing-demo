-- The employee master: the application that owns the personal data of the people of the company, in the schema hr of the
-- database employees. The database (and its owner, the user employees) is created by Platys from POSTGRESQL_multiple_databases
-- in config.yml; this script runs after it, copied into the Platys PostgreSQL init folder by deploy.sh. An existing stack,
-- whose init scripts do not run again, gets the database and this script from deploy.sh.
\connect employees

CREATE SCHEMA IF NOT EXISTS hr AUTHORIZATION employees;

CREATE TABLE hr.employee (
    id         UUID         PRIMARY KEY,
    username   VARCHAR(50)  NOT NULL,
    first_name VARCHAR(100) NOT NULL,
    last_name  VARCHAR(100) NOT NULL,
    email      VARCHAR(200),
    department VARCHAR(80),
    job_title  VARCHAR(80),
    location   VARCHAR(80),
    active     BOOLEAN      NOT NULL DEFAULT TRUE,
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT now()
);
-- usernames are unique regardless of case; the application stores them in lower case
CREATE UNIQUE INDEX employee_username_idx ON hr.employee (lower(username));

CREATE TABLE hr.employee_phone (
    employee_id UUID         NOT NULL REFERENCES hr.employee(id) ON DELETE CASCADE,
    pos         SMALLINT     NOT NULL,
    number      VARCHAR(40)  NOT NULL,
    type        VARCHAR(10),
    PRIMARY KEY (employee_id, pos)
);

CREATE TABLE hr.employee_address (
    employee_id UUID         NOT NULL REFERENCES hr.employee(id) ON DELETE CASCADE,
    pos         SMALLINT     NOT NULL,
    street      VARCHAR(120),
    zip_code    VARCHAR(20),
    city        VARCHAR(80)  NOT NULL,
    country     VARCHAR(2),
    type        VARCHAR(10),
    PRIMARY KEY (employee_id, pos)
);

-- Transactional outbox: every change of an employee writes the new state here in the same transaction. The row is deleted
-- at once; the insert is read from the write-ahead log by Debezium (input-ports/outbox-cdc) and published to Kafka.
CREATE TABLE hr.outbox (
    id          UUID        PRIMARY KEY,
    event_type  VARCHAR(40) NOT NULL,
    event_key   VARCHAR(80) NOT NULL,
    payload     BYTEA       NOT NULL,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- the people of the demo: the ones the ticketing system and the simulators already know by username
INSERT INTO hr.employee(id, username, first_name, last_name, email, department, job_title, location) VALUES
    ('00000000-0000-4000-8000-000000000001', 'frank', 'Frank', 'Meier',   'frank.meier@example.com',   'Sales',       'Account Manager',     'Zurich HQ'),
    ('00000000-0000-4000-8000-000000000002', 'grace', 'Grace', 'Keller',  'grace.keller@example.com',  'Finance',     'Controller',          'Zurich HQ'),
    ('00000000-0000-4000-8000-000000000003', 'heidi', 'Heidi', 'Brunner', 'heidi.brunner@example.com', 'Marketing',   'Campaign Lead',       'Zurich HQ'),
    ('00000000-0000-4000-8000-000000000004', 'ivan',  'Ivan',  'Petrov',  'ivan.petrov@example.com',   'Engineering', 'Software Engineer',   'Zurich HQ'),
    ('00000000-0000-4000-8000-000000000005', 'judy',  'Judy',  'Steiner', 'judy.steiner@example.com',  'Legal',       'Counsel',             'Zurich HQ'),
    ('00000000-0000-4000-8000-000000000006', 'alice', 'Alice', 'Baumann', 'alice.baumann@example.com', 'IT Support',  'Support Engineer',    'Bern Office'),
    ('00000000-0000-4000-8000-000000000007', 'bob',   'Bob',   'Fischer', 'bob.fischer@example.com',   'IT Support',  'Support Engineer',    'Bern Office'),
    ('00000000-0000-4000-8000-000000000008', 'carol', 'Carol', 'Weber',   'carol.weber@example.com',   'Operations',  'Facility Manager',    'Bern Office'),
    ('00000000-0000-4000-8000-000000000009', 'dave',  'Dave',  'Huber',   'dave.huber@example.com',    'Operations',  'Logistics Planner',   'Bern Office'),
    ('00000000-0000-4000-8000-000000000010', 'erin',  'Erin',  'Gerber',  'erin.gerber@example.com',   'HR',          'People Partner',      'Bern Office');
INSERT INTO hr.employee_phone(employee_id, pos, number, type) VALUES
    ('00000000-0000-4000-8000-000000000001', 0, '+41 79 555 01 11', 'MOBILE'),
    ('00000000-0000-4000-8000-000000000002', 0, '+41 79 555 02 22', 'MOBILE'),
    ('00000000-0000-4000-8000-000000000003', 0, '+41 79 555 03 33', 'MOBILE'),
    ('00000000-0000-4000-8000-000000000004', 0, '+41 79 555 04 44', 'MOBILE'),
    ('00000000-0000-4000-8000-000000000005', 0, '+41 79 555 05 55', 'MOBILE'),
    ('00000000-0000-4000-8000-000000000006', 0, '+41 58 555 10 01', 'WORK'),
    ('00000000-0000-4000-8000-000000000007', 0, '+41 58 555 10 02', 'WORK'),
    ('00000000-0000-4000-8000-000000000008', 0, '+41 58 555 10 03', 'WORK'),
    ('00000000-0000-4000-8000-000000000009', 0, '+41 58 555 10 04', 'WORK'),
    ('00000000-0000-4000-8000-000000000010', 0, '+41 58 555 10 05', 'WORK');
INSERT INTO hr.employee_address(employee_id, pos, street, zip_code, city, country, type)
SELECT id, 0, CASE WHEN location = 'Zurich HQ' THEN 'Europaallee 1' ELSE 'Bundesplatz 2' END,
       CASE WHEN location = 'Zurich HQ' THEN '8004' ELSE '3011' END,
       CASE WHEN location = 'Zurich HQ' THEN 'Zurich' ELSE 'Bern' END, 'CH', 'WORK'
FROM hr.employee;
-- The seeded employees reach Kafka when deploy.sh asks the application to publish every employee
-- (POST /api/employees/republish), after the connector of the outbox is running.
