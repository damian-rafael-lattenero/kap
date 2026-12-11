# Changelog

All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/), and this project adheres to [Semantic Versioning](https://semver.org/).

## [6.1.0] - 2026-12-11 — local Maven only (not published to Maven Central)

The enforcement-and-proof release: the doctrine gains a cast rule, the durable
cell gains its read-and-replace, and the docs stop being prose that can drift.

- **`NoDowncast` detekt rule** (`kap-detekt-rules`) — flags every `as` / `as?`
  cast, main and test: a cast is a runtime assertion the compiler cannot check.
  The safe shapes are ADT dispatch, a typed parse at the boundary, and a typed
  accessor for a foreign hierarchy; upcasts need no syntax in Kotlin, so the
  rule costs nothing.
- **`Store.swap` — the atomic read-and-replace** (`kap-fs`): the queue-drain
  shape (read the box, leave it empty, answer what was taken) with one lock
  acquisition and no read/clear window; `update` keeps its "null = don't write"
  law.
- **Executable docs** — `docs/guide/executable-snippets.md`: every verified
  block is a compiled snippet, and `ExecutableDocsTest` refuses a doc that
  drifts from the code or from its pinned output (`timeout`, `race`,
  `traverse`, `zip`, `settled`, `traverse(concurrency)`, first slice).

The artifacts are installed to Maven Local for the fleet only; Maven Central
publication stays blocked until the monthly size limit resets (2027-01-01).

## [6.0.0] - unreleased, local Maven only (not published to Maven Central)

The type sweep: every scalar role in the public API is now a nominal value
class. Source-breaking by design, because a raw `String`, `Int`, `Duration` or
`Boolean` no longer compiles at the wrong call site. Behavior and the algebraic
laws are unchanged; the compiler now carries the roles.

The 6.0.0 artifacts are installed to Maven Local for the fleet only; Maven
Central publication waits for the monthly size limit to reset (2027-01-01).
This entry supersedes the unpublished 5.10.0 below and carries its `converge`
and `ProcessHandle.beats` changes too.

### Breaking

- **kap-core.** `Meter` takes `MetricName`; `Tags.of` takes `Pair<TagKey,
  TagValue>`, and `Tags.forEach`/`asMap` are typed; `MeterFailure.name` is
  `MetricName`. `traverse`/`sequence`/`traverseDiscard`/`sequenceDiscard` and
  their `Settled` forms, plus `Flow.mapKap`/`mapKapOrdered`, take `Concurrency`.
  `Kap.named`, `Kap.traced` and `TraceEvent` use `OperationName`.
  `timeout`/`timeoutAsFailure` take `Timeout`; `retry` takes
  `MaxAttempts`/`FixedDelay`/`Attempt`; `exponential` is
  `(FixedDelay) -> FixedDelay`; `TimedResult.duration` is `ElapsedTime`.
- **kap-resilience.** `CircuitBreaker` takes `MaxFailures`, `RetryAfter`,
  `SuccessThreshold` and `CircuitName`; the rejection carries
  `CircuitName`/`RemainingTime`. `RateLimiter` takes `PermitCount`/`RateWindow`.
  `Schedule` factories and `Decision.Continue` use `AttemptIndex`,
  `RepeatCount`, `Delay`, `MaxDelay`, `TimeBudget`, `BackoffFactor`,
  `JitterFactor` and `QuietWindow`; `RetryResult` uses `RepeatCount`/
  `TotalDelay`. `Process` and `Supervisor` take `ProcessName`, `ChildName`,
  `MaxRestarts`, `RestartDelay`, `HeartbeatInterval` and `RestartCount`;
  `RestartPolicy` takes `RestartDelay`/`MaxRestarts`; `DEFAULT_MAX_RESTARTS` is
  a `MaxRestarts` value; restart counters are `StateFlow<RestartCount>` and the
  supervisor map is keyed by `ChildName`.
- **kap-stream.** `Backpressure` capacities are `SlotCount`/`BufferCapacity`;
  `KapProcess` takes `MailboxName`/`ItemBudget`; `Progress` is `TotalItems`
  plus `ProgressState` (`Working`/`Quiet`); `mapKap`/`mapKapOrdered`/
  `flatMapKap` take `Concurrency`.
- **kap-arrow.** The bounded `traverseV`/`sequenceV` take `Concurrency`.
- **kap-fs.** `Flock.withLock` takes `LockDeadline`/`PollInterval`; `Heartbeat`
  uses `EpochMillis`/`StaleAfter`.
- **kap-ktor.** `cioClient` takes `RequestTimeout`/`SocketTimeout`/
  `ConnectTimeout`; the plugin registers breakers by `CircuitName`.
- **Behavior changes.** `HeartbeatInterval` rejects `Duration.INFINITE`; use
  `Duration.ZERO` to disable the heartbeat. A plugin-registered breaker now
  passes its registered name into the breaker, so rejections name it. Java
  source callers of value-class parameters see mangled method names.

### Migration

```kotlin
// before -> after
meter.increment("polls")                     -> meter.increment(MetricName("polls"))
Tags.of("lane" to "main")                     -> Tags.of(TagKey("lane") to TagValue("main"))
ids.traverse(4) { ... }                       -> ids.traverse(Concurrency(4)) { ... }
CircuitBreaker(5, 30.seconds)                 -> CircuitBreaker(MaxFailures(5), RetryAfter(30.seconds))
RateLimiter(30, 1.seconds)                    -> RateLimiter(PermitCount(30), RateWindow(1.seconds))
Schedule.times<Throwable>(3)                  -> Schedule.times<Throwable>(RepeatCount(3))
Schedule.exponential(100.milliseconds)        -> Schedule.exponential(Delay(100.milliseconds))
Schedule.debounce(3)                          -> Schedule.debounce(QuietWindow(3))
Backpressure.Buffer(64)                       -> Backpressure.Buffer(BufferCapacity.slots(64))
Progress(total = n, quiet = true)             -> Progress(TotalItems(n), ProgressState.Quiet)
.timeout(3.seconds)                           -> .timeout(Timeout(3.seconds))
Kap { ... }.retry(3)                          -> Kap { ... }.retry(MaxAttempts(3))
RestartPolicy.exponential(base = 1.seconds)   -> RestartPolicy.exponential(base = RestartDelay(1.seconds))
KapProcess("mailbox", ...)                    -> KapProcess(MailboxName("mailbox"), ...)
Flock.withLock(deadline = 5.seconds)          -> Flock.withLock(deadline = LockDeadline(5.seconds))
Heartbeat.isStale(olderThan = 1.minutes)      -> Heartbeat.isStale(olderThan = StaleAfter(1.minutes))
KapHttp.cioClient(requestTimeout = 2.seconds) -> KapHttp.cioClient(requestTimeout = RequestTimeout(2.seconds))
```

## [5.10.0] - unpublished (Maven Central monthly size limit; resets 2027-01-01)

### Added

- **`Kap.blocking` — the interruptible blocking edge** (kap-core, JVM). Wraps a
  blocking call (JDBC, sockets, NIO, blocking queues) in `runInterruptible`:
  cancelling the graph, or a `.timeout(...)` above it, now INTERRUPTS the
  blocked thread instead of leaving it busy until the call returns. The
  correct shape users were writing by hand as `withContext(Dispatchers.IO)`,
  which suspends the coroutine but not the call. Laws in `BlockingTest.kt`
  (the value flows; cancellation interrupts the blocked thread). Docs:
  `docs/guide/coroutines-traps.md`, trap 4.
- **`catchingResult` — the synchronous CE-safe catch** (kap-core). The twin of
  `catching` for ordinary blocks: an ordinary failure becomes a `Result` value,
  a `CancellationException` is rethrown. The primitive that replaces
  `runCatching` at plain call sites, where the laundering bug lived. Laws in
  `CatchingResultTest.kt`.
- **`evalSettled` — run and capture** (kap-core). The named shorthand for
  `settled().evalGraph()`: runs the graph HERE and answers its outcome as a
  `Result`; cancellation still propagates. The execution edge stays visible in
  the name. Laws in `CatchingResultTest.kt`.
- **Four new detekt rules** (kap-detekt-rules): `BlockingIoInSuspend`
  (`DriverManager`/`RandomAccessFile`/file streams inside suspend code →
  `Kap.blocking`), `HandRolledAtomicWrite` (`ATOMIC_MOVE`/`fd.sync` outside
  `kap.fs` → `AtomicFile`), `HandRolledTimeout` (`withTimeout` + a
  `TimeoutCancellationException` catch → `timeoutAsFailure`/`timeout`), and
  `RunBlockingInSuspend` (`runBlocking` inside a suspend function → move the
  bridge to the process edge). With `RunCatchingInSuspend` (5.6.0) they make
  the audit's traps mechanical. Tests: `BlockingIoInSuspendTest`,
  `HandRolledAtomicWriteTest`, `HandRolledTimeoutTest`,
  `RunBlockingInSuspendTest`; docs in `docs/detekt-rules.md`.
- **`kap.fs.Store<T>` — the durable cell** (kap-fs). One value at a path:
  `read()` answers the last whole generation or null, `update(f)` runs the
  read-modify-write under `Flock` and writes via `AtomicFile` (fsync + atomic
  replace), `null` from the transform means "don't write", and a corrupt file
  is a domain default the next update starts from. The pattern three repos
  hand-rolled (outbox, offsets, watchdogs) now has one home. Laws in
  `StoreTest.kt`.
- **`converge` — the lawful iteration primitive** (kap-core). A suspend-capable
  fold whose step decides whether the sequence continues: `Convergence.Next`
  carries the next state, `Convergence.Stop` ends the fold with the final one.
  The state travels through a conflated channel, so the fold is sequential,
  stack-safe and constant-memory for an unbounded number of steps. Every
  schedule-driven engine in KAP is this denotation now: retry, repeat, the
  process heartbeat, rate-limit admission and the stream poll sources. Laws in
  `ConvergeLawsTest.kt` and `LAWS.md` — `converge` laws.
- **`ProcessHandle.beats` — the heartbeat as events** (kap-resilience). The
  event companion of `heartbeatAge()`: one emission per beat (the first at
  start, then every `heartbeatEvery`), conflated like the beat itself, and
  empty when the heartbeat is disabled. Supervision surfaces and tests await a
  beat instead of polling the age — "is the process there" answered by an
  event, never a sleep-loop. Laws in `ProcessTest.kt` (one event per beat, no
  events with a disabled heartbeat) and the `process` section of the module
  docs.

### Changed

- **The process hooks may suspend** (kap-resilience, kap-stream).
  `Process`'s and `KapProcess.asProcess`'s `onRestart`/`onHeartbeat` are now
  `suspend` lambdas, so a blocking observer leaves the process loop's thread
  (`onHeartbeat = { Kap.blocking { touch(file) }.evalGraph() }`) instead of
  pinning it. Lambda call sites compile unchanged; a stored `() -> Unit` hook
  variable changes type. A suspending hook delays the next beat by its own
  duration. Rule in the KDoc and `docs/guide/coroutines-traps.md`.
- **`raceN` / `raceQuorum` stop reifying cancellation as a value**
  (kap-core, kap-resilience). Their racer wrapper now rethrows
  `CancellationException` and keeps ordinary failures as values, so a racer's
  own `withTimeout` reaches the race as a cancelled `Deferred` — terminal, as
  both KDocs always said. No public behavior change. `race` keeps its pinned
  hedge semantics (a racer's CE is a discardable failure, the other racer may
  win — `EdgeCaseStressTest`); its KDoc now says so explicitly and points at
  `settled` for per-racer budgets. Laws in `RaceTerminalCancellationTest.kt`.
- The hand-rolled waits are gone from every library and test source: CAS
  retries are `tailrec`, bounded races and quorum races recurse, the schedule
  engines are folds over `converge`, and the tests park on `awaitCancellation`
  or bounded sampling instead of sleep loops. (The detekt rule's own fixtures
  and the README's "raw problem" exhibit keep their intentional
  `while`/`Thread.sleep` samples.)

## [5.9.0] - 2026-12-01

### Added

- **`Behavior.modify` — the read-modify-write with a result** (kap-stream).
  The one `Ref`/`SyncCell` operation `Behavior` lacked: the transform receives
  the value it observed and answers the next value plus the caller's result; a
  concurrent writer forces a retry, so a result computed against a losing
  observation is discarded with it. It is what atomic cross-map decisions need
  (a registry whose answer names the entries it evicted), and it lets those
  holders move off `synchronized` monitors without losing atomicity. Laws in
  `BehaviorLawsTest.kt` (result semantics, observed-values-exactly-once,
  concurrent no-loss) and `LAWS.md` — `Behavior` laws.

## [5.8.0] - 2026-12-01

### Added

- **`Behavior` — the time-varying value** (kap-stream). The FRP Behavior is one
  current state, readable without suspension (`current`), writable without
  suspension (`set`, atomic `update`/`getAndUpdate` with the `Ref`/`SyncCell`
  contract), and observable as a `KapStream` of states (`updates()`: current
  first, then every distinct state, conflated). It is the lawful home of the
  "state that folds events" pattern the bots hand-roll as `MutableStateFlow`
  plus a mutex: the fold stays pure, the holder is a `Behavior`, and the stream
  is the fold's materialized accumulator. Laws in `BehaviorLawsTest.kt`
  (current-first, order, concurrent atomicity on real threads, distinct states,
  conflation without losing the last, local cancellation) and `LAWS.md` —
  `Behavior` laws.

## [5.7.0] - 2026-11-30

### Added

- **The stream algebra's missing half — `scan`, `merge` and `mapNotNullKap`**
  (kap-stream). `scan(initial, backpressure, operation)` is the running fold:
  N inputs produce N states, the seed is the accumulator and never an element,
  and every collection starts from it (cold). `merge(vararg streams)` /
  `a.merge(b)` is the readiness union: every element of every lane exactly
  once, each lane's own order kept, a failure fails the merge and cancels the
  siblings, cancellation fans out to every lane, and the merge introduces no
  backpressure of its own (each lane keeps its policies; the output's is the
  caller's). `mapNotNullKap { Kap<B?> }` is the decline: the fused `mapKap` +
  null drop, in upstream order, with a failing `Kap` still failing the stream.
  Laws in `KapStreamAlgebraLawsTest.kt` (property-checked left folds;
  union/order/empty/cancellation/sibling-failure; null drop/fusion) and
  `LAWS.md` — the stream algebra. Born from the bot's render spine, which
  re-wrapped raw Flow three times (`mapNotNull`, `merge`, `scan + drop(1)`)
  because these stages did not exist.

### Changed

- Binary-compat baselines extended (additions only).

## [5.6.0] - 2026-11-29

### Added

- **The error envelope — `bestEffort` + `recoverKinds`** (kap-core, kap-arrow).
  `Kap<A>.bestEffort(onSwallowed)` is the lawful swallow: every ordinary
  failure is reported then dropped (outcome `null`), cancellation rethrows by
  construction — the replacement for the `runCatching { }.onFailure { }`
  laces on heartbeats, cursor persists and best-effort sends.
  `Kap<A>.recoverKinds(classify)` classifies every failure into the caller's
  TOTAL sealed error ADT as `Either.Left` — the one combinator for the
  CE-rethrow-then-redact catch ladders every edge service hand-rolls. Both
  isolate their operand (the Isolation law); laws in `BestEffortLawsTest.kt`
  and `RecoverKindsLawsTest.kt` (cancellation never swallowed, never
  classified).
- **Fourth detekt rule `RunCatchingInSuspend`**: flags `runCatching` inside
  suspend code — the laundering trap ("runCatching used to launder it", the
  fleet audit's words). It caught four real sites in kap's own
  `KapMatchers.kt` on its first self-applied run; all converted to an
  explicit CE-armed `evalAsResult`.
- **`kap-fs`, a new JVM module of the fleet's durable file-state edges.**
  `AtomicFile` (pid-suffixed tmp + fsync + `ATOMIC_MOVE` — the tg-offset
  cursor and outbox shape that ended the truncated-write replays),
  `Heartbeat` (the mtime IS the clock — the hb-* family, silent-by-design
  beats, staleness against an injected now), `Flock` (cross-process
  tryLock whose WAIT is schedule algebra — `doWhile { busy } and
  spaced(poll).withMaxDuration(deadline)` — the deadline verdict typed as
  `FlockTimeoutException`, the per-process Mutex keeping the file lock a
  cross-process concern). Laws on real file locks under virtual time.
- **kap-ktor grows the HTTP client side.** `KapHttp.cioClient` makes all
  three bounds mandatory parameters — request, socket AND connect — because
  the request timeout does not cover the connect phase (the 17/11 incident:
  a dead route never expired and a daemon restarted hourly to escape it).
  `HttpClient.kapCall` turns one call into a `Kap`, so `retry`,
  `withCircuitBreaker` and `timeoutAsFailure` compose on the same value.
- **`RateLimiter`** (kap-resilience): admission as a lawful value, the
  Schedule lattice read backwards. A sealed ADT — `Window` (sliding-window
  log, FIFO fairness riding the fair Mutex, the token consumed AT grant so
  a retried call burns a token per attempt), `Unbounded` (the identity of
  `and`), `Never` (the annihilator of `and`, the identity of `or`) and the
  `and`/`or` composites, whose window bounds hold by absorption.
  `Kap<A>.rateLimited(limiter)` gates an effect; clock and wait edges are
  injected so the laws run under a fake clock with zero sleeps.
  `RateLimiterLawsTest.kt`: capacity, the four identities/annihilators as
  admission equivalence, FIFO.

### Changed

- Binary-compat baselines extended (additions only); `kap-fs` joins the
  published coordinates as `io.github.damian-rafael-lattenero:kap-fs`.

## [5.5.0] - 2026-11-17

### Added

- **The raise world — `Raise<E>` + `either { }` / `eitherSuspend { }`**
  (kap-arrow). Direct-style typed errors over Arrow's `Either<E, A>` with a
  single error channel: `bind`, `ensure`, `ensureNotNull` as members of
  `Raise`, the short-circuit riding a `ControlFlowException` (no stack trace,
  the error rides the exception — no mutable scope state). The CE law is
  structural: the builders only intercept their own control-flow exception, so
  `CancellationException` and bugs propagate untouched (the `runCatching` trap
  the fleet audit measured at seven sites is simply impossible in this DSL).
  Builder inference follows the `buildList` recipe (custom `@BuilderInference`
  meta-annotated with `ExperimentalTypeInference` + `callsInPlace` contracts).
  Laws in `RaiseTest.kt`; LAWS.md gains the Raise section. Companion to
  `validated { }` (the Kap world, NonEmptyList channel).
- **`kap-detekt-rules` wired into kap itself**: `detektPlugins` +
  `config/detekt/kap-rules.yml` + per-module baselines with written reasons —
  the doctrine gate self-applies (it caught 8 real sites on its first run).

### Changed

- **`CancellationArmBeforeCatchAll` scope narrowed**: it flags broad catches
  ONLY inside `suspend` functions. A non-suspend function cannot call suspend
  code, so a `CancellationException` cannot legally reach its catch arms — the
  audit measured six of seven flagged sites as synchronous file-IO borders
  (false positives). Mechanical catch-all detection stays for the suspend
  world, where the laundering trap lives. 14 rule tests.
- **Daemon headroom**: `org.gradle.jvmargs` in `gradle.properties`
  (`-Xmx3g -XX:MaxMetaspaceSize=1536m`) — Gradle's default 384 MB metaspace
  cap killed the daemon mid cold 12-module KMP build (measured 17/11).

## [5.4.0] - 2026-11-16

### Added

- **`Meter` — the observability SPI** (kap-core, commonMain). Four surfaces
  (`increment`, `record`, `gauge` read at scrape time, and call-shaped
  `time`/`timeSuspending` so the no-op runs the block bare with zero clock
  reads and zero allocations) plus an immutable ordered `Tags` value.
  `Meter.Noop` is the strict OFF; foreign implementations are wrapped once by
  `Meter.guarded` so a throwing meter can never break the measured code —
  failures are reported, the block's value and exception pass through
  untouched, a throwing gauge reads `NaN` instead of a fake zero, and
  `timeSuspending` records exactly once in `finally` while cancellation
  propagates. Laws in `MeterLawsTest`.
- **`kap-micrometer` — the Micrometer adapter** (new JVM module). A thin
  `MeterRegistry` implementation (Prometheus-friendly dot names, tags as
  dimensions); Micrometer never enters kap-core's dependencies. Docs at
  `docs/modules/kap-micrometer.md`.
- **Reusable law suites** (kap-kotest): `backpressureLaws` (a producer with a
  named `Backpressure`: exact strategies never drop, lossy drop only what
  they name, order preserved, no duplication) and `consumerLaws` (a bounded
  mailbox with one consumer: at-most-one handler, FIFO for exact strategies,
  failure isolation, per-item budget abandonment, cancellation never
  swallowed, honest drop accounting). A downstream project implements a tiny
  test harness and calls `.verify()` inside `runTest` — virtual time only.
  `KapStreamLawsTest` dogfoods `backpressureLaws` over the real stages.
- **`KapProcess` — the typed mailbox actor** (kap-stream). A bounded mailbox
  of an application ADT whose capacity/strategy is a named `Backpressure`
  value (`Suspend`, `Buffer(n)`, `Conflate`, `DropOldest(n)`, `DropLatest(n)`,
  `Latest(n)`), with a non-throwing `offer` that suspends exactly where the
  strategy says, lossy strategies that drop **and count** (`dropped:
  StateFlow<Long>`), a single sequential consumer (`consume`) with per-item
  failure isolation (`MailboxEvent.Failed`), a per-item time budget
  (`MailboxEvent.TimedOut`, cancellation never swallowed) and a full
  `Process` lifecycle (`asProcess`: normal completion on `close`, stop/scope
  cancellation never failures, restart on a fatal drain error, heartbeat
  while the drain runs). Ships with its six laws in `LAWS.md` and
  `KapProcessLawsTest`/`KapProcessTest` (property-checked, virtual time).
- **`Signal`/`Beat` — the hot wake-up primitive** (kap-resilience). One
  conflated pending wake with a non-suspending `send()` and a suspending
  `awaitOr(schedule: Schedule<Unit>)` that returns `Beat.Signalled` or
  `Beat.TimedOut` (no exception on the timeout path). Laws: a pending wake
  wakes immediately, silence waits exactly the schedule's delay, `N` sends
  collapse to one pending wake, cancellation propagates without losing a
  wake, one wake per await. Proven in `SignalLawsTest`/`SignalTest` under
  virtual time. It is the library form of the bot's `LiveHub.requestTick` /
  `awaitBeat` idiom.

## [5.3.0] - 2026-11-13

### Added

- **`kap-detekt-rules`: the CE-arm rule — `CancellationArmBeforeCatchAll`.**
  The audit's dominant systemic finding becomes a mechanical gate: a broad
  catch (`Exception` / `RuntimeException` / `Throwable`) that swallows
  cancellation — no earlier `catch (e: CancellationException) { throw e }`
  sibling, no inline `is CancellationException` rethrow (if or when/is-pattern
  arm), no unconditional rethrow — is flagged, pointing at the sibling-arm
  idiom. The consumers' audits fixed 35+ such sites by hand (14 bot, 15
  whatsdigest, 6 brain); the rule keeps them from coming back.
- **`kap-detekt-rules`: the RMW rule — `VolatileReadModifyWrite`.** A
  `@Volatile` property used as a read-modify-write accumulator (`x++`,
  `x += n`, `x = x + 1`, `x = f(x)`) races and loses writes — the audit law
  "@Volatile shared RMW cell is kap `Ref`, never `@Volatile`" as a gate.
  Single-writer flags and plain stores/reads are never flagged.
- **`CircuitBreaker` observability** (kap-resilience): `name` identity
  (default `"circuit"`), `observedState` — a read-only snapshot that reports
  HalfOpen once the window elapsed without admitting a probe, firing no
  `onStateChange` — and a rejection exception that carries its fields:
  `CircuitBreakerOpenException(name, state, remaining)` ("retry allowed in
  12.5s"). Both rejection paths (`protect` and `withCircuitBreaker`) build it
  under the breaker's mutex. Born from the bot's `TgBreaker` facade, which
  kept its own `openedMark` and house exception because kap's rejection said
  neither who nor for how long.

## [5.2.1] - 2026-11-08

### Fixed

- **`traverseSettled`/`sequenceSettled` now honor error-semantics Law 1**: a
  child's CancellationException (its own `timeout()`) rethrows instead of being
  captured into `Result.failure(CE)` — matching `Kap.settled()` exactly. The
  settled family now shares one `settledBody` implementation, and the
  timeout-fuzz property test that was missing from `CancellationPropertyTest`
  pins it. Found by the 2026-11-08 library self-audit.

### Changed

- `Process` heartbeat/restart observer hooks rethrow `CancellationException`
  before the `RuntimeException` swallow — the transparency law keeps swallowing
  hook failures; it never swallows the caller's cancellation (CE extends
  `RuntimeException` on the JVM).
- `raceN`/`race` KDoc states the cancellation edge: a racer's internal
  `withTimeout` is terminal for the whole race; `.settled()` that racer or
  time out the race itself.
- The readme-examples "raw problem" exhibit carries an explicit DO-NOT-COPY
  signpost (and is flagged by `kap-detekt-rules` — the module that audits its
  own repository's example).

## [5.2.0] - 2026-11-08

### Added

- **`kap-detekt-rules` PUBLISHED to Maven Central** — the kap doctrine as a
  mechanical gate. The module ships `KapRuleSetProvider` (rule set id `kap`)
  with the `ManualWaitLoop` rule: it flags busy-wait loops (`while(true)` with
  an internal `delay`, `do { } while(true)`, bare `Thread.sleep`-style waits)
  in kap-using code, pointing the author at the declarative replacements
  (`Schedule`, `Kap.repeat`, `KapStream`). Discovered via
  `META-INF/services/dev.detekt.api.RuleSetProvider`; the detekt API rides
  `compileOnly` — the jar never bundles the API it implements.

  ```kotlin
  dependencies {
      detektPlugins("io.github.damian-rafael-lattenero:kap-detekt-rules:5.2.0")
  }
  ```

  Born from the 2026-11-08 FP/concurrency audits of the three consumer repos
  (zcode-bot-kotlin, agent-brain, whatsdigest-kt): the audit's recurring
  finding was that the "no hand-rolled concurrency" law lived in review
  checklists and CI greps — this module is the definitive gate.
- Consumer README for the module (`kap-detekt-rules/README.md`) with the
  registration and config snippet.

### Notes

- All other modules are unchanged from 5.1.0 (re-published at 5.2.0 so the
  release carries one consistent version).

## [5.1.0] - 2026-11-04

### Added

- **`KapStream.pollUntilQuiet` + `Progress`** (kap-stream): the drain source —
  the lawful home of agent-brain's `drainUntilQuiet` (D3). It polls a
  `suspend () -> Progress` (`total` = what this poll handed over, `quiet` =
  the source has nothing left) on the schedule's cadence, emits **every report
  that found work** and completes when the schedule says `Done`; the quiet
  window is a policy value, not a counter in the loop:
  `Schedule.spaced<Progress>(50.milliseconds) and Schedule.debounce<Progress>(3) { it.quiet }`.
  Backpressure is an explicit parameter at the source stage (default
  `Suspend`, exact). Laws pinned in `KapStreamPollUntilQuietTest` under virtual
  time: work-only emission, quiet-driven termination (a transient empty poll
  does not end the drain; a budget is an explicit early stop), exact cadence,
  failure propagation, and the named-strategy drop behaviour.
- **`Schedule.debounce`** (kap-resilience): the quiet-window stop condition —
  the lawful home of the "drain until quiet" loop that agent-brain's
  `drainUntilQuiet` hand-rolled as an interim. `Schedule.debounce(n, isQuiet)`
  continues while fewer than `n` consecutive inputs report quiet and is `Done`
  once the window fills; `Schedule.debounce(n)` is the count shorthand (a poll
  that hands over nothing is quiet). Every `Continue` carries `ZERO`, so
  `cadence and debounce(n)` keeps the cadence's delays exactly
  (`max(d, 0) == d`) and stops with the window:
  `Kap { poll() }.repeat(Schedule.spaced<Int>(50.milliseconds) and Schedule.debounce(3))`.
  Laws pinned in `ScheduleDebounceLawsTest` (property-checked against an
  independent oracle): stop at the filled window, reset on work, delay
  neutrality, `debounce(0) ≡ never()`, `debounce(1) ≡ doUntil(isQuiet)`, plus
  the documented statefulness (one fresh instance per run).
- **`SyncCell` / `Ref.sync`** (kap-core): a non-suspending, thread-safe cell
  with the `Ref` value semantics — `get`, `set`, `update` (returns the new
  value), `getAndUpdate` (returns the previous one) and `modify` (general
  read-modify-write) — implemented as a lock-free atomic register
  (`AtomicReference` + compare-and-set: no coroutines, no lock). It exists for
  the SPIs that **cannot suspend** (`KapTracer.onEvent`, a listener, a shutdown
  hook), where `Ref`'s `Mutex` is unusable. Laws pinned in `SyncCellTest`
  (real threads, latches instead of sleeps): concurrent updates never lose a
  write, every previous value is handed out exactly once, a compare-and-set
  idiom claims its value exactly once, reads observe whole values, and a
  throwing transform leaves the cell untouched.
- **`Schedule.Decision` matchers** (kap-kotest): `shouldContinue(expectedDelay:
  Duration? = null)` (exact delay check, `null` accepts any) and `shouldStop()`
  (strict `Done`), with tests covering factories, semiring composition and the
  `Continue(INFINITE)` observational nuance (issue #14).
- **Friendly compile errors for `.with` mistakes** (kap-core): two
  `@Deprecated(level = ERROR)` guards on `Kap.with` — the plain-value slip
  (`.with(user)` instead of `.with { user }`) and a catch-all for arguments
  that are neither a `Kap` nor a suspend lambda — replace the cryptic
  `None of the following candidates is applicable … Kap<uninferred A>` with the
  fix in the message. Nothing that compiled before changes resolution
  (issue #19).
- **Dokka API reference on the site**: the docs deploy generates the aggregated
  API docs (`dokkaGenerate` → `/api/`), links them from the MkDocs nav and now
  also triggers on library source changes, so the reference tracks the code;
  the previous reference is preserved across deploys like the benchmark data
  (issue #20).

### Changed

- Full KDoc coverage of the kap-resilience public API (`@param`/`@return`/
  `@throws` where meaningful, `CircuitBreaker.State` documented, the six
  `KapLikeResilience` mirror extensions documented, the `ResourceZip` generator
  emits a KDoc per zip overload) — docs only, no signature or behavior change
  (issue #16).
- The Cookbook documents why interactive Kotlin Playground embeds are not
  shipped yet: the public compile server runs only bundled libraries
  (`kap-core` 4.2.0 from Maven Central does not resolve there, verified against
  the live API); the CDN embed + `data-server` pattern is documented for when
  that changes (issue #18).
- Docs cleanup: the stale root `blog-draft.md` was removed (the published post
  `docs/blog/posts/from-30-lines-to-12.md` supersedes it), and the `Ref` KDoc
  example now calls `counter.get().evalGraph()` — `get()` returns a `Kap<A>`,
  so the old `counter.get() == 2` comment was false.

## [5.0.0] - 2026-11-03

Milestone 5.0 of SPEC-5.0 ("streams, supervision, semiring, benchmarks") and
the 4.3 unlocks, which were never released on their own: this entry covers
both. The test count grew to 1188 across 87 suites in 7 modules + benchmarks,
and the benchmark suite to 144 JMH benchmarks.

### Added — 5.0: streams (`kap-stream`, new module)

- **`KapStream<A>`** (kap-stream): backpressured streams whose stages are
  `Kap`s. `KapStream.from(flow)` lifts a Flow (`asFlow()` is the escape hatch);
  `KapStream.emitted(kap).every(schedule)` is a polling source whose cadence —
  and stop condition, via the schedule's input — is a `Schedule` value.
- **Stages:** `mapKap(concurrency, backpressure)`, `filterKap(backpressure)`,
  `mapKapOrdered(concurrency, backpressure)` and `flatMapKap(concurrency,
  backpressure)` (merges inner streams). Backpressure is a **named value at
  every stage** and defaults to `Backpressure.Suspend`: exact, nothing is ever
  dropped.
- **Strategies:** `buffer(n)` (exact, decoupled), `conflate()`, `dropOldest(n)`,
  `dropLatest(n)`, `latest(n)` and `withBackpressure(Backpressure)`. The
  `Backpressure` type documents, per strategy, what it drops and what it
  **never** drops. Implemented as real channel boundaries, so the semantics
  are not subject to flow operator fusion.
- **Sinks:** `collectAsKap()` (finite streams) and `drainTo(channel)`, which
  suspends on the channel's own capacity and owns no lifecycle.
- **Laws** (`LAWS.md` — KapStream laws, property-tested under virtual time in
  `KapStreamLawsTest`): exact strategies never drop; lossy strategies drop
  only their documented victims; every strategy preserves order and never
  duplicates; `mapKapOrdered` preserves order for every concurrency;
  cancellation propagates through every channel boundary.

### Added — 5.0: supervision

- **`Supervisor(children, strategy, restartPolicy)`** (kap-resilience) with
  `Supervisor.child(name) { block }` named bodies and
  `SupervisionStrategy.OneForOne` / `AllForOne`. `startIn(scope)` returns a
  `SupervisorHandle` with `restarts: Map<String, StateFlow<Int>>`, `isAlive`,
  `stop()` (idempotent, never a failure) and `await()`; exhaustion fails the
  group with `SupervisorExhaustedException` (child name, restart count, last
  cause as `cause`). Backoff and the restart cap come from the existing
  `RestartPolicy`, so the convergence law holds by construction.
- **Supervisor laws** (`LAWS.md`): OneForOne isolation, AllForOne totality
  (simultaneous failures coalesce into one group restart), terminal success,
  stop/cancel never failures, honest exhaustion, honest liveness. Enforced by
  `SupervisorLawsTest` (property-checked) and `SupervisorTest`, all virtual
  time.

### Added — 5.0: the `Schedule` semiring

- **`Schedule.never()`** (always `Done`, additive identity / multiplicative
  annihilator) and **`Schedule.immediate()`** (always `Continue(ZERO)`,
  multiplicative identity; the same value as `forever()`, named for its
  algebraic role). `and` is documented as multiplication (delays merge with
  `max`) and `or` as addition (delays merge with `min`), with `Done` behaving
  as the delay `+∞` — which makes distributivity hold exactly.
- **Laws** (`LAWS.md`): associativity and commutativity of both operations,
  both identities, the annihilator, distributivity and idempotence —
  property-tested over a generated family of composed schedules in
  `ScheduleLawsTest`. `Schedule.decideAt(attempt, value)` exposes the decision
  a driver takes (a schedule is a value).

### Added — 5.0: benchmarks and docs

- **JMH stream suite** (`StreamBenchmark.kt`): map/filter/flatMap at
  n = 1,000,000 across raw Flow, KapStream with each strategy and RxJava 3
  (3.1.12, new dependency), plus two explanatory baselines (a suspend call per
  element; a `coroutineScope` per element). Not wired into CI.
  Measured 2026-11-03 on Apple M1 / Corretto 25.0.5 (1 fork, 2 warmup + 3
  measurement iterations x 1 s; exact command in the commit): map 4.7 ms raw
  vs 14.3 ms KapStream suspend (RxJava 2.1), filter 4.6 vs 11.2 (RxJava 1.3),
  flatMap 236 vs 241 (RxJava 57). The suspend default is **1.02x** raw Flow
  for flatMap and **1.39x** the equivalent suspend-call baseline for map; a
  trivial map/filter is 2.4-3.0x raw Flow because the per-element `Kap`
  allocation dominates a ~5 ns baseline. The SPEC target ("within 2x raw Flow
  for suspend stages") is met for flatMap (and its exact buffer, 1.28x) and
  documented as missed for trivial map/filter, with the honest comparator
  stated.
- New module page `docs/modules/kap-stream.md` (mkdocs nav included), a
  `Supervisor` section in the kap-resilience page, a `Ref` section in the
  kap-core page, and the new `Schedule` building blocks in the resilience page.

### Added — 4.3 unlocks (never published as 4.3; shipped here)

- **`CircuitBreaker`: `successThreshold` + `retryAfter`.** `retryAfter` is the
  open-state cooldown (the pre-4.3 `resetTimeout` name is a deprecated
  source-compatible alias, including a deprecated constructor overload); the
  circuit closes only after `successThreshold` consecutive successful HalfOpen
  probes, and a failed probe reopens it.
- **`Schedule.delays(array/list)`**: an explicit sequence of delays consumed in
  order, then `Done`; the array form exists because Kotlin forbids `vararg` of
  value-class types (`Duration`).
- **`Schedule.delayBy { }`**: Continue delays as a function of the input
  (longer waits for rate limits than for transient timeouts), with a negative
  delay failing fast.
- **`Ref<A>`** (kap-core): a typed atomic mutable reference (mutex-guarded
  `get`/`set`/`update`/`modify`, created with `Ref.of`) for shared state that
  does not need STM.
- **`kap-detekt-rules`: `ManualWaitLoop`**: a Detekt rule that flags
  hand-rolled wait loops (see `docs/detekt-rules.md`).

### Changed

- Sequential stream stages (`mapKap`/`mapKapOrdered` at concurrency 1,
  `filterKap`) run in one isolation scope per stage, not a `coroutineScope`
  per element: elements are strictly sequential, and the per-element scope was
  the dominant benchmark cost. Observable semantics are unchanged; a stage
  `Kap` with parallel children still fails the stream cleanly.
- README module table and stream docs, module pages, mkdocs nav and `LAWS.md`
  cover the new modules and laws; the numeric claims (1188 tests / 87 suites /
  144 benchmarks) are the ones `scripts/verify-claims.nu` checks.
- `kap-stream` joins the CI test matrix (`:kap-stream:jvmTest`) and the claims
  script's module list; the stream JMH suite is deliberately NOT in CI.

## [4.2.0] - 2026-10-29

Milestone 4.2 closes: `Process`, the supervised loop of SPEC-5.0, lands with
its laws. The design brief came from the bot's heal architecture (three
supervision layers earned through incidents) — heartbeat independence is the
codified lesson of the kill-loop incident where a beat that only fired at
cycle end read a healthy poller as dead.

### Added
- **`Process` (SPEC-5.0, milestone 4.2 first cut).** `Kap<A>.process(name, restart, heartbeatEvery, onRestart, onHeartbeat, timeSource)` (kap-resilience): a long-lived supervised computation. The body completing normally finishes the process; a failure restarts it after the policy's delay; exhausting the policy fails `await()` with `ProcessExhaustedException` (cause = the last failure). A `Process` is a lazy description; `startIn(scope)` interprets it as a child of the given scope — structured concurrency, no daemon escape — and returns a `ProcessHandle` with `stop()` (idempotent, never a failure), `await()`, `isAlive`, `restarts: StateFlow<Int>` and `heartbeatAge()`. The heartbeat beats at its own period while the process is alive, including mid-body and during restart delays (`Duration.ZERO` disables it). `stop()`/scope death never trigger a restart; observability callbacks are transparent by law.
- **`RestartPolicy`.** `constant(delay, maxRestarts)` and `exponential(base, factor, max, maxRestarts)` (default: 100 ms base, ×2, cap 8 restarts). The **convergence law** is enforced at construction: delays are strictly positive and the restart count is finite, so an instantly-failing body can never hot-loop. The private constructor means an unlawful policy cannot be expressed.
- **Process laws** in `LAWS.md` (convergence, terminal success, stop/cancel never failures, heartbeat independence, transparent observation), enforced by `ProcessTest` (virtual time) and `ProcessLawsTest` (property-checked, plus the bounded-restart law: an instantly-failing body runs exactly `maxRestarts + 1` times).

### Docs
- Module page (`docs/modules/kap-resilience.md`) gains the `process` section; README module table and dependency versions updated; test counts re-verified (1112 tests, 82 suites).

## [4.1.0] - 2026-10-28

Findings from the first external integration (agent-brain); the full analysis
with reproductions is `SPEC-4.1.0-agent-brain-findings.md`.

### Fixed
- **Isolation law (CONVERT/RETRY operators).** `settled`, `traverseSettled` (both overloads), `recover`, `recoverWith`, `orElse`, `firstSuccessOf`/`firstSuccess`, `catching`, core `retry`, resilience `retry`/`retryOrElse`/`retryWithResult` and `withCircuitBreaker` now run their operand inside its own `coroutineScope`. Before, a failing child of a nested parallel graph (`traverse`, `with`, `zip`) cancelled the operator's coroutine through structured concurrency and the exception escaped the operator unconverted. New law in `docs/design/error-semantics.md`; `IsolationLawsTest` and `IsolationResilienceTest` enforce it.
- **KSP: the plain `kap(::T)` entry was never generated for classes inside a package.** The signature pre-pass keyed classes by simple name while the lookup used the qualified name; only root-package fixtures matched, so every real project got `kap$BaseName`. Keys now agree; a packaged golden fixture guards it.
- **KSP: nested `@KapTypeSafe` classes generated code that did not compile** (the outer class was dropped from the reference). Classes are now referenced by their qualified name and generated declarations are named by the enclosing chain (`OuterInnerKap`); nested golden fixture added.
- `kap-ktor`: `ktor-server-status-pages` is a runtime dependency, so `kapExceptionHandlers()` works without the user adding it.
- `kap-kotest`: unused import.

### Added
- **Loops as policies (SPEC-5.0, milestone 4.2 first cut).** `Kap<A>.repeat(schedule)`, `repeatWhile`, `repeatUntil` (kap-resilience): run again while the `Schedule` says so, returning the last value; `retry` composes per iteration. `Kap.awaitUntil(every, upTo) { condition }`: poll until true or time runs out, as schedule algebra. `Kap.awaiting { resume, cancel -> }` (kap-core): lift a callback into a cancellable `Kap`. All proven under virtual time (`RepeatTest`).
- `Kap.isolated()` — the scope boundary as a public operator.
- `timeoutAsFailure(duration)` and `KapTimeoutException` — a timeout that `retry`/`recover`/`settled` can handle. `timeout(duration)` is documented as **not retryable** (it is a `CancellationException`).
- `Kap.of` and `Kap.empty` are companion **members** (no import needed); the old extensions are hidden but binary-compatible.
- `CircuitBreaker` public, mutex-taking API: `tryAcquire()`, `onSuccess()`, `onFailure()`, `protect { }` — guard code that is not a `Kap`.
- `KapLike` delegates so `@KapTypeSafe` chains can apply operators mid-way: `timeout(d, fallback)`, `timeoutAsFailure`, `orElse`, `isolated`, `traced`, `named`, `on` (core) and `retry` ×2, `retryOrElse`, `retryWithResult`, `withCircuitBreaker`, `timeoutRace` (resilience).
- `kap-ktor`: `KapPlugin`, an alias of the `Kap` plugin that does not collide with `kap.Kap`.

### Docs
- Module pages and quickstart point at 4.1.0; "Unreleased" warnings removed (everything is on Central since 4.0.0).
- `Flow.mapEffect`/`mapEffectOrdered` → the real names `mapKap`/`mapKapOrdered`; `evalGraph(MDCContext())` → `withContext(MDCContext()) { evalGraph() }`.
- README: imports note (`kap.KapTypeSafe`, not `kap.ksp.*`), race semantics ("first success wins"), retrying timeouts.
- CHANGELOG 4.0.0 claimed `shouldAttempt/recordSuccess/recordFailure` were public; they were internal. 4.1.0 ships the public API above instead.

## [4.0.0] - 2026-10-01

### Breaking (ABI)
- **`CircuitBreaker` internals removed from the ABI** — `mutex`, `state`, `failureCount`, `openedAt`, `setFailureCount`, `setOpenedAt`, `setState`, `transitionTo` are now `internal`. Public surface: `currentState`, `shouldAttempt`, `recordSuccess`, `recordFailure`, `maxFailures`, `resetTimeout`, `onStateChange`.
- **`PhaseBarrier` is now `internal`.** The public phase seam is `withPair` / `thenPair` / `asPhaseBarrier` — barrier-aware primitives that `with`/`then`/`withV`/`thenV` are built on.
- **`ValidatedScope` state removed from the ABI** — `shortCircuitErrors` and the constructor are internal; the scope exposes only `bind` / `bindV` / `call`.

### Deprecated (removal planned for 5.x)
- **Suspend-lambda `combine` (arity 2-9), `pair`, `triple`** — replaced by the Kap-based `zip`/`combine` family (arity up to 22) and the `kap(::T).with { }` DSL. Same semantics, one API.
- **Generic `@KapTypeSafe` entries**: use `kap<Double>(::Checkout2)` (canonical, mirrors `kap(::C)`) or the zero-arg `kapCheckout2<Double>()` fallback for shape-colliding declarations.

### Added
- **Generic `@KapTypeSafe`** — type-parameterized classes and functions generate lawful builders: free-variable generalization (each generated declaration quantifies exactly the type variables it spans), α-conversion of generated binders (`E`, `Rest` never collide with your names), bounds preserved, `kap<T>(::C)` canonical entry + `kapC<T>()` zero-arg fallback.
- **`thenValue` / `thenValueV` per-slot operators** in generated builders — sequential-without-barrier semantics now expressible in `@KapTypeSafe` chains; all generated operators are `infix`.
- **`withPair` / `thenPair` / `asPhaseBarrier`** — public phase primitives (the seam behind barrier gating).
- **Golden-file tests for the KSP processor** (self-processing via `kspTest`) — generator changes must now be intentional.
- **Real property-based laws**: arbitrary-function functor/applicative/monad laws, failure-path laws, phase-semantics properties, and the full validated-applicative law suite (`ValidatedLawsTest`).
- **detekt with type resolution** (commonMain via JVM classpath + per-target TR) — new violations fail CI; `!!`-free main sources.

### Fixed
- Build no longer depends on a private npm mirror (`kotlin-js-store/yarn.lock` regenerated against the public registry; `.npmrc` pins it).
- Class-vs-function entry collision in generated `kap(f)` (star-projection mismatch) — identical signatures now fall back to class-named entries.
- `ksp-demo`'s generic demo compiles against the final generic entry API.

### Infrastructure
- Claim verification (`scripts/verify-claims.sh` + CI job): every numeric claim in README/LAWS/docs is checked against the repo on every push. **1062 tests · 76 suites · 122 benchmarks.**
- Benchmark smoke-run flags (`-Pjmh.includes`), root `benchmarks` alias, `detektAll` CI gate, apiCheck CI job.

## [3.0.0] - 2026-05-14

### Breaking
- **Step-class API removed entirely.** `kapDsl(...)`, `.withX { }`, `.thenX { }`, `XxxStep0/Step1/...` are no longer generated. The single supported entry point is `kap(::T)` (or `kap${FunctionName}(::fn)` for functions with colliding signatures), which returns a **scoped wrapper `${T}Kap<F>`** with per-slot tag interfaces.
- **Infix verb renamed: `eq` → `from`.** Search-and-replace `eq` → `from` inside `.with { … }` / `.then { … }` blocks. Reads more naturally as prose: `.with { user from fetchUser() }`.
- **`.with(field eq Kap { ... })` parens form is now `.with(WrapperKap.field from Kap { ... })`** — the tag val lives on the wrapper's companion object so it's accessible outside the slot lambda.
- **Marker objects are no longer generated for `@KapTypeSafe` functions.** Use `kap(::functionName)` directly. If two `@KapTypeSafe` functions share the same `(params) -> return` signature, the processor falls back to `kap${FunctionName}(::fn)` to disambiguate.
- **`@KapTypeSafe(prefix = "...")` semantics narrowed** — `prefix` now only affects generated **file names and tag class names**, not call-site method or tag names. The call site is always `.with { paramName from value }` using the original parameter name.

### Added
- **Per-slot interfaces `${BaseName}${Field}Slot`** — the lambda receiver of `.with { … }` / `.then { … }` exposes exactly one tag (`fieldName: ${BaseName}${Field}Tag`). The IDE narrows autocomplete to that single member; typing any other field is a compile error citing the expected tag.
- **Companion mirrors of tag vals** — `${BaseName}Kap.field` is accessible from anywhere, enabling the parens form `.with(${BaseName}Kap.field from Kap { ... })` for Kap-decorated values without entering the slot lambda.
- **Infix `from` with `Kap<T>` overload** — `WrapperKap.field from Kap { ... }.timeout(…)` keeps combinators inside the graph instead of escaping via `.evalGraph()` per slot.
- **`.asKap` member property** — `${BaseName}Kap<F>.asKap: Kap<F>` (via `KapLike<F>`) unwraps the scoped wrapper to a plain `Kap<F>` for external APIs or type-annotation conformance.
- **Last slot returns `Kap<R>` directly** — when the curry has reduced to the final parameter, `.with { lastField from … }` / `.then { lastField from … }` return `Kap<ReturnType>` instead of the wrapper. Chains inside `andThen { kap(::X)… }`, `bracketCase use { … }`, or followed by kap-core operators (`.map`, `.recover`, `.timeout`, …) no longer need `.asKap` at the end.
- **`KapLike<F>` marker interface in kap-core** — generated wrappers implement it; kap-core ships delegate extensions (`.map`, `.recover`, `.recoverWith`, `.timeout`, `.settled`, `.memoize`, `.timed`, `.andThen`, `.evalGraph`) that delegate to `asKap`. The wrapper is operatively interchangeable with `Kap<F>` for all kap-core operators, without extending the `Kap` hierarchy and without K2 overload conflicts.
- **`kapV<E>(::T)` auto-emitted for every `@KapTypeSafe` class when kap-arrow is in the classpath** — generates `${T}ValidatedKap<E, F>` with slot-narrowed `.withV { field from validate() }` / `.thenV { field from … }` operators, sharing the same slot interfaces as `kap(::T)`. The infix `from` gets a third overload accepting `Either<NonEmptyList<E>, FieldType>`, emitted in a separate `${T}KapBuilderValidated.kt` file. Migration: `kapV<E, P1, …, Pn, R>(::T).withV { fn() }` → `@KapTypeSafe data class T(…); kapV<E>(::T).withV { field from fn() }`.

### Migration guide
```kotlin
// Before (2.x step-class)
kap(::CheckoutResult)
    .withUser { fetchUser() }
    .withCart { fetchCart() }
    .thenStock { validateStock() }
    .evalGraph()

// After (3.0 scoped wrapper)
kap(::CheckoutResult)
    .with { user from fetchUser() }
    .with { cart from fetchCart() }
    .then { stock from validateStock() }
    .evalGraph()

// Kap-decorated values: parens + companion-qualified tag
kap(::CheckoutResult)
    .with(CheckoutResultKap.user from Kap { fetchUser() }.timeout(2.seconds))
    .with { cart from fetchCart() }
    .evalGraph()

// Inside .andThen returning another kap(::X)... chain — end with .asKap
kap(::UserContext)
    .with { profile from fetchProfile() }
    .with { tier from fetchTier() }
    .andThen { ctx ->
        kap(::PersonalizedDashboard)
            .with { recs from fetchRecs(ctx.profile) }
            .with { promos from fetchPromos(ctx.tier) }
            .asKap                            // ← drop wrapper to Kap<…>
    }
    .evalGraph()
```

## [Unreleased]


## [2.7.0] - 2026-04-04

### Breaking
- **`executeGraph()` renamed to `evalGraph()`** — shorter, clearer. Search-and-replace: `executeGraph` → `evalGraph`

### Added
- **`timed { }` top-level shorthand** — like `settled { }`, wraps a call to return `TimedResult<A>` with wall-clock duration
- **Extension properties for opaque types** — KSP generates `val String.firstNameUser: UserFirstName` for fluent `kapTyped` usage
- **Blog post: "I Replaced 90 Lines of Coroutine Spaghetti with 35"** — visceral storytelling for r/Kotlin

### Changed
- **Progressive disclosure README** — rewritten with "The problem" → "Start simple" → "What if one call fails?" → "The full picture" narrative
- README uses `Kap { }` SAM syntax exclusively (no `.toKap()`)
- Added Spring Boot example to "Works with your stack"
- Added real HTTP example (GitHub API) to superpowers section
- Added GitHub stars badge
- Updated docs site landing page with storytelling narrative
- LAWS.md: renamed `Effect` → `Kap`

## [2.6.0] - 2026-04-04

### Added
- **`timed { }` top-level shorthand** — like `settled { }`, wraps a call to return `TimedResult<A>` with wall-clock duration
- **Progressive disclosure README** — rewritten for open-source pitch with "The problem" → "Start simple" → "What if one call fails?" → "The full picture" narrative
- **Full placeOrder showcase** — realistic example combining `kapV`, `raceN`, `retry`, `CircuitBreaker`, `settled`, and `bracketCase` with raw coroutines comparison
- **"Composable superpowers" section** — standalone examples for `settled {}`, `raceN`, `traverse(concurrency)`, `timeoutRace`, `timed {}`, `memoizeOnSuccess`
- **All README examples verified** — every code block has a compilable, runnable function in readme-examples

### Changed
- README uses `Kap { }` SAM syntax exclusively (no `.toKap()`)
- README uses single `evalGraph()` per graph via `Kap<A>` overloads on `.withX()` / `.thenX()`
- Updated docs/index.md tagline and API-at-a-glance to match README narrative
- Added `timed { }` documentation to kap-core module docs

## [2.5.0] - 2026-03-29

### Added
- **`settled { }` top-level function** — shorthand for `Kap { }.settled()`, reads immediately
- **Native test coverage** for kap-resilience (ScheduleTest, CircuitBreakerTest, ResourceTest) — contributed by @guilherme-dionysio
- **38 Arrow comparison tabs** across all KDocs (every tabbed section now has Raw/Arrow/KAP)
- **36 new verified examples** in readme-examples (69 total, 100% API coverage)

### Changed
- KSP processor generates `data class` instead of `@JvmInline value class` — now fully multiplatform
- Documentation restructured: Guides + Modules merged into single "KDocs" tab
- Comparison page rewritten with 4 triple-tab code comparisons
- Cookbook rewritten with complete self-contained examples
- Quickstart rewritten with copy-paste-runnable code (no `/* ... */` comments)
- `.settled()` docs rewritten with progressive reveal (problem → solution)

### Fixed
- MkDocs CI pinned to stable versions (pygments compatibility)

## [2.4.0] - 2026-03-27

### Added
- **`kap-ksp`** — KSP2 processor for compile-time safe same-type parameters
  - `@KapTypeSafe` annotation generates value class wrappers per parameter
  - Works on data classes and functions
  - `prefix` parameter to avoid collisions
  - `.toParamName()` extension functions for fluent wrapping
- **`kap-ktor`** — Ktor server integration plugin
  - `Kap` plugin with circuit breaker registry and shared tracer
  - `respondAsync` / `respondKap` extensions for routing
  - `kapExceptionHandlers()` for StatusPages (503, 504, 400)
  - `ktorTracer()` / `structuredTracer()` for observability
- **`kap-kotest`** — Test matchers and utilities
  - `shouldSucceedWith`, `shouldSucceed`, `shouldFailWith`, `shouldFailWithMessage`
  - `shouldBeMillis`, `shouldBeAtMostMillis`, `shouldProveParallel` (virtual-time)
  - `shouldBeClosed/Open/HalfOpen`, `CircuitBreakerTracker` (resilience)
  - `shouldBeRight/Left`, `shouldHaveErrors`, `shouldContainError` (Arrow)
  - `LifecycleTracker` for resource lifecycle assertions
- **`kap-ksp-annotations`** — Multiplatform annotation module for `@KapTypeSafe`
- **WASM target** (`wasmJs`) for kap-core and kap-resilience
- MkDocs Material documentation site with full API coverage
- Blog section at `/blog/`
- Migration guides: "Coming from Arrow" and "Coming from Raw Coroutines"
- CONTRIBUTING.md, CODE_OF_CONDUCT.md, SECURITY.md, CHANGELOG.md
- Issue templates, PR template, GitHub Discussions
- `kotlinx-binary-compatibility-validator` for API stability
- 8 good first issues for contributors

### Changed
- README rewritten — 769 lines → 176 lines with triple comparison (Raw/Arrow/KAP)
- Logo redesigned — Pac-Man K with Kotlin eye and `.with` `.then` `.andThen` syntax
- Renamed package `applicative` to `kap`, type `Effect` to `Kap`
- Updated all references to new repo URL `github.com/damian-rafael-lattenero/kap`

## [2.3.0] - 2025-12-01

### Changed
- Renamed core API for mainstream adoption (`Effect` -> `Kap`, idiomatic naming)
- Rewrote README — cut 60%, front-loaded pain/payoff/quickstart
- Eliminated all `@Suppress("UNCHECKED_CAST")` and `@Suppress("UNREACHABLE_CODE")` from production code

### Fixed
- JMH benchmark compilation and warnings
- Version centralized to single source of truth for CI compatibility

## [2.2.0] - 2025-11-01

### Changed
- Renamed public API to JVM-idiomatic names
- Radical README rewrite for adoption conversion
- Added `readme-examples` project — every code snippet compiled and verified
- Comprehensive Ktor integration example with 28 tests

### Added
- Benchmark dashboard badge and link
- `readme-examples` project verifying all README code in CI

## [2.1.0] - 2025-10-01

### Changed
- Major dependency upgrades:
  - Kotlin 2.3.20
  - kotlinx-coroutines 1.10.2
  - Dokka 2.1.0
  - Arrow 2.1.2
- Migrated to Gradle version catalog (`libs.versions.toml`)
- Bumped all CI actions to latest versions

## [2.0.3] - 2025-09-15

### Fixed
- Local project references for examples
- CI permissions for benchmark tracking
- Codegen + signing configuration for local builds

## [2.0.2] - 2025-09-10

### Fixed
- GitHub token for benchmark tracking action
- Native commonizer repository configuration
- CI codegen regeneration with signing skip for mavenLocal

### Added
- Comprehensive CI/CD pipeline with benchmark tracking on `gh-pages`

## [2.0.0] - 2025-09-01

### Added
- **Modular architecture**: Split monolith into `kap-core`, `kap-resilience`, `kap-arrow`
- **kap-core**: Multiplatform (JVM, JS, Native) orchestration with `Kap`, `with`, `then`, `andThen`, `zip`, `combine`, `race`, `raceN`, `traverse`, `sequence`, Flow integration, tracing
- **kap-resilience**: `Schedule` (composable retry policies), `CircuitBreaker`, `bracket`, `Resource`, `timeoutRace`, `raceQuorum`
- **kap-arrow**: `Validated` DSL with error accumulation, `zipV`/`kapV` (arity 2-22), `attempt`, `raceEither`, Either/Nel bridges
- **Benchmarks**: 119 JMH benchmarks with historical tracking dashboard
- **Examples**: 7 runnable example applications (ecommerce, dashboard, validation, Ktor, resilience, full-stack)
- **CI/CD**: Full pipeline — tests, platform compilation, codegen verification, benchmark tracking, Maven Central publishing
- Maven Central publication for all modules
- Property-based testing with Kotest
- Algebraic law verification (Functor, Applicative, Monad)
- Code generation for arities 2-22 (curry, kap, zip, combine, zipV, kapV, Resource.zip)

[Unreleased]: https://github.com/damian-rafael-lattenero/kap/compare/v2.7.0...HEAD
[2.7.0]: https://github.com/damian-rafael-lattenero/kap/compare/v2.6.0...v2.7.0
[2.6.0]: https://github.com/damian-rafael-lattenero/kap/compare/v2.5.0...v2.6.0
[2.5.0]: https://github.com/damian-rafael-lattenero/kap/compare/v2.4.0...v2.5.0
[2.4.0]: https://github.com/damian-rafael-lattenero/kap/compare/v2.3.0...v2.4.0
[2.3.0]: https://github.com/damian-rafael-lattenero/kap/compare/v2.2.0...v2.3.0
[2.2.0]: https://github.com/damian-rafael-lattenero/kap/compare/v2.1.0...v2.2.0
[2.1.0]: https://github.com/damian-rafael-lattenero/kap/compare/v2.0.3...v2.1.0
[2.0.3]: https://github.com/damian-rafael-lattenero/kap/compare/v2.0.2...v2.0.3
[2.0.2]: https://github.com/damian-rafael-lattenero/kap/compare/v2.0.0...v2.0.2
[2.0.0]: https://github.com/damian-rafael-lattenero/kap/releases/tag/v2.0.0
