# Executable snippets

These blocks are not illustrations. Each one is a compiled Kotlin source under
`kap-core/src/jvmTest/kotlin/kap/docs/snippets/`, executed by
`ExecutableDocsTest`. The test compares the code below to the snippet file —
package and imports aside — and the printed output to the pinned block, so a
doc that drifts from the code fails the build.

Each snippet's `main` is its program's one coroutine root: `runBlocking` at the
process edge, `Kap` for everything inside it.

## A budget with a default: `timeout`

`timeout(Timeout(d), default)` answers `default` when the computation does not
finish inside the budget. Unlike `withTimeoutOrNull`, a computation that
legitimately returns the default value is never confused with a timeout.

<!-- verify TimeoutSnippet -->
```kotlin
/**
 * A budget answers with a default instead of throwing: the fast computation
 * keeps its value, the slow one falls back.
 */
fun main() = runBlocking {
    val answered = Kap { 7 }
        .timeout(Timeout(1.seconds), -1)
        .evalGraph()
    val fellBack = Kap {
        delay(10.seconds)
        7
    }.timeout(Timeout(50.milliseconds), -1)
        .evalGraph()
    println(answered)
    println(fellBack)
}
```

```text
7
-1
```
<!-- /verify TimeoutSnippet -->

## First success wins: `race`

`race` starts both computations and keeps the first SUCCESS. A failure loses
the race even when it arrives first — the other racer still gets its chance.

<!-- verify RaceSnippet -->
```kotlin
/**
 * The first SUCCESS wins: an early failure never beats a later success.
 */
fun main() = runBlocking {
    val winner = race(
        Kap { throw IllegalStateException("downstream is down") },
        Kap { 2 },
    ).evalGraph()
    println(winner)
}
```

```text
2
```
<!-- /verify RaceSnippet -->

## Every element, one shape: `traverse`

`traverse` turns a list of computations into one computation of a list; the
sequencing policy (sequential, parallel with a bound) is the argument's.

<!-- verify TraverseSnippet -->
```kotlin
/**
 * Every element in the same shape: a list of Kap becomes one Kap of a list.
 */
fun main() = runBlocking {
    val doubled = listOf(1, 2, 3)
        .traverse { n -> Kap { n * 2 } }
        .evalGraph()
    println(doubled.joinToString())
}
```

```text
2, 4, 6
```
<!-- /verify TraverseSnippet -->

## Two computations, one value: `zip`

`zip` runs two independent computations and hands both results to a function —
the applicative shape that keeps the pieces independent until the last step.

<!-- verify ZipSnippet -->
```kotlin
/**
 * Two independent computations, one pair: the function decides how they meet.
 */
fun main() = runBlocking {
    val total = Kap { 1 }
        .zip(Kap { 2 }) { a, b -> a + b }
        .evalGraph()
    println(total)
}
```

```text
3
```
<!-- /verify ZipSnippet -->

## Threw or answered, one value: `settled`

`settled()` runs the graph and hands back a `Result`: failures become values
the caller inspects, while cancellation stays structural and is rethrown.

<!-- verify SettledSnippet -->
```kotlin
/**
 * settled() turns "threw or answered" into one value: a Result the caller
 * inspects — cancellation still propagates.
 */
fun main() = runBlocking {
    val failed = Kap { throw IllegalStateException("boom") }.settled().evalGraph()
    println(failed.isFailure)
    println(Kap { 5 }.settled().evalGraph().getOrNull())
}
```

```text
true
5
```
<!-- /verify SettledSnippet -->

## Same list, bounded concurrency: `traverse(concurrency)`

The traversal's policy is an argument: the same list and function, two in
flight at a time.

<!-- verify ConcurrentTraverseSnippet -->
```kotlin
/**
 * The same traverse, with a bound: the policy is the argument, not the code.
 */
fun main() = runBlocking {
    val doubled = listOf(1, 2, 3)
        .traverse(Concurrency(2)) { n -> Kap { n * 2 } }
        .evalGraph()
    println(doubled.joinToString())
}
```

```text
2, 4, 6
```
<!-- /verify ConcurrentTraverseSnippet -->
