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

CREATE TABLE readmodel.person (
    id   BIGSERIAL PRIMARY KEY,
    name VARCHAR(100) NOT NULL UNIQUE
);

CREATE TABLE readmodel.ticket (
    id            BIGINT PRIMARY KEY,
    title         VARCHAR(200) NOT NULL,
    description   TEXT,
    priority_code VARCHAR(10)  NOT NULL REFERENCES readmodel.priority(code),
    status_code   VARCHAR(12)  NOT NULL REFERENCES readmodel.status(code),
    reporter_id   BIGINT       NOT NULL REFERENCES readmodel.person(id),
    assignee_id   BIGINT       REFERENCES readmodel.person(id),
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

CREATE ROLE readmodel_reader WITH LOGIN PASSWORD 'readmodel_reader';
GRANT USAGE ON SCHEMA readmodel TO readmodel_reader;
GRANT SELECT ON ALL TABLES IN SCHEMA readmodel TO readmodel_reader;
