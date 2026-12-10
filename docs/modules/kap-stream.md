# kap-stream

Backpressured streams whose stages are `Kap`s. The backpressure policy is a **named value at every stage**; the default is exact (nothing is ever dropped).

```kotlin
implementation("io.github.damian-rafael-lattenero:kap-stream:5.7.0")
```

**Depends on:** `kap-core`, `kap-resilience` (for `Schedule`).
**Platforms:** JVM, JS (IR), WASM (JS), Linux X64, macOS (x64/ARM64), iOS (x64/ARM64/Simulator).
**Tests:** 71 tests across 7 test classes, all virtual time (no sleeps).
**Laws:** strategy drops, ordering and cancellation are property-tested in `KapStreamLawsTest`; the stream algebra in `KapStreamAlgebraLawsTest`; the time-varying value in `BehaviorLawsTest`; the mailbox laws in `KapProcessLawsTest`.

---

## Why a stream layer over Flow?

Kotlin flows already give you suspension, cancellation and backpressure. `KapStream` adds the two things flows leave implicit:

1. **Backpressure is a value, not a hidden detail.** A slow consumer can buffer, conflate, drop the oldest, drop the incoming or keep the last `n` — and the choice is written at the stage where it applies.
2. **Stages are `Kap`s**, so they compose with the error semantics, isolation law and retry policies of the rest of KAP.

It wraps the runtime (`channelFlow`, `Channel`, structured concurrency); it never reimplements it.

## Sources

```kotlin
// lift a Flow
val users = KapStream.from(userQueries.channelFlow())

// poll a Kap on a schedule's cadence
val readings = KapStream.emitted(Kap { sensor.read() })
    .every(Schedule.spaced<Reading>(Delay(1.seconds)) and Schedule.doUntil { it == Reading.CLOSED })
```

`emitted(kap).every(schedule)` runs the `Kap` immediately, emits the value, then asks the schedule (with that value as input) whether to continue and how long to wait. `Schedule.times(RepeatCount(n))` gives `n + 1` emissions; `Schedule.spaced(Delay(d))` polls forever; `doUntil { }` stops on the data.

## Drain sources — `pollUntilQuiet`

A drain asks a source for work until the source has none left. `pollUntilQuiet` polls a `suspend () -> Progress` (what this poll handed over, and whether the source is quiet) on the schedule's cadence, emits **every report that found work**, and completes when the schedule says `Done` — never on an internal count.

```kotlin
KapStream.pollUntilQuiet(
    progress = {
        val count = consumer.pollOnce()
        Progress(TotalItems(count), if (count == 0) ProgressState.Quiet else ProgressState.Working)
    },
    schedule = Schedule.spaced<Progress>(Delay(50.milliseconds)) and
        Schedule.debounce<Progress>(QuietWindow(3)) { it.state is ProgressState.Quiet },   // the quiet window: 3 empty polls in a row
).drainTo(sink)
```

The quiet window is a policy value (`Schedule.debounce`, see the kap-resilience page), not a counter in the loop. The laws (virtual time, `KapStreamPollUntilQuietTest`):

1. **Work-only emission.** Exactly the reports with `state` `ProgressState.Working` are emitted, in poll order; a quiet report carries nothing and is never emitted.
2. **Quiet-driven termination.** With the canonical policy the stream completes exactly on the `n`-th consecutive quiet poll and nothing is polled or emitted after it — a transient empty poll does not end the drain. A budget (`Schedule.times(RepeatCount(n))`, `withMaxDuration(...)`) is an explicit early stop.
3. **Cadence.** The wait between polls is exactly the schedule's `Continue` delay; `Done` waits nothing.
4. **Failure propagates.** A failing poll fails the stream (each poll is an isolated run).
5. **Backpressure is named.** The source stage takes a `backpressure` parameter (default `Suspend`, exact): a drain never runs away from its sink.

## Stages

```kotlin
users
    .filterKap { user -> Kap { !user.isDeleted } }          // sequential, order preserved
    .mapKap(concurrency = Concurrency(8)) { user -> Kap { enrich(user) } } // completion order
    .mapKapOrdered(concurrency = Concurrency(8)) { user -> Kap { charge(user) } } // upstream order
    .flatMapKap(concurrency = Concurrency(4)) { id -> loadRelated(id) }   // merges inner streams
    .collectAsKap()
    .evalGraph()
```

| Stage | Order | Notes |
|---|---|---|
| `filterKap { Kap<Boolean> }` | upstream | sequential predicate |
| `mapKap(concurrency)` | completion | `Concurrency(1)` is sequential and exact |
| `mapKapOrdered(concurrency)` | upstream | buffers completed results until earlier ones finish |
| `flatMapKap(concurrency) { KapStream }` | completion | merges inner streams, bounded in-flight |

### The running fold and the fan-in

Two stages complete the algebra: `scan` folds the stream into its states, and `merge` unions lanes by readiness.

```kotlin
val states = KapStream.merge(thoughts, exact, ticks)
    .scan(RenderState.empty, ::reduce)   // one state per event; the seed is not emitted
    .drainTo(cards)

val classified = KapStream.from(frames)
    .mapNotNullKap { frame -> Kap { classify(frame) } }   // decline = null, no wrapper stage
```

| Stage | Order | Notes |
|---|---|---|
| `scan(initial, operation)` | upstream | one state per input; the seed is the accumulator, never an element |
| `mapNotNullKap { Kap<B?> }` | upstream | fused map + null drop; a `null` is a decline, a `Kap` failure fails the stream |
| `merge(a, b, …)` / `a.merge(b)` | per lane | readiness union: every element exactly once, each lane's order kept |

`merge` introduces no backpressure of its own: each lane keeps the policies of its stages, and the merged output's policy is the caller's (`withBackpressure` on the result). A failure in one lane fails the merge and cancels its siblings; cancelling the collection cancels every lane. Laws in `LAWS.md` — the stream algebra.

## Behavior — the time-varying value

`Behavior` is the FRP state value: one current state, readable without suspension, plus its changes as a `KapStream`. It is the lawful home of the "state that folds events" pattern the bots hand-roll as `StateFlow` plus a mutex.

```kotlin
val card = Behavior.of(RenderState.empty)
card.update { state -> reduce(state, event) }   // atomic, non-suspending
card.updates()                                  // current first, then every state
    .mapKap { state -> Kap { render(state) } }
    .drainTo(phone)
```

| Operation | Semantics |
|---|---|
| `current` | the value now; never suspends |
| `set(value)` | replace; an equal value is the same state |
| `update { }` | atomic read-modify-write, returns the installed value |
| `getAndUpdate { }` | atomic read-modify-write, returns the replaced value |
| `modify { }` | atomic read-modify-write, returns the transform's result (Ref/SyncCell `modify`) |
| `updates()` | cold stream over the hot value: current first, then distinct states, conflated |

Equal values conflate (one state); a slow collector may skip intermediate states but never the latest. Writers never suspend; collectors live in their own structured scope. Laws in `LAWS.md` — `Behavior` laws.

## Backpressure strategies

Every stage takes a `backpressure` parameter; it defaults to `Backpressure.Suspend` (exact). Strategies can also be applied as stages:

```kotlin
source
    .buffer(BufferCapacity.slots(64))   // exact, decoupled: the producer waits when full
    .mapKap(concurrency = Concurrency(4)) { value -> Kap { transform(value) } }
    .conflate()                         // keep only the latest while the consumer is busy
    .drainTo(viewerChannel)
```

| Strategy | Drops | Never drops |
|---|---|---|
| `Backpressure.Suspend` (default) | nothing | every element, exact order |
| `Backpressure.Buffer(BufferCapacity.slots(n))` | nothing — the producer suspends | every element, exact order |
| `Backpressure.Conflate` = `latest(SlotCount(1))` | every superseded element | the element buffered at completion |
| `Backpressure.DropOldest(SlotCount(n))` | the oldest buffered element | the most recent element |
| `Backpressure.DropLatest(SlotCount(n))` | the incoming element | the buffered (older) elements |
| `Backpressure.Latest(SlotCount(n))` | everything older than the last `n` | the last `n` elements |

All strategies preserve the upstream order of the elements they keep, and never duplicate one.

```kotlin
// per-stage naming: the map stage's input uses a 32-slot exact buffer
KapStream.from(events)
    .mapKap(concurrency = Concurrency(4), backpressure = Backpressure.Buffer(BufferCapacity.slots(32))) { e ->
        Kap { handle(e) }
    }
    .dropLatest(capacity = SlotCount(8))   // explicitly lossy downstream: freshness of the oldest wins
```

## Sinks

```kotlin
// finite streams: collect everything (exact by construction)
val all: List<Event> = stream.collectAsKap().evalGraph()

// long-lived streams: a backpressured channel sink
with(stream.drainTo(outbox)) { execute() }
```

`drainTo` suspends on the channel's own capacity and owns no lifecycle: the caller closes the channel. `asFlow()` is the escape hatch to plain flows.

## Mailbox process — `KapProcess`

`KapProcess` is the typed mailbox actor (SPEC-5.0: "actors yes, Akka no"): a bounded mailbox of an application ADT, a **named** `Backpressure` policy, one sequential consumer with per-item failure isolation and a time budget, and a `Process` lifecycle. It is the library form of the hand-rolled bounded-queue-plus-drain the bot runs for its stream effects.

```kotlin
sealed interface Command
data class EnforceMode(val taskId: String) : Command
data class RefreshMenu(val taskId: String, val options: List<Option>) : Command

val mailbox = KapProcess<Command>(
    name = MailboxName("stream-effects"),
    // exact: the producer waits when full
    backpressure = Backpressure.Buffer(BufferCapacity.slots(256)),
    itemBudget = ItemBudget(45.seconds),         // a stuck effect is abandoned, never the loop
    observe = { event -> log(event) },          // drops, failures, timeouts as a typed ADT
)

coroutineScope {
    val worker = mailbox.asProcess(handler = { command -> runEffect(command) }).startIn(this)
    mailbox.offer(EnforceMode(taskId))          // suspends only when the buffer is full
    awaitShutdownSignal()
    worker.stop()                               // idempotent, not a failure
}
```

| Concern | Behavior |
|---|---|
| Capacity | `Backpressure.Suspend` (rendezvous), `Buffer(n)`, `Conflate`, `DropOldest(n)`, `DropLatest(n)`, `Latest(n)` — the same values as every stream stage. |
| `offer` | Non-throwing; suspends exactly where the strategy says; lossy strategies drop and increment `dropped` (`StateFlow<Long>`). |
| Consumer | One sequential `consume` (a second is rejected): at most one handler at a time, FIFO. |
| Failure | `Exception` from the handler → `MailboxEvent.Failed`, the loop continues, no process restart. `CancellationException` propagates. |
| Budget | An item over `itemBudget` (`ItemBudget`, strictly positive; `ItemBudget(Duration.INFINITE)` disables it) is cancelled and reported as `MailboxEvent.TimedOut`; its `finally` runs. |
| Lifecycle | `close()` drains and completes the process normally; `stop()`/scope cancellation are never failures; a fatal drain error restarts under the `RestartPolicy`; the heartbeat beats while the drain runs. |

The laws (`LAWS.md` — KapProcess laws): exact strategies never drop, lossy strategies drop only what they advertise and count every loss, at-most-one handler, failure isolation, budget honesty, and the Process lifecycle. Proven in `KapProcessLawsTest` (property-checked, virtual time) and `KapProcessTest`.

**Why kap-stream?** The mailbox's policy is `Backpressure` (owned here) and its lifecycle is `Process` (kap-resilience, already a dependency); a dedicated `kap-actors` module would add a Gradle module, a publication coordinate and a dependency edge for ~250 lines that reuse exactly these two algebras.

## Cancellation

Streams are cold and structured. `collectAsKap()`/`drainTo()` live in the caller's scope, and cancelling that scope cancels the collection through every channel boundary back to the source — proven in `KapStreamTest` under virtual time.

```kotlin
withTimeout(5.seconds) {
    with(KapStream.emitted(Kap { poll() }).every(Schedule.spaced(Delay(500.milliseconds))).drainTo(sink)) { execute() }
}
// the timeout cancels the poll loop; the source's finally blocks run
```

## Performance

JMH, n = 1,000,000 elements, Apple M1 / Corretto 25 (see
`benchmarks/src/jmh/kotlin/kap/benchmarks/StreamBenchmark.kt` for the exact
commands and the annotated table). Average time in ms:

| Pipeline | Raw Flow | KapStream (suspend) | RxJava 3 |
|---|---|---|---|
| map | 4.7 | 14.3 | 2.1 |
| filter | 4.6 | 11.2 | 1.3 |
| flatMap (concurrency 16) | 236 | 241 | 57 |

The suspend default is **1.02x** raw Flow for flatMap. For trivial `map`/`filter`
bodies the per-element Kap allocation dominates a ~5 ns baseline: the honest
comparator is a suspend call per element (10.3 ms for the same map), against
which the stage is **1.39x**. Lossy strategies trade exactness for throughput;
the exact `buffer` boundary costs a channel handoff per element (~67 ms), so
use it only when producer/consumer decoupling is the point.
