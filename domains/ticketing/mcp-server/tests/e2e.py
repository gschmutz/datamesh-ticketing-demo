#!/usr/bin/env python3
"""End-to-end test of the MCP server against the RUNNING stack (standard library only), over Streamable HTTP.

createTicket goes through the front door (answers a requestId), listTickets/getTicket read the ticket-state data
product's REST API, addComment/updateTicket still call the legacy application.
The connection acts for a person (header X-On-Behalf-Of, ADR 0010): the person is the reporter of what createTicket
makes and listTickets/getTicket return only that person's tickets.
"""
import json
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

URL = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:28801/mcp"
TOKEN_URL = "http://localhost:28204/realms/ticketing/protocol/openid-connect/token"
session = None
next_id = 0
SUBJECT = "e2e"


def token():
    """Access token of the caller demo-client (OAuth2 client-credentials flow)."""
    form = urllib.parse.urlencode({"grant_type": "client_credentials", "client_id": "demo-client",
                                   "client_secret": "demo-client-secret"}).encode()
    with urllib.request.urlopen(urllib.request.Request(TOKEN_URL, data=form), timeout=10) as r:
        return json.load(r)["access_token"]


BEARER = token()


def rpc(method, params=None, notify=False, subject=None):
    global session, next_id
    body = {"jsonrpc": "2.0", "method": method}
    if params is not None:
        body["params"] = params
    if not notify:
        next_id += 1
        body["id"] = next_id
    headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream",
               "Authorization": "Bearer " + BEARER, "X-On-Behalf-Of": SUBJECT if subject is None else subject}
    if session:
        headers["Mcp-Session-Id"] = session
    req = urllib.request.Request(URL, data=json.dumps(body).encode(), headers=headers, method="POST")
    with urllib.request.urlopen(req, timeout=30) as r:
        session = r.headers.get("Mcp-Session-Id", session)
        text = r.read().decode()
    if notify or not text.strip():
        return None
    payload = next((l[5:].strip() for l in text.splitlines() if l.startswith("data:")), text)
    msg = json.loads(payload)
    assert "error" not in msg, msg
    return msg["result"]


def call(tool, _subject=None, **args):
    res = rpc("tools/call", {"name": tool, "arguments": args}, subject=_subject)
    assert not res.get("isError"), res
    text = res["content"][0]["text"]
    return json.loads(text)


try:
    urllib.request.urlopen(urllib.request.Request(URL, data=b"{}", headers={"Content-Type": "application/json"}, method="POST"), timeout=10)
    raise AssertionError("the MCP endpoint answered without a token")
except urllib.error.HTTPError as e:
    assert e.code == 401, e.code
print("OK  the MCP endpoint refuses requests without a token (401)")

rpc("initialize", {"protocolVersion": "2025-03-26", "capabilities": {},
                   "clientInfo": {"name": "e2e", "version": "1"}})
rpc("notifications/initialized", notify=True)
tools = sorted(t["name"] for t in rpc("tools/list")["tools"])
assert tools == ["addComment", "createTicket", "getTicket", "listTickets", "updateTicket"], tools
print("OK  tools:", ", ".join(tools))

title = f"e2e-mcp-{int(time.time())}"
created = call("createTicket", title=title, description="via mcp", priority="HIGH", reporter="somebody-else")
rid = created["requestId"]
print("OK  createTicket answered a requestId:", rid)

ticket = None
for _ in range(40):
    found = call("listTickets", requestId=rid)
    if found:
        ticket = found[0]
        break
    time.sleep(2)
assert ticket, f"no ticket with requestId {rid} through listTickets"
assert ticket["title"] == title and ticket["status"] == "OPEN" and ticket["priority"] == "HIGH", ticket
assert ticket["reporter"] == SUBJECT, f"reporter should be forced to the subject: {ticket}"
print("OK  listTickets(requestId) found it through the data product, id", ticket["id"])

got = call("getTicket", id=ticket["id"])
assert got["id"] == ticket["id"] and got["comments"] == [], got
print("OK  getTicket reads it from the data product")

assert call("listTickets", _subject="somebody-else", requestId=rid) == [], "another person must not see the ticket"
assert call("listTickets", _subject="", requestId=rid) == [], "a connection without a person must see nothing"
print("OK  another person, or no person, does not see the ticket (access policy)")

call("addComment", id=ticket["id"], author="e2e-bot", text="hello from mcp")
upd = call("updateTicket", id=ticket["id"], status="IN_PROGRESS", assignee="e2e-bot")
assert upd["status"] == "IN_PROGRESS", upd
print("OK  addComment and updateTicket reached the legacy application")

for _ in range(40):
    got = call("getTicket", id=ticket["id"])
    if got["status"] == "IN_PROGRESS" and got["assignee"] == "e2e-bot" and [c["text"] for c in got["comments"]] == ["hello from mcp"]:
        break
    time.sleep(2)
else:
    sys.exit(f"FAIL: the data product never showed the update and comment: {got}")
print("OK  the data product shows the update and the comment:", got["status"], got["assignee"], len(got["comments"]), "comment")
