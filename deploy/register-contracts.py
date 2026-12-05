#!/usr/bin/env python3
"""Registers the data products (ODPS) and data contracts (ODCS) of this repository in the Data Contract Manager.

  register-contracts.py [--url http://localhost:28382] [--dry-run]

The API key comes from the environment variable DCM_API_KEY or from the file .dcm-api-key in the repository root
(git-ignored). Create it in the manager: sign in, then organization settings > API keys.

What is registered: for every domain a team (the manager requires an owning team), then every *.odcs.yaml, then every
*.odps.yaml found under domains/. The id inside each file is used as the id in the manager, so running it again
updates what is there. Needs PyYAML (pip install pyyaml).
"""
import argparse
import json
import os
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


if __name__ == "__main__":
    main()
