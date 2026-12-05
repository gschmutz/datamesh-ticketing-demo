#!/usr/bin/env python3
"""Applies the Schema Registry settings that data products and commands declare in schema-registry.json files.

Each file lists subjects: {"subject": ..., "compatibility": ..., "register": "<avsc next to the file>" (optional)}.
"register" is for schemas nobody registers on their own, e.g. the command schema the front door encodes against.
Usage: register-schemas.py <schema-registry-url> <root-folder>
"""
import json
import sys
import urllib.request
from pathlib import Path

HEADERS = {"Content-Type": "application/vnd.schemaregistry.v1+json"}


def call(method, url, body=None):
    req = urllib.request.Request(url, method=method, headers=HEADERS,
                                 data=json.dumps(body).encode() if body is not None else None)
    urllib.request.urlopen(req).read()


def main(sr, root):
    sr = sr.rstrip("/")
    for f in sorted(Path(root).rglob("schema-registry.json")):
        for s in json.loads(f.read_text())["subjects"]:
            name = s["subject"]
            if "register" in s:
                schema = json.dumps(json.loads((f.parent / s["register"]).read_text()))
                call("POST", f"{sr}/subjects/{name}/versions", {"schema": schema})
            call("PUT", f"{sr}/config/{name}", {"compatibility": s["compatibility"]})
            print(f"   {name}: {s['compatibility']}" + (f", registered {s['register']}" if "register" in s else ""))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
