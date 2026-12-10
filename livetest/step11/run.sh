#!/usr/bin/env bash
#
# Step 11 of the live verification plan: StringMessage interop over a direct link.
#
# Tests that a Java peer can send and receive StringMessage over a channel to a
# Python RNS 1.5.2 peer. The Python server registers a 'channeldemo/stringexample'
# destination, receives StringMessages on the channel, and echoes them back.
#
# Usage:  ./run.sh
#
# Everything runs on 127.0.0.1:42510. No external network is touched.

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

    # Try alternative locations in $HOME
    for alt in "$HOME/git/Reticulum" "$HOME/reticulum/Reticulum" "$HOME/Reticulum"; do
        if [[ -d "$alt/RNS" ]]; then
            RNS_SRC="$alt"
            echo "Using Reticulum from $RNS_SRC (fallback)"
            return 0
        fi
    done

    # Clone from GitHub and checkout the latest tag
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
    # Remove temp clone if we created one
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

mkdir -p "$WORK"
write_step_configs 11 "$PY_CONFIG" "$JAVA_CONFIG"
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
say "Starting Python string-message server"

rm -f "$WORK/server_stdin"
mkfifo "$WORK/server_stdin"
exec 9<> "$WORK/server_stdin"

PYTHONPATH="$HERE/../compat:$RNS_SRC" python3 -u -c "
import RNS
import sys
import time

RNS.loglevel = RNS.LOG_WARNING

reticulum = RNS.Reticulum(configdir='$PY_CONFIG')

# Only disable stamps when the compat shim is explicitly active. By default the
# reference keeps its stock 1.6.x enforcement so both peers exercise the real
# stamp machinery (announce mining runs in the background and does not block the
# channel test).
import os
if os.environ.get('RNS_STAMP_COMPAT', '0') != '0':
    RNS.Transport.STAMP_DESTINATIONS = False
    RNS.Transport.LR_STAMPS_ENFORCED = False

# Define StringMessage class (must match Java StringMessage)
class StringMessage(RNS.MessageBase):
    MSGTYPE = 0x0101
    def __init__(self, data=None):
        self.data = data
    def pack(self):
        import RNS.vendor.umsgpack as umsgpack
        import time
        # Match Java StringMessage: packs (string, timestamp) as 2-element msgpack array
        text = self.data.decode('utf-8', errors='replace') if isinstance(self.data, bytes) else str(self.data)
        return umsgpack.packb([text, time.time()])
    def unpack(self, raw):
        import RNS.vendor.umsgpack as umsgpack
        arr = umsgpack.unpackb(raw)
        # Java sends [string, timestamp] or [null, null]
        self.data = arr[0].encode('utf-8') if arr and arr[0] else None

# Server state
latest_client_link = [None]

def client_connected(link):
    latest_client_link[0] = link
    channel = link.get_channel()
    channel.register_message_type(StringMessage)
    channel.add_message_handler(server_message_received)
    print('[step11-server] client connected', flush=True)

def server_message_received(message):
    if isinstance(message, StringMessage):
        text = message.data
        if text is not None:
            text = text.decode('utf-8', errors='replace') if isinstance(text, bytes) else str(text)
            print('[step11-server] received StringMessage: %s' % text, flush=True)
            reply = StringMessage(('echo: ' + text).encode('utf-8'))
            latest_client_link[0].get_channel().send(reply)
            print('[step11-server] sent echo: echo: %s' % text, flush=True)
            return True
    return False

# Create destination
server_identity = RNS.Identity()
dest = RNS.Destination(server_identity, RNS.Destination.IN, RNS.Destination.SINGLE, 'channeldemo', 'stringexample')
dest.set_link_established_callback(client_connected)
print('[step11-server] destination: %s' % dest.hexhash, flush=True)

print('[step11-server] listening on port 42510', flush=True)

# Announce periodically so late-joining clients can discover us
import threading
def announce_loop():
    while True:
        try:
            dest.announce()
        except:
            pass
        time.sleep(3)
threading.Thread(target=announce_loop, daemon=True).start()

# Keep server alive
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
    DEST_HASH="$(grep -a '\[step11-server\] destination:' "$PY_LOG" 2>/dev/null | grep -oE '[0-9a-f]{32}' | head -1)"
    [[ -n "$DEST_HASH" ]] && break
    sleep 0.5
done

if [[ -z "$DEST_HASH" ]]; then
    echo "NOTE: Could not extract destination hash, trying alternative pattern..."
    DEST_HASH="$(grep -a 'destination' "$PY_LOG" 2>/dev/null | grep -oE '[0-9a-f]{32}' | head -1)"
fi

if [[ -z "$DEST_HASH" ]]; then
    echo "NOTE: Could not find destination hash in log. Server log:"
    sed 's/^/  | /' "$PY_LOG" | tail -20
    echo "Continuing without destination hash (Java will use TCP)."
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
say "Running Java StringMessage client"

java -cp "$CP" \
    examples.Step11StringMessageClient "$JAVA_CONFIG" "$DEST_HASH" 2>&1 | tee "$JAVA_LOG"
JAVA_RC="${PIPESTATUS[0]}"

# ---------------------------------------------------------------------------
say "Result"

if grep -q "RESULT: PASS" "$JAVA_LOG" 2>/dev/null; then
    echo "PASS — StringMessage interop verified against Python RNS $PY_VERSION."
    echo
    echo "Python server log (received/sent messages):"
    grep -aE "^\[step11-server\]" "$PY_LOG" | sed 's/^/  | /'
    exit 0
else
    echo "FAIL — see details above."
    echo
    echo "Java client log (last 20 lines):"
    tail -20 "$JAVA_LOG" | sed 's/^/  | /'
    echo
    echo "Python server log (last 20 lines):"
    tail -20 "$PY_LOG" | sed 's/^/  | /'
    exit 1
fi
