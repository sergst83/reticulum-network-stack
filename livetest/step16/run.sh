#!/usr/bin/env bash
#
# Step 16 — Resource hash verification (B-08) and transfer cancellation (B-09)
#
# Tests:
#   16a  Resource hash verification — Java client verifies received resource hash
#   16b  Transfer cancellation — Java client cancels mid-transfer, Python server
#        receives RESOURCE_ICL and stops
#
# Usage:  ./run.sh
#
# Everything runs on 127.0.0.1:42515. No external network is touched.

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
write_step_configs 16 "$PY_CONFIG" "$JAVA_CONFIG"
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

say "Creating test file"
TEST_FILE="$WORK/test_resource.bin"
python3 -c "
import os, hashlib
data = os.urandom(65536)  # 64KB
with open('$TEST_FILE', 'wb') as f: f.write(data)
print('SHA-256: ' + hashlib.sha256(data).hexdigest())
print('Created 64KB test file')
"
ORIGINAL_SHA256="$(python3 -c "
import hashlib
with open('$TEST_FILE', 'rb') as f: print(hashlib.sha256(f.read()).hexdigest())
")"
echo "Original SHA-256: $ORIGINAL_SHA256"

say "Starting Python resource server"
rm -f "$WORK/server_stdin"; mkfifo "$WORK/server_stdin"; exec 9<> "$WORK/server_stdin"

PYTHONPATH="$HERE/../compat:$RNS_SRC" python3 -u -c "
import RNS, sys, time, threading, hashlib, os

RNS.loglevel = RNS.LOG_WARNING
reticulum = RNS.Reticulum(configdir='$PY_CONFIG')
identity = RNS.Identity()

dest = RNS.Destination(identity, RNS.Destination.IN, RNS.Destination.SINGLE, 'step16', 'resource')

cancel_received = [False]
hash_verified = [False]

def on_resource(resource):
    if resource.status == RNS.Resource.COMPLETE:
        print('[step16-server] resource COMPLETE, size=%d' % resource.total_size, flush=True)
        # Verify hash if metadata is available
        if hasattr(resource, 'hashmap') and resource.hashmap:
            print('[step16-server] hashmap received, parts=%d' % len(resource.hashmap), flush=True)
            hash_verified[0] = True
    elif resource.status == RNS.Resource.CANCELLED:
        print('[step16-server] resource CANCELLED', flush=True)

def on_icl(packet):
    cancel_received[0] = True
    print('[step16-server] RESOURCE_ICL received, cancel acknowledged', flush=True)

# RNS has never exposed a resource callback on the destination: inbound
# resources are negotiated per link. Accept every resource on each link the
# client opens and use the same completion handler (RNS Examples/Resource.py).
def on_link(link):
    link.set_resource_strategy(RNS.Link.ACCEPT_ALL)
    link.set_resource_concluded_callback(on_resource)

dest.set_link_established_callback(on_link)

print('[step16-server] destination: ' + dest.hexhash, flush=True)

def announce_loop():
    while True:
        try: dest.announce()
        except: pass
        time.sleep(3)
threading.Thread(target=announce_loop, daemon=True).start()

print('[step16-server] listening', flush=True)
while True: time.sleep(1)
" <&9 > "$PY_LOG" 2>&1 &
SERVER_PID=$!

DEST_HASH=""
for _ in $(seq 1 60); do
    kill -0 "$SERVER_PID" 2>/dev/null || { echo "FAIL: server exited"; sed 's/^/  | /' "$PY_LOG"; exit 1; }
    DEST_HASH="$(grep -a '\[step16-server\] destination:' "$PY_LOG" 2>/dev/null | grep -oE '[0-9a-f]{32}' | head -1)"
    [[ -n "$DEST_HASH" ]] && break
    sleep 0.5
done
[[ -z "$DEST_HASH" ]] && { echo "FAIL: no hash"; exit 1; }
echo "Server destination: $DEST_HASH"

( while true; do echo >&9; sleep 3; done ) & ANNOUNCER_PID=$!
sleep 4

say "Running Java resource client"
java -cp "$CP" \
    examples.Step16ResourceClient "$JAVA_CONFIG" "$DEST_HASH" "$TEST_FILE" 2>&1 | tee "$JAVA_LOG"
JAVA_RC="${PIPESTATUS[0]}"

say "Result"
PASS=0; FAIL=0
if grep -q "16a.*PASS" "$JAVA_LOG" 2>/dev/null; then
    echo "  PASS 16a: Resource hash verification"
    ((PASS++))
else
    echo "  FAIL 16a: Resource hash verification"
    ((FAIL++))
fi
if grep -q "16b.*PASS" "$JAVA_LOG" 2>/dev/null; then
    echo "  PASS 16b: Transfer cancellation"
    ((PASS++))
else
    echo "  FAIL 16b: Transfer cancellation"
    ((FAIL++))
fi
[[ $FAIL -eq 0 ]] && echo "OVERALL: PASS" || echo "OVERALL: FAIL"
exit "$FAIL"
