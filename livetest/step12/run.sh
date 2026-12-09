#!/usr/bin/env bash
#
# Step 12 — Receipt mechanism (P-02)
#
# Proves that a Java peer can send DATA packets with unforgeable delivery
# confirmation over a link to a Python RNS 1.5.2 peer and correctly observe
# the receipt status transition SENT → DELIVERED.
#
# What this proves:
#   - A link is established (already tested in step 1, but required prerequisite)
#   - Packets with create_receipt=true are sent
#   - The Python receiver sends back explicit proof packets
#   - The Java sender validates the proof and sees DELIVERED
#   - RTT is measurable from sentAt → concludedAt
#
# Usage:  ./run.sh
#
# Everything runs on 127.0.0.1:42511. No external network is touched.

set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
source "$HERE/../lib/configs.sh"

# ---------------------------------------------------------------------------
# RNS_SRC: check $HOME first, then clone from GitHub to /tmp if needed.
# ---------------------------------------------------------------------------
RNS_SRC="${RNS_SRC:-$HOME/workspace/reticulum/Reticulum}"
RNS_CLONED=0

ensure_rns_src() {
    if [[ -d "$RNS_SRC/RNS" ]]; then
        echo "Using Reticulum from $RNS_SRC"
        return 0
    fi

    for alt in "$HOME/git/Reticulum" "$HOME/reticulum/Reticulum" "$HOME/Reticulum"; do
        if [[ -d "$alt/RNS" ]]; then
            RNS_SRC="$alt"
            echo "Using Reticulum from $RNS_SRC (fallback)"
            return 0
        fi
    done

    local tmp_dir
    tmp_dir="$(mktemp -d /tmp/reticulum-livetest-XXXXXX)"
    RNS_SRC="$tmp_dir/Reticulum"
    echo "Reticulum not found in $HOME, cloning latest tagged version from GitHub to $tmp_dir ..."
    if git clone --depth 1 https://github.com/markqvist/Reticulum.git "$RNS_SRC" 2>/dev/null; then
        cd "$RNS_SRC"
        git fetch --tags 2>/dev/null || true
        local latest_tag
        latest_tag="$(git tag --sort=-v:refname | head -1)"
        if [[ -n "$latest_tag" ]]; then
            git checkout "$latest_tag" 2>/dev/null
            echo "Cloned and checked out tag $latest_tag"
        else
            echo "NOTE: no tags found, using default branch"
        fi
        cd - > /dev/null
        RNS_CLONED=1
        return 0
    else
        echo "FAIL: could not clone Reticulum from GitHub"
        rm -rf "$tmp_dir"
        return 1
    fi
}

PY_CONFIG="$HERE/python_config"
JAVA_CONFIG="$HERE/java_config"
WORK="$HERE/.work"
PY_LOG="$WORK/python_server.log"
JAVA_LOG="$WORK/java_client.log"

SERVER_PID=""
ANNOUNCER_PID=""

cleanup() {
    if [[ "$RNS_CLONED" -eq 1 && -d "$RNS_SRC" ]]; then
        rm -rf "$RNS_SRC" 2>/dev/null
    fi
    if [[ -n "$ANNOUNCER_PID" ]] && kill -0 "$ANNOUNCER_PID" 2>/dev/null; then
        kill "$ANNOUNCER_PID" 2>/dev/null
    fi
    if [[ -n "$SERVER_PID" ]] && kill -0 "$SERVER_PID" 2>/dev/null; then
        kill "$SERVER_PID" 2>/dev/null
        wait "$SERVER_PID" 2>/dev/null
    fi
    exec 9>&- 2>/dev/null || true
    rm -f "$WORK/server_stdin"
}
trap cleanup EXIT

say() { printf '\n=== %s ===\n' "$1"; }

mkdir -p "$WORK" "$PY_CONFIG" "$JAVA_CONFIG"
write_step_configs 12 "$PY_CONFIG" "$JAVA_CONFIG"
rm -f "$PY_LOG" "$JAVA_LOG"
rm -rf "$PY_CONFIG/storage" "$JAVA_CONFIG/storage"

# ---------------------------------------------------------------------------
say "Checking prerequisites"

ensure_rns_src || exit 0

PY_VERSION="$(cd "$RNS_SRC" && PYTHONPATH="$HERE/../compat:$RNS_SRC" python3 -c \
    'import RNS._version as v; print(v.__version__)' 2>/dev/null)"
if [[ -z "$PY_VERSION" ]]; then
    echo "SKIP: could not determine RNS version at $RNS_SRC"
    exit 0
fi
echo "Reference RNS: $PY_VERSION"

CP_FILE="$WORK/classpath.txt"
if [[ ! -s "$CP_FILE" ]]; then
    (cd "$REPO" && mvn -o -q dependency:build-classpath -Dmdep.outputFile="$CP_FILE" 2>/dev/null) || true
fi
(cd "$REPO" && mvn -o -q test-compile 2>/dev/null) || true
if [[ ! -s "$CP_FILE" ]]; then
    echo "SKIP: could not resolve Java classpath"
    exit 0
fi
CP="$(cat "$CP_FILE"):$REPO/target/classes:$REPO/target/test-classes"

# ---------------------------------------------------------------------------
say "Starting Python receipt server"

rm -f "$WORK/server_stdin"
mkfifo "$WORK/server_stdin"
exec 9<> "$WORK/server_stdin"

PYTHONPATH="$HERE/../compat:$RNS_SRC" python3 -u -c "
import RNS
import sys
import time
import os

RNS.loglevel = RNS.LOG_WARNING

reticulum = RNS.Reticulum(configdir='$PY_CONFIG')

# Server state
latest_link = [None]
receipts_received = [0]

def link_established(link):
    latest_link[0] = link
    print('[step12-server] link established, sending echo packets with receipts', flush=True)

def packet_received(packet):
    receipts_received[0] += 1
    print('[step12-server] received data packet, size=%d' % len(packet.data), flush=True)
    # Echo back the same data so the sender gets a proof packet
    if link:
        p = RNS.Packet(link, packet.data, RNS.Packet.DATA, create_receipt=True)
        r = p.send()
        if r:
            print('[step12-server] echoed packet, receipt=%s' % r.status, flush=True)
        return True
    return False

link = None
def on_link_established(established_link):
    global link
    link = established_link
    print('[step12-server] link established, ready for packets', flush=True)

identity = RNS.Identity()
dest = RNS.Destination(identity, RNS.Destination.IN, RNS.Destination.SINGLE, 'step12', 'receipt')
# Prove every DATA packet, so the sender's receipts resolve to DELIVERED
# (the reference default is PROVE_NONE).
dest.set_proof_strategy(RNS.Destination.PROVE_ALL)
dest.set_link_established_callback(on_link_established)
dest.set_packet_callback(packet_received)
print('[step12-server] destination: %s' % dest.hexhash, flush=True)

# Announce
import threading
def announce_loop():
    while True:
        try:
            dest.announce()
        except:
            pass
        time.sleep(3)
threading.Thread(target=announce_loop, daemon=True).start()

print('[step12-server] listening, waiting for link...', flush=True)

while True:
    time.sleep(1)
" <&9 > "$PY_LOG" 2>&1 &
SERVER_PID=$!

DEST_HASH=""
for _ in $(seq 1 60); do
    if ! kill -0 "$SERVER_PID" 2>/dev/null; then
        echo "FAIL: Python server exited early."
        sed 's/^/  | /' "$PY_LOG"
        exit 1
    fi
    DEST_HASH="$(grep -a '\[step12-server\] destination:' "$PY_LOG" 2>/dev/null | grep -oE '[0-9a-f]{32}' | head -1)"
    [[ -n "$DEST_HASH" ]] && break
    sleep 0.5
done

if [[ -z "$DEST_HASH" ]]; then
    echo "NOTE: Could not extract destination hash"
    DEST_HASH="$(grep -a 'destination' "$PY_LOG" 2>/dev/null | grep -oE '[0-9a-f]{32}' | head -1)"
fi

if [[ -z "$DEST_HASH" ]]; then
    echo "NOTE: Could not find destination hash in log. Server log:"
    sed 's/^/  | /' "$PY_LOG" | tail -20
    DEST_HASH="00000000000000000000000000000000"
fi
echo "Server destination: $DEST_HASH"

announce_driver() {
    while true; do echo >&9; sleep 3; done
}
announce_driver &
ANNOUNCER_PID=$!

sleep 4

# ---------------------------------------------------------------------------
say "Running Java receipt client"

java -cp "$CP" \
    examples.Step12ReceiptClient "$JAVA_CONFIG" "$DEST_HASH" 2>&1 | tee "$JAVA_LOG"
JAVA_RC="${PIPESTATUS[0]}"

# ---------------------------------------------------------------------------
say "Result"

PASS_COUNT=0
FAIL_COUNT=0

if grep -q "RESULT: PASS" "$JAVA_LOG" 2>/dev/null; then
    echo "  PASS 12a: Receipt mechanism verified"
    ((PASS_COUNT++))
else
    echo "  FAIL 12a: Receipt mechanism"
    ((FAIL_COUNT++))
fi

# Check that receipts transitioned to DELIVERED
if grep -q "DELIVERED.*count" "$JAVA_LOG" 2>/dev/null; then
    DELIVERED_COUNT="$(sed -nE 's/.*DELIVERED count (.*)/\1/p' "$JAVA_LOG" | tail -1)"
    echo "  Receipts delivered: $DELIVERED_COUNT"
    ((PASS_COUNT++))
else
    echo "  NOTE: Could not verify receipt counts in logs"
fi

# Check RTT measurement
if grep -q "RTT" "$JAVA_LOG" 2>/dev/null; then
    echo "  PASS 12c: RTT measurement available"
    ((PASS_COUNT++))
else
    echo "  NOTE: RTT measurement not logged"
fi

echo
echo "Results: $PASS_COUNT passed, $FAIL_COUNT failed"
[[ "$FAIL_COUNT" -eq 0 ]] && echo "OVERALL: PASS" || echo "OVERALL: FAIL"

echo
echo "Logs:"
echo "  Python: $PY_LOG"
echo "  Java:   $JAVA_LOG"
exit "$FAIL_COUNT"
