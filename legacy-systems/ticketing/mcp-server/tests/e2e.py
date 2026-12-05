#!/usr/bin/env python3
"""End-to-end test of the MCP server against the RUNNING stack (standard library only), over Streamable HTTP.

createTicket goes through the front door (answers a requestId), listTickets/getTicket read the ticket-state data
product's REST API, addComment/updateTicket still call the legacy application.
"""
import json
import sys
import time
import urllib.request

URL = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:28801/mcp"
session = None
next_id = 0


def rpc(method, params=None, notify=False):
    global session, next_id
    body = {"jsonrpc": "2.0", "method": method}
    if params is not None:
        body["params"] = params
    if not notify:
        next_id += 1
        body["id"] = next_id
    headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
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


def call(tool, **args):
    res = rpc("tools/call", {"name": tool, "arguments": args})
    assert not res.get("isError"), res
    text = res["content"][0]["text"]
    return json.loads(text)


rpc("initialize", {"protocolVersion": "2025-03-26", "capabilities": {},
                   "clientInfo": {"name": "e2e", "version": "1"}})
rpc("notifications/initialized", notify=True)
tools = sorted(t["name"] for t in rpc("tools/list")["tools"])
assert tools == ["addComment", "createTicket", "getTicket", "listTickets", "updateTicket"], tools
print("OK  tools:", ", ".join(tools))

title = f"e2e-mcp-{int(time.time())}"
created = call("createTicket", title=title, description="via mcp", priority="HIGH", reporter="e2e")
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
print("OK  listTickets(requestId) found it through the data product, id", ticket["id"])

got = call("getTicket", id=ticket["id"])
assert got["id"] == ticket["id"] and got["comments"] == [], got
print("OK  getTicket reads it from the data product")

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
