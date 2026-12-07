#!/usr/bin/env python3
"""End-to-end test of the knowledge-article product against the RUNNING stack (after ./deploy.sh), standard library only.

Checks: the golden questions find their article in the top three (hit rate at least GOLDEN_MIN), the audience rule
(the bot sees public articles only), that drafts and deprecated articles are not searchable, stale articles are flagged,
a new file is published and searchable and a deleted file is withdrawn, the MCP tool and the token checks.
"""
import json
import os
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

HERE = Path(__file__).parent
API = os.environ.get("KNOWLEDGE_API", "http://localhost:28803")
TOKEN_URL = os.environ.get("TOKEN_URL", "http://localhost:28204/realms/ticketing/protocol/openid-connect/token")
GOLDEN_MIN = float(os.environ.get("GOLDEN_MIN", "0.85"))
ARTICLES = HERE.parent / "articles"


def request(method, path, token=None, body=None, headers=None):
    h = {"Content-Type": "application/json", **(headers or {})}
    if token:
        h["Authorization"] = f"Bearer {token}"
    req = urllib.request.Request(API + path, method=method, headers=h, data=json.dumps(body).encode() if body is not None else None)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, json.loads(r.read() or b"null")
    except urllib.error.HTTPError as e:
        raw = e.read()
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, raw.decode()


def token(client):
    data = f"grant_type=client_credentials&client_id={client}&client_secret={client}-secret".encode()
    with urllib.request.urlopen(urllib.request.Request(TOKEN_URL, data=data), timeout=30) as r:
        return json.load(r)["access_token"]


def search(tok, query, **kw):
    status, body = request("POST", "/api/articles/search", tok, {"query": query, **kw})
    assert status == 200, (status, body)
    return body["results"]


def ids(results):
    return [r["id"] for r in results]


def ok(message):
    print("OK  " + message)


def fail(message):
    print("FAIL: " + message)
    sys.exit(1)


internal, bot = token("demo-client"), token("voicebot")

print("waiting for the index ", end="", flush=True)
for _ in range(90):
    try:
        if "en/printers/paper-jam" in ids(search(internal, "paper jam in tray 2", limit=5)):
            break
    except Exception:  # noqa: BLE001 - the service may still be starting
        pass
    print(".", end="", flush=True)
    time.sleep(2)
else:
    fail("the articles were not searchable within three minutes")
print()

# 1. the golden set: every question must bring its article into the top three
golden = json.loads((HERE / "golden.json").read_text())
misses = []
for g in golden:
    got = ids(search(internal, g["q"], limit=3))
    if not set(got) & set(g["expect"]):
        misses.append((g["q"], g["expect"], got))
rate = 1 - len(misses) / len(golden)
for q, expect, got in misses:
    print(f"  miss: {q!r}\n        expected {expect}, got {got}")
if rate < GOLDEN_MIN:
    fail(f"golden set hit rate {rate:.0%} is below {GOLDEN_MIN:.0%}")
ok(f"golden set: {len(golden) - len(misses)} of {len(golden)} questions find their article in the top three ({rate:.0%})")

# 2. the audience rule: the bot sees public articles only, assignees see both
for g in golden:
    for hit in search(bot, g["q"], limit=10):
        if hit["audience"] != "public":
            fail(f"the bot was shown a non-public article: {hit['id']}")
if any(r["audience"] == "internal" for g in golden for r in search(internal, g["q"], limit=10)) is False:
    fail("the assignee never saw an internal article")
status, _ = request("GET", "/api/articles/en/access/vpn-login-fails", bot)
status_internal, article = request("GET", "/api/articles/en/access/vpn-login-fails", internal)
if (status, status_internal) != (404, 200) or "VPN" not in article["body"]:
    fail(f"internal article: bot got {status}, assignee got {status_internal}")
ok("audience: the bot sees public articles only and gets 404 for an internal one, assignees see both")

# 3. drafts and deprecated articles are not searchable
for hidden in ("en/access/legacy-vpn-client", "de/access/legacy-vpn-client", "en/software/install-ide", "de/software/install-ide"):
    status, _ = request("GET", f"/api/articles/{hidden}", internal)
    if status != 404:
        fail(f"{hidden} (draft or deprecated) can be read: {status}")
    if hidden in ids(search(internal, "old VPN client retired install IDE development environment", limit=20)):
        fail(f"{hidden} (draft or deprecated) is in the search results")
ok("drafts and deprecated articles are not searchable")

# 4. stale articles are flagged, fresh ones are not
by_id = {r["id"]: r for r in search(internal, "email attachment does not open", limit=10)}
if not by_id.get("en/email/attachments-wont-open", {}).get("stale"):
    fail("the article past its stale_after date is not flagged stale")
if any(r["stale"] for i, r in by_id.items() if "attachments-wont-open" not in i):
    fail("a fresh article is flagged stale")
ok("stale articles are flagged")

# 5. language filter and tag filter
if {r["language"] for r in search(internal, "printer paper jam", language="de", limit=10)} != {"de"}:
    fail("language filter does not hold")
if not all("printer" in r["tags"] for r in search(internal, "problem", tags=["printer"], limit=10)):
    fail("tag filter does not hold")
ok("language and tag filters")

# 6. token checks
if request("POST", "/api/articles/search", None, {"query": "x"})[0] != 401:
    fail("a request without a token was not answered 401")
if request("POST", "/api/articles/search", "forged", {"query": "x"})[0] != 401:
    fail("a forged token was not answered 401")
ok("requests without a valid token are answered 401")

# 7. the MCP tool, same search and same rules
def mcp(tok, name, args):
    status, body = request("POST", "/mcp", tok, {"jsonrpc": "2.0", "id": 1, "method": "tools/call",
                                                 "params": {"name": name, "arguments": args}},
                           headers={"Accept": "application/json, text/event-stream"})
    return status, body
status, body = mcp(internal, "searchKnowledge", {"query": "paper jam tray 2", "limit": 3})
if status != 200 or "en/printers/paper-jam" not in json.dumps(body):
    fail(f"MCP searchKnowledge: {status} {str(body)[:300]}")
status, _ = mcp(None, "searchKnowledge", {"query": "x"})
if status != 401:
    fail(f"MCP without a token answered {status}")
ok("MCP tool searchKnowledge answers, and refuses requests without a token")

# 8. a new file is published and searchable, a deleted file is withdrawn (the adapter polls the folder)
probe = ARTICLES / "en" / "e2e-probe.md"
probe.write_text("""---
type: Article
title: Zebra crossing flux capacitor
description: A probe article written by the e2e test.
tags: [probe]
language: en
audience: public
status: stable
---
The quokka flux capacitor needs recalibration when the zebra crossing light blinks twice.
""")
try:
    for _ in range(60):
        if "en/e2e-probe" in ids(search(bot, "quokka flux capacitor zebra crossing", limit=3)):
            break
        time.sleep(2)
    else:
        fail("a new article file was not searchable within two minutes")
    ok("a new article file is published and searchable")
finally:
    probe.unlink(missing_ok=True)
for _ in range(60):
    if "en/e2e-probe" not in ids(search(bot, "quokka flux capacitor zebra crossing", limit=3)):
        break
    time.sleep(2)
else:
    fail("a deleted article file is still searchable after two minutes")
ok("a deleted article file is withdrawn from the search (published as DEPRECATED)")
