-- Legacy ticketing system: its own schema. Not part of any data product.
-- Copied into the Platys PostgreSQL init folder by deploy.sh.
-- Runs after the Platys script that creates database "ticketing" and user "ticketing".
\connect ticketing

-- ===================== Legacy system schema =====================
CREATE SCHEMA IF NOT EXISTS legacy AUTHORIZATION ticketing;

CREATE TABLE legacy.ticket (
    id          BIGSERIAL PRIMARY KEY,
    title       VARCHAR(200) NOT NULL,
    description TEXT,
    priority    VARCHAR(10)  NOT NULL CHECK (priority IN ('LOW','MEDIUM','HIGH','CRITICAL')),
    status      VARCHAR(12)  NOT NULL CHECK (status IN ('OPEN','IN_PROGRESS','RESOLVED','CLOSED')),
    reporter    VARCHAR(100) NOT NULL,
    assignee    VARCHAR(100),
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL
);

CREATE TABLE legacy.comment (
    id         BIGSERIAL PRIMARY KEY,
    ticket_id  BIGINT       NOT NULL REFERENCES legacy.ticket(id),
    author     VARCHAR(100) NOT NULL,
    text       TEXT         NOT NULL,
    created_at TIMESTAMPTZ  NOT NULL
);
CREATE INDEX comment_ticket_idx ON legacy.comment(ticket_id);

CREATE TABLE legacy.idempotency_key (
    key          VARCHAR(200) PRIMARY KEY,
    request_hash VARCHAR(64)  NOT NULL,
    ticket_id    BIGINT       NOT NULL REFERENCES legacy.ticket(id),
    created_at   TIMESTAMPTZ  NOT NULL
);

ALTER TABLE legacy.ticket OWNER TO ticketing;
ALTER TABLE legacy.comment OWNER TO ticketing;
ALTER TABLE legacy.idempotency_key OWNER TO ticketing;
ALTER SEQUENCE legacy.ticket_id_seq OWNER TO ticketing;
ALTER SEQUENCE legacy.comment_id_seq OWNER TO ticketing;
