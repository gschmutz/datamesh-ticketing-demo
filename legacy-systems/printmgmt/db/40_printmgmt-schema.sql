-- Legacy print management system: the schema pm in the database devices, next to the schema readmodel of the device product
-- (as the database ticketing holds the schemas legacy and readmodel). Not part of any data product.
-- The database devices is created by Platys from POSTGRESQL_multiple_databases in config.yml. Copied into the Platys PostgreSQL
-- init folder by deploy.sh (an existing stack gets it applied by deploy.sh as well).
-- It stands in for the print server and device inventory of a real organisation (discovery, print server logs).
-- Deliberately "legacy": abbreviated names and numeric codes, decoded by whoever reads these tables
-- (dvc = device, prn = printer, jb = job, tg = tag, typ = type, mdl = model, bld = building, flr = floor, rm = room,
-- fw_ver = firmware version, stat_cd = status code, err_cd = error code, ton_pct = toner percent, seen_ts = last seen,
-- upd_ts = last update, usr_nm = user name, pg_cnt = pages, ok_flg = succeeded flag, crt_ts = created timestamp).
DO $$ BEGIN
  IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'printmgmt') THEN
    CREATE ROLE printmgmt WITH LOGIN PASSWORD 'printmgmt';
  END IF;
END $$;
\connect devices

CREATE SCHEMA pm AUTHORIZATION printmgmt;

-- Every device the system knows. dvc_tg is the label on the device and the name of its print queue.
-- status codes: 1 online, 2 offline, 3 error, 4 maintenance
-- error codes:  0 none, 101 paper jam, 102 toner low, 103 toner empty, 104 cover open, 105 network unreachable
-- type: P printer (the only type simulated so far)
CREATE TABLE pm.dvc (
    dvc_id  SERIAL       PRIMARY KEY,
    dvc_tg  VARCHAR(40)  NOT NULL UNIQUE,
    dvc_typ CHAR(1)      NOT NULL DEFAULT 'P',
    dvc_mdl VARCHAR(80),
    bld     VARCHAR(20),
    flr     SMALLINT,
    rm      VARCHAR(20),
    fw_ver  VARCHAR(20),
    stat_cd SMALLINT     NOT NULL DEFAULT 1,
    err_cd  SMALLINT     NOT NULL DEFAULT 0,
    ton_pct SMALLINT,
    seen_ts TIMESTAMPTZ,
    upd_ts  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- One row per document sent to a printer, written by the print server. It records who and when, never what.
-- prn_nm is the print queue, which is the dvc_tg of the printer. ok_flg: Y printed, N failed (err_cd says why).
CREATE TABLE pm.prn_job (
    jb_id   BIGSERIAL    PRIMARY KEY,
    prn_nm  VARCHAR(40)  NOT NULL,
    usr_nm  VARCHAR(100) NOT NULL,
    pg_cnt  INTEGER      NOT NULL,
    ok_flg  CHAR(1)      NOT NULL,
    err_cd  SMALLINT     NOT NULL DEFAULT 0,
    crt_ts  TIMESTAMPTZ  NOT NULL DEFAULT now()
);
CREATE INDEX prn_job_usr_idx ON pm.prn_job(usr_nm, crt_ts);

ALTER TABLE pm.dvc     OWNER TO printmgmt;
ALTER TABLE pm.prn_job OWNER TO printmgmt;
ALTER SEQUENCE pm.dvc_dvc_id_seq   OWNER TO printmgmt;
ALTER SEQUENCE pm.prn_job_jb_id_seq OWNER TO printmgmt;

-- the printers of the demo
INSERT INTO pm.dvc(dvc_tg, dvc_mdl, bld, flr, rm, fw_ver, ton_pct, seen_ts) VALUES
    ('PRT-1F-01', 'HP LaserJet Pro M404',  'HQ',    1, '1.04',  '4.1.2', 80, now()),
    ('PRT-2F-01', 'Ricoh MP C3004',        'HQ',    2, '2.05',  '2.9.0', 65, now()),
    ('PRT-2F-02', 'Ricoh MP C3004',        'HQ',    2, '2.11',  '3.1.0', 90, now()),
    ('PRT-3F-02', 'HP LaserJet Pro M404',  'HQ',    3, '3.02',  '4.0.1', 55, now()),
    ('PRT-3F-03', 'HP LaserJet Pro M404',  'HQ',    3, '3.10',  '4.1.2', 70, now()),
    ('PRT-AX-01', 'Brother HL-L6400DW',    'Annex', 1, '1.01',  '1.8.4', 40, now());
