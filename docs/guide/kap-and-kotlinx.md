# kap and kotlinx.coroutines: layers, not rivals

kotlinx.coroutines is the runtime: structured concurrency, cancellation,
suspending functions, dispatchers, `Flow`. KAP is a **composition layer** on
top of it — it runs nothing without kotlinx and does not try. This page is the
honest split: where the runtime wins, where the layer wins, and what KAP does
about each advantage of the runtime.

## Debuggability

The runtime's debugger works on KAP graphs because a KAP graph is pure suspend
code. Turn it on and name the graph:

```kotlin
// JVM flag / system property
// -Dkotlinx.coroutines.debug

val checkout = kap(::Checkout)
    .with { user from fetchUser() }
    .then { payment from reservePayment() }
    .named(OperationName("checkout"))   // the coroutine name in dumps and spans
    .traced(OperationName("checkout"), tracer)
```

- `DebugProbes.dumpCoroutines()` sees KAP's children like any other coroutine.
- `.named(...)` puts a domain name on the graph; stack traces still show
  kotlinx frames below it (that layer cost is real — the name is how you find
  your frame).
- `.traced(...)` emits start/success/error spans per graph; `Meter` records
  per-operator metrics. The layer cannot remove the extra frame, so it pays
  for observability instead.

## Novelty

Every new kotlinx feature is usable inside `Kap { … }` on day one — the escape
hatch is the language itself. KAP adds a denotation only when a pattern is
repeated enough to earn a law, and it pins a tested kotlinx version per
release. If upstream ships a primitive that makes a KAP operator redundant,
the operator is retired (see the sunset rule below).

## Ecosystem idiom

Libraries hand you `Deferred`, `Flow`, `CoroutineScope`. The rule is: **KAP
inside the service, kotlinx at the edges.** All four bridges exist:

| You have | KAP |
|---|---|
| `Deferred<A>` | `Deferred<A>.toKap()` |
| `suspend () -> A` | `.toKap()` |
| `Flow<A>` | `Flow<A>.firstAsKap()` |
| callback API | `Kap.awaiting { resume, cancel -> … }` |
| `Kap<A>` for kotlinx | `Kap<A>.toDeferred(scope)`, `Kap<A>.toFlow()` |

## Simplicity: when **not** to use KAP

A good abstraction knows its boundary. Do not wrap:

- a single `launch` or one `suspend` call;
- a `Flow` pipeline that has no graph semantics (use Flow operators);
- UI code whose lifecycle is the scope;
- a helper whose whole body is one call — the function is clearer.

Use KAP when there is **composition**: more than one concurrent branch, a
phase barrier, a retry/schedule policy, a supervision tree, a race, a durable
edge. The trap decision table is [here](coroutines-traps.md).

## The language is closing gaps — and KAP should shrink

Kotlin 2.5 already absorbed things a library once had to emulate:

- **Value classes** — KAP 6.0.0's role types (`Delay`, `Timeout`, `SlotCount`,
  …) are nominal value classes instead of raw scalars.
- **Name-based destructuring** — reading a multi-field result by name instead
  of positional `componentN`.
- **Context parameters** (stable since 2.4.0) — the Reader seam; KAP keeps
  capabilities (`Meter`, `Clock`) explicit at the edge rather than ambient.

**The sunset rule:** when a language feature makes a KAP construct redundant,
the construct is deprecated and removed — the KSP named builder exists because
Kotlin lacks named-argument partial application; the day it ships, the
builder's reason is gone. A library that competes with the language loses;
one that retires itself into it wins.

## The honest bottom line

KAP is not "better than kotlinx.coroutines" — it is the layer kotlinx
deliberately leaves to libraries: typed parallel composition, schedule
algebra, supervision, laws. The runtime's wins (debugger, novelty, ecosystem,
zero abstraction) are real, and the layer's response is above: pay for
observability, bridge at the edges, stay out of the small cases, and shrink
when the language grows.
