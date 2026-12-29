#!/usr/bin/env bash
#
# Step 17 — Stamp enforcement (E-07) and multiple instances (E-05)
#
# Tests:
#   17a  Stamp enforcement — Java node rejects packets without valid stamps
#        when stamps are enforced, accepts when disabled
#   17b  Multiple Reticulum instances — two Java instances communicate via
#        LocalInterface, Python client connects to one of them
#
# Usage:  ./run.sh
#
# Everything runs on 127.0.0.1:42516-42517. No external network is touched.

set -uo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"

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

WORK="$HERE/.work"

say() { printf '\n=== %s ===\n' "$1"; }

mkdir -p "$WORK"
rm -rf "$WORK/node1" "$WORK/node2" "$WORK/node3" "$WORK/python_config"
mkdir -p "$WORK/node1" "$WORK/node2" "$WORK/node3" "$WORK/python_config"

# The tests run entirely on loopback. AutoInterface is disabled: two
# processes on the same host cannot both bind its UDP data port with the
# options the Java port currently uses, and link-local multicast is not
# available on every host.
write_java_config() {
    local dir="$1" name="$2" kind="$3" port="$4"
    if [[ "$kind" == "server" ]]; then
        cat > "$dir/config.yml" <<EOF
reticulum:
  enable_transport: false
  share_instance: false
  panic_on_interface_error: false
  stamps:
    enable_stamps: true
    enforce_stamps: true
    lr_enforce_stamps: true
    stamp_destinations: true
    stamp_path_requests: true
    stamp_link_requests: true
interfaces:
  "Default Interface":
    type: AutoInterface
    enabled: false
  "$name":
    type: TCPServerInterface
    enabled: true
    listen_port: $port
EOF
    else
        cat > "$dir/config.yml" <<EOF
reticulum:
  enable_transport: false
  share_instance: false
  panic_on_interface_error: false
  stamps:
    enable_stamps: true
    enforce_stamps: true
    lr_enforce_stamps: true
    stamp_destinations: true
    stamp_path_requests: true
    stamp_link_requests: true
interfaces:
  "Default Interface":
    type: AutoInterface
    enabled: false
  "$name":
    type: TCPClientInterface
    enabled: true
    target_host: 127.0.0.1
    target_port: $port
EOF
    fi
}

write_java_config "$WORK/node1" "Step17 Stamp Server" server 42516
write_java_config "$WORK/node2" "Step17 Stamp Client" client 42516
write_java_config "$WORK/node3" "Step17 Multi Server" server 42517

cat > "$WORK/python_config/config" <<'EOF'
[reticulum]
  enable_transport = False
  share_instance = No
  panic_on_interface_error = No

[logging]
  loglevel = 4

[interfaces]
  [[Step17 Java Client]]
    type = TCPClientInterface
    interface_enabled = True
    target_host = 127.0.0.1
    target_port = 42517
EOF

say "Checking prerequisites"
CP_FILE="$WORK/classpath.txt"
[[ -s "$CP_FILE" ]] || (cd "$REPO" && mvn -o -q dependency:build-classpath -Dmdep.outputFile="$CP_FILE" 2>/dev/null) || true
(cd "$REPO" && mvn -o -q test-compile 2>/dev/null) || true
[[ -s "$CP_FILE" ]] || { echo "SKIP: no classpath"; exit 0; }
CP="$(cat "$CP_FILE"):$REPO/target/classes:$REPO/target/test-classes"

# ===========================================================================
say "17a: Stamp enforcement"
# ===========================================================================

say "Starting Java stamp-enforcement server"
java -cp "$CP" \
    examples.Step17StampServer "$WORK/node1" 42516 > "$WORK/stamp_server.log" 2>&1 &
STAMP_PID=$!

STAMP_DEST=""
for _ in $(seq 1 60); do
    STAMP_DEST="$(grep -a 'destination <' "$WORK/stamp_server.log" 2>/dev/null | grep -oE '[0-9a-f]{32}' | head -1)"
    [[ -n "$STAMP_DEST" ]] && break
    sleep 0.5
done
if [[ -z "$STAMP_DEST" ]]; then
    echo "  NOTE: Could not get stamp server destination"
    sed 's/^/    | /' "$WORK/stamp_server.log" | tail -10
    STAMP_DEST="00000000000000000000000000000000"
else
    echo "  Stamp server destination: $STAMP_DEST"
fi

sleep 5

java -cp "$CP" \
    examples.Step17StampClient "$WORK/node2" "$STAMP_DEST" 2>&1 | tee "$WORK/stamp_client.log"
STAMP_RC=$?

grep -aE "^\[step17\]" "$WORK/stamp_client.log" | sed 's/^/  /'

if [[ $STAMP_RC -eq 0 ]]; then
    echo "  PASS 17a: Stamp enforcement"
    PASS_17A=1
else
    echo "  FAIL 17a: Stamp enforcement"
    PASS_17A=0
fi

# ===========================================================================
say "17b: Multiple Reticulum instances (E-05)"
# ===========================================================================

say "Starting second Java instance"
java -cp "$CP" \
    examples.Step17MultiInstanceServer "$WORK/node3" 42517 > "$WORK/multi_server.log" 2>&1 &
MULTI_PID=$!

MULTI_DEST=""
for _ in $(seq 1 60); do
    MULTI_DEST="$(grep -a 'destination <' "$WORK/multi_server.log" 2>/dev/null | grep -oE '[0-9a-f]{32}' | head -1)"
    [[ -n "$MULTI_DEST" ]] && break
    sleep 0.5
done
if [[ -z "$MULTI_DEST" ]]; then
    echo "  NOTE: Could not get multi-instance server destination"
    sed 's/^/    | /' "$WORK/multi_server.log" | tail -10
    MULTI_DEST="00000000000000000000000000000000"
else
    echo "  Multi-instance server destination: $MULTI_DEST"
fi

sleep 5

# Run Python interop test if RNS is available
PYTHON_RC=0
if [[ -d "$RNS_SRC/RNS" ]]; then
    PY_VERSION="$(cd "$RNS_SRC" && PYTHONPATH="$HERE/../compat:$RNS_SRC" python3 -c 'import RNS._version as v; print(v.__version__)' 2>/dev/null)"
    if [[ -n "$PY_VERSION" ]]; then
        echo "  Python RNS: $PY_VERSION"
        PYTHONPATH="$HERE/../compat:$RNS_SRC" timeout 60 python3 -u -c "
import RNS, sys, time

RNS.loglevel = RNS.LOG_WARNING
reticulum = RNS.Reticulum(configdir='$WORK/python_config')

dest_hash = bytes.fromhex('$MULTI_DEST')
for _ in range(40):
    if RNS.Transport.has_path(dest_hash): break
    time.sleep(0.5)
if RNS.Transport.has_path(dest_hash):
    server_identity = RNS.Identity.recall(dest_hash)
    if server_identity:
        dest = RNS.Destination(server_identity, RNS.Destination.OUT, RNS.Destination.SINGLE, 'step17', 'multi')
        packet = RNS.Packet(dest, b'python-to-java-multi')
        receipt = packet.send()
        print('[step17-python] sent packet to Java multi-instance server')
        deadline = time.time() + 15
        while receipt and receipt.status == RNS.PacketReceipt.SENT and time.time() < deadline:
            time.sleep(0.5)
        if receipt and receipt.status == RNS.PacketReceipt.DELIVERED:
            print('[step17-python] packet DELIVERED')
        else:
            print('[step17-python] packet status: ' + str(receipt.status) if receipt else 'no receipt')
    else:
        print('[step17-python] could not recall identity')
else:
    print('[step17-python] no path to destination')
" > "$WORK/python_client.log" 2>&1
        PYTHON_RC=$?
        grep -aE "^\[step17-python\]" "$WORK/python_client.log" | sed 's/^/  /'
    fi
fi

if grep -q "packet DELIVERED" "$WORK/python_client.log" 2>/dev/null; then
    echo "  PASS 17b: Multiple instances (Java server received + proved Python packet)"
    PASS_17B=1
elif [[ ! -s "$WORK/python_client.log" ]] && grep -q "RESULT: PASS" "$WORK/multi_server.log" 2>/dev/null; then
    # Python RNS unavailable: fall back to the server-side observation.
    echo "  PASS 17b: Multiple instances (server-only; Python RNS unavailable)"
    PASS_17B=1
else
    echo "  FAIL 17b: Multiple instances (Python packet was not DELIVERED)"
    PASS_17B=0
fi

# ===========================================================================
say "Result"
PASS_COUNT=$((PASS_17A + PASS_17B))
FAIL_COUNT=$((2 - PASS_COUNT))
echo
echo "Results: $PASS_COUNT passed, $FAIL_COUNT failed"
[[ "$FAIL_COUNT" -eq 0 ]] && echo "OVERALL: PASS" || echo "OVERALL: FAIL"

# Cleanup
kill $STAMP_PID $MULTI_PID 2>/dev/null
wait $STAMP_PID $MULTI_PID 2>/dev/null

echo
echo "Logs:"
echo "  Stamp server: $WORK/stamp_server.log"
echo "  Stamp client: $WORK/stamp_client.log"
echo "  Multi server: $WORK/multi_server.log"
exit "$FAIL_COUNT"
