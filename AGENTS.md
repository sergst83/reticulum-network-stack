# AGENTS.md

Single-module Maven library, Java 11 language level: a Java port of the Python
Reticulum protocol. Library version is 1.7.4; wire parity target is Python RNS
1.6.2. Entrypoint `io.reticulum.Reticulum`; `io.reticulum.Transport` is a
process-wide singleton (`Transport.getInstance()`). Runnable examples are in
`src/main/java/examples`; manual/test harnesses are in `src/test/java/examples`.

## Commands

- Build + test: `mvn clean install`
- Tests only: `mvn test`
- One class: `mvn -Dtest=ConstantParityTest test`
- One method: `mvn -Dtest='ConstantParityTest#reticulumConstants' test`
- Offline compile used by the live harnesses: `mvn -o -q test-compile`

No checkstyle/spotless/PMD/typecheck plugin is configured. Do not invent lint
commands. CI (`.github/workflows/maven-publish.yml`) runs only when a release is
created; there is no push/PR test gate, so verify locally.

## Build environment on this machine

- Default `java` is Temurin JDK 27 — the project DOES NOT build on it: javac
  dies with an internal `EndPosTable` error and Mockito's inline mock maker
  cannot instrument `Link` (78 test errors). Use JDK 21:
  `$HOME/.jdks/jdk-21.0.13.1+2/Contents/Home` (installed for this work).
- Maven 3.9.11 is cached by the wrapper, not on PATH:
  `$HOME/.m2/wrapper/dists/apache-maven-3.9.11/a2d47e15/bin/mvn`. Put both in
  `JAVA_HOME`/`PATH` before any mvn/javac call.
- Prefer `-o` (offline): dependencies are in `~/.m2`. Full `mvn test` after the
  PR #30 review fixes: 360 run / 0 failures / 0 errors / 4 skipped.
- Builds and commits are serialized: one `mvn` on the shared `target/` at a
  time,  commit by commit by explicit paths. The conversation/subagent rules
  live in the user-global `~/.config/opencode/AGENTS.md`, not in this file.

## Protocol parity (most important domain rule)

Protocol constants and timing formulas are pinned to the Python reference by
parity tests (`ConstantParityTest`, `ResourceConstantParityTest`,
`TransportTimeoutTest`, `ChannelTimingTest`, `TokenTest`, etc.). Changing a
constant, header layout, timeout, or token format without matching Python RNS
1.6.2 breaks interoperability. Java often stores times in milliseconds where
the reference uses seconds; the parity tests document the conversion.

`ConstantParityTest.transportConstants` encodes this release's stamp POLICY
default (generate stamps, do not enforce `STAMPS_ENABLED` true,
`STAMPS_ENFORCED` / `LR_STAMPS_ENFORCED` false). The flag storage is mutable
runtime policy; the wire math (costs, caps, layouts, 6300s
`UNUSED_PATH_LINGER`, 180s `REVERSE_TIMEOUT`, RTT guard ceil `60` / ceiling
`10 min`) stays stock and parity-pinned.

## Review-fix state on this branch (PR #30 head)

History carries the PR #30 review fixes on top of the original PR commits
(the AGENTS.md instruction-file experiments are NOT in history; they live
only in the user-global config):

- Blocker: `StorageOptions.defaults()` no longer enables MVStore recovery
  mode; a damaged `jreticulum.db` is quarantined (`.corrupt`) and the node
  starts with an empty store, as 1.7.1 did.
- Stamp policy flags are mutable (`TransportConstant` facade armed once from
  `StampConfig.resolve()` at Reticulum config load; precedence: compat env >
  `reticulum.stamps.*` properties > `stamps:` YAML map > release default
  generate-on/enforce-off; `RNS_STAMP_LEVEL` only lowers work).
- Stamp cost: shared bounded daemon pool in `io.reticulum.cryptography.Stamp`
  (shutdown via `Stamp.shutdownExecutor()` from the Reticulum exit path);
  path-request stamp off the inbound I/O thread (bounded wait when unenforced,
  full wait when enforced, wire layout unchanged); announce first-hit mines on
  the pool behind the per-destination cache; link-request stamped keys stay
  synchronous with a cost note in the Link constructor.
- Correctness: watchdog STALE send in try/catch; `Resource._rejected()`
  callbacks outside the monitor; RTT guard for mixed Java deployments
  (`Link.guardRttMillis`, `RTT_SECONDS_CEIL`/`RTT_MAX_MS`); Step12ReceiptClient
  receipt race closed in the harness (library untouched); `Response.ofValue`
  (handlers may return values, not only bytes) for LXMF; exitHandler
  periodic-job wait is `SHUTDOWN_PERIODIC_WAIT_MS` = 1s (was 5).
- Niceties: `LocalClientInterface` buffered socket read; `TCPServerInterface`
  shutdownEventLoopGroups synchronized; `REVERSE_TIMEOUT` comment corrected to
  1.6.x (value unchanged); Channel shutdown/runCallbacks already without the
  monitor inversion.
- Shared-instance listener fix (commit `32ed394`, supersedes the deferred
  "links through a shared instance stay PENDING" from external PR #32):
  `LocalServerInterface` binds the shared-instance listener to loopback only
  and keeps accepted sockets open (`getListenAddress()` exposes the bind
  address, `isLocalSharedInstance()` returns true); a server-accepted
  `LocalClientInterface` slot reports `isConnectedToSharedInstance() == false`
  and `isConnectedToSharedInstance()` is overridden so the shared-instance
  state actually reaches `Transport` (constructor-initiator slots stay true).
  `connect()` uses a fresh socket each time and closes the previous one;
  `reconnect()` no longer holds the monitor across its wait (atomic
  `reconnecting` guard), stops once detached, and reports reappeared after a
  successful reconnect; `teardown()` closes the socket so the reader loop
  ends; `Transport.isInitialized()` plus teardown guards keep interface
  teardown from throwing when the transport singleton is absent (unit tests).
- Livetest `step_shared_instance/run.sh` + `src/test/java/examples/StepSharedInstanceRegression.java`
  is the regression: a server-accepted `LocalClientInterface` over a closed
  socket driven through `processOutgoing` must not request process
  termination (fails if the accepted-slot flag regresses to `true`).
- Livetest step17 `run.sh` pins `stamps:` enforce on in the Java node configs
  so the enforcement test still exercises enforcement at the new default.

## Runtime artifacts — never commit

`new Reticulum(configDir)` creates `configDir`, `storage/`, and
`storage/resources/`; if `config.yml` is absent it copies the classpath
`reticulum.default.yml`. Running then writes `jreticulum.db` and
`resources/identity` (raw private keys).

- Examples hardcode config dirs under `src/main/resources/{example,
  reticulumclient, reticulumserver}`; tests/harnesses use paths under
  `src/test/resources/` (e.g. `announce`, `node1`, `node2`, `tcp_server_node`).
- Running code (and `mvn test`) dirties the source tree: untracked `storage/`,
  `resources/identity`, `jreticulum.db`, generated `config.yml`, and per-run
  dirs like `src/test/resources/tcp_server_node/storage`. `.gitignore` does
  not exclude these, so inspect `git status` and stage only intended files.
- `src/main/resources/reticulum.default.config` is an unused Python/ConfigObj
  leftover. The loaded config name is `config.yml`
  (`ReticulumConstant.CONFIG_FILE_NAME`); the template is `reticulum.default.yml`.
  Do not model new config work on the `.config` file.

## Embedding in a host process

`new Reticulum(configDir)` installs a JVM shutdown hook that detaches
interfaces and runs the exit handler. A host that owns the process lifecycle
(Android foreground service) passes `new Reticulum(configDir, false)` and
calls `stop()` instead: it removes the hook, detaches interfaces, persists
transport state and stops interface discovery, the shared scheduler and the
daemon stamp executor, without ending the process.

`CommonUtils.setProcessTerminationEnabled(false)` plus
`CommonUtils.setTerminationCallback(IntConsumer)` make `panic()` / `exit()`
report the requested exit code to the host instead of calling `System.exit`.
With the flag off, no code path ends the process (the direct `System.exit(255)`
calls in the TCP/backbone clients were removed in favour of `panic()`).

The node is a process-wide singleton: after `stop()` the same process must not
create another `Reticulum` instance — restart the process instead.

## Testing quirks

- JUnit 5 + Mockito. A plain `mvn test` constructs a real `Reticulum` in
  `LinkTest`'s `@BeforeAll` (even though its link test is `@Disabled`), binding
  TCP port 4242 and creating storage under `src/test/resources/tcp_server_node`.
  Keep that port free and prefer `-Dtest=...` for focused runs.
- Most `src/test/java/examples/*` classes are manual harnesses; several are
  `@Disabled`.
- `AutoInterfaceAnnounceTest` skips itself via `assumeTrue` when no multicast
  IPv6 interface is available.

## Livetest — wire compatibility verification

`livetest/` contains bash scripts that verify Java <-> Python RNS 1.6.2 wire
compatibility. Each step starts a Python reference server (from a local
checkout or cloned to /tmp) and runs a Java client, then checks the result.

Prerequisites: Python Reticulum at `$RNS_SRC` (default
`$HOME/workspace/reticulum/Reticulum`; override with `RNS_SRC=/path`).
Livetests write only to `livetest/**/.work/` and per-run `storage/`.

Stamps (RNS 1.6.2): `livetest/compat/sitecustomize.py` is on the PYTHONPATH
of every step and changes nothing by default, so a bare `./run.sh` checks the
Java port against the reference exactly as shipped. Two knobs:

- `RNS_STAMP_COMPAT=<non-zero>` disables the stamp machinery on both peers
  (Java reads `TransportConstant.STAMPS_COMPAT`). Unset or `0` means stock.
- `RNS_STAMP_LEVEL=<n>` keeps enforcement on but lowers every stamp difficulty
  to `n` (`TransportConstant.stampDifficulty`).

Coverage matrix: steps 1 (L-01/02 link+data), 3 (B-10 resources), 4 (R-01
request/response), 5 (N-02 TCP framing/MTU), 6 (E-03 ingress control), 7
(N-06 git-remote-rns; `transport/` is the Java hub multi-hop variant), 11
(C-01 StringMessage), 12 (P-02 receipts+RTT), 13 (P-04/05/06, D-01/02/03
encryption types), 14 (L-04/05/08 link lifecycle), 15 (C-03/04/07 channels),
16 (B-08/09 resource hash+cancel), 17 (E-05/07 stamp enforcement + multiple
instances, pinned to enforce-on config). No step 2/9/10 (coverage lives in 4
and `transport/`). All steps use `LocalInterface` and `127.0.0.1`.
`step_shared_instance` is the pure-Java shared-instance accepted-client
regression (no Python peer); run it with the same JDK21/maven PATH and
`RNS_SRC` is not needed.

Full `mvn test` after the shared-instance fix: 371 run / 0 failures / 0 errors
/ 4 skipped.

## Javadoc gate (how this branch was verified)

`mvn javadoc:javadoc` exits 0 with an empty warning stream in this pom (not a
real gate). The strict check used for the review fixes: direct
`javadoc -Xdoclint:all -sourcepath src/main/java -subpackages io.reticulum`
run on this tree and on a `master` worktree, per-file doclint message counts
diffed; zero new warnings from any touched file (the `awaitStamp` javadoc edit
removed three `IdentityKnownDestination` notes). Touch no doclint-failing
public/protected declaration without a javadoc.