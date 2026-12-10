# kap-core

The foundation module. Type-safe parallel orchestration with visible phases.

```kotlin
implementation("io.github.damian-rafael-lattenero:kap-core:4.1.0")
```

**Depends on:** `kotlinx-coroutines-core` only.
**Platforms:** JVM, JS (IR), WASM (JS), Linux X64, macOS (x64/ARM64), iOS (x64/ARM64/Simulator).
**Tests:** 477 tests across 40 test classes, including property-based algebraic law verification.

---

## What kap-core solves

You have multiple async calls. Some parallel, some sequential. kap-core gives you `.with` for independent tasks, `.then` for barriers, and `.andThen` for dependent phases. The code shape becomes the execution plan.

With `@KapTypeSafe` (via the [kap-ksp](kap-ksp.md) module), you get **named builder methods** generated from your data class properties — `.with { user from  }`, `.then { stock from  }`, etc. — making chains self-documenting while retaining full compile-time type safety. The generic `.with {}` / `.then {}` API shown throughout this page is the underlying core API; named builders are the recommended user-facing pattern built on top of it.

---

## Level 1 — Learn First

### `.with` — Independent tasks in parallel

=== "Raw Coroutines"

    ```kotlin
    val dashboard = coroutineScope {
        val dUser = async { fetchUser() }
        val dCart = async { fetchCart() }
        val dPromos = async { fetchPromos() }
        Dashboard(
            dUser.await(),   // ← swap with dCart? Same type, no error
            dCart.await(),
            dPromos.await()
        )
    }
    ```

=== "Arrow"

    ```kotlin
    val dashboard = parZip(
        { fetchUser() },
        { fetchCart() },
        { fetchPromos() },
    ) { user, cart, promos ->    // ← swap user/cart? Same type, no error
        Dashboard(user, cart, promos)
    }
    ```

=== "KAP (named builders)"

    ```kotlin
    @KapTypeSafe
    data class Dashboard(val user: String, val cart: String, val promos: String)

    val dashboard: Dashboard = kap(::Dashboard)
        .with { user from fetchUser() }     // ┐ all three start at t=0
        .with { cart from fetchCart() }      // │ total time = max(individual)
        .with { promos from fetchPromos() }  // ┘ swap any two? COMPILE ERROR
        .evalGraph()
    ```

=== "KAP (generic API)"

    ```kotlin
    val dashboard: Dashboard = kap(::Dashboard)
        .with { fetchUser() }     // ┐ all three start at t=0
        .with { fetchCart() }      // │ total time = max(individual)
        .with { fetchPromos() }    // ┘ swap any two? COMPILE ERROR
        .evalGraph()
    ```

`@KapTypeSafe` generates `.with { user from  }`, `.with { cart from  }`, `.with { promos from  }` from the data class properties. The generic `.with {}` API is equivalent but positional — named builders enforce the correct parameter at each step.

#### Troubleshooting `.with` compiler errors (4.3.0+)

`.with` is a small overload family on a *curried* receiver — `Kap<(A) -> B>.with(Kap<A>)` and `Kap<(A) -> B>.with(suspend () -> A)` — and the slot's argument must be a **producer** of `A`, never the plain value. The two classic mistakes are guarded by deprecations (issue #19), so they still fail to compile but with the fix in the message instead of the old wall of text:

You pass the plain value (`.with(user)` instead of `.with { user }`):

```text
'fun <A, B> Kap<(A) -> B>.with(value: A): Kap<B>' is deprecated.
with() needs a producer of the slot's type, not the value itself.
Write `.with { value }` (lambda) or `.with(Kap { value })`.
```

Fix: `.with { user }` (lambda) or `.with(Kap { user })` (explicit Kap, runs in parallel).

You pass a `Kap` (or value) of the **wrong type** — e.g. `.with(Kap { 42 })` when the slot expects `User`:

```text
'fun <A, B> Kap<(A) -> B>.with(wrong: Any?): Kap<B>' is deprecated.
with() takes a Kap<A> or a suspend lambda producing the slot's argument type A —
the type the next curried slot expects. The value you passed matches neither.
```

Fix: read the curried function's next parameter (that is `A`) and provide a producer of exactly that type.

Note the difference: a **lambda** with a wrong body gets a precise error (`Return type mismatch: expected 'User', actual 'String'`) — prefer lambdas and you rarely see either guard. A **non-function receiver** (`Kap.of(1).with { ... }` — the left side is not a curried function) is still reported as `Candidate ... is inapplicable because of a receiver type mismatch`; the fix is to start from a curried function (`Kap.of { a -> { b -> ... } }`, `kap(::Result)` with `@KapTypeSafe`, or `Kap.of(::twoArgFn)`). Long-term option (out of scope here): a compiler plugin emitting custom diagnostics for these cases; the deprecation guards cover the common slips today.

### `.then` — Phase barrier

=== "Raw Coroutines"

    ```kotlin
    val result = coroutineScope {
        val dA = async { fetchA() }
        val dB = async { fetchB() }
        val a = dA.await()
        val b = dB.await()
        // Where does the barrier start? You have to read every line.
        val validated = validate(a, b)
        Result(a, b, validated)
    }
    ```

=== "KAP"

    ```kotlin
    @KapTypeSafe
    data class Result(val a: A, val b: B, val validated: Validated)

    val result = kap(::Result)
        .with { a from fetchA() }             // ┐ parallel
        .with { b from fetchB() }             // ┘
        .then { validated from validate() }   // ── barrier: waits for A and B
        .evalGraph()
    ```

`.then` creates an explicit synchronization point. Everything above must complete before anything below starts.

### `.andThen` — Dependent phase

=== "Raw Coroutines"

    ```kotlin
    // Phase 1
    val ctx = coroutineScope {
        val dProfile = async { fetchProfile(userId) }
        val dPrefs = async { fetchPreferences(userId) }
        val dTier = async { fetchLoyaltyTier(userId) }
        UserContext(dProfile.await(), dPrefs.await(), dTier.await())
    }
    // Phase 2 — needs ctx
    val enriched = coroutineScope {
        val dRecs = async { fetchRecommendations(ctx.profile) }
        val dPromos = async { fetchPromotions(ctx.tier) }
        val dTrending = async { fetchTrending(ctx.prefs) }
        val dHistory = async { fetchHistory(ctx.profile) }
        EnrichedContent(dRecs.await(), dPromos.await(), dTrending.await(), dHistory.await())
    }
    // Phase 3 — needs both
    val dashboard = coroutineScope {
        val dLayout = async { renderLayout(ctx, enriched) }
        val dTrack = async { trackAnalytics(ctx, enriched) }
        FinalDashboard(dLayout.await(), dTrack.await())
    }
    ```

=== "KAP (named builders)"

    ```kotlin
    // With @KapTypeSafe on UserContext, EnrichedContent, and FinalDashboard
    val dashboard: FinalDashboard = kap(::UserContext)
        .with { profile from fetchProfile(userId) }       // ┐
        .with { preferences from fetchPreferences(userId) }   // ├─ phase 1
        .with { loyaltyTier from fetchLoyaltyTier(userId) }   // ┘
        .andThen { ctx ->                    // ── barrier: ctx available
            kap(::EnrichedContent)
                .with { recommendations from fetchRecommendations(ctx.profile) }  // ┐
                .with { promotions from fetchPromotions(ctx.tier) }               // ├─ phase 2
                .with { trending from fetchTrending(ctx.prefs) }                  // │
                .with { history from fetchHistory(ctx.profile) }                  // ┘
                .andThen { enriched ->                         // ── barrier
                    kap(::FinalDashboard)
                        .with { layout from renderLayout(ctx, enriched) }     // ┐ phase 3
                        .with { analytics from trackAnalytics(ctx, enriched) }   // ┘
                }
        }
        .evalGraph()
    ```

=== "KAP (generic API)"

    ```kotlin
    val dashboard: FinalDashboard = kap(::UserContext)
        .with { fetchProfile(userId) }       // ┐
        .with { fetchPreferences(userId) }   // ├─ phase 1
        .with { fetchLoyaltyTier(userId) }   // ┘
        .andThen { ctx ->                    // ── barrier: ctx available
            kap(::EnrichedContent)
                .with { fetchRecommendations(ctx.profile) }  // ┐
                .with { fetchPromotions(ctx.tier) }           // ├─ phase 2
                .with { fetchTrending(ctx.prefs) }            // │
                .with { fetchHistory(ctx.profile) }           // ┘
                .andThen { enriched ->                         // ── barrier
                    kap(::FinalDashboard)
                        .with { renderLayout(ctx, enriched) }     // ┐ phase 3
                        .with { trackAnalytics(ctx, enriched) }   // ┘
                }
        }
        .evalGraph()
    ```

24 lines of nested `coroutineScope`/`async`/`await` vs 14 lines of flat chain. The dependency graph **is** the code shape.

---

## Level 2 — Common Patterns

### Composition styles

=== "kap + @KapTypeSafe (recommended)"

    ```kotlin
    @KapTypeSafe
    data class Dashboard(val user: String, val cart: String, val promos: String)

    val result = kap(::Dashboard)
        .with { user from fetchUser() }
        .with { cart from fetchCart() }
        .with { promos from fetchPromos() }
        .evalGraph()
    ```

=== "kap + with (generic API)"

    ```kotlin
    val result = kap(::Dashboard)
        .with { fetchUser() }
        .with { fetchCart() }
        .with { fetchPromos() }
        .evalGraph()
    ```

=== "combine (suspend lambdas — deprecated)"

    ```kotlin
    // WARNING: the suspend-lambda combine family is deprecated (WARNING level)
    // and will be removed in a future release — prefer zip/combine over Kaps.
    val result = combine(
        { fetchUser() },
        { fetchCart() },
        { fetchPromos() },
    ) { user, cart, promos -> Dashboard(user, cart, promos) }
        .evalGraph()
    ```

=== "zip (pre-built Kaps)"

    ```kotlin
    val result = zip(
        Kap { fetchUser() },
        Kap { fetchCart() },
        Kap { fetchPromos() },
    ) { user, cart, promos -> Dashboard(user, cart, promos) }
        .evalGraph()
    ```

=== "pair / triple (deprecated)"

    ```kotlin
    // Also deprecated suspend-lambda helpers — use zip with ::Pair / ::Triple.
    val (user, cart) = pair({ fetchUser() }, { fetchCart() }).evalGraph()
    val (a, b, c) = triple({ fetchA() }, { fetchB() }, { fetchC() }).evalGraph()
    ```

`zip` and `combine` support arities 2-22.

### Partial failure

**Use this when:** one service can fail but you still want the rest.

=== "Raw Coroutines"

    ```kotlin
    // supervisorScope is manual and error-prone
    val result = supervisorScope {
        val dUser = async { fetchUserMayFail() }
        val dCart = async { fetchCartAlways() }
        val dConfig = async { fetchConfigAlways() }
        val user = try { dUser.await() } catch (e: Exception) { "anonymous" }
        val cart = dCart.await()
        val config = dConfig.await()
        PartialDashboard(user, cart, config)
    }
    ```

=== "KAP"

    **Without `settled` — one failure cancels everything:**

    ```kotlin
    @KapTypeSafe
    data class Dashboard(val user: String, val cart: String, val config: String)

    val dashboard = kap(::Dashboard)
        .with { user from fetchUser() }     // throws! → cart and config CANCELLED
        .with { cart from fetchCart() }      // never runs
        .with { config from fetchConfig() }  // never runs
        .evalGraph()
    // RuntimeException — entire dashboard lost. Cart and config were fine.
    ```

    **With `settled { }` — failure wrapped, siblings continue:**

    ```kotlin
    // The type changes: user becomes Result<String> instead of String
    @KapTypeSafe
    data class Dashboard(val user: Result<String>, val cart: String, val config: String)

    val dashboard = kap(::Dashboard)
        .with(DashboardKap.user from settled { fetchUser() })   // Result<String> — won't cancel siblings
        .with { cart from fetchCart() }                         // String — runs normally
        .with { config from fetchConfig() }                     // String — runs normally
        .evalGraph()
    // Dashboard(user=Result.failure(RuntimeException), cart=cart-ok, config=config-ok)

    // Use the result with a fallback:
    val userName = dashboard.user.getOrDefault("anonymous")  // "anonymous"
    ```

Since 4.1.0 `settled` (and every other CONVERT/RETRY operator) runs its operand inside its own `coroutineScope`, so a failure inside a **nested** parallel graph (`traverse`/`with`/`zip` children) is converted to `Result.failure` too instead of cancelling the surrounding chain — the Isolation law (see [error semantics](../design/error-semantics.md)). The escape hatch `Kap<A>.isolated()` applies the same scope boundary to any graph you hand to a third party.

#### `timed { }` — Measure any call without manual instrumentation

The `timed { }` shorthand wraps a call so it returns `TimedResult<A>` — the value plus its wall-clock duration:

```kotlin
@KapTypeSafe
data class Dashboard(val user: String, val latency: TimedResult<String>)

val dashboard = kap(::Dashboard)
    .with { user from fetchUser() }
    .with(DashboardKap.latency from timed { fetchSlowService() })   // TimedResult(value, duration)
    .evalGraph()

println(dashboard.latency.duration) // 230.ms
println(dashboard.latency.value)    // "slow-result"
```

Like `settled { }`, `timed { }` is a top-level shorthand for `Kap { block() }.timed()`. Use it inline in `.with` calls to measure individual branches without restructuring your graph.

#### `traverseSettled` — Collect ALL results, no cancellation

=== "Raw Coroutines"

    ```kotlin
    // supervisorScope + try/catch per item
    val results = supervisorScope {
        ids.map { id ->
            async {
                try { Result.success(fetchUser(id)) }
                catch (e: Exception) { Result.failure(e) }
            }
        }.awaitAll()
    }
    ```

=== "KAP"

    ```kotlin
    val ids = listOf(1, 2, 3, 4, 5)
    val results: List<Result<String>> = ids.traverseSettled { id ->
        Kap {
            if (id % 2 == 0) throw RuntimeException("fail-$id")
            "user-$id"
        }
    }.evalGraph()
    // successes=[user-1, user-3, user-5], failures=[fail-2, fail-4]
    ```

### Collections

**Use this when:** you have a list of items to process in parallel with bounded concurrency.

#### `traverse`

=== "Raw Coroutines"

    ```kotlin
    // Manual Semaphore management
    val semaphore = Semaphore(10)
    val results = coroutineScope {
        userIds.map { id ->
            async {
                semaphore.withPermit {
                    fetchUser(id)
                }
            }
        }.awaitAll()
    }
    ```

=== "Arrow"

    ```kotlin
    val results = userIds.parMap(concurrency = 10) { id ->
        fetchUser(id)
    }
    ```

=== "KAP"

    ```kotlin
    val results = userIds.traverse(concurrency = Concurrency(10)) { id ->
        Kap { fetchUser(id) }
    }.evalGraph()
    ```

#### `traverseDiscard` — Fire-and-forget

=== "Raw Coroutines"

    ```kotlin
    val semaphore = Semaphore(5)
    coroutineScope {
        userIds.map { id ->
            async {
                semaphore.withPermit { notifyUser(id) }
            }
        }.awaitAll()
    }
    // Result discarded — only side-effects matter
    ```

=== "Arrow"

    ```kotlin
    userIds.parMap(concurrency = 5) { id ->
        notifyUser(id)
    }
    // Arrow's parMap returns results; discard them manually
    ```

=== "KAP"

    ```kotlin
    userIds.traverseDiscard(concurrency = Concurrency(5)) { id ->
        Kap { notifyUser(id) }
    }.evalGraph()
    ```

#### `sequence` / `sequence(concurrency)`

=== "Raw Coroutines"

    ```kotlin
    val semaphore = Semaphore(10)
    val results = coroutineScope {
        userIds.map { id ->
            async { semaphore.withPermit { fetchUser(id) } }
        }.awaitAll()
    }
    ```

=== "Arrow"

    ```kotlin
    val results = userIds.parMap(concurrency = 10) { id ->
        fetchUser(id)
    }
    // Arrow has no pre-built effect list to sequence;
    // use parMap over the original collection instead
    ```

=== "KAP"

    ```kotlin
    val kaps: List<Kap<String>> = userIds.map { id -> Kap { fetchUser(id) } }
    val results: List<String> = kaps.sequence(concurrency = Concurrency(10)).evalGraph()
    ```

### Error handling

**Use this when:** you need fallbacks, timeouts, or retries.

#### `.timeout(duration: Timeout, default)`

=== "Raw Coroutines"

    ```kotlin
    val result = withTimeoutOrNull(500) { fetchSlowService() } ?: "fallback-value"
    ```

=== "Arrow"

    ```kotlin
    // Arrow has no built-in timeout combinator; use kotlinx.coroutines directly:
    val result = withTimeoutOrNull(500) { fetchSlowService() } ?: "fallback-value"
    ```

=== "KAP"

    ```kotlin
    val result = Kap { fetchSlowService() }
        .timeout(Timeout(500.milliseconds), "fallback-value")
        .evalGraph()
    ```

#### `.timeoutAsFailure(duration: Timeout)` — a timeout that retry/recover can handle

`timeout(duration: Timeout)` fails with `TimeoutCancellationException`, which is a `CancellationException` — and by law every `retry` rethrows cancellations, so `timeout(Timeout(d)).retry(...)` **never retries a slow call**. Use `timeoutAsFailure(Timeout(d))` when the timeout should be an ordinary failure (`KapTimeoutException`) that `retry`, `recover` and `settled` can handle:

```kotlin
val result = Kap { fetchSlowService() }
    .timeoutAsFailure(Timeout(2.seconds))   // KapTimeoutException, not a cancellation
    .retry(Schedule.times<Throwable>(RepeatCount(3)))  // retries slow calls too (kap-resilience)
    .evalGraph()
```

There is also a `timeout(duration: Timeout, fallback: Kap<A>)` overload that runs a fallback graph on expiry.

#### `.recover { }` / `.recoverWith { }`

=== "Raw Coroutines"

    ```kotlin
    val result = try {
        fetchUser()
    } catch (e: Exception) {
        "recovered"
    }
    ```

=== "Arrow"

    ```kotlin
    val result = Either.catch { fetchUser() }
        .getOrElse { "recovered" }
    ```

=== "KAP"

    ```kotlin
    val result = Kap<String> { throw RuntimeException("fail") }
        .recover { "recovered" }
        .evalGraph()
    ```

#### `.retry(maxAttempts: MaxAttempts, delay: FixedDelay, backoff)`

Simple retry (for composable Schedule-based retry, see [kap-resilience](kap-resilience.md)):

=== "Raw Coroutines"

    ```kotlin
    var result: String? = null
    var lastError: Exception? = null
    repeat(3) { attempt ->
        try {
            result = flakyService()
            return@repeat
        } catch (e: Exception) {
            lastError = e
            delay(10L * (attempt + 1))  // manual backoff
        }
    }
    result ?: throw lastError!!
    ```

=== "Arrow"

    ```kotlin
    // Arrow's Schedule can express retry policies, but requires arrow-resilience:
    val result = Schedule.recurs<Throwable>(3)
        .and(Schedule.exponential<Throwable>(Delay(10.milliseconds)))
        .retry { flakyService() }
    ```

=== "KAP"

    ```kotlin
    val result = Kap { flakyService() }
        .retry(MaxAttempts(3), delay = FixedDelay(10.milliseconds))
        .evalGraph()
    ```

#### `.ensure(error) { predicate }` / `.ensureNotNull(error) { extract }`

=== "Raw Coroutines"

    ```kotlin
    val age = fetchAge()
    if (age < 18) throw IllegalArgumentException("Must be 18+")

    val user = fetchUserOrNull()
        ?: throw NoSuchElementException("User not found")
    ```

=== "Arrow"

    ```kotlin
    // Arrow's either { } block provides ensure via Raise:
    val result: Either<String, Int> = either {
        val age = fetchAge()
        ensure(age >= 18) { "Must be 18+" }
        age
    }

    val result2: Either<String, User> = either {
        val user = fetchUserOrNull()
        ensureNotNull(user) { "User not found" }
        user
    }
    ```

=== "KAP"

    ```kotlin
    val result = Kap { fetchAge() }
        .ensure(IllegalArgumentException("Must be 18+")) { it >= 18 }
        .evalGraph()

    val result2 = Kap { fetchUserOrNull() }
        .ensureNotNull(NoSuchElementException("User not found")) { it }
        .evalGraph()
    ```

#### `catching { }` — Exception-safe Result

=== "Raw Coroutines"

    ```kotlin
    val result: Result<String> = try {
        Result.success(riskyOperation())
    } catch (e: Exception) {
        Result.failure(e)
    }
    ```

=== "Arrow"

    ```kotlin
    val result: Either<Throwable, String> = Either.catch { riskyOperation() }
    // Either.Right("value") or Either.Left(exception)
    ```

=== "KAP"

    ```kotlin
    val result: Result<String> = catching { riskyOperation() }
    // Result.success("value") or Result.failure(exception)
    ```

#### `.orElse(other)` / `firstSuccessOf`

=== "Raw Coroutines"

    ```kotlin
    val result = try {
        source1()
    } catch (e: Exception) {
        try {
            source2()
        } catch (e: Exception) {
            source3()  // nested try/catch hell
        }
    }
    ```

=== "KAP"

    ```kotlin
    val result = firstSuccessOf(
        Kap { source1() },  // fails
        Kap { source2() },  // fails
        Kap { source3() },  // wins
    ).evalGraph()

    // Or: chained fallback
    val result2 = Kap<String> { throw RuntimeException("fail") }
        .orElse(Kap { "fallback-ok" })
        .evalGraph()
    ```

### Racing

**Use this when:** you want the first *success* from multiple sources (an early failure does not win — it only surfaces when every racer fails, accumulated as suppressed exceptions).

#### `raceN(c1, c2, ..., cN)` — First to succeed wins, rest cancelled

=== "Raw Coroutines"

    ```kotlin
    // Complex select expression
    val result = coroutineScope {
        select {
            async { fetchFromRegionUS() }.onAwait { it }
            async { fetchFromRegionEU() }.onAwait { it }
            async { fetchFromRegionAP() }.onAwait { it }
        }
        // Problem: losing coroutines not cancelled automatically
    }
    ```

=== "Arrow"

    ```kotlin
    val result = raceN(
        { fetchFromRegionUS() },
        { fetchFromRegionEU() },
        { fetchFromRegionAP() },
    )
    ```

=== "KAP"

    ```kotlin
    val fastest = raceN(
        Kap { fetchFromRegionUS() },   // 100ms
        Kap { fetchFromRegionEU() },   // 30ms
        Kap { fetchFromRegionAP() },   // 60ms
    ).evalGraph()
    // Returns EU at 30ms. US and AP cancelled automatically.
    ```

#### `race(fa, fb)` — Two-way race

=== "Raw Coroutines"

    ```kotlin
    val winner = coroutineScope {
        select {
            async { delay(100); "slow" }.onAwait { it }
            async { delay(30); "fast" }.onAwait { it }
        }
        // Loser coroutine still running — must cancel manually
    }
    ```

=== "Arrow"

    ```kotlin
    val winner = raceN(
        { delay(100); "slow" },
        { delay(30); "fast" },
    )
    // "fast" at 30ms, loser cancelled automatically
    ```

=== "KAP"

    ```kotlin
    val winner = race(
        Kap { delay(100); "slow" },
        Kap { delay(30); "fast" },
    ).evalGraph()
    // "fast" at 30ms, loser cancelled automatically
    ```

#### `raceAll(list)` — Race a dynamic list

=== "Raw Coroutines"

    ```kotlin
    val fastest = coroutineScope {
        val jobs = regions.map { region -> async { fetchFrom(region) } }
        select {
            jobs.forEach { deferred ->
                deferred.onAwait { it }
            }
        }
        // Must manually cancel remaining jobs
        jobs.forEach { it.cancel() }
    }
    ```

=== "Arrow"

    ```kotlin
    // Arrow's raceN supports a fixed number of args (max 9), not a dynamic list.
    // For a dynamic list, you'd need to implement it manually:
    val fastest = coroutineScope {
        select {
            regions.map { region ->
                async { fetchFrom(region) }
            }.forEach { deferred ->
                deferred.onAwait { it }
            }
        }
    }
    ```

=== "KAP"

    ```kotlin
    val replicas = regions.map { region -> Kap { fetchFrom(region) } }
    val fastest = raceAll(replicas).evalGraph()
    // Losers cancelled automatically
    ```

---

## Level 3 — Advanced

### Construction utilities

#### `Kap { }` — Wrap a suspend lambda

```kotlin
val effect: Kap<String> = Kap { fetchUser() }  // nothing runs yet
val result: String = effect.evalGraph()       // NOW it runs
```

#### `kap(f)` — Curry a function for `.with` chains

Works with constructor refs, function refs, and lambdas:

```kotlin
// Constructor reference
@KapTypeSafe
data class Greeting(val name: String, val message: String)

val g1 = kap(::Greeting).with { name from fetchName() }.with { message from "hello" }.evalGraph()

// Lambda — use Kap.of with manual currying
val greet: (String, Int) -> String = { name, age -> "Hi $name, you're $age" }
val g2 = Kap.of { name: String -> { age: Int -> greet(name, age) } }
    .with { fetchName() }.with { fetchAge() }.evalGraph()

// Function — annotate with @KapTypeSafe for named builders
@KapTypeSafe
fun buildSummary(name: String, items: Int): String = "$name has $items items"
val g3 = kap(::buildSummary).with { name from fetchName() }.with { items from 5 }.evalGraph()
```

#### `Kap.of(value)` / `Kap.empty` / `Kap.failed(error)` / `Kap.defer { }`

`of`, `empty`, `failed` and `defer` are companion members (since 4.1.0) — no `import kap.of` needed:

```kotlin
val pure: Kap<Int> = Kap.of(42)                              // pure value
val unit: Kap<Unit> = Kap.empty                              // Unit computation
val failed: Kap<Nothing> = Kap.failed(RuntimeException("boom")) // wrapped failure
val lazy: Kap<String> = Kap.defer { Kap { expensiveSetup() } } // lazy construction
```

### `.thenValue`

Unlike `.then` which creates a real barrier, `.thenValue` fills a slot sequentially without blocking parallel siblings:

=== "Raw Coroutines"

    ```kotlin
    val result = coroutineScope {
        val dContent = async { fetchContent() }
        val dSidebar = async { fetchSidebar() }
        val content = dContent.await()
        val sidebar = dSidebar.await()
        val timestamp = computeTimestamp()  // sequential, but you manually thread it
        Page(content, sidebar, timestamp)
    }
    ```

=== "KAP"

    ```kotlin
    @KapTypeSafe
    data class Page(val content: Content, val sidebar: Sidebar, val timestamp: Timestamp)

    val result = kap(::Page)
        .with { content from fetchContent() }                    // parallel
        .with { sidebar from fetchSidebar() }                    // parallel
        .thenValue { timestamp from computeTimestamp() }  // sequential fill, no barrier
        .evalGraph()
    ```

### Flow integration

=== "Raw Coroutines"

    ```kotlin
    // Manual concurrency in Flow
    userIdFlow
        .flatMapMerge(concurrency = 5) { id ->
            flow { emit(fetchUser(id)) }
        }
        .collect { user -> process(user) }
    ```

=== "KAP"

    ```kotlin
    // Parallel Flow processing
    userIdFlow
        .mapKap(concurrency = Concurrency(5)) { id -> Kap { fetchUser(id) } }
        .collect { user -> process(user) }
    ```

#### `Flow.mapKapOrdered` — Preserve upstream order

=== "Raw Coroutines"

    ```kotlin
    // channelFlow + manual index tracking to preserve order
    val results: Flow<String> = channelFlow {
        val buffer = ConcurrentHashMap<Int, String>()
        var nextIndex = 0
        val semaphore = Semaphore(5)
        userIdFlow.collectIndexed { index, id ->
            semaphore.acquire()
            launch {
                val result = fetchUser(id)
                buffer[index] = result
                semaphore.release()
                // Flush in-order results... (complex bookkeeping)
            }
        }
    }
    ```

=== "KAP"

    ```kotlin
    val results: Flow<String> = userIdFlow
        .mapKapOrdered(concurrency = Concurrency(5)) { id -> Kap { fetchUser(id) } }
    // Results arrive in the same order as the input Flow
    ```

#### `Flow.firstAsKap()`

=== "Raw Coroutines"

    ```kotlin
    val result: String = userIdFlow.first()
    // Direct, but not composable with other Kap chains
    ```

=== "KAP"

    ```kotlin
    val first: Kap<String> = userIdFlow.firstAsKap()
    val result = first.evalGraph()
    // Composable — can .map, .recover, .timeout, combine with other Kaps
    ```

### Memoization

=== "Raw Coroutines"

    ```kotlin
    // Manual Mutex + double-checked locking
    private val mutex = Mutex()
    private var cached: String? = null

    suspend fun fetchOnce(): String {
        cached?.let { return it }
        return mutex.withLock {
            cached?.let { return it }
            val result = expensiveCall()
            cached = result
            result
        }
    }
    // Caches failures too. Transient error? Cached forever.
    ```

=== "KAP — `.memoize()`"

    ```kotlin
    val fetchOnce = Kap { expensiveCall() }.memoize()
    val a = fetchOnce.evalGraph() // runs the actual call
    val b = fetchOnce.evalGraph() // cached, instant
    ```

=== "KAP — `.memoizeOnSuccess()`"

    ```kotlin
    var callCount = 0
    val fetchOnce = Kap { callCount++; "expensive-result" }.memoizeOnSuccess()

    val a = fetchOnce.evalGraph()  // runs, callCount=1
    val b = fetchOnce.evalGraph()  // cached, callCount still 1
    // If first call FAILS? Not cached. Next call retries.
    ```

### Shared state — `Ref` (4.3.0)

`Ref<A>` is the typed atomic mutable reference for the shared state that does not need STM: every operation runs under a `Mutex`, so concurrent updates never lose writes, and cancellation while waiting for the lock leaves the value untouched.

```kotlin
val counter = Ref.of(0).evalGraph()          // a Kap builds the reference

val graph = Kap.of { a: Int -> { b: Int -> a + b } }
    .with { counter.update { it + 1 } }      // atomic read-modify-write
    .with { counter.update { it + 1 } }
graph.evalGraph()
// counter.get().evalGraph() == 2
```

| Operation | Effect |
|---|---|
| `get(): Kap<A>` | reads the current value |
| `set(a): Kap<Unit>` | replaces it |
| `update { a -> a' }: Kap<A>` | atomic transform, returns the new value |
| `modify { a -> next to result }: Kap<B>` | general read-modify-write with a separate result |

The function passed to `update`/`modify` must be pure, fast and must not call back into the same `Ref` (that would deadlock — the mutex is not reentrant).

#### Non-suspending state — `SyncCell` / `Ref.sync`

`Ref` operations are `Kap`s over a `Mutex`, so every read and write is a suspension point. An SPI that **cannot suspend** — `KapTracer.onEvent`, a listener, a shutdown hook — gets the same state as a `SyncCell`: a lock-free atomic register (compare-and-set, no coroutines, no lock) with the `Ref` value semantics.

```kotlin
class Metrics : KapTracer {
    private val events = Ref.sync(0)              // or SyncCell.of(0)
    override fun onEvent(event: TraceEvent) {
        val previous = events.getAndUpdate { it + 1 }   // atomic; returns the previous count
        if (previous == 0) log.firstEvent(event)
    }
}
```

| Operation | Effect |
|---|---|
| `get(): A` | reads the current value |
| `set(a: A)` | replaces it |
| `update { a -> a' }: A` | atomic transform, returns the **new** value |
| `getAndUpdate { a -> a' }: A` | atomic transform, returns the **previous** value |
| `modify { a -> next to result }: B` | general read-modify-write with a separate result |

Laws (`SyncCellTest`, real threads and latches, no sleeps): concurrent updates never lose a write (`N` threads × `M` increments leave `N * M`), every previous value is handed out exactly once, a compare-and-set idiom claims its value exactly once, reads observe whole values, and a throwing transform leaves the cell untouched. The transform may be re-invoked under contention, so it must be pure and must not call back into the same cell.

### Interop

#### `Deferred.toKap()` / `Kap.toDeferred(scope)`

Bridge between existing coroutine code and KAP. Useful when you have a `Deferred` from a library or legacy code and want to compose it with other `Kap` combinators (`.map`, `.recover`, `.timeout`, parallel `.with` chains, etc.).

```kotlin
val deferred: Deferred<String> = scope.async { fetchUser() }
val kap: Kap<String> = deferred.toKap()
val result = kap.evalGraph()
```

#### `(suspend () -> A).toKap()`

```kotlin
val lambda: suspend () -> String = { fetchUser() }
val kap: Kap<String> = lambda.toKap()
```

#### `computation { }` — Imperative builder

=== "Raw Coroutines"

    ```kotlin
    val result = coroutineScope {
        val user = fetchDashUser()     // sequential
        val cart = fetchDashCart()      // sequential, could be parallel
        "$user has $cart"
    }
    ```

=== "Arrow"

    ```kotlin
    // Arrow's either { } block provides similar monadic composition:
    val result: Either<Throwable, String> = either {
        val user = Either.catch { fetchDashUser() }.bind()
        val cart = Either.catch { fetchDashCart() }.bind()
        "$user has $cart"
    }
    ```

=== "KAP"

    ```kotlin
    val result = computation {
        val user = Kap { fetchDashUser() }.bind()
        val cart = Kap { fetchDashCart() }.bind()
        "$user has $cart"
    }.evalGraph()
    ```

### Observability

```kotlin
@KapTypeSafe
data class Dashboard(val user: String, val config: String)

val tracer = KapTracer { event ->
    when (event) {
        is TraceEvent.Started -> logger.info("${event.name.value} started")
        is TraceEvent.Succeeded -> metrics.timer(event.name.value).record(event.duration)
        is TraceEvent.Failed -> logger.error("${event.name.value} failed", event.error)
    }
}

val result = kap(::Dashboard)
    .with(DashboardKap.user   from Kap { fetchUser()   }.traced(OperationName("fetch-user"), tracer))
    .with(DashboardKap.config from Kap { fetchConfig() }.traced(OperationName("fetch-config"), tracer))
    .evalGraph()
```

#### Metrics — the `Meter` SPI

`Meter` is the small multiplatform seam between KAP code and any metrics
registry: counters by name+tags, timers that take the call, gauges read at
scrape time. `Meter.Noop` is the strict OFF value: the block runs bare, with
no clock read and zero allocation. `MetricName`, `TagKey` and `TagValue` are
inline value classes, so a blank name or tag key cannot reach a registry and
the three roles cannot be swapped; an empty tag value stays legal (Prometheus
allows it).

```kotlin
val meter: Meter = if (metricsEnabled) MicrometerMeter(registry) else Meter.Noop

meter.increment(MetricName("poller.cycles"))
meter.increment(MetricName("turns.sealed"), Tags.of(TagKey("outcome") to TagValue("failed")))

// timed operations take the call — the OFF meter just runs it
val answer = meter.time(MetricName("brain.request")) { brain.ask(prompt) }

// gauges are read at scrape time, never cached
meter.gauge(MetricName("outbox.depth"), Tags.of(TagKey("lane") to TagValue("main"))) {
    outbox.depth().toDouble()
}
```

Instrumentation must never break the measured code. Wrap a foreign
implementation once so a throwing meter is reported (never silently swallowed)
while the measured block's value and exception pass through untouched:

```kotlin
val meter = Meter.guarded(MicrometerMeter(registry)) { failure ->
    log.warn("metrics failure in ${failure.operation} ${failure.name.value}", failure.error)
}
```

Build `Tags` values once at wiring time and reuse them on the hot path. The
SPI ships with its laws (`MeterLawsTest`): the no-op is inert, tags never
rewrite the metric name, a throwing meter cannot affect the block, and a timed
suspend block records exactly once under cancellation. The optional
`kap-micrometer` module implements the SPI over a Micrometer `MeterRegistry`.

### Utilities

#### `.keepFirst` / `.keepSecond`

Run both in parallel, keep only one result:

=== "Raw Coroutines"

    ```kotlin
    val user = coroutineScope {
        val dUser = async { fetchUser() }
        val dLog = async { logAccess() }
        dLog.await()    // must explicitly await to ensure it completes
        dUser.await()   // easy to forget awaiting the side-effect
    }
    ```

=== "Arrow"

    ```kotlin
    val user = parZip(
        { fetchUser() },
        { logAccess() },
    ) { user, _ -> user }   // both run, manually discard second
    ```

=== "KAP"

    ```kotlin
    val user = Kap { fetchUser() }
        .keepFirst(Kap { logAccess() })  // both run, only user returned
        .evalGraph()
    ```

#### `.discard()` / `.peek { }`

```kotlin
val unit = Kap { fetchUser() }.discard().evalGraph()  // runs but returns Unit

val user = Kap { fetchUser() }
    .peek { println("Fetched: $it") }  // side-effect, returns original value
    .evalGraph()
```

#### `.on(context)` / `.named(name)`

```kotlin
val result = Kap { readFile() }
    .on(Dispatchers.IO)          // switch dispatcher
    .named(OperationName("file-read"))          // coroutine name for debugging
    .evalGraph()
```

#### `.evalGraph()` — Execute from any suspend context

```kotlin
suspend fun myFunction(): String {
    return Kap { fetchUser() }.evalGraph()
}
```

#### `delayed(duration, value)` / `.withOrNull(fa)`

```kotlin
val result = delayed(100.milliseconds, "delayed-value").evalGraph()

// withOrNull fills a NULLABLE slot of a curried function — passes null when the Kap is null
val insurance: Kap<String>? = null
val booking = kap(::Booking)                       // Booking(flight: String, insurance: String?)
    .with { flight from fetchFlight() }
    .withOrNull(insurance)                          // insurance slot gets null, no launch
    .evalGraph()
```

### Execution model

`Kap<A>` is **lazy** — nothing runs until `.evalGraph()`:

```kotlin
@KapTypeSafe
data class Dashboard(val user: String, val cart: String, val promos: String)

val plan: Kap<Dashboard> = kap(::Dashboard)
    .with { user from fetchDashUser() }
    .with { cart from fetchDashCart() }
    .with { promos from fetchDashPromos() }

println("Plan built. Nothing has executed yet.")
println("plan is: ${plan::class.simpleName}")

val result: Dashboard = plan.evalGraph()  // NOW it runs
```

**Key guarantees:**

- **Structured concurrency**: All parallel branches run inside `coroutineScope`. One fails → siblings cancel.
- **Cancellation safety**: `CancellationException` is never caught. All combinators re-throw it.
- **Context propagation**: `withContext(MDCContext()) { graph.evalGraph() }` propagates context to all branches (`evalGraph()` takes no arguments); the `context` Kap captures the caller's context inside a graph.
- **No reflection**: All type safety is compile-time. Zero runtime overhead.
- **Algebraic laws**: Functor, Applicative, Monad — property-tested via Kotest. See [LAWS.md](https://github.com/damian-rafael-lattenero/kap/blob/master/LAWS.md).

---

## API Reference Map

| I want to... | Use this |
|---|---|
| Run tasks in parallel (named) | `.with { paramName from  }` via `@KapTypeSafe` |
| Run tasks in parallel (generic) | `.with { }` |
| Wait for all before continuing | `.then { }` / `.then { paramName from  }` |
| Use previous result in next phase | `.andThen { ctx -> }` |
| Handle one failure without cancelling rest | `settled { }` |
| Process a list with bounded concurrency | `traverse(Concurrency(n)) { }` |
| Retry on failure | `.retry(maxAttempts: MaxAttempts, delay = FixedDelay(…))` (core) / `.retry(schedule)` (kap-resilience) |
| Timeout with fallback | `.timeout(duration: Timeout, default)` |
| Timeout that retry can handle | `.timeoutAsFailure(duration: Timeout)` |
| Recover from errors | `.recover { }` |
| Race multiple sources | `raceN(c1, c2, c3)` |
| Cache computation result | `.memoizeOnSuccess()` |
| Guaranteed resource cleanup | `bracket(acquire, use, release)` |
