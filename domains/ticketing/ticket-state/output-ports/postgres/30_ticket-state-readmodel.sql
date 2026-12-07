-- Output port ticket-state-postgres: read model in third normal form, plus its roles.
-- Copied into the Platys PostgreSQL init folder by deploy.sh.
\connect ticketing

-- ===================== Read model (Output Port of ticket-state) =====================
CREATE SCHEMA IF NOT EXISTS readmodel;

CREATE TABLE readmodel.status (
    code       VARCHAR(12) PRIMARY KEY,
    sort_order SMALLINT    NOT NULL UNIQUE
);
INSERT INTO readmodel.status VALUES ('OPEN',1),('IN_PROGRESS',2),('RESOLVED',3),('CLOSED',4);

CREATE TABLE readmodel.priority (
    code       VARCHAR(10) PRIMARY KEY,
    sort_order SMALLINT    NOT NULL UNIQUE
);
INSERT INTO readmodel.priority VALUES ('LOW',1),('MEDIUM',2),('HIGH',3),('CRITICAL',4);

-- personal data (PII): first_name, last_name, email, phone. Consumers with the plain reader role see them
-- only masked, through readmodel.person_masked.
CREATE TABLE readmodel.person (
    id         BIGSERIAL PRIMARY KEY,
    username   VARCHAR(100) NOT NULL UNIQUE,
    first_name VARCHAR(100),
    last_name  VARCHAR(100),
    email      VARCHAR(200),
    phone      VARCHAR(40)
);

CREATE TABLE readmodel.ticket (
    id            BIGINT PRIMARY KEY,
    title         VARCHAR(200) NOT NULL,
    description   TEXT,
    priority_code VARCHAR(10)  NOT NULL REFERENCES readmodel.priority(code),
    status_code   VARCHAR(12)  NOT NULL REFERENCES readmodel.status(code),
    reporter_id   BIGINT       NOT NULL REFERENCES readmodel.person(id),
    assignee_id   BIGINT       REFERENCES readmodel.person(id),
    device_tag    VARCHAR(40),
    request_id    VARCHAR(200) UNIQUE,
    created_at    TIMESTAMPTZ  NOT NULL,
    updated_at    TIMESTAMPTZ  NOT NULL
);

CREATE TABLE readmodel.comment (
    id         BIGINT PRIMARY KEY,
    ticket_id  BIGINT       NOT NULL REFERENCES readmodel.ticket(id) ON DELETE CASCADE,
    author_id  BIGINT       NOT NULL REFERENCES readmodel.person(id),
    text       TEXT         NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL
);
CREATE INDEX rm_comment_ticket_idx ON readmodel.comment(ticket_id);

-- writer: used by the adapter only; reader: for consumers (read-only)
CREATE ROLE readmodel_writer WITH LOGIN PASSWORD 'readmodel_writer';
GRANT USAGE ON SCHEMA readmodel TO readmodel_writer;
GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA readmodel TO readmodel_writer;
GRANT USAGE ON ALL SEQUENCES IN SCHEMA readmodel TO readmodel_writer;

-- the same person with its PII masked; the masking shapes match the product API (partial: initial or last digits kept)
CREATE VIEW readmodel.person_masked AS
SELECT id, username,
       left(first_name, 1) || '***'                                AS first_name,
       left(last_name, 1) || '***'                                 AS last_name,
       left(email, 1) || '***@' || split_part(email, '@', 2)       AS email,
       '[REDACTED]'                                                AS phone
FROM readmodel.person;

-- readmodel_api: used by the product's own REST and GraphQL API, which masks according to the Access Policy;
-- readmodel_reader: for other consumers (read-only), without access to the PII in readmodel.person
CREATE ROLE readmodel_api WITH LOGIN PASSWORD 'readmodel_api';
GRANT USAGE ON SCHEMA readmodel TO readmodel_api;
GRANT SELECT ON readmodel.status, readmodel.priority, readmodel.person, readmodel.ticket, readmodel.comment TO readmodel_api;

CREATE ROLE readmodel_reader WITH LOGIN PASSWORD 'readmodel_reader';
GRANT USAGE ON SCHEMA readmodel TO readmodel_reader;
GRANT SELECT ON readmodel.status, readmodel.priority, readmodel.ticket, readmodel.comment, readmodel.person_masked TO readmodel_reader;
