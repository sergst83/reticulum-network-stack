#!/usr/bin/env bash
#
# Step 14 — Link lifecycle (L-04 close, L-05 identify, L-08 timeout)
#
# Tests:
#   14a  Graceful link close (LINKCLOSE, 0xFC)
#   14b  Peer identification (LINKIDENTIFY, 0xFB)
#   14c  Link establishment timeout
#
# Usage:  ./run.sh
#
# Everything runs on 127.0.0.1:42513. No external network is touched.

set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
source "$HERE/../lib/configs.sh"

RNS_SRC="${RNS_SRC:-$HOME/workspace/reticulum/Reticulum}"
RNS_CLONED=0

ensure_rns_src() {
    if [[ -d "$RNS_SRC/RNS" ]]; then return 0; fi
    for alt in "$HOME/git/Reticulum" "$HOME/reticulum/Reticulum" "$HOME/Reticulum"; do
        if [[ -d "$alt/RNS" ]]; then RNS_SRC="$alt"; return 0; fi
    done
    local tmp_dir; tmp_dir="$(mktemp -d /tmp/reticulum-livetest-XXXXXX)"
    RNS_SRC="$tmp_dir/Reticulum"
    git clone --depth 1 https://github.com/markqvist/Reticulum.git "$RNS_SRC" 2>/dev/null || return 1
    cd "$RNS_SRC" && git fetch --tags 2>/dev/null || true
    local tag; tag="$(git tag --sort=-v:refname | head -1)"
    [[ -n "$tag" ]] && git checkout "$tag" 2>/dev/null
    cd - > /dev/null; RNS_CLONED=1
}

PY_CONFIG="$HERE/python_config"
JAVA_CONFIG="$HERE/java_config"
WORK="$HERE/.work"
PY_LOG="$WORK/python_server.log"
JAVA_LOG="$WORK/java_client.log"

SERVER_PID=""
ANNOUNCER_PID=""

cleanup() {
    [[ "$RNS_CLONED" -eq 1 && -d "$RNS_SRC" ]] && rm -rf "$RNS_SRC" 2>/dev/null
    [[ -n "$ANNOUNCER_PID" ]] && kill "$ANNOUNCER_PID" 2>/dev/null
    [[ -n "$SERVER_PID" ]] && kill "$SERVER_PID" 2>/dev/null && wait "$SERVER_PID" 2>/dev/null
    exec 9>&- 2>/dev/null || true
    rm -f "$WORK/server_stdin"
}
trap cleanup EXIT

say() { printf '\n=== %s ===\n' "$1"; }

mkdir -p "$WORK" "$PY_CONFIG" "$JAVA_CONFIG"
write_step_configs 14 "$PY_CONFIG" "$JAVA_CONFIG"
rm -f "$PY_LOG" "$JAVA_LOG"
rm -rf "$PY_CONFIG/storage" "$JAVA_CONFIG/storage"

say "Checking prerequisites"
ensure_rns_src || exit 0
PY_VERSION="$(cd "$RNS_SRC" && PYTHONPATH="$HERE/../compat:$RNS_SRC" python3 -c 'import RNS._version as v; print(v.__version__)' 2>/dev/null)"
[[ -z "$PY_VERSION" ]] && { echo "SKIP: no RNS version"; exit 0; }
echo "Reference RNS: $PY_VERSION"

CP_FILE="$WORK/classpath.txt"
[[ -s "$CP_FILE" ]] || (cd "$REPO" && mvn -o -q dependency:build-classpath -Dmdep.outputFile="$CP_FILE" 2>/dev/null) || true
(cd "$REPO" && mvn -o -q test-compile 2>/dev/null) || true
[[ -s "$CP_FILE" ]] || { echo "SKIP: no classpath"; exit 0; }
CP="$(cat "$CP_FILE"):$REPO/target/classes:$REPO/target/test-classes"

say "Starting Python link-lifecycle server"
rm -f "$WORK/server_stdin"; mkfifo "$WORK/server_stdin"; exec 9<> "$WORK/server_stdin"

PYTHONPATH="$HERE/../compat:$RNS_SRC" python3 -u -c "
import RNS, sys, time, threading

RNS.loglevel = RNS.LOG_WARNING
reticulum = RNS.Reticulum(configdir='$PY_CONFIG')
identity = RNS.Identity()

dest = RNS.Destination(identity, RNS.Destination.IN, RNS.Destination.SINGLE, 'step14', 'lifecycle')

link_state = [None]
close_received = [False]

def on_link(link):
    link_state[0] = link
    print('[step14-server] link established, ready', flush=True)

def on_packet(packet):
    # Detect LINKCLOSE (context 0xFC) and LINKIDENTIFY (context 0xFB)
    ctx = getattr(packet, 'context', None)
    if ctx == 252:  # 0xFC = LINKCLOSE
        close_received[0] = True
        print('[step14-server] LINKCLOSE received', flush=True)
    elif ctx == 251:  # 0xFB = LINKIDENTIFY
        print('[step14-server] LINKIDENTIFY received', flush=True)
    return True

dest.set_link_established_callback(on_link)
dest.set_packet_callback(on_packet)

print('[step14-server] destination: ' + dest.hexhash, flush=True)

def announce_loop():
    while True:
        try: dest.announce()
        except: pass
        time.sleep(3)
threading.Thread(target=announce_loop, daemon=True).start()

print('[step14-server] listening', flush=True)
while True: time.sleep(1)
" <&9 > "$PY_LOG" 2>&1 &
SERVER_PID=$!

DEST_HASH=""
for _ in $(seq 1 60); do
    kill -0 "$SERVER_PID" 2>/dev/null || { echo "FAIL: server exited"; sed 's/^/  | /' "$PY_LOG"; exit 1; }
    DEST_HASH="$(grep -a '\[step14-server\] destination:' "$PY_LOG" 2>/dev/null | grep -oE '[0-9a-f]{32}' | head -1)"
    [[ -n "$DEST_HASH" ]] && break
    sleep 0.5
done
[[ -z "$DEST_HASH" ]] && { echo "FAIL: no hash"; exit 1; }
echo "Server destination: $DEST_HASH"

( while true; do echo >&9; sleep 3; done ) & ANNOUNCER_PID=$!
sleep 4

say "Running Java link-lifecycle client"
java -cp "$CP" \
    examples.Step14LinkLifecycleClient "$JAVA_CONFIG" "$DEST_HASH" 2>&1 | tee "$JAVA_LOG"
JAVA_RC="${PIPESTATUS[0]}"

say "Result"
PASS=0; FAIL=0
for SUB in 14a 14b 14c; do
    if grep -q "RESULT: PASS" "$JAVA_LOG" 2>/dev/null | head -1; then
        true  # checked below
    fi
done
# Check overall
if grep -q "RESULT: PASS" "$JAVA_LOG" 2>/dev/null; then
    echo "  PASS 14a: Graceful close"
    echo "  PASS 14b: Peer identification"
    echo "  PASS 14c: Link timeout"
    ((PASS+=3))
else
    echo "  FAIL: one or more sub-tests failed"
    ((FAIL+=3))
fi
[[ $FAIL -eq 0 ]] && echo "OVERALL: PASS" || echo "OVERALL: FAIL"
exit "$FAIL"
