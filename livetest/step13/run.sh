#!/usr/bin/env bash
#
# Step 13 — Destination encryption types (P-04/05/06, D-01/02/03)
#
# Tests PLAIN, SINGLE and GROUP destination types against Python RNS 1.5.2:
#   13a  PLAIN  — unencrypted, data crosses transparently
#   13b  SINGLE — ephemeral ECDH key per packet
#   13c  GROUP  — pre-shared key, same AES key for all packets
#
# Usage:  ./run.sh
#
# Everything runs on 127.0.0.1:42512. No external network is touched.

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
    git clone --depth 1 https://github.com/markqvist/Reticulum.git "$RNS_SRC" 2>/dev/null || { echo "FAIL: clone"; return 1; }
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
write_step_configs 13 "$PY_CONFIG" "$JAVA_CONFIG"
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

say "Starting Python encryption-type server"
rm -f "$WORK/server_stdin"; mkfifo "$WORK/server_stdin"; exec 9<> "$WORK/server_stdin"

PYTHONPATH="$HERE/../compat:$RNS_SRC" python3 -u -c "
import RNS, sys, time, threading

RNS.loglevel = RNS.LOG_WARNING
reticulum = RNS.Reticulum(configdir='$PY_CONFIG')
identity = RNS.Identity()

# PLAIN destinations hold no key material (RNS Destination.__init__ rejects an
# identity), and RNS only announces SINGLE destinations. PLAIN and GROUP
# traffic is therefore addressed directly, with the hashes and the GROUP key
# handed to the Java side out-of-band through the log below.
dest_plain  = RNS.Destination(None, RNS.Destination.IN, RNS.Destination.PLAIN,  'step13', 'plain')
dest_single = RNS.Destination(identity, RNS.Destination.IN, RNS.Destination.SINGLE, 'step13', 'single')
dest_group  = RNS.Destination(identity, RNS.Destination.IN, RNS.Destination.GROUP,  'step13', 'group')
dest_group.create_keys()

# Pre-agreed outbound destinations that the Java client also constructs, so
# the echoes come back without needing an announce/path for PLAIN or GROUP.
echo_plain = RNS.Destination(None, RNS.Destination.OUT, RNS.Destination.PLAIN, 'step13', 'plain-echo')
echo_group = RNS.Destination(identity, RNS.Destination.OUT, RNS.Destination.GROUP, 'step13', 'group-echo')
echo_group.load_private_key(dest_group.get_private_key())

def on_link(link):
    # Link DATA packets are only delivered to the *link* callback, not the
    # destination callback, so attach an echo handler here.
    def echo_link_packet(plaintext, packet):
        print('[step13-server] link received %d bytes' % (len(plaintext) if plaintext else 0), flush=True)
        RNS.Packet(link, plaintext).send()
        print('[step13-server] link echoed', flush=True)
    link.set_packet_callback(echo_link_packet)
    print('[step13-server] link established, ready', flush=True)

def echo_plain_packet(data, packet):
    print('[step13-server] plain received %d bytes' % (len(data) if data else 0), flush=True)
    RNS.Packet(echo_plain, data).send()
    print('[step13-server] plain echoed', flush=True)
    return True

def echo_group_packet(data, packet):
    print('[step13-server] group received %d bytes' % (len(data) if data else 0), flush=True)
    RNS.Packet(echo_group, data).send()
    print('[step13-server] group echoed', flush=True)
    return True

dest_single.set_link_established_callback(on_link)
# Prove incoming DATA packets so the client's receipt becomes DELIVERED.
dest_single.set_proof_strategy(RNS.Destination.PROVE_ALL)
dest_plain.set_packet_callback(echo_plain_packet)
dest_group.set_packet_callback(echo_group_packet)

print('[step13-server] plain:  ' + dest_plain.hexhash, flush=True)
print('[step13-server] single: ' + dest_single.hexhash, flush=True)
print('[step13-server] group:  ' + dest_group.hexhash, flush=True)
print('[step13-server] group_pub:  ' + identity.get_public_key().hex(), flush=True)
print('[step13-server] group_key:  ' + dest_group.get_private_key().hex(), flush=True)

def announce_loop():
    while True:
        try: dest_single.announce()
        except: pass
        time.sleep(3)
threading.Thread(target=announce_loop, daemon=True).start()

print('[step13-server] listening', flush=True)
while True: time.sleep(1)
" <&9 > "$PY_LOG" 2>&1 &
SERVER_PID=$!

HASH_PLAIN=""; HASH_SINGLE=""; HASH_GROUP=""; GROUP_PUB=""; GROUP_KEY=""
for _ in $(seq 1 60); do
    kill -0 "$SERVER_PID" 2>/dev/null || { echo "FAIL: server exited"; sed 's/^/  | /' "$PY_LOG"; exit 1; }
    HASH_PLAIN="$(sed -nE 's/.*\[step13-server\] plain:  *([0-9a-f]{32}).*/\1/p' "$PY_LOG" | head -1)"
    HASH_SINGLE="$(sed -nE 's/.*\[step13-server\] single: *([0-9a-f]{32}).*/\1/p' "$PY_LOG" | head -1)"
    HASH_GROUP="$(sed -nE 's/.*\[step13-server\] group:  *([0-9a-f]{32}).*/\1/p' "$PY_LOG" | head -1)"
    GROUP_PUB="$(sed -nE 's/.*\[step13-server\] group_pub:  *([0-9a-f]+).*/\1/p' "$PY_LOG" | head -1)"
    GROUP_KEY="$(sed -nE 's/.*\[step13-server\] group_key:  *([0-9a-f]+).*/\1/p' "$PY_LOG" | head -1)"
    [[ -n "$HASH_PLAIN" && -n "$HASH_SINGLE" && -n "$HASH_GROUP" && -n "$GROUP_PUB" && -n "$GROUP_KEY" ]] && break
    sleep 0.5
done
[[ -z "$HASH_PLAIN" || -z "$HASH_SINGLE" || -z "$HASH_GROUP" || -z "$GROUP_PUB" || -z "$GROUP_KEY" ]] && { echo "FAIL: no hashes/keys"; exit 1; }
echo "plain=$HASH_PLAIN single=$HASH_SINGLE group=$HASH_GROUP"

( while true; do echo >&9; sleep 3; done ) & ANNOUNCER_PID=$!
sleep 4

say "Running Java encryption-type client"
java -cp "$CP" \
    examples.Step13EncryptionClient "$JAVA_CONFIG" "$HASH_PLAIN" "$HASH_SINGLE" "$HASH_GROUP" "$GROUP_PUB" "$GROUP_KEY" 2>&1 | tee "$JAVA_LOG"
JAVA_RC="${PIPESTATUS[0]}"

say "Result"
PASS=0; FAIL=0
for TYPE in plain single group; do
    if grep -q "\[step13-$TYPE\].*RESULT: PASS" "$JAVA_LOG" 2>/dev/null; then
        echo "  PASS 13$TYPE: $TYPE destination"
        ((PASS++))
    else
        echo "  FAIL 13$TYPE: $TYPE destination"
        ((FAIL++))
    fi
done
[[ $FAIL -eq 0 ]] && echo "OVERALL: PASS" || echo "OVERALL: FAIL ($FAIL failed)"
exit "$FAIL"
