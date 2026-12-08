#!/usr/bin/env python3
"""Traffic generator for the legacy print management system (standard library only, needs Docker).

It writes straight into the legacy schema pm (database devices, container "postgresql"), as the print server and the device
discovery would: print jobs, and changes to a device's status, error code and toner level.

Examples:
  simulate.py                                  # random traffic: jobs from the ticketing people, now and then a fault
  simulate.py --speed 10                       # ten times faster
  simulate.py jam --printer PRT-2F-01 --user frank    # paper jam on that printer; frank's job fails
  simulate.py toner-low --printer PRT-1F-01           # toner drops to 8 percent
  simulate.py reset                                   # every printer online, no error, toner refilled
"""
import argparse
import random
import subprocess
import time

USERS = ["frank", "grace", "heidi", "ivan", "judy"]
ERRORS = {"jam": 101, "toner-low": 102, "toner-empty": 103, "cover-open": 104, "offline": 105}


def sql(statement):
    r = subprocess.run(["docker", "exec", "-i", "postgresql", "psql", "-U", "printmgmt", "-d", "devices",
                        "-v", "ON_ERROR_STOP=1", "-tA"], input=statement, capture_output=True, text=True)
    if r.returncode != 0:
        raise SystemExit(r.stderr.strip() or "psql failed")
    return r.stdout.strip()


def q(value):
    return "'" + value.replace("'", "''") + "'"


def job(printer, user, pages, ok, err=0):
    sql(f"INSERT INTO pm.prn_job(prn_nm, usr_nm, pg_cnt, ok_flg, err_cd) "
        f"VALUES ({q(printer)}, {q(user)}, {pages}, '{'Y' if ok else 'N'}', {err});"
        f"UPDATE pm.dvc SET seen_ts = now(), upd_ts = now() WHERE dvc_tg = {q(printer)};")


def fault(printer, kind):
    err = ERRORS[kind]
    if kind == "toner-low":
        set_ = "stat_cd = 1, err_cd = 102, ton_pct = 8"
    elif kind == "toner-empty":
        set_ = "stat_cd = 3, err_cd = 103, ton_pct = 0"
    elif kind == "offline":
        set_ = "stat_cd = 2, err_cd = 105"
    else:
        set_ = f"stat_cd = 3, err_cd = {err}"
    if not sql(f"UPDATE pm.dvc SET {set_}, upd_ts = now() WHERE dvc_tg = {q(printer)} RETURNING dvc_tg;"):
        raise SystemExit(f"unknown printer {printer}")
    print(f"{printer}: {kind}")


def printers():
    return sql("SELECT dvc_tg FROM pm.dvc ORDER BY dvc_tg;").split()


def random_traffic(speed):
    prs = printers()
    while True:
        printer, user = random.choice(prs), random.choice(USERS)
        state = sql(f"SELECT stat_cd, err_cd FROM pm.dvc WHERE dvc_tg = {q(printer)};").split("|")
        stat, err = int(state[0]), int(state[1])
        if stat == 1 and err in (0, 102):
            job(printer, user, random.randint(1, 40), True)
            print(f"{user} printed on {printer}")
            if random.random() < 0.05:
                fault(printer, random.choice(["jam", "toner-low", "cover-open"]))
        else:
            job(printer, user, random.randint(1, 40), False, err)
            print(f"{user} failed on {printer} (error {err})")
            if random.random() < 0.3:   # somebody fixes it
                sql(f"UPDATE pm.dvc SET stat_cd = 1, err_cd = 0, upd_ts = now() WHERE dvc_tg = {q(printer)};")
                print(f"{printer}: fixed")
        time.sleep(random.uniform(2, 6) / speed)


def main():
    p = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    p.add_argument("scenario", nargs="?", default="random", choices=["random", "reset"] + list(ERRORS))
    p.add_argument("--printer", default="PRT-2F-01")
    p.add_argument("--user", help="a person whose job fails on the faulty printer")
    p.add_argument("--speed", type=float, default=1.0)
    a = p.parse_args()
    if a.scenario == "random":
        random_traffic(a.speed)
    elif a.scenario == "reset":
        sql("UPDATE pm.dvc SET stat_cd = 1, err_cd = 0, ton_pct = 80, seen_ts = now(), upd_ts = now();")
        print("all printers online")
    else:
        fault(a.printer, a.scenario)
        if a.user:
            job(a.printer, a.user, 5, False, ERRORS[a.scenario])
            print(f"{a.user}'s job on {a.printer} failed")


if __name__ == "__main__":
    main()
