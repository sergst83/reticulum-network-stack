# PR #30 review fixes — release notes (1.7.x next)

Wire parity target stays Python RNS 1.6.2; this round closes the review on
PR #30. Test matrix after the fixes: unit suite green; livetest 13/14 steps
at `RNS_STAMP_LEVEL=8` and the step-12 receipt race fixed in the harness.

## 1. Blocker: a damaged store never saves again

`StorageOptions.defaults()` no longer enables MVStore recovery mode. The
previous default let H2 replace unreadable pages with empty ones instead of
throwing, so `openOrRecover()` never saw the damage: known-destination
indexes drifted from the data and every later save failed with
`UniqueConstraintException`; `Reticulum.exitHandler()` threw before
`Scheduler.shutdown()`. Defaults are now plaintext + compression, recovery
off — a corrupt `jreticulum.db` is quarantined (`.corrupt`) and the node
starts with an empty store, exactly as 1.7.1 did. A test pins the new
default. Operators who want the old "keep the readable records" behaviour
can still pass a one-off `StorageOptions` with recovery on and copy records
into a fresh store.

## 2. Mixed deployments: stamp policy is configurable now

The six stamp flags (`STAMPS_ENABLED`, `STAMPS_ENFORCED`, `LR_STAMPS_ENFORCED`,
`STAMP_DESTINATIONS`, `STAMP_PRS`, `STAMP_LRS`) stopped being static finals
set at class load. They are a mutable facade in `TransportConstant`, armed
once at node start by `Reticulum.initializeStampConfig()` with precedence:

1. `RNS_STAMP_COMPAT` / `reticulum.stamp.compat` non-zero → everything off
   together (livetest bisect hook, unchanged);
2. per-key system properties `reticulum.stamps.enable-stamps`,
   `reticulum.stamps.enforce-stamps`, `reticulum.stamps.lr-enforce-stamps`,
   `reticulum.stamps.stamp-destinations`, `reticulum.stamps.stamp-path-requests`;
3. the `stamps:` map of the YAML config (`reticulum.default.yml` carries the
   documented keys: `enable_stamps`, `enforce_stamps`, `lr_enforce_stamps`,
   `stamp_destinations`, `stamp_path_requests`);
4. this release's defaults: **generate stamps, do not enforce them**.

`RNS_STAMP_LEVEL` / `reticulum.stamp.level` still only lowers the work and
never touches the booleans; the compat hatch still turns generation and
enforcement off together.

Why the soft default: a stock-1.6.2 Java node drops unstamped announces, path
requests and link requests. Every node on the current release sends all three
unstamped, so hard enforcement is a one-way break (updated nodes stop hearing
older ones; older nodes still accept stamped traffic). Generate-only keeps
mixed 1.7.x / 1.6.x / Python-1.5.5 deployments talking while every node gets a
generator. Stock behaviour is one line: `stamps: enforce_stamps: true`
(and `lr_enforce_stamps: true` for link requests; livetest step 17 pins both
on in its own config so the enforcement test still tests enforcement).

## 3. Stamp generation cost

- `Stamp.findStamp()` no longer spawns up to eight fresh threads per call.
  Mining runs on a shared bounded daemon pool (`stamp-gen-pooled`, `min(8,
  availableProcessors)` threads, 128-slot queue, caller-runs saturation so a
  stamp is never lost to a full queue — the caller's own thread mines in that
  case, same as the old per-call threads). `Stamp.shutdownExecutor()` drains
  it from `Reticulum.exitHandler()` / `stop()`.
- Path-request stamps on transport nodes leave the inbound I/O thread: the
  generation is submitted to the pool and the I/O path waits. When
  enforcement is off the wait is bounded (250 ms) and the request goes out
  unstamped on timeout — wire layout and "cancel emission if generation
  fails" semantics are unchanged. When enforcement is on, the path request
  waits for the stamp, matching stock.
- Announce stamps keep the per-destination cache; the first computation for
  a destination runs on the pool, and concurrent waiters for the same
  destination collapse onto one in-flight computation via `stampLock` (the
  lock only serialises field access; pool workers never touch it). Callers
  still wait — the mining stack moved off them. Small-machine first-announce
  latency is documented here, not hidden.
- Link-request stamped X25519 keys stay synchronous in the `Link`
  constructor, as in the reference (the Python side also mines link-request
  stamps at request time); the constructor javadoc now notes the cost
  (~5.8k candidate keys at 12.5 bits on the constructing thread).

## 4. Correctness from the review

- **Watchdog STALE branch**: `teardownPacket.send()` is wrapped so a failing
  send cannot kill the watchdog before `status = CLOSED` / `linkClosed()`;
  the Channel gets shut down and the link never hangs in STALE.
- **`Resource._rejected()`**: the state transition and ring removal stay
  under the monitor; the user callback and `link.resourceConcluded()` run
  outside it, removing the monitor→`watchdogLock` ordering inversion with
  `Link.receive`/`Channel.shutdown()`.
- **RTT guard for mixed Java deployments**: the wire value is treated as
  milliseconds when it exceeds `LinkConstant.RTT_SECONDS_CEIL` (60 s —
  implausible as seconds, exactly what old-Java ms senders produce) and a
  hard ceiling `RTT_MAX_MS` (10 min) bounds corrupt values so request
  timeouts, the stale grace period and the watchdog sleep can never blow up.
  Unit cases in `LinkRttUnitParityTest`.
- **LXMF responses**: `Response.ofValue(Object)` packs any msgpack value
  (list, boolean, integer) unwrapped with the request id, exactly like
  Python's `umsgpack.packb([request_id, response])`; `Response.of(byte[])`
  keeps bin semantics; `Response.getData()` / `PackedResponse.getResponse()`
  widen to `Object`. Java LXMF offer/download interop with stock Python
  works both directions (was: Python received bytes `c3` instead of `True`
  and sync failed with error 195).
- **Step-12 harness race**: the delivery/timeout callbacks are registered
  before the receipt can be proven (no statement between `send()` and the
  callback write in either loop); the intermittent "DELIVERED but the
  callback never fired" is gone. Library untouched, as the reviewer asked.
- **`exitHandler` wait**: the in-flight periodic-job wait before the final
  persist is one second (was five), so hosts with their own shutdown budget
  (Qortal: five seconds) no longer lose the final persist. The constant
  (`SHUTDOWN_PERIODIC_WAIT_MS`) is documented.

## 5. Small things

- `LocalClientInterface.readLoop()` wraps the socket stream in a
  `BufferedInputStream` (was one byte per syscall on the unbuffered stream).
- `TCPServerInterface.shutdownEventLoopGroups()` check-then-null is
  `synchronized` (was called from the event-loop close listener and
  `detach()` — NPE race).
- `REVERSE_TIMEOUT` comment: 3 minutes come from Python RNS 1.6.x (1.5.5
  still used 8); value unchanged.
- `Channel.shutdown()` / `runCallbacks()` were already unsynchronised in
  this tree (both paths serialised by `lock`, no monitor→lock inversion).

## 6. Known, deliberately not changed

- Announce-stamp latency on very small machines: the first announce per
  destination can still take tens of seconds at stock difficulty; it now
  mines on the pool, the caller waits as before. Documented in section 3.
- When a stamp is present but does not validate (or validation is off), the
  stamp bytes stay at the end of `app_data` handed to announce handlers,
  and older Java receivers never strip them: 18 trailing bytes
  (0xC1 marker, flags, 14-byte stamp, 2-byte cost). Application developers
  parsing `app_data` themselves should expect them on mixed deployments.
- Livetest step 12: the race fix is in the harness; the library receipt
  path was not a regression (reproduced on library master code too).