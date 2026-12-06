#!/usr/bin/env python3
"""Traffic generator for the ticketing legacy system (standard library only).

Simulates support workers who pick up OPEN tickets, comment on them and move them through the lifecycle
OPEN -> IN_PROGRESS -> RESOLVED -> CLOSED (sometimes reopening). Optionally also creates new tickets,
a share of them as reporter "voicebot", so manual and voice-bot tickets get worked on as well.
Voice-bot tickets are submitted as commands through the front door (priv.ticketing.create-ticket.command.v1), like the real bot
would, so they appear a moment later; all other tickets are created synchronously through the REST API.

Examples:
  generate.py                              # workers only (default): work on tickets entered by hand
  generate.py --create-rate 6              # additionally create ~6 new tickets per minute
  generate.py --create-rate 6 --speed 10   # everything 10x faster, for a live demo
"""
import argparse
import json
import random
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
import uuid

WORKERS = ["alice", "bob", "carol", "dave", "erin"]
REPORTERS = ["frank", "grace", "heidi", "ivan", "judy"]
TITLES = [
    "Cannot log in to the VPN", "Printer on floor 3 is offline", "Laptop battery drains too fast",
    "Request access to the finance share", "Email attachments are not opening", "Monitor flickers",
    "Password reset needed", "Software license expired", "Wi-Fi drops in meeting room 2", "Install IDE on new machine",
]
COMMENTS = [
    "Looking into it.", "Could you send a screenshot?", "Reproduced the problem on my side.",
    "Waiting for a reply from the vendor.", "Applied a workaround, please verify.", "Fixed on the server side.",
]

TOKEN_URL = "http://localhost:28204/realms/ticketing/protocol/openid-connect/token"
_token = {"value": None, "expires": 0.0}


def bearer(client_id, client_secret):
    """Access token of the front door's caller (OAuth2 client-credentials flow), cached until shortly before it expires."""
    if _token["value"] is None or time.time() > _token["expires"] - 30:
        form = urllib.parse.urlencode({"grant_type": "client_credentials", "client_id": client_id,
                                       "client_secret": client_secret}).encode()
        with urllib.request.urlopen(urllib.request.Request(TOKEN_URL, data=form), timeout=10) as r:
            body = json.load(r)
        _token["value"], _token["expires"] = body["access_token"], time.time() + body.get("expires_in", 60)
    return _token["value"]


class Api:
    def __init__(self, base):
        self.base = base.rstrip("/")

    def call(self, method, path, body=None, headers=None):
        data = json.dumps(body).encode() if body is not None else None
        req = urllib.request.Request(self.base + path, data=data, method=method,
                                     headers={"Content-Type": "application/json", **(headers or {})})
        try:
            with urllib.request.urlopen(req, timeout=10) as r:
                return r.status, json.loads(r.read() or "null")
        except urllib.error.HTTPError as e:
            return e.code, None


def sleep(seconds, speed, stop):
    stop.wait(max(seconds / speed, 0.05))


def creator(api, front_door, rate_per_min, speed, stop):
    while not stop.is_set():
        sleep(60 / rate_per_min * random.uniform(0.5, 1.5), 1, stop)  # rate is already wall-clock
        voicebot = random.random() < 0.3
        reporter = "voicebot" if voicebot else random.choice(REPORTERS)
        title = random.choice(TITLES)
        body = {"title": title, "description": ("Reported by phone: " if voicebot else "") + title.lower(),
                "priority": random.choice(["LOW", "MEDIUM", "MEDIUM", "HIGH", "CRITICAL"]), "reporter": reporter}
        if voicebot:
            req = urllib.request.Request(front_door, data=json.dumps(body).encode(), method="POST",
                                         headers={"Content-Type": "application/json",
                                                  "Authorization": "Bearer " + bearer("voicebot", "voicebot-secret")})
            try:
                with urllib.request.urlopen(req, timeout=10) as r:
                    print(f"[creator] {r.status} command accepted, requestId {json.load(r)['requestId']} by {reporter}")
            except urllib.error.HTTPError as e:
                print(f"[creator] {e.code} front door refused the command")
            continue
        status, t = api.call("POST", "/api/tickets", body, {"Idempotency-Key": str(uuid.uuid4())})
        print(f"[creator] {status} new ticket {t['id'] if t else '?'} by {reporter}")


def worker(api, name, speed, stop):
    """One worker: takes one ticket at a time through its lifecycle."""
    while not stop.is_set():
        status, tickets = api.call("GET", "/api/tickets?status=OPEN")
        # claim: unassigned tickets only; 409/ignored races are fine for a simulation
        open_tickets = [t for t in (tickets or []) if not t["assignee"]]
        if not open_tickets:
            sleep(random.uniform(3, 8), speed, stop)
            continue
        t = random.choice(open_tickets)
        tid = t["id"]
        if api.call("PATCH", f"/api/tickets/{tid}", {"assignee": name})[0] != 200:
            continue
        print(f"[{name}] took ticket {tid}")
        sleep(random.uniform(5, 15), speed, stop)
        api.call("PATCH", f"/api/tickets/{tid}", {"status": "IN_PROGRESS"})
        for _ in range(random.randint(1, 3)):
            sleep(random.uniform(5, 20), speed, stop)
            api.call("POST", f"/api/tickets/{tid}/comments", {"author": name, "text": random.choice(COMMENTS)})
        sleep(random.uniform(5, 20), speed, stop)
        api.call("PATCH", f"/api/tickets/{tid}", {"status": "RESOLVED"})
        print(f"[{name}] resolved ticket {tid}")
        if random.random() < 0.15:  # reporter is not happy
            sleep(random.uniform(3, 10), speed, stop)
            api.call("POST", f"/api/tickets/{tid}/comments", {"author": t["reporter"], "text": "Still not working."})
            api.call("PATCH", f"/api/tickets/{tid}", {"status": "OPEN", "assignee": ""})
            print(f"[{name}] ticket {tid} reopened by {t['reporter']}")


def closer(api, speed, stop):
    """Closes tickets that have been RESOLVED for a while."""
    seen = {}
    while not stop.is_set():
        _, tickets = api.call("GET", "/api/tickets?status=RESOLVED")
        now = time.time()
        for t in tickets or []:
            first = seen.setdefault(t["id"], now)
            if (now - first) * speed > 45:
                if api.call("PATCH", f"/api/tickets/{t['id']}", {"status": "CLOSED"})[0] == 200:
                    print(f"[closer] closed ticket {t['id']}")
                seen.pop(t["id"], None)
        sleep(10, speed, stop)


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--url", default="http://localhost:28800", help="base URL of the legacy app")
    ap.add_argument("--front-door", default="http://localhost:28740/create-ticket",
                    help="create-ticket front door, used for voice-bot tickets")
    ap.add_argument("--create-rate", type=float, default=0, help="new tickets per minute (0 = off, default)")
    ap.add_argument("--workers", type=int, default=3, help=f"number of simulated workers, max {len(WORKERS)}")
    ap.add_argument("--speed", type=float, default=1.0, help="multiplier on all worker delays")
    a = ap.parse_args()

    api, stop = Api(a.url), threading.Event()
    threads = []
    if a.create_rate > 0:
        threads.append(threading.Thread(target=creator, args=(api, a.front_door, a.create_rate, a.speed, stop)))
    for name in WORKERS[:max(0, min(a.workers, len(WORKERS)))]:
        threads.append(threading.Thread(target=worker, args=(api, name, a.speed, stop)))
    if a.workers > 0:
        threads.append(threading.Thread(target=closer, args=(api, a.speed, stop)))
    for t in threads:
        t.daemon = True
        t.start()
    print(f"Generator running against {a.url}: create-rate={a.create_rate}/min workers={a.workers} speed={a.speed}x (Ctrl+C to stop)")
    try:
        while True:
            time.sleep(1)
    except KeyboardInterrupt:
        stop.set()


if __name__ == "__main__":
    main()
