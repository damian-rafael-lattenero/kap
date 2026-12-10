package kap

import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** 0-based retry attempt: the first retry after the initial run is 0. */
inline value class AttemptIndex(val value: Int) {
    init { require(value >= 0) { "attempt index must be >= 0, was $value" } }
}

/** Number of retries allowed after the first attempt. Zero means none. */
inline value class RepeatCount(val value: Int) {
    init { require(value >= 0) { "repeat count must be >= 0, was $value" } }
}

/** A wait between attempts. Non-negative; INFINITE is allowed and is observationally Done. */
inline value class Delay(val value: Duration) {
    init { require(value >= Duration.ZERO) { "delay must be >= 0, was $value" } }
}

/** A cap on a computed delay. Non-negative; INFINITE means no cap. */
inline value class MaxDelay(val value: Duration) {
    init { require(value >= Duration.ZERO) { "max delay must be >= 0, was $value" } }
}

/** Total wall-time budget across retries. Non-negative; INFINITE is allowed. */
inline value class TimeBudget(val value: Duration) {
    init { require(value >= Duration.ZERO) { "time budget must be >= 0, was $value" } }
}

/** Exponential growth multiplier. Strictly positive; 2.0 doubles each retry. */
inline value class BackoffFactor(val value: Double) {
    init { require(value > 0.0) { "backoff factor must be > 0, was $value" } }
}

/** Jitter spread in [0.0, 1.0]: each delay is multiplied by 1 ± factor. */
inline value class JitterFactor(val value: Double) {
    init { require(value in 0.0..1.0) { "jitter factor must be in [0.0, 1.0], was $value" } }
}

/** Consecutive quiet inputs that end a debounce window. Zero stops immediately. */
inline value class QuietWindow(val value: Int) {
    init { require(value >= 0) { "quiet window must be >= 0, was $value" } }
}

/** The default jitter spread: ±50% around each computed delay. */
private const val DEFAULT_JITTER_FACTOR: Double = 0.5

/**
 * A composable retry policy that decides whether to continue and how long to wait.
 *
 * Schedules are descriptions -- they don't execute anything. Combine them with
 * [and] (both must agree) or [or] (either can continue), then pass to
 * [Kap.retry].
 *
 * ```
 * val policy = Schedule.times<Throwable>(RepeatCount(5)) and
 *     Schedule.exponential(Delay(100.milliseconds)) and
 *     Schedule.doWhile { it is IOException }
 *
 * Kap { fetchUser() }.retry(policy)
 * ```
 *
 * ## The schedule semiring
 *
 * [and] is **multiplication** and [or] is **addition**, with delays merged as
 * `max` and `min` respectively. A [Decision.Done] behaves as the delay `+∞`
 * (an infinite wait is a stop), which makes the algebra total:
 *
 * | Law | Property |
 * |---|---|
 * | `or` associative / commutative | `(a or b) or c == a or (b or c)`, `a or b == b or a` |
 * | `and` associative / commutative | `(a and b) and c == a and (b and c)`, `a and b == b and a` |
 * | Additive identity | `a or Schedule.never() == a` |
 * | Multiplicative identity | `a and Schedule.immediate() == a` |
 * | Multiplicative annihilator | `a and Schedule.never() == Schedule.never()` |
 * | Distributivity | `a and (b or c) == (a and b) or (a and c)` |
 *
 * Because `max`/`min` on the extended non-negative reals form a distributive
 * lattice, `or`/`and` also satisfy the idempotent laws (`a or a == a`,
 * `a and a == a`). The laws are property-tested in `ScheduleLawsTest`.
 *
 * Two boundary notes: the law statements compare underlying decisions, and a
 * [Decision.Continue] whose [Delay] is [Duration.INFINITE] is observationally
 * [Decision.Done] (a retry that waits forever stops). Schedules produced by
 * the factories only yield finite delays unless an explicit [MaxDelay] of
 * [Duration.INFINITE] is passed.
 */
class Schedule<A>(
    @PublishedApi internal val decide: (attempt: AttemptIndex, value: A) -> Decision,
) {
    sealed class Decision {
        data class Continue(val delay: Delay) : Decision()
        data object Done : Decision()
    }

    // A policy algebra is a wide factory surface by nature; the 4.3 delays
    // overloads (array + list) push it past the default object threshold.
    @Suppress("TooManyFunctions")
    companion object {
        /**
         * Retry up to [n] times (total attempts = n + 1 including the first).
         *
         * @param n number of retries allowed after the first attempt.
         * @return a schedule that continues for attempts `0..n-1` and is
         *   [Decision.Done] from attempt `n` on.
         */
        fun <A> times(n: RepeatCount): Schedule<A> = Schedule { attempt, _ ->
            if (attempt.value < n.value) Decision.Continue(Delay(ZERO)) else Decision.Done
        }

        /**
         * Retry with a fixed delay between attempts, unlimited count.
         *
         * @param duration the wait between consecutive attempts.
         * @return a schedule that always continues with [duration].
         */
        fun <A> spaced(duration: Delay): Schedule<A> = Schedule { _, _ ->
            Decision.Continue(duration)
        }

        /**
         * A schedule that waits exactly [delays] in order: the first retry waits
         * `delays[0]`, the second `delays[1]`, and so on. Once the sequence is
         * exhausted the schedule is [Decision.Done]; an empty sequence is done
         * immediately (no retries).
         *
         * Kotlin forbids `vararg` parameters of value-class types, and
         * [Delay] is a value class, so the "literal" form takes an array —
         * pass `arrayOf(...)` or spread an existing one:
         * ```
         * Kap { fetch() }.retry(Schedule.delays(arrayOf(Delay(100.milliseconds), Delay(2.seconds))))
         * val delays = arrayOf(Delay(100.milliseconds), Delay(500.milliseconds))
         * Kap { fetch() }.retry(Schedule.delays(*delays))
         * // retries after 100 ms and 500 ms; the third failure is final.
         * ```
         *
         * @param delays delays, consumed in order; [Delay] guarantees non-negativity.
         */
        fun <A> delays(delays: Array<Delay>): Schedule<A> = fromDelays(delays.asList())

        /**
         * List overload of [delays] — same semantics, for a dynamic sequence of delays.
         */
        fun <A> delays(delays: List<Delay>): Schedule<A> = fromDelays(delays)

        private fun <A> fromDelays(delays: List<Delay>): Schedule<A> {
            val snapshot = delays.toList()
            return Schedule { attempt, _ ->
                if (attempt.value >= snapshot.size) Decision.Done
                else Decision.Continue(snapshot[attempt.value])
            }
        }

        /**
         * Exponential backoff starting from [base], multiplied by [factor] each retry, capped at [max].
         *
         * @param base the delay before the first retry (`Delay(ZERO)` retries immediately).
         * @param factor the multiplier applied per retry; `BackoffFactor(2.0)` doubles each wait.
         * @param max the cap; a computed delay beyond it is clamped. Defaults to
         *   no cap.
         * @return a schedule producing `base, base*factor, base*factor^2, ...`
         *   capped at [max].
         */
        fun <A> exponential(
            base: Delay,
            factor: BackoffFactor = BackoffFactor(2.0),
            max: MaxDelay = MaxDelay(Duration.INFINITE),
        ): Schedule<A> = Schedule { attempt, _ ->
            val grown = (0 until attempt.value).fold(base.value) { delay, _ ->
                minOf(delay * factor.value, max.value)
            }
            Decision.Continue(Delay(grown))
        }

        /**
         * Continue while the predicate holds.
         *
         * @param predicate applied to the current input (the failure in a
         *   `retry`); continue when it returns `true`.
         * @return a schedule that retries immediately while [predicate] holds.
         */
        fun <A> doWhile(predicate: (A) -> Boolean): Schedule<A> = Schedule { _, a ->
            if (predicate(a)) Decision.Continue(Delay(ZERO)) else Decision.Done
        }

        /**
         * Continue until the predicate holds. Complement of [doWhile].
         *
         * @param predicate applied to the current input; stop as soon as it
         *   returns `true`.
         * @return a schedule that retries immediately until [predicate] holds.
         */
        fun <A> doUntil(predicate: (A) -> Boolean): Schedule<A> = Schedule { _, a ->
            if (predicate(a)) Decision.Done else Decision.Continue(Delay(ZERO))
        }

        /**
         * Synonym for [doWhile] — Arrow naming compatibility.
         *
         * @param predicate applied to the current input.
         * @return the same schedule [doWhile] builds.
         */
        fun <A> whileInput(predicate: (A) -> Boolean): Schedule<A> = doWhile(predicate)

        /**
         * Synonym for [doUntil] — Arrow naming compatibility.
         *
         * @param predicate applied to the current input.
         * @return the same schedule [doUntil] builds.
         */
        fun <A> untilInput(predicate: (A) -> Boolean): Schedule<A> = doUntil(predicate)

        /**
         * The **quiet-window stop condition**: keep going while the work keeps
         * coming, and stop once [n] consecutive inputs have reported quiet.
         *
         * This is the lawful home of the "drain until quiet" loop. A polling
         * body returns what it found (a count, a `Progress`, anything [isQuiet]
         * can read); the schedule ends the loop exactly when the quiet window
         * fills. Compose it with a cadence by [and] — the cadence supplies the
         * delays, the window supplies the stop:
         *
         * ```
         * // Poll every 50 ms until three consecutive polls come back empty
         * Kap { poll() }
         *     .repeat(Schedule.spaced<Int>(Delay(50.milliseconds)) and Schedule.debounce(QuietWindow(3)))
         * ```
         *
         * ## Laws
         *
         * For a fresh instance and the input sequence `a0, a1, ...`:
         *
         * | Law | Property |
         * |---|---|
         * | Stop at the filled window | [Decision.Done] exactly when the run of quiet inputs ending at `ai` is `>= n` |
         * | Reset | a non-quiet input resets the run to zero |
         * | Delay neutrality | every [Decision.Continue] carries [ZERO] |
         * | Empty window | `debounce(QuietWindow(0), isQuiet)` decides exactly like [never] (Done at attempt 0) |
         * | Singleton window | `debounce(QuietWindow(1), isQuiet)` decides exactly like [doUntil]`(isQuiet)` |
         *
         * Because every Continue delay is [ZERO], `cadence and debounce(n)`
         * keeps the cadence's delays exactly (`max(d, 0) == d`) and is Done
         * when either operand is: the window is a stop condition, not a clock.
         * Property-tested in `ScheduleDebounceLawsTest`.
         *
         * **Statefulness.** Unlike the pointwise factories the semiring laws
         * range over, `debounce` remembers its quiet run: the decision depends
         * on the inputs this instance has already seen, exactly like
         * [withMaxDuration]'s clock. Build one fresh instance per run and never
         * share an instance between concurrent drivers.
         *
         * @param n the window: how many consecutive quiet inputs end the loop.
         *   `QuietWindow(0)` stops immediately — the first decision is [Decision.Done].
         * @param isQuiet reads one input as "this attempt found no work".
         * @return a schedule that continues with no delay until the window fills.
         */
        fun <A> debounce(n: QuietWindow, isQuiet: (A) -> Boolean): Schedule<A> {
            val quietRun = MutableStateFlow(0)
            return Schedule { _, value ->
                quietRun.value = if (isQuiet(value)) quietRun.value + 1 else 0
                if (quietRun.value >= n.value) Decision.Done else Decision.Continue(Delay(ZERO))
            }
        }

        /**
         * The count shorthand of [debounce]: a poll that returns how many items
         * it handed over is quiet when it handed over nothing (`0`).
         *
         * ```
         * // Drain until three consecutive polls find nothing, then stop
         * Kap { poll() }.repeat(Schedule.spaced<Int>(Delay(50.milliseconds)) and Schedule.debounce(QuietWindow(3)))
         * ```
         *
         * Same laws as [debounce]; the result is a `Schedule<Int>`, so it
         * composes with a polling body that returns an `Int` count.
         *
         * @param n the window: how many consecutive empty polls end the loop.
         */
        fun debounce(n: QuietWindow): Schedule<Int> = debounce(n) { it == 0 }

        /**
         * Retry forever with no delay. Combine with other schedules for
         * backoff or time limits:
         *
         * ```
         * // Infinite retries with exponential backoff, capped at 30 seconds total
         * Schedule.forever<Throwable>()
         *     .and(Schedule.exponential(Delay(100.milliseconds)))
         *     .withMaxDuration(TimeBudget(30.seconds))
         * ```
         *
         * This is the same value as [immediate]: always
         * [Decision.Continue] with a zero delay, the multiplicative identity
         * of the schedule semiring ([and] leaves the other schedule's delays
         * untouched).
         */
        fun <A> forever(): Schedule<A> = Schedule { _, _ ->
            Decision.Continue(Delay(ZERO))
        }

        /**
         * Always [Decision.Continue] with a [ZERO] delay — the **multiplicative
         * identity** of the schedule semiring: `s and Schedule.immediate() == s`
         * and `Schedule.immediate() and s == s`.
         *
         * Same value as [forever], named for its algebraic role so a policy
         * reads as an equation: `times(RepeatCount(5)) and (maybeRetry() or immediate())`.
         */
        fun <A> immediate(): Schedule<A> = forever()

        /**
         * Always [Decision.Done] — the **additive identity** of the schedule
         * semiring: `s or Schedule.never() == s`. Combining with [and] makes
         * the whole policy [Decision.Done] (multiplicative annihilator), which
         * expresses "this branch never retries".
         *
         * ```
         * val policy = Schedule.exponential<Throwable>(Delay(100.milliseconds))
         *     .and(Schedule.never<Throwable>())   // never retries at all
         * ```
         */
        fun <A> never(): Schedule<A> = Schedule { _, _ ->
            Decision.Done
        }

        /**
         * Linear backoff starting from [base], capped at [max].
         *
         * Produces delays: base, 2*base, 3*base, 4*base, ...
         *
         * Linear backoff grows steadily, making it a good middle ground
         * between fixed spacing and exponential growth.
         *
         * @param base the delay before the first retry; each subsequent wait
         *   grows by one more [base].
         * @param max the cap; a computed delay beyond it is clamped.
         * @return a schedule producing `base * (attempt + 1)`, capped at [max].
         */
        fun <A> linear(
            base: Delay,
            max: MaxDelay = MaxDelay(Duration.INFINITE),
        ): Schedule<A> = Schedule { attempt, _ ->
            val delay = minOf(base.value * (attempt.value + 1), max.value)
            Decision.Continue(Delay(delay))
        }

        /**
         * Fibonacci backoff starting from [base], capped at [max].
         *
         * Produces delays: base, base, 2*base, 3*base, 5*base, 8*base, ...
         *
         * Fibonacci backoff ramps up more gently than exponential, making it
         * suitable for services that recover gradually.
         *
         * @param base the delay before the first two retries.
         * @param max the cap; a computed delay beyond it is clamped.
         * @return a schedule producing Fibonacci multiples of [base], capped at [max].
         */
        fun <A> fibonacci(
            base: Delay,
            max: MaxDelay = MaxDelay(Duration.INFINITE),
        ): Schedule<A> = Schedule { attempt, _ ->
            val (a, _) = (0 until attempt.value).fold(base.value to base.value) { (a, b), _ ->
                b to a + b
            }
            Decision.Continue(Delay(minOf(a, max.value)))
        }
    }

    /**
     * Evaluates this schedule: the decision a driver ([Kap.retry],
     * `KapStream.emitted(...).every(...)`) takes for the 0-based [attempt]
     * with the current input [value]. A schedule is a value, so inspecting it
     * is lawful — this is exactly the call the drivers make.
     *
     * ```
     * val policy = Schedule.times<Throwable>(RepeatCount(3))
     * policy.decideAt(AttemptIndex(2), error)   // Continue(Delay(ZERO))
     * policy.decideAt(AttemptIndex(3), error)   // Done
     * ```
     *
     * @param attempt 0-based retry attempt number (the first call after the
     *   initial run is attempt `0`).
     * @param value the current input (the failure in a `retry`).
     * @return [Decision.Continue] with the wait before the next attempt, or
     *   [Decision.Done] when the schedule is exhausted.
     */
    fun decideAt(attempt: AttemptIndex, value: A): Decision = decide(attempt, value)

    /**
     * Accumulates all retry inputs into a list. Specialization of [fold].
     *
     * @return a schedule that behaves exactly like this one, but remembers
     *   every input it has seen (inspectable with a second [fold] or a
     *   [decideAt]-driven test).
     */
    fun collect(): Schedule<A> = fold<List<A>>(emptyList()) { acc, a -> acc + a }


    /**
     * Combines two schedules with a custom delay merge. Both must agree to continue.
     *
     * @param other the schedule composed with this one.
     * @param f merges the two Continue delays into the combined delay.
     * @return a schedule that continues only when both operands continue at the
     *   same attempt, carrying `f(delay1, delay2)`.
     */
    fun zipWith(other: Schedule<A>, f: (Delay, Delay) -> Delay): Schedule<A> = Schedule { attempt, a ->
        val d1 = this@Schedule.decide(attempt, a)
        val d2 = other.decide(attempt, a)
        if (d1 is Decision.Continue && d2 is Decision.Continue)
            Decision.Continue(f(d1.delay, d2.delay))
        else Decision.Done
    }

    /**
     * **Multiplication** of the schedule semiring: both schedules must agree
     * to continue. Delays merge with `max` (the slower schedule sets the pace —
     * a policy is as patient as its most patient constraint). If either says
     * [Decision.Done] the result is [Decision.Done] (a [Decision.Done] is the
     * delay `+∞`, so `max` with it is `+∞`).
     *
     * Laws: associative, commutative, identity `Schedule.immediate()`,
     * annihilator `Schedule.never()`, and distributive over [or]
     * (`a and (b or c) == (a and b) or (a and c)`). Property-tested in
     * `ScheduleLawsTest`.
     *
     * ```
     * // At most 5 retries, each waiting at least 100 ms, growing ×2
     * Schedule.times<Throwable>(RepeatCount(5)) and Schedule.exponential(Delay(100.milliseconds))
     * ```
     *
     * @param other the schedule composed with this one.
     * @return a schedule that continues only while both operands continue,
     *   waiting `max(delay1, delay2)`.
     */
    infix fun and(other: Schedule<A>): Schedule<A> = Schedule { attempt, a ->
        val d1 = this@Schedule.decide(attempt, a)
        val d2 = other.decide(attempt, a)
        if (d1 is Decision.Continue && d2 is Decision.Continue)
            Decision.Continue(Delay(maxOf(d1.delay.value, d2.delay.value)))
        else Decision.Done
    }

    /**
     * Adds random jitter to delays, spreading retry storms across time.
     *
     * Each delay is multiplied by a random factor in the range
     * `[1 - factor, 1 + factor]`. The default [factor] of `JitterFactor(0.5)`
     * gives ±50% spread.
     *
     * Essential for production retry policies to prevent thundering herd:
     * ```
     * Schedule.exponential<Throwable>(Delay(100.milliseconds)).jittered()
     * // Delays: ~100ms, ~200ms, ~400ms... each ±50% random
     * ```
     *
     * @param factor jitter spread; [JitterFactor] guarantees `[0.0, 1.0]`.
     *   Default `JitterFactor(0.5)`.
     * @param random random source, injectable for testing.
     * @return a schedule whose Continue delays are `original * (1 ± factor)`.
     */
    fun jittered(
        factor: JitterFactor = JitterFactor(DEFAULT_JITTER_FACTOR),
        random: Random = Random,
    ): Schedule<A> {
        return Schedule { attempt, a ->
            when (val d = this@Schedule.decide(attempt, a)) {
                is Decision.Continue -> {
                    val jitter = 1.0 - factor.value + random.nextDouble() * factor.value * 2.0
                    Decision.Continue(Delay(d.delay.value * jitter))
                }
                is Decision.Done -> Decision.Done
            }
        }
    }

    /**
     * Derives each Continue delay from the schedule's input: the Continue/Done
     * decision and the attempt count are unchanged, but every Continue delay is
     * replaced by `f(input)`.
     *
     * The delay becomes a function of the failure (or value) driving the
     * decision — e.g. longer waits for a rate-limit error than for a transient
     * timeout — without touching the stop condition:
     *
     * ```
     * Schedule.forever<Throwable>()
     *     .delayBy { error -> if (error is RateLimited) Delay(30.seconds) else Delay(500.milliseconds) }
     * ```
     *
     * [f] is only called when the original schedule says
     * [Decision.Continue]; a [Decision.Done] result is passed through untouched.
     * [Delay] is non-negative by construction, so a negative wait cannot be
     * expressed.
     *
     * @param f computes the wait for the current input.
     * @return a schedule with the same Continue/Done decisions and `f`-derived delays.
     */
    fun delayBy(f: (A) -> Delay): Schedule<A> = Schedule { attempt, a ->
        when (this@Schedule.decide(attempt, a)) {
            is Decision.Continue -> Decision.Continue(f(a))
            is Decision.Done -> Decision.Done
        }
    }

    /**
     * Limits the total time across all retries. Once the elapsed time since
     * the first [decide] call exceeds [maxDuration], the schedule stops.
     *
     * If the next delay would push the total past [maxDuration], the schedule
     * returns [Decision.Done] instead of overshooting.
     *
     * **Statefulness warning:** This creates a stateful schedule — each instance
     * tracks its own start time. If you reuse the same instance across multiple
     * [Kap.retry] calls, the timer carries over from the first invocation.
     * Use the `retry(scheduleFactory)` overload to get a fresh schedule each time:
     * ```
     * comp.retry { Schedule.exponential<Throwable>(Delay(100.ms)).withMaxDuration(TimeBudget(5.seconds)) }
     * ```
     *
     * ```
     * val policy = Schedule.exponential<Throwable>(Delay(100.milliseconds))
     *     .withMaxDuration(TimeBudget(5.seconds))
     * // Stops retrying after 5 seconds total, regardless of attempt count.
     * ```
     *
     * @param maxDuration total wall time budget from the first decide call.
     * @param timeSource injectable time source for testing.
     * @return a schedule that is [Decision.Done] once the budget is spent.
     */
    fun withMaxDuration(
        maxDuration: TimeBudget,
        timeSource: TimeSource = TimeSource.Monotonic,
    ): Schedule<A> {
        val startMark = MutableStateFlow<TimeMark?>(null)
        return Schedule { attempt, a ->
            val mark = startMark.value ?: timeSource.markNow().also { startMark.value = it }
            val elapsed = mark.elapsedNow()
            if (elapsed >= maxDuration.value) Decision.Done
            else when (val d = this@Schedule.decide(attempt, a)) {
                is Decision.Continue -> {
                    val remaining = maxDuration.value - elapsed
                    if (d.delay.value > remaining) Decision.Done else d
                }
                is Decision.Done -> Decision.Done
            }
        }
    }

    /**
     * Accumulates a value across retry attempts by folding each input with [combine].
     *
     * The accumulated value is available via the [Schedule.Decision] but does not
     * change retry behavior — this schedule delegates decisions to the original.
     * Useful for collecting all errors, building a retry log, or counting specific
     * failure types.
     *
     * ```
     * val countIOErrors = Schedule.times<Throwable>(RepeatCount(5))
     *     .fold(0) { count, err -> if (err is IOException) count + 1 else count }
     * ```
     *
     * @param initial starting accumulator value
     * @param combine function to merge each input into the accumulator
     * @return a schedule that behaves exactly like this one while accumulating.
     */
    fun <B> fold(initial: B, combine: (B, A) -> B): Schedule<A> {
        val acc = MutableStateFlow(initial)
        return Schedule { attempt, a ->
            acc.value = combine(acc.value, a)
            this@Schedule.decide(attempt, a)
        }
    }

    /**
     * **Addition** of the schedule semiring: either schedule can continue,
     * and that is the point — two independent reasons to retry add up. Delays
     * merge with `min` (the earliest retry wins; the policies race and the
     * fastest one sets the cadence). Only [Decision.Done] when both say done
     * (a [Decision.Done] is the delay `+∞`, so `min` ignores it).
     *
     * Laws: associative, commutative, identity `Schedule.never()`, and it is
     * the addition of the distributive semiring ([and] distributes over it).
     * Property-tested in `ScheduleLawsTest`.
     *
     * ```
     * // Retry 5 times *or* while the error is an IOException, whichever lasts longer
     * Schedule.times<Throwable>(RepeatCount(5)) or Schedule.doWhile { it is IOException }
     * ```
     *
     * @param other the schedule composed with this one.
     * @return a schedule that continues while either operand continues,
     *   waiting `min(delay1, delay2)`.
     */
    infix fun or(other: Schedule<A>): Schedule<A> = Schedule { attempt, a ->
        val d1 = this@Schedule.decide(attempt, a)
        val d2 = other.decide(attempt, a)
        when {
            d1 is Decision.Continue && d2 is Decision.Continue ->
                Decision.Continue(Delay(minOf(d1.delay.value, d2.delay.value)))
            d1 is Decision.Continue -> d1
            d2 is Decision.Continue -> d2
            else -> Decision.Done
        }
    }
}
