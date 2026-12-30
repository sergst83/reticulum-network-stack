#!/usr/bin/env bash
#
# Live regression for the shared-instance listener bug (share_instance: true).
#
# A node running as the shared instance used to listen on all addresses and
# close every accepted socket right after accept(). A plain TCP connect to its
# shared-instance port — no data needed — then made the node log "Permanently
# lost connection to local shared RNS instance. Exiting now." and die the next
# time it sent a packet (for example an announce).
#
# The harness (examples.StepSharedInstanceRegression) builds a
# server-accepted LocalClientInterface over a closed loopback socket and drives
# processOutgoing on it — the exact write-failure teardown path a plain
# connect+close from nc <node> 37428 exercises. Post-fix the accepted slot is
# not shared-instance state, so teardown does not request process termination;
# if the flag regresses to `true`, the exit path fires and the harness fails.
#
# Usage:  ./run.sh
#
# Pure Java: no Python reference peer is needed. Loopback only, fresh free
# port, no external network is touched.

set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"

WORK="$HERE/.work"
LOG="$WORK/harness.log"

mkdir -p "$WORK"
rm -f "$LOG"

# ---------------------------------------------------------------------------
say() { printf '\n=== %s ===\n' "$1"; }

# ---------------------------------------------------------------------------
say "Resolving Java classpath"

CP_FILE="$WORK/classpath.txt"
if [[ ! -s "$CP_FILE" ]]; then
    (cd "$REPO" && mvn -o -q dependency:build-classpath -Dmdep.outputFile="$CP_FILE") || {
        echo "FAIL: could not resolve the Java classpath"; exit 1; }
fi
(cd "$REPO" && mvn -o -q test-compile) || { echo "FAIL: Java test-compile failed"; exit 1; }
CP="$(cat "$CP_FILE"):$REPO/target/classes:$REPO/target/test-classes"

# ---------------------------------------------------------------------------
say "Running shared-instance regression harness"

java -cp "$CP" examples.StepSharedInstanceRegression 2>&1 | tee "$LOG"
RC="${PIPESTATUS[0]}"

# ---------------------------------------------------------------------------
say "Result"

if grep -aq "RESULT: PASS" "$LOG"; then
    echo "PASS — the accepted-client write failure did not end the shared-instance node."
    exit 0
elif [[ "$RC" -ne 0 ]] || grep -aq "RESULT: FAIL" "$LOG"; then
    echo "FAIL — see details above."
    echo
    echo "Reading the failure:"
    echo "  - reports shared-instance state -> the accepted slot regressed to shared-instance state (the bug)"
    echo "  - termination requested       -> the accepted-client write failure still ends the node (the bug)"
    echo
    echo "Log: $LOG"
    exit 1
else
    echo "FAIL — harness exited $RC without a RESULT marker."
    exit 1
fi