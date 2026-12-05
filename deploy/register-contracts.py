#!/usr/bin/env python3
"""Registers the data products (ODPS) and data contracts (ODCS) of this repository in the Data Contract Manager.

  register-contracts.py [--url http://localhost:28382] [--dry-run] [--link-git]

The API key comes from the environment variable DCM_API_KEY or from the file .dcm-api-key in the repository root
(git-ignored). Create it in the manager: sign in, then organization settings > API keys.

What is registered: for every domain a team (the manager requires an owning team), then every *.odcs.yaml, then every
*.odps.yaml found under domains/. The id inside each file is used as the id in the manager, so running it again
updates what is there. Needs PyYAML (pip install pyyaml).

--link-git additionally connects every contract and product to its file in the Git repository (origin, branch main by
default), so the manager shows its sync status and can pull and push. The manager reads the repository with an
organization-level GitHub credential, created from the token in DCM_GIT_TOKEN (environment only, never stored in the
repository; fine-grained token, Contents: read, plus write to push from the manager). A file is only linked when it is
identical on origin/<branch>, otherwise the manager would show it as changed from the start: push first.
"""
import argparse
import json
import os
import subprocess
import sys
import urllib.error
import urllib.request
from pathlib import Path

try:
    import yaml
except ImportError:
    sys.exit("PyYAML is needed to read the YAML files: pip install pyyaml")

ROOT = Path(__file__).resolve().parent.parent


def load(path):
    return yaml.safe_load(path.read_text(encoding="utf-8"))


def team_name(domain):
    """Display name of a domain: the title of its glossary ('# Chat & Voice'), else the capitalized id."""
    glossary = ROOT / "domains" / domain / "GLOSSARY.md"
    if glossary.exists():
        first = glossary.read_text(encoding="utf-8").splitlines()[0]
        if first.startswith("# "):
            return first[2:].strip()
    return domain.capitalize()


def call(base, key, method, path, body=None):
    """Returns (status, parsed JSON or None); HTTP errors are returned, not raised."""
    req = urllib.request.Request(base + path, method=method,
                                 data=json.dumps(body).encode() if body is not None else None,
                                 headers={"Content-Type": "application/json", "x-api-key": key})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            raw = r.read()
            return r.status, json.loads(raw) if raw else None
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        try:
            return e.code, json.loads(raw)
        except ValueError:
            return e.code, raw


def git(*args):
    return subprocess.run(["git", "-C", str(ROOT), *args], capture_output=True, text=True)


def repository_url():
    url = git("remote", "get-url", "origin").stdout.strip()
    if url.startswith("git@github.com:"):
        url = "https://github.com/" + url[len("git@github.com:"):]
    return url[:-4] if url.endswith(".git") else url


def ensure_git_credential(base, key, external_id, dry):
    token = os.environ.get("DCM_GIT_TOKEN")
    if dry and not key:
        print(f"   [dry run] would make sure git credential '{external_id}' exists")
        return
    status, creds = call(base, key, "GET", "/api/organization/gitcredentials")
    if status == 200 and any(c.get("externalId") == external_id for c in creds):
        print(f"   git credential '{external_id}' already exists")
        return
    if dry:
        print(f"   [dry run] would create git credential '{external_id}'")
        return
    if not token:
        sys.exit("No git credential in the manager and DCM_GIT_TOKEN is not set (see --help)")
    status, body = call(base, key, "POST", "/api/organization/gitcredentials",
                        {"gitConnectionType": "github", "authenticationToken": token, "externalId": external_id,
                         "tokenName": "datamesh-ticketing-demo"})
    if status not in (200, 201):
        sys.exit(f"FAIL: creating the git credential -> {status}: {body}")
    print(f"   {status} created git credential '{external_id}'")


def link_git(base, key, kind, ident, path, branch, external_id, dry):
    rel = path.relative_to(ROOT).as_posix()
    remote = f"origin/{branch}"
    if git("cat-file", "-e", f"{remote}:{rel}").returncode != 0:
        print(f"   skipped {ident}: {rel} is not on {remote}, push first")
        return
    if git("diff", "--quiet", remote, "--", rel).returncode != 0:
        print(f"   skipped {ident}: {rel} differs from {remote}, push first")
        return
    body = {"gitCredentialExternalId": external_id, "gitConnectionType": "github", "repositoryUrl": repository_url(),
            "repositoryBranch": branch, "repositoryPath": rel}
    if dry:
        print(f"   [dry run] link {ident} -> {rel}")
        return
    status, resp = call(base, key, "PUT", f"/api/{kind}/{ident}/gitconnection", body)
    if status != 200:
        sys.exit(f"FAIL: linking {ident} -> {status}: {resp}")
    status, resp = call(base, key, "GET", f"/api/{kind}/{ident}/gitconnection")
    print(f"   linked {ident} -> {rel}  [{resp.get('syncStatus') if isinstance(resp, dict) else status}]")


def put(base, key, kind, ident, body, dry):
    url = f"{base}/api/{kind}/{ident}"
    if dry:
        print(f"   [dry run] PUT {url}  ({len(json.dumps(body))} bytes)")
        return
    req = urllib.request.Request(url, data=json.dumps(body).encode(), method="PUT",
                                 headers={"Content-Type": "application/json", "x-api-key": key})
    try:
        with urllib.request.urlopen(req, timeout=30) as r:
            print(f"   {r.status} PUT {kind}/{ident}")
    except urllib.error.HTTPError as e:
        sys.exit(f"FAIL: PUT {kind}/{ident} -> {e.code}: {e.read().decode()[:500]}")


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--url", default="http://localhost:28382", help="base URL of the Data Contract Manager")
    ap.add_argument("--dry-run", action="store_true", help="only list what would be registered")
    ap.add_argument("--link-git", action="store_true", help="also link each file to its place in the Git repository")
    ap.add_argument("--git-branch", default="main", help="branch the files are linked to (default main)")
    ap.add_argument("--git-credential", default="github", help="externalId of the organization git credential")
    a = ap.parse_args()

    key = os.environ.get("DCM_API_KEY")
    keyfile = ROOT / ".dcm-api-key"
    if not key and keyfile.exists():
        key = keyfile.read_text().strip()
    if not key and not a.dry_run:
        sys.exit("No API key: set DCM_API_KEY or put it in .dcm-api-key (see --help)")
    base = a.url.rstrip("/")

    contracts = sorted((ROOT / "domains").rglob("*.odcs.yaml"))
    products = sorted((ROOT / "domains").rglob("*.odps.yaml"))
    docs = {p: load(p) for p in contracts + products}
    domains = sorted({d["domain"] for d in docs.values() if d.get("domain")})

    print(f"teams ({len(domains)})")
    for dom in domains:
        put(base, key, "teams", dom, {"id": dom, "name": team_name(dom), "type": "Team",
                                      "description": f"Owns the {dom} domain's data products and contracts."}, a.dry_run)
    print(f"data contracts ({len(contracts)})")
    for p in contracts:
        put(base, key, "datacontracts", docs[p]["id"], docs[p], a.dry_run)
    print(f"data products ({len(products)})")
    for p in products:
        put(base, key, "dataproducts", docs[p]["id"], docs[p], a.dry_run)

    if a.link_git:
        print(f"git links ({repository_url()}, branch {a.git_branch})")
        ensure_git_credential(base, key, a.git_credential, a.dry_run)
        for p in contracts:
            link_git(base, key, "datacontracts", docs[p]["id"], p, a.git_branch, a.git_credential, a.dry_run)
        for p in products:
            link_git(base, key, "dataproducts", docs[p]["id"], p, a.git_branch, a.git_credential, a.dry_run)


if __name__ == "__main__":
    main()
