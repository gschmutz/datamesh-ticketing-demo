#!/usr/bin/env python3
"""Fake voice bot: posts bot-style JSON payloads (German field names, like the real Aristech bot) to the webhook.

  send.py                 # one payload
  send.py --count 20 --interval 2 --ticket-share 0.3

Some payloads carry a placeholder callID (like the real bot), the rest a real one; --ticket-share is the share
that references a ticket id (the id is looked up from the ticketing REST API, so the reference is real).
--new-ticket-share is the share of conversations in which the bot first asks for a NEW ticket through the
ticketing front door (a command), waits until the ticket exists and then references it. Waiting means finding the
request id on a ticket in the read model (needs docker); without a result after 20 s the conversation has no ticketId.
"""
import subprocess
import argparse
import json
import random
import time
import urllib.parse
import urllib.request
import uuid

REASONS = [
    ("Allgemeine Frage zur Ortsabwesenheit", "Wie lange ist meine Ortsabwesenheit gemeldet?"),
    ("Adressaenderung", "Ich moechte meine Adresse aendern."),
    ("Rechnung unklar", "Ich verstehe die letzte Rechnung nicht."),
    ("Stoerung melden", "Mein Anschluss funktioniert seit gestern nicht."),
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


def post(url, payload):
    req = urllib.request.Request(url, data=json.dumps(payload).encode(), method="POST",
                                 headers={"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=10) as r:
        return r.status


def ticket_ids(api):
    try:
        with urllib.request.urlopen(api.rstrip("/") + "/api/tickets", timeout=5) as r:
            return [t["id"] for t in json.load(r)]
    except Exception:
        return []


def create_ticket(front_door, reason, request):
    """Asks the ticketing front door for a ticket; returns the new ticket id or None."""
    body = {"title": reason, "description": request, "priority": random.choice(["LOW", "MEDIUM", "HIGH"]),
            "reporter": "voicebot"}
    try:
        # the voice bot is a caller of the front door and authenticates as its own Keycloak client
        req = urllib.request.Request(front_door, data=json.dumps(body).encode(), method="POST",
                                     headers={"Content-Type": "application/json",
                                              "Authorization": "Bearer " + bearer("voicebot", "voicebot-secret")})
        with urllib.request.urlopen(req, timeout=10) as r:
            request_id = json.load(r)["requestId"]
    except Exception as e:
        print(f"    front door failed: {e}")
        return None
    for _ in range(10):
        time.sleep(2)
        out = subprocess.run(["docker", "exec", "postgresql", "psql", "-U", "readmodel_reader", "-d", "ticketing", "-tA",
                              "-c", f"select id from readmodel.ticket where request_id='{request_id}'"],
                             capture_output=True, text=True).stdout.strip()
        if out:
            print(f"    command {request_id} -> ticket {out}")
            return int(out)
    print(f"    command {request_id}: no ticket after 20 s")
    return None


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--url", default="http://localhost:28741/aristech", help="webhook of the adapter")
    ap.add_argument("--ticketing-api", default="http://localhost:28800")
    ap.add_argument("--count", type=int, default=1)
    ap.add_argument("--interval", type=float, default=2.0)
    ap.add_argument("--ticket-share", type=float, default=0.0)
    ap.add_argument("--new-ticket-share", type=float, default=0.0,
                    help="share of conversations that first create a new ticket via the front door")
    ap.add_argument("--front-door", default="http://localhost:28740/create-ticket")
    a = ap.parse_args()

    for i in range(a.count):
        reason, request = random.choice(REASONS)
        payload = {
            "callID": "Aristech AI-Suite" if random.random() < 0.7 else f"call-{uuid.uuid4().hex[:12]}",
            "isAuthenticated": random.random() < 0.5,
            "isIdentified": random.random() < 0.6,
            "userData": {"anliegen": reason, "anfrage": request, "bedrohung": random.random() < 0.05,
                         "kundennummer": f"{random.randint(100, 999)}A{random.randint(100000, 999999)}",
                         "plz": str(random.randint(10000, 99999)), "prio": str(random.randint(1, 9)),
                         "socL": False},
        }
        if random.random() < a.new_ticket_share:
            new_id = create_ticket(a.front_door, reason, request)
            if new_id:
                payload["ticketId"] = new_id
        elif random.random() < a.ticket_share:
            ids = ticket_ids(a.ticketing_api)
            if ids:
                payload["ticketId"] = random.choice(ids)
        print(f"[{i + 1}/{a.count}] POST {a.url} -> {post(a.url, payload)}  ({reason})")
        if i + 1 < a.count:
            time.sleep(a.interval)


if __name__ == "__main__":
    main()
