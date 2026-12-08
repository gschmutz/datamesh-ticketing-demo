#!/usr/bin/env python3
"""Checks the rules of the topic naming convention (ADR 0011) that Jikkou's name validation cannot express.

Pattern <pub|priv>.<domain>.<name>.<state|event|cdc|command>.v<n> is checked by Jikkou (the regex is JIKKOU_validation_default_topic_name_regex in infra/platys/config.yml).
Here, for every topic in every topics.yml below the given folder (default: domains):
  * the domain segment is the folder under domains/ the file lives in
  * pub topics are output ports (folder output-ports/) and every topic in output-ports/ is pub
  * state and cdc topics are compacted (cleanup.policy: compact), event and command topics are not
Standard library only. Usage: check-topics.py [root]
"""
import re
import sys
from pathlib import Path

SHAPE = re.compile(r"^(pub|priv)\.([a-z0-9-]+)\.([a-z0-9-]+)\.(state|event|cdc|command)\.v[0-9]+$")
NAME = re.compile(r"""name:\s*['"]?([^'",}\s]+)""")
POLICY = re.compile(r"cleanup\.policy:\s*['\"]?([a-z,]+)")


def topics(path):
    """(name, cleanup.policy or None) of every topic in a topics.yml; the files are simple enough for a line scan."""
    found, current = [], None
    for line in path.read_text().splitlines():
        code = line.split("#", 1)[0]
        if re.search(r"^\s*-\s*metadata:", code) or (current is None and "name:" in code):
            if current:
                found.append(current)
            m = NAME.search(code)
            current = [m.group(1), None] if m else None
        elif current and (m := POLICY.search(code)):
            current[1] = m.group(1)
    if current:
        found.append(current)
    return [tuple(t) for t in found]


def main(root):
    errors = []
    files = sorted(Path(root).rglob("topics.yml"))
    for f in files:
        parts = f.parts
        domain = parts[parts.index(root.name) + 1] if root.name in parts else None
        for name, policy in topics(f):
            m = SHAPE.match(name)
            if not m:
                errors.append(f"{f}: '{name}' does not follow <pub|priv>.<domain>.<name>.<kind>.v<n>")
                continue
            visibility, topic_domain, _, kind = m.groups()
            if topic_domain != domain:
                errors.append(f"{f}: '{name}' says domain '{topic_domain}' but the file is in domain '{domain}'")
            in_output_ports = "output-ports" in parts
            if visibility == "pub" and not in_output_ports:
                errors.append(f"{f}: '{name}' is pub but not an output port (pub topics belong in output-ports/)")
            if visibility == "priv" and in_output_ports:
                errors.append(f"{f}: '{name}' is in output-ports/ but priv (an output port is pub)")
            compacted = policy is not None and "compact" in policy
            if kind in ("state", "cdc") and not compacted:
                errors.append(f"{f}: '{name}' is of kind {kind}, so cleanup.policy must be compact")
            if kind in ("event", "command") and compacted:
                errors.append(f"{f}: '{name}' is of kind {kind}, so it must not be compacted")
    if errors:
        print("Topic naming convention violated:")
        print("\n".join("  " + e for e in errors))
        return 1
    print(f"   topic naming convention: {sum(len(topics(f)) for f in files)} topics in {len(files)} files, OK")
    return 0


if __name__ == "__main__":
    sys.exit(main(Path(sys.argv[1] if len(sys.argv) > 1 else "domains")))
