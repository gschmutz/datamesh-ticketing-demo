#!/bin/bash
# End-to-end test of the ticket advisor against the RUNNING stack (after ./deploy.sh):
#   legacy ticket -> ticket-state + device products -> advisor -> add-comment front door -> handler -> legacy ticket
# 1. a ticket with a device tag gets a comment with the device's status and error, written by device-advisor,
# 2. a ticket without a tag that mentions a printer gets the printer of the reporter's failed print job,
# 3. an unknown device tag is reported as such,
# 4. a further change to a commented ticket does not produce a second comment.
set -euo pipefail
LEGACY=${LEGACY:-http://localhost:28800}
SIM="$(dirname "$0")/../../../../legacy-systems/printmgmt/simulator/simulate.py"
PRINTER=PRT-2F-01
PERSONA=device-advisor

create() {  # title, reporter, [deviceTag]
  local tag=""; [ -n "${3:-}" ] && tag=",\"deviceTag\":\"$3\""
  curl -fsS -X POST "$LEGACY/api/tickets" -H 'Content-Type: application/json' \
    -d "{\"title\":\"$1\",\"priority\":\"MEDIUM\",\"reporter\":\"$2\"$tag}" | python3 -c 'import sys,json; print(json.load(sys.stdin)["id"])'
}
advice() {  # ticket id -> text of the persona's comments (empty when none), waits up to 90 s
  local out=""
  for i in $(seq 1 45); do
    out=$(curl -fsS "$LEGACY/api/tickets/$1" | python3 -c "
import sys,json
print('\n---\n'.join(c['text'] for c in json.load(sys.stdin)['comments'] if c['author']=='$PERSONA'))")
    [ -n "$out" ] && break
    sleep 2
  done
  echo "$out"
}
expect() {  # text, pattern, label
  echo "$1" | grep -q "$2" || { echo "FAIL: $3: no '$2' in:"; echo "$1"; exit 1; }
}

python3 "$SIM" reset >/dev/null
python3 "$SIM" jam --printer "$PRINTER" --user grace >/dev/null
echo "a paper jam on $PRINTER, with a failed job of grace; waiting for the data products to carry it"
sleep 10

# --- 1. device tag
T1=$(create "e2e advisor: cannot print" frank "$PRINTER")
C1=$(advice "$T1")
expect "$C1" "Status: ERROR, last error PAPER_JAM" "tagged ticket $T1"
expect "$C1" "paper jam" "tagged ticket $T1"
echo "OK  ticket $T1 (device tag): $(echo "$C1" | head -3 | tr '\n' '|')"

# --- 2. no tag: the printer of the reporter's failed job
T2=$(create "e2e advisor: my printer does not print" grace)
C2=$(advice "$T2")
expect "$C2" "No device tag" "inferred ticket $T2"
expect "$C2" "failed print job of the reporter was on $PRINTER" "inferred ticket $T2"
expect "$C2" "1 failed\|failed" "inferred ticket $T2"
echo "OK  ticket $T2 (no tag, printer inferred from the failed job)"

# --- 3. unknown tag
T3=$(create "e2e advisor: unknown device" frank "PRT-9F-99")
C3=$(advice "$T3")
expect "$C3" "not known in the device inventory" "unknown tag ticket $T3"
echo "OK  ticket $T3 (unknown device tag reported)"

# --- 4. once only: change the ticket and look again
curl -fsS -X PATCH "$LEGACY/api/tickets/$T1" -H 'Content-Type: application/json' -d '{"priority":"HIGH"}' >/dev/null
sleep 15
N=$(curl -fsS "$LEGACY/api/tickets/$T1" | python3 -c "import sys,json; print(sum(1 for c in json.load(sys.stdin)['comments'] if c['author']=='$PERSONA'))")
[ "$N" = "1" ] || { echo "FAIL: ticket $T1 has $N advisor comments after a change, expected 1"; exit 1; }
echo "OK  a further change of ticket $T1 produced no second comment"

python3 "$SIM" reset >/dev/null
