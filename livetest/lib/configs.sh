#!/usr/bin/env bash
#
# Shared loopback config generator for the livetest steps.
#
# Each interop step pairs a Python RNS peer (TCP server) with the Java port
# (TCP client) on 127.0.0.1 only. Generating the configs here keeps every step
# self-contained on a fresh clone and avoids committing runtime state.
#
# Usage (after defining HERE):
#   source "$HERE/../lib/configs.sh"
#   write_step_configs <step-number> "$PY_CONFIG" "$JAVA_CONFIG"
#
# The peer listens on port 42499 + <step-number>, i.e. step 11 -> 42510.

write_step_configs() {
    local n="$1" pdir="$2" jdir="$3"
    local port=$(( 42499 + n ))
    mkdir -p "$pdir" "$jdir"

    cat > "$pdir/config" <<EOF
# Python RNS peer for the step-$n interop test. Loopback only.
[reticulum]
  enable_transport = False
  share_instance = No
  panic_on_interface_error = No

[logging]
  loglevel = 4

[interfaces]
  [[Step$n TCP Server]]
    type = TCPServerInterface
    interface_enabled = True
    listen_ip = 127.0.0.1
    listen_port = $port
EOF

    cat > "$jdir/config.yml" <<EOF
# Java peer for the step-$n interop test. Connects to the Python
# RNS peer on loopback only; AutoInterface is disabled so the test is
# deterministic on hosts where link-local multicast is unavailable.
reticulum:
  enable_transport: false
  share_instance: false
  panic_on_interface_error: false
interfaces:
  "Default Interface":
    type: AutoInterface
    enabled: false
  "Step$n TCP Client":
    type: TCPClientInterface
    enabled: true
    target_host: 127.0.0.1
    target_port: $port
EOF
}
