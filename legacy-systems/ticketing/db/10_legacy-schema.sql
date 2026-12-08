-- Legacy ticketing system: its own schema. Not part of any data product.
-- Copied into the Platys PostgreSQL init folder by deploy.sh.
-- Runs after the Platys script that creates database "ticketing" and user "ticketing".
\connect ticketing

-- ===================== Legacy system schema =====================
-- Deliberately "legacy": third normal form with lookup tables, numeric codes and abbreviated column names
-- (usr = user, tkt = ticket, cmt = comment, stat = status, prio = priority, rptr = reporter, asgn = assignee,
-- dsc = description, nm = name, ttl = title, crt/upd = created/updated, ts = timestamp, req = request,
-- hsh = hash). Meaning lives in the application, not in the data: codes and names must be decoded
-- by whoever reads these tables. The data product ticket-state hides all of this from its consumers.
CREATE SCHEMA IF NOT EXISTS legacy AUTHORIZATION ticketing;

-- everybody who reports, is assigned to, or comments on a ticket, stored once.
-- usr_nm is the user name the application knows a person by; fnm/lnm = first/last name, eml = email, tel = phone
-- (personal data, optional: people the application meets on the fly have none until the employee data product delivers them).
CREATE TABLE legacy.usr (
    usr_id  BIGSERIAL    PRIMARY KEY,
    usr_nm  VARCHAR(100) NOT NULL UNIQUE,
    usr_fnm VARCHAR(100),
    usr_lnm VARCHAR(100),
    usr_eml VARCHAR(200),
    usr_tel VARCHAR(40)
);
-- usernames are unique regardless of case (the application stores them in lower case; the access policy compares them
-- case-insensitively). An existing database needs: CREATE UNIQUE INDEX usr_nm_lower_idx ON legacy.usr (lower(usr_nm));
CREATE UNIQUE INDEX usr_nm_lower_idx ON legacy.usr (lower(usr_nm));
-- The personal data of a person comes from the employee data product (ADR 0016): a stream of the employees domain upserts
-- the rows of the employees by username. Nothing is seeded here. The application still adds a row by username, on first use.

-- status codes: 1 open, 2 in progress, 3 resolved, 4 closed
CREATE TABLE legacy.tkt_stat (
    stat_cd  SMALLINT    PRIMARY KEY,
    stat_dsc VARCHAR(30) NOT NULL
);
INSERT INTO legacy.tkt_stat VALUES (1,'Open'),(2,'In Progress'),(3,'Resolved'),(4,'Closed');

-- priority codes: 1 is the MOST urgent, 4 the least (1 critical, 2 high, 3 medium, 4 low)
CREATE TABLE legacy.tkt_prio (
    prio_cd  SMALLINT    PRIMARY KEY,
    prio_dsc VARCHAR(30) NOT NULL
);
INSERT INTO legacy.tkt_prio VALUES (1,'Critical'),(2,'High'),(3,'Medium'),(4,'Low');

CREATE TABLE legacy.tkt (
    tkt_id      BIGSERIAL    PRIMARY KEY,
    tkt_ttl     VARCHAR(200) NOT NULL,
    tkt_dsc     TEXT,
    prio_cd     SMALLINT     NOT NULL REFERENCES legacy.tkt_prio(prio_cd),
    stat_cd     SMALLINT     NOT NULL REFERENCES legacy.tkt_stat(stat_cd),
    rptr_usr_id BIGINT       NOT NULL REFERENCES legacy.usr(usr_id),
    asgn_usr_id BIGINT       REFERENCES legacy.usr(usr_id),
    dvc_tg      VARCHAR(40),   -- optional free text: the tag of the device the ticket is about (an existing database needs: ALTER TABLE legacy.tkt ADD COLUMN dvc_tg VARCHAR(40))
    crt_ts      TIMESTAMPTZ  NOT NULL,
    upd_ts      TIMESTAMPTZ  NOT NULL
);
CREATE INDEX tkt_stat_idx ON legacy.tkt(stat_cd);
CREATE INDEX tkt_rptr_idx ON legacy.tkt(rptr_usr_id);

CREATE TABLE legacy.tkt_cmt (
    cmt_id  BIGSERIAL   PRIMARY KEY,
    tkt_id  BIGINT      NOT NULL REFERENCES legacy.tkt(tkt_id),
    usr_id  BIGINT      NOT NULL REFERENCES legacy.usr(usr_id),
    cmt_txt TEXT        NOT NULL,
    crt_ts  TIMESTAMPTZ NOT NULL
);
CREATE INDEX tkt_cmt_tkt_idx ON legacy.tkt_cmt(tkt_id);

-- requests that already created a ticket (the application's Idempotency-Key support)
CREATE TABLE legacy.tkt_req (
    req_key VARCHAR(200) PRIMARY KEY,
    req_hsh VARCHAR(64)  NOT NULL,
    tkt_id  BIGINT       NOT NULL REFERENCES legacy.tkt(tkt_id),
    crt_ts  TIMESTAMPTZ  NOT NULL
);

ALTER TABLE legacy.usr       OWNER TO ticketing;
ALTER TABLE legacy.tkt_stat  OWNER TO ticketing;
ALTER TABLE legacy.tkt_prio  OWNER TO ticketing;
ALTER TABLE legacy.tkt       OWNER TO ticketing;
ALTER TABLE legacy.tkt_cmt   OWNER TO ticketing;
ALTER TABLE legacy.tkt_req   OWNER TO ticketing;
ALTER SEQUENCE legacy.usr_usr_id_seq     OWNER TO ticketing;
ALTER SEQUENCE legacy.tkt_tkt_id_seq     OWNER TO ticketing;
ALTER SEQUENCE legacy.tkt_cmt_cmt_id_seq OWNER TO ticketing;
