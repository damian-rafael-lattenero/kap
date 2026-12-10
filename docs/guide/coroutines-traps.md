# The five coroutine traps KAP exists to prevent

Every KAP operator replaces a hand-written coroutine pattern that fails in a
specific, reproducible way. This page names each trap, shows the wrong code,
and points at the operator that carries the law. The runnable versions live in
the [coroutine examples](https://github.com/damian-rafael-lattenero/kotlin-coroutines-example)
repository — one lesson per trap, with its real output.

## 1. The catch-all that swallows cancellation

```kotlin
// ❌ cancellation becomes a value: the caller has already cancelled, yet the
// failure branch runs, and `withTimeout` around this call stops working
val result = runCatching { fetchUser() }
```

`CancellationException` is control flow, not an error. A catch-all converts it
into `Result.failure`, so the coroutine keeps working inside a scope that is
going down.

```kotlin
// ✅ rethrow cancellation first; only domain failures become values
val result = runCatching { fetchUser() }
    .onFailure { if (it is CancellationException) throw it }
```

KAP: `settled()` and `traverseSettled` exist for exactly this shape, and
`attempt()` never catches `CancellationException`. The norm is Law 1 of
[the error-semantics document](../design/error-semantics.md).

## 2. A failing `async` cancels the scope before `await`

```kotlin
// ❌ the scope is already cancelled when await throws: the catch cannot help
coroutineScope {
    val d = async { boom() }
    try { d.await() } catch (e: IllegalStateException) { recover() }
}
```

A child's failure propagates to a plain `coroutineScope` immediately; `await`
only rethrows afterwards. Nothing after the failure runs.

```kotlin
// ✅ supervise when one child's death must not kill its siblings
supervisorScope {
    val d = async { boom() }
    try { d.await() } catch (e: IllegalStateException) { recover() }
}
```

KAP: `settled()` per computation and `traverseSettled` per collection. In
`raceN`/`raceQuorum` a racer's cancellation is terminal; `race` is the hedge —
a racer's `CancellationException` is a discardable failure so the other racer
can still win, and `.settled()` is how you make one racer's budget discardable.

## 3. The exception handler that never fires

```kotlin
// ❌ a launch inside a parent coroutine forwards its failure upward;
// the handler element is ignored for non-root coroutines
scope.launch(CoroutineExceptionHandler { _, e -> log(e) }) { boom() }
```

A `CoroutineExceptionHandler` is honoured only for **root** coroutines.

```kotlin
// ✅ build the root scope with the handler in its context
val root = CoroutineScope(SupervisorJob() + Dispatchers.Default + handler)
root.launch { boom() }
```

KAP: scopes are built at the border (`SupervisorJob` + handler + dispatcher),
never inherited by accident; `traced` reports the failure without swallowing
it.

## 4. Cancellation that leaves the thread blocked

```kotlin
// ❌ the coroutine is cancelled, the call is not: the worker stays blocked
// until the driver returns, and the timeout above it fires too late
withContext(Dispatchers.IO) { jdbc.query() }
```

`Dispatchers.IO` moves the call, it does not make it interruptible.

```kotlin
// ✅ cancellation INTERRUPTS the blocked thread
Kap.blocking { jdbc.query() }.timeout(Timeout(2.seconds))
```

KAP: `Kap.blocking` (JVM) wraps the call in `runInterruptible`; the timeout and
any scope cancellation now stop the work instead of leaking a worker.

## 5. The event nobody receives, and the teardown nobody owns

```kotlin
// ❌ emit with no subscriber: the event is dropped, and first() waits forever
val events = MutableSharedFlow<Event>()
events.emit(event)
```

A hot flow without replay drops what nobody is listening for.

```kotlin
// ✅ wait for a subscriber, and own the release
events.subscriptionCount.first { it > 0 }
events.emit(event)
```

KAP: `Signal` is a conflated channel — a wake-up is never lost before the
receiver arrives — and `Resource`/`bracket` own the teardown so a callback is
always unregistered, even under cancellation.

## Where each trap maps

| You are writing | The trap | Use |
|---|---|---|
| `runCatching` around suspend code | 1 | `settled`, `attempt` |
| per-item failure handling in a loop | 2 | `traverseSettled` |
| a scope-level error logger | 3 | a root scope with `CoroutineExceptionHandler` |
| blocking JDBC/socket/NIO calls | 4 | `Kap.blocking` |
| a hot event or a callback SDK | 5 | `Signal`, `Resource`, `bracket` |
