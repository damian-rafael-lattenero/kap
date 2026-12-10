# Applying KAP 6's new pieces in your project

A migration recipe per feature: what changed, the before/after, and where to grep.
Everything here is additive except the process hooks, whose lambdas keep
compiling unchanged.

## 1. `Kap.blocking` — the interruptible edge (JVM)

```kotlin
// ❌ before: the coroutine is cancelled, the blocking call is not — a timeout
// returns while the worker thread keeps running until the driver answers
Kap { withContext(Dispatchers.IO) { jdbc.query(sql) } }

// ✅ after: cancellation interrupts the thread; the timeout stops the work
Kap.blocking { jdbc.query(sql) }.timeout(Timeout(2.seconds))
```

Where to grep in your codebase:

- `withContext(Dispatchers.IO)` around a **blocking** API: JDBC, sockets,
  `RandomAccessFile`, file `fsync`, blocking queues.
- `Resource.acquire` closures that open connections or read models.
- `AtomicFile` / `Heartbeat` writes (the fsync is the slow part).

Where **not** to use it: Ktor or any coroutine-aware client (they suspend),
`delay`, CPU work, and `Flock`'s `tryLock` (already non-blocking).

## 2. Process hooks may suspend

`onHeartbeat`/`onRestart` are now `suspend` lambdas. Lambda call sites compile
unchanged; only stored variables of type `() -> Unit` need their type updated.

```kotlin
// before: a blocking beat ran on the process loop's thread
onHeartbeat = { touch(hbFile) }

// after: the hook may suspend, so the blocking write leaves the loop
onHeartbeat = { Kap.blocking { touch(hbFile) }.evalGraph() }
```

```kotlin
// a stored hook, if you keep one
private val onBeat: suspend () -> Unit = { Kap.blocking { touch(hbFile) }.evalGraph() }
```

A suspending hook delays the next beat by its own duration; keep hooks short
and move real work behind the blocking/IO edge.

## 3. Race semantics — the same behavior, now written down

| Operator | A racer's ordinary failure | A racer's cancellation (own timeout) |
|---|---|---|
| `race` | other racer may win | **discardable** — the hedge: the other may still win |
| `raceN` / `raceQuorum` | discarded while another is running | **terminal** for the whole race |
| any racer you want non-terminal | `.settled()` turns its timeout into a value | — |

No code change is required; the rule matters when you choose between `race`
(hedged primary/fallback) and `raceN` (a pool where a cancelled member must
stop the whole operation).

## 4. The trap checklist

Before shipping coroutine code, check
[the five traps](coroutines-traps.md): swallow-free catch-alls, supervised
per-item handling, root handlers, interruptible blocking, and owned teardown.
Each maps to an operator: `settled`, `traverseSettled`, a root scope with
`CoroutineExceptionHandler`, `Kap.blocking`, `Resource`/`bracket`.

## 5. Upgrading from 5.x

6.0.0's role types (value classes instead of raw `String`/`Int`/`Duration`
parameters) are in the [CHANGELOG](https://github.com/damian-rafael-lattenero/kap/blob/master/CHANGELOG.md)
with the full migration table. The KSP builder emits both families from one
annotation — `kap(::C).with { … }` for exceptions and `kapV(::C).withV { … }`
for accumulating validation — so a validated builder never needs hand-written
glue.
