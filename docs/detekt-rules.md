# Detekt rules

`kap-detekt-rules` is a JVM-only tooling module: it packages Detekt rule sets
that enforce KAP's concurrency doctrine. It is not a runtime dependency.
**Published since 5.2.0** — add it as `detektPlugins` and the ruleset registers
itself (see the module README).

## ManualWaitLoop

Flags a hand-rolled wait loop: a `while (true)` / `while(true)` whose body
waits with `kotlinx.coroutines.delay(...)` or `Thread.sleep(...)`.

The doctrine forbids polling loops as control flow. A cadence is a value — a
`Schedule` — interpreted by `repeat`/`retry`, so the delay, the jitter, the
stop condition and cancellation stay policy instead of code.

```kotlin
// noncompliant — the cadence lives in the loop body
while (true) {
    val job = api.poll()
    if (job != null) break
    delay(1.seconds)
}

// compliant — the cadence is a Schedule value
Kap { api.poll() }
    .repeatWhile { it == null }
    .retry(Schedule.spaced(Delay(1.seconds)))
```

`delay` is only matched when it is the coroutines delay (imported from
`kotlinx.coroutines`, star-imported, or fully qualified); a same-named local
function is left alone. `Thread.sleep` is matched on `Thread` /
`java.lang.Thread`. The rule is syntactic and needs no type resolution.

### Dependency

```kotlin
// build.gradle.kts
dependencies {
    detektPlugins("io.github.damian-rafael-lattenero:kap-detekt-rules:4.2.0")
}
```

The module is built from source in this repository and is not published to
Maven Central yet; until it is, point `detektPlugins` at the local jar (or a
project/`includeBuild` dependency).

### Configuration

```yaml
# detekt.yml
kap:
  ManualWaitLoop:
    active: true
```

The rule is not enabled on KAP's own build; the ruleset ships for consumers.
Suppress a justified exception at the declaration with
`@Suppress("ManualWaitLoop")`.

## RunCatchingInSuspend

Flags `runCatching` inside a `suspend` function: on the JVM
`CancellationException` extends `RuntimeException`, so a `runCatching` turns a
cancellation into a `Result.failure` and structured concurrency can never
cancel through it. Replace with `settled()`, `bestEffort { }`, `recoverKinds`,
or the synchronous `catchingResult { }`; a hand-written `try/catch` must arm
the `CancellationException` rethrow first.

Shipped in 5.6.0. **Activate it explicitly** — a ruleset entry alone does not
run it:

```yaml
kap:
  active: true
  RunCatchingInSuspend:
    active: true
```

## BlockingIoInSuspend

Flags `DriverManager.getConnection`, `RandomAccessFile`, `FileInputStream`
and `FileOutputStream` inside suspend code. `withContext(Dispatchers.IO)`
moves the call but does not make it cancellable; the lawful edge is
`Kap.blocking { … }` (`runInterruptible` — cancellation interrupts the
thread). A client that cannot be interrupted (a socket read unblocked by
`kill()`) stays legal: the finding is a review prompt.

## HandRolledAtomicWrite

Flags `StandardCopyOption.ATOMIC_MOVE` and `fd.sync()` outside `kap.fs`: the
pid-tmp + fsync + atomic-replace dance belongs to `kap.fs.AtomicFile`, which
has the laws (tear-free, pid-suffixed tmp, concurrent-writer safe). The
implementation itself is skipped.

## RunBlockingInSuspend

Flags `runBlocking` inside a `suspend` function: it starts an event loop on
the caller's thread — a dispatcher worker inside a coroutine — and can
deadlock against the dispatcher it blocks. The one lawful home is the process
edge (a non-suspend `main`); there, the bridge is expected and not flagged.

## HandRolledTimeout

Flags `catch (e: TimeoutCancellationException)` in a file that calls
`withTimeout`/`withTimeoutOrNull`: the bespoke deadline-to-domain-error
converter. Prefer `timeoutAsFailure(Timeout(...))` (failure as a value) or
`timeout(duration, fallback)`. A test asserting the timeout type, or an edge
that must distinguish a timeout from an external cancel, keeps its catch.

## NoDowncast

Flags every `as` / `as?` cast. A cast is a runtime assertion the compiler
cannot check: `as` fails with a context-free `ClassCastException`, `as?`
answers null and the caller's null-handling was never the domain question.
Replace it with an `is` check plus a smart cast (`when (v) { is T -> v.field }`,
an early `if (v !is T) return`), or parse once at the boundary into the domain
type. Upcasts need no syntax in Kotlin — every `as` is a downcast or an
unchecked assertion — so the rule costs nothing.

## Enabling in a consumer

```yaml
kap:
  active: true
  ManualWaitLoop:
    active: true
  CancellationArmBeforeCatchAll:
    active: true
  VolatileReadModifyWrite:
    active: true
  RunCatchingInSuspend:
    active: true
  BlockingIoInSuspend:
    active: true
  HandRolledAtomicWrite:
    active: true
  HandRolledTimeout:
    active: true
  RunBlockingInSuspend:
    active: true
  NoDowncast:
    active: true
```
