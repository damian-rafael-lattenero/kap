package kap
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.TimeSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException

// ── timeoutRace: parallel timeout with eager fallback ───────────────────

/**
 * Races this computation against a [fallback] that starts immediately.
 * If this computation does not complete within [duration], the fallback
 * result is used. Unlike [timeout] with a fallback computation, the
 * fallback runs **from the start** in parallel — so total time is
 * `max(min(this, duration), fallback)` instead of `duration + fallback`.
 *
 * ```
 * Kap { fetchFromSlowService() }
 *     .timeoutRace(Timeout(200.milliseconds), Kap { fetchFromCache() })
 * ```
 */
fun <A> Kap<A>.timeoutRace(duration: Timeout, fallback: Kap<A>): Kap<A> = Kap {
    val primary = this@timeoutRace
    with(race(
        primary.timeout(duration),
        fallback,
    )) { execute() }
}

// ── retry with Schedule ──────────────────────────────────────────────────

/** The retry fold's state: the attempt about to run, and what a run ended with. */
private sealed interface RetryState<out A> {
    data class Run(val attempt: Int, val totalDelay: Duration = Duration.ZERO) : RetryState<Nothing>
    data class Done<A>(val value: A, val attempts: Int, val totalDelay: Duration) : RetryState<A>
    data class Failed(val error: Throwable) : RetryState<Nothing>
}

/**
 * The Schedule retry engine as a fold: run the body, decide with the
 * Schedule, then continue from the next attempt or stop with the outcome.
 * A cancellation is rethrown before the schedule ever sees it.
 */
private suspend fun <A> retryFold(
    schedule: Schedule<Throwable>,
    onRetry: suspend (attempt: Int, error: Throwable, nextDelay: Duration) -> Unit,
    body: suspend () -> A,
): RetryState<A> =
    converge<RetryState<A>>(RetryState.Run(0)) { state ->
        when (state) {
            is RetryState.Done, is RetryState.Failed -> Convergence.Stop(state)
            is RetryState.Run -> {
                currentCoroutineContext().ensureActive()
                try {
                    Convergence.Stop(RetryState.Done(body(), state.attempt, state.totalDelay))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    when (val decision = schedule.decide(AttemptIndex(state.attempt), e)) {
                        is Schedule.Decision.Continue -> {
                            onRetry(state.attempt + 1, e, decision.delay.value)
                            if (decision.delay.value > Duration.ZERO) delay(decision.delay.value)
                            Convergence.Next(
                                RetryState.Run(state.attempt + 1, state.totalDelay + decision.delay.value),
                            )
                        }
                        is Schedule.Decision.Done -> Convergence.Stop(RetryState.Failed(e))
                    }
                }
            }
        }
    }

/**
 * Retries this computation according to the given [schedule].
 *
 * ```
 * val policy = Schedule.times<Throwable>(RepeatCount(3)) and Schedule.exponential(Delay(100.milliseconds))
 * Kap { fetchUser() }.retry(policy)
 * ```
 *
 * @param schedule composable retry policy
 * @param onRetry optional callback before each retry
 */
fun <A> Kap<A>.retry(
    schedule: Schedule<Throwable>,
    onRetry: suspend (attempt: Int, error: Throwable, nextDelay: Duration) -> Unit = { _, _, _ -> },
): Kap<A> = Kap {
    when (val end = retryFold(schedule, onRetry) { with(this@retry.isolated()) { execute() } }) {
        is RetryState.Done -> end.value
        is RetryState.Failed -> throw end.error
        is RetryState.Run -> error("unreachable: the retry fold always stops")
    }
}

/**
 * Retries this computation using a fresh [Schedule] from [scheduleFactory] each time.
 *
 * Stateful schedules (e.g., those using [Schedule.withMaxDuration] or [Schedule.fold])
 * capture mutable state. If you reuse the same instance across multiple retries, the
 * state leaks. This overload creates a fresh schedule per invocation:
 *
 * ```
 * val policyFactory = {
 *     Schedule.exponential<Throwable>(Delay(100.milliseconds))
 *         .withMaxDuration(TimeBudget(5.seconds))
 * }
 * comp.retry(policyFactory)  // fresh timer each time
 * ```
 */
fun <A> Kap<A>.retry(
    scheduleFactory: () -> Schedule<Throwable>,
    onRetry: suspend (attempt: Int, error: Throwable, nextDelay: Duration) -> Unit = { _, _, _ -> },
): Kap<A> = retry(scheduleFactory(), onRetry)

// ── retryOrElse: fallback instead of throw on exhaustion ────────────

/**
 * Retries this computation according to the given [schedule].
 * When retries are exhausted, calls [orElse] with the last error instead of throwing.
 *
 * ```
 * val policy = Schedule.times<Throwable>(RepeatCount(3)) and Schedule.exponential(Delay(100.milliseconds))
 * Kap { fetchUser() }
 *     .retryOrElse(policy) { err -> User.cached() }
 * ```
 *
 * @param schedule composable retry policy
 * @param orElse fallback invoked with the last error when the schedule says [Schedule.Decision.Done]
 */
fun <A> Kap<A>.retryOrElse(
    schedule: Schedule<Throwable>,
    orElse: suspend (Throwable) -> A,
): Kap<A> = Kap {
    val end = retryFold(schedule, { _, _, _ -> }) { with(this@retryOrElse.isolated()) { execute() } }
    when (end) {
        is RetryState.Done -> end.value
        is RetryState.Failed -> orElse(end.error)
        is RetryState.Run -> error("unreachable: the retry fold always stops")
    }
}

// ── retry with result metadata ───────────────────────────────────────────

/** Sum of the scheduled waits between retries. Non-negative. */
inline value class TotalDelay(val value: Duration) {
    init { require(value >= Duration.ZERO) { "total delay must be >= 0, was $value" } }
}

/**
 * Metadata about a successful retry execution.
 *
 * @param value the successful result
 * @param attempts retries that actually ran (0 = succeeded on first try)
 * @param totalDelay cumulative delay spent waiting between retries
 */
data class RetryResult<out A>(
    val value: A,
    val attempts: RepeatCount,
    val totalDelay: TotalDelay,
)

/**
 * Like [retry] with a [Schedule], but returns a [RetryResult] containing
 * the successful value along with retry metadata (attempt count and total delay).
 *
 * Useful for telemetry, logging, and understanding retry behavior:
 *
 * ```
 * val (user, attempts, totalDelay) = Kap { fetchUser() }
 *     .retryWithResult(
 *         Schedule.times<Throwable>(RepeatCount(3)) and Schedule.exponential(Delay(100.milliseconds)),
 *     )
 *     .evalGraph()
 * logger.info("Fetched user after ${attempts.value} retries (${totalDelay.value} delay)")
 * ```
 */
fun <A> Kap<A>.retryWithResult(
    schedule: Schedule<Throwable>,
): Kap<RetryResult<A>> = Kap {
    val end = retryFold(schedule, { _, _, _ -> }) { with(this@retryWithResult.isolated()) { execute() } }
    when (end) {
        is RetryState.Done -> RetryResult(end.value, RepeatCount(end.attempts), TotalDelay(end.totalDelay))
        is RetryState.Failed -> throw end.error
        is RetryState.Run -> error("unreachable: the retry fold always stops")
    }
}

/** The repeat fold's state: the next attempt with its value, or the final value. */
private sealed interface RepeatState<out A> {
    data class Run<A>(val attempt: Int, val value: A) : RepeatState<A>
    data class Finished<A>(val value: A) : RepeatState<A>
}

/**
 * Repeats this computation according to [schedule], returning the value of
 * the LAST completed run. The schedule decides, from the attempt number and
 * the last value, whether to continue (and after what delay) or to stop:
 * cadence, jitter, backoff, `withMaxDuration` and the stop condition are all
 * policy, not code.
 *
 * `retry` composes per iteration: `.retry(policy).repeat(schedule)` retries
 * each run; `.repeat(schedule).retry(policy)` retries the whole loop's final
 * failure. Cancellation between iterations is respected by law.
 *
 * ```
 * Kap { poll() }
 *     .retry(Schedule.times(RepeatCount(2)))
 *     .repeat(Schedule.spaced(Delay(500.milliseconds)))   // forever, every 500 ms
 * ```
 */
fun <A> Kap<A>.repeat(schedule: Schedule<A>): Kap<A> = Kap {
    val end = converge<RepeatState<A>>(
        RepeatState.Run(0, with(this@repeat.isolated()) { execute() }),
    ) { state ->
        when (state) {
            is RepeatState.Finished -> Convergence.Stop(state)
            is RepeatState.Run -> {
                currentCoroutineContext().ensureActive()
                when (val decision = schedule.decide(AttemptIndex(state.attempt), state.value)) {
                    is Schedule.Decision.Continue -> {
                        if (decision.delay.value > Duration.ZERO) delay(decision.delay.value)
                        Convergence.Next(
                            RepeatState.Run(state.attempt + 1, with(this@repeat.isolated()) { execute() }),
                        )
                    }
                    is Schedule.Decision.Done -> Convergence.Stop(RepeatState.Finished(state.value))
                }
            }
        }
    }
    when (end) {
        is RepeatState.Finished -> end.value
        is RepeatState.Run -> error("unreachable: the repeat fold always stops")
    }
}

/** Repeats while the last value satisfies [predicate], with no delay between runs. */
fun <A> Kap<A>.repeatWhile(predicate: (A) -> Boolean): Kap<A> =
    repeat(Schedule.doWhile(predicate))

/** Repeats until the last value satisfies [predicate], with no delay between runs. */
fun <A> Kap<A>.repeatUntil(predicate: (A) -> Boolean): Kap<A> =
    repeat(Schedule.doUntil(predicate))

/**
 * Polls [condition] every [every] until it holds or [upTo] elapses; the
 * result is the LAST observation, so `true` means "it happened" and `false`
 * means "time ran out". Nothing but schedule algebra: `doUntil { it } and
 * spaced(every) and withMaxDuration(upTo)`. The test-suite idiom
 * ("await until the counter reaches N") as a denotation.
 *
 * ```
 * val landed = Kap.awaitUntil(
 *     upTo = TimeBudget(30.seconds),
 *     every = Delay(250.milliseconds),
 * ) { status().dbEvents >= 6 }.evalGraph()
 * check(landed) { "events never landed" }
 * ```
 */
fun Kap.Companion.awaitUntil(
    upTo: TimeBudget,
    every: Delay,
    timeSource: TimeSource = TimeSource.Monotonic,
    condition: suspend () -> Boolean,
): Kap<Boolean> = Kap { condition() }.repeat(
    Schedule.doUntil<Boolean> { it } and
        Schedule.spaced<Boolean>(every).withMaxDuration(upTo, timeSource),
)
