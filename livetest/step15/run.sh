#!/usr/bin/env bash
#
# Step 15 — Channel API: retry (C-03), flow control (C-04), multiplexing (C-07)
#
# Usage:  ./run.sh
#
# Everything runs on 127.0.0.1:42514. No external network is touched.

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
write_step_configs 15 "$PY_CONFIG" "$JAVA_CONFIG"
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

say "Starting Python channel server"
rm -f "$WORK/server_stdin"; mkfifo "$WORK/server_stdin"; exec 9<> "$WORK/server_stdin"

PYTHONPATH="$HERE/../compat:$RNS_SRC" python3 -u -c "
import RNS, sys, time, threading, queue
from datetime import datetime
from RNS.vendor import umsgpack

RNS.loglevel = RNS.LOG_WARNING
reticulum = RNS.Reticulum(configdir='$PY_CONFIG')
identity = RNS.Identity()

# Mirrors Examples/Channel.py's StringMessage and the Java
# io.reticulum.message.StringMessage: MSGTYPE 0x0101, packed as
# (str payload, timestamp).
class StringMessage(RNS.MessageBase):
    MSGTYPE = 0x0101
    def __init__(self, data=None):
        self.data = data
        self.timestamp = datetime.now()
    def pack(self):
        return umsgpack.packb((self.data, self.timestamp))
    def unpack(self, raw):
        self.data, self.timestamp = umsgpack.unpackb(raw)

dest = RNS.Destination(identity, RNS.Destination.IN, RNS.Destination.SINGLE, 'step15', 'channel')

links = {}

def on_link(link):
    channel = link.get_channel()
    channel.register_message_type(StringMessage)
    send_q = queue.Queue()

    # Echo from a dedicated thread so the channel message callback never
    # blocks (a blocked callback stops consuming inbound packets and drops
    # them). Wait for window capacity before each send, as the reference
    # Channel.send() raises when the link is not ready.
    def sender():
        while True:
            data = send_q.get()
            deadline = time.time() + 15
            while not channel.is_ready_to_send() and time.time() < deadline:
                time.sleep(0.005)
            try:
                channel.send(StringMessage(data))
            except Exception as e:
                print('[step15-server] send error: %s' % str(e), flush=True)
    threading.Thread(target=sender, daemon=True).start()

    def on_message(message):
        if isinstance(message, StringMessage):
            print('[step15-server] channel message received: %s' % str(message.data), flush=True)
            send_q.put(message.data)
            return True
        return False
    channel.add_message_handler(on_message)
    links[link] = channel
    print('[step15-server] link established, ready', flush=True)

dest.set_link_established_callback(on_link)

print('[step15-server] destination: ' + dest.hexhash, flush=True)

def announce_loop():
    while True:
        try: dest.announce()
        except: pass
        time.sleep(3)
threading.Thread(target=announce_loop, daemon=True).start()

print('[step15-server] listening', flush=True)
while True: time.sleep(1)
" <&9 > "$PY_LOG" 2>&1 &
SERVER_PID=$!

DEST_HASH=""
for _ in $(seq 1 60); do
    kill -0 "$SERVER_PID" 2>/dev/null || { echo "FAIL: server exited"; sed 's/^/  | /' "$PY_LOG"; exit 1; }
    DEST_HASH="$(grep -a '\[step15-server\] destination:' "$PY_LOG" 2>/dev/null | grep -oE '[0-9a-f]{32}' | head -1)"
    [[ -n "$DEST_HASH" ]] && break
    sleep 0.5
done
[[ -z "$DEST_HASH" ]] && { echo "FAIL: no hash"; exit 1; }
echo "Server destination: $DEST_HASH"

( while true; do echo >&9; sleep 3; done ) & ANNOUNCER_PID=$!
sleep 4

say "Running Java channel client"
java -cp "$CP" \
    examples.Step15ChannelClient "$JAVA_CONFIG" "$DEST_HASH" 2>&1 | tee "$JAVA_LOG"
JAVA_RC="${PIPESTATUS[0]}"

say "Result"
PASS=0; FAIL=0
for SUB in 15a 15b 15c; do
    if grep -q "$SUB.*PASS" "$JAVA_LOG" 2>/dev/null; then
        echo "  PASS $SUB"
        ((PASS++))
    else
        echo "  FAIL $SUB"
        ((FAIL++))
    fi
done
[[ $FAIL -eq 0 ]] && echo "OVERALL: PASS" || echo "OVERALL: FAIL"
exit "$FAIL"
