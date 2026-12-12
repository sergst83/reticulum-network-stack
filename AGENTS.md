# AGENTS.md

Single-module Maven library, Java 11 language level: a Java port of the Python Reticulum protocol. Library version is 1.7.1; wire parity target is Python RNS 1.6.2. Entrypoint `io.reticulum.Reticulum`; `io.reticulum.Transport` is a process-wide singleton (`Transport.getInstance()`). Runnable examples are in `src/main/java/examples`; manual/test harnesses are in `src/test/java/examples`.

## Commands

- Build + test: `mvn clean install`
- Tests only: `mvn test`
- One class: `mvn -Dtest=ConstantParityTest test`
- One method: `mvn -Dtest='ConstantParityTest#reticulumConstants' test`
- Offline compile used by the live harnesses: `mvn -o -q test-compile`

No checkstyle/spotless/PMD/typecheck plugin is configured. Do not invent lint commands. CI (`.github/workflows/maven-publish.yml`) runs only when a release is created; there is no push/PR test gate, so verify locally.

`mvn test` needs JDK 17/21. On JDK 25 (JetBrains JBR) Mockito's inline mock maker cannot instrument `Link` and 78 tests error out with `Could not modify all classes` — that is the environment, not the code.

## Embedding in a host process

`new Reticulum(configDir)` installs a JVM shutdown hook that detaches interfaces and runs the exit handler. A host that owns the process lifecycle (Android foreground service) passes `new Reticulum(configDir, false)` and calls `stop()` instead: it removes the hook, detaches interfaces, persists transport state and stops interface discovery and the shared scheduler, without ending the process.

`CommonUtils.setProcessTerminationEnabled(false)` plus `CommonUtils.setTerminationCallback(IntConsumer)` make `panic()` / `exit()` report the requested exit code to the host instead of calling `System.exit`. With the flag off, no code path ends the process (the direct `System.exit(255)` calls in the TCP/backbone clients were removed in favour of `panic()`).

The node is a process-wide singleton: after `stop()` the same process must not create another `Reticulum` instance — restart the process instead.

## Protocol parity (most important domain rule)

Protocol constants and timing formulas are pinned to the Python reference by parity tests (`ConstantParityTest`, `ResourceConstantParityTest`, `TransportTimeoutTest`, `ChannelTimingTest`, `TokenTest`, etc.). Changing a constant, header layout, timeout, or token format without matching Python RNS 1.6.2 breaks interoperability. Java often stores times in milliseconds where the reference uses seconds; the parity tests document the conversion.

## Runtime artifacts — never commit

`new Reticulum(configDir)` creates `configDir`, `storage/`, and `storage/resources/`; if `config.yml` is absent it copies the classpath `reticulum.default.yml`. Running then writes `jreticulum.db` and `resources/identity` (raw private keys).

- Examples hardcode config dirs under `src/main/resources/{example,reticulumclient,reticulumserver}`; tests/harnesses use paths under `src/test/resources/` (e.g. `announce`, `node1`, `node2`, `tcp_server_node`).
- Running code dirties the source tree: untracked `storage/`, `resources/identity`, `jreticulum.db`, and generated `config.yml` files. `.gitignore` does not exclude these, so inspect `git status` and stage only intended files.
- `src/main/resources/reticulum.default.config` is an unused Python/ConfigObj-style leftover. The loaded config name is `config.yml` (`ReticulumConstant.CONFIG_FILE_NAME`); the template is `reticulum.default.yml`. Do not model new config work on the `.config` file.

## Testing quirks

- JUnit 5 + Mockito. A plain `mvn test` constructs a real `Reticulum` in `LinkTest`'s `@BeforeAll` (even though its link test is `@Disabled`), binding TCP port 4242 and creating storage under `src/test/resources/tcp_server_node`. Keep that port free and prefer `-Dtest=...` for focused runs.
- Most `src/test/java/examples/*` classes are manual harnesses; several are `@Disabled`.
- `AutoInterfaceAnnounceTest` skips itself via `assumeTrue` when no multicast IPv6 interface is available.

## Livetest — wire compatibility verification

`livetest/` contains 14 bash scripts that verify Java ↔ Python RNS 1.6.2 wire compatibility. Each step starts a Python reference server (from a local checkout or cloned from GitHub) and runs a Java client, then checks the result.

**Prerequisites:** Python Reticulum at `$RNS_SRC` (default `$HOME/workspace/reticulum/Reticulum`; override with `RNS_SRC=/path`). If not found, the script clones the latest tag from GitHub to `/tmp`.

**Run a single step:**
```bash
cd livetest/step12 && ./run.sh
```

**Stamps (RNS 1.6.2).** Stock 1.6.2 enforces proof-of-work stamps on announces,
path requests and link requests. `livetest/compat/sitecustomize.py` is on the
`PYTHONPATH` of every step and changes nothing by default, so a bare
`./run.sh` checks the Java port against the reference exactly as shipped. Two
knobs exist:

- `RNS_STAMP_COMPAT=<non-zero>` disables the stamp machinery on both peers
  (Java reads the same variable via `TransportConstant.STAMP_COMPAT`), for
  bisecting pre-1.6 wire behaviour. Unset or `0` means stock 1.6.2.
- `RNS_STAMP_LEVEL=<n>` keeps enforcement on but lowers every stamp difficulty
  to `n` on both peers (`TransportConstant.stampDifficulty`). Step 6 sets this
  itself: a 20 announces/s flood cannot exist at stock difficulty, because the
  reference mines each announce for minutes.

At the stock difficulty the Python reference mines announce stamps on a single
core (~0.5 Mhash/s), so its first announce can take 1–3 minutes. The Java
livetest clients extend the path timeout automatically at stock difficulty and
honor `RNS_PATH_TIMEOUT_MS`; shell wrappers around path-waiting clients honor
`LIVETEST_JAVA_TIMEOUT`. The reference also cancels link-request stamp mining
after 15 s; because mining a link request means X25519 key generation (~1.4 ms
per candidate with RNS's pure-Python fallback), the shim raises that local
watchdog to 120 s when stamps are enabled. Neither adjustment touches the wire
format or the required stamp value.

**Coverage matrix:**

| Step | Spec | What it tests |
|------|------|---------------|
| 1 | L-01, L-02 | Link establishment + encrypted data round-trip |
| 3 | B-10 | Resource transfer (small, compressible, large, segmented) |
| 4 | R-01 | Bidirectional request/response (Java↔Python, file with metadata) |
| 5 | N-02 | TCP framing, MTU negotiation (16384, 2048, clamped) |
| 6 | E-03 | Ingress control / rate limiting (announce flood, hold+drain) |
| 7 | N-06 | git-remote-rns interop (clone, push, re-clone, concurrent requests) |
| transport | N-06 | Multi-hop routing through a Java transport hub (Hub→NodeA→NodeB, tunnel synthesis) |
| 11 | C-01 | StringMessage over Channel (register type, send, echo, verify) |
| 12 | P-02 | Receipt mechanism — SENT→DELIVERED transition, RTT measurement |
| 13 | P-04/05/06, D-01/02/03 | PLAIN / SINGLE / GROUP encryption types |
| 14 | L-04, L-05, L-08 | Link lifecycle — graceful close, peer identify, timeout |
| 15 | C-03, C-04, C-07 | Channel retry, flow control burst, 3-channel multiplexing |
| 16 | B-08, B-09 | Resource hash verification, transfer cancellation (RESOURCE_ICL) |
| 17 | E-05, E-07 | Stamp enforcement + multiple Reticulum instances |

Step numbers match the directory names, so the sequence is not contiguous: there is no step 2, 9 or 10 in this branch (step 2's request/response coverage lives in step 4; step 8's multi-hop coverage lives in `transport/`).

All steps use `LocalInterface` and `127.0.0.1` — no external network or hardware required.
