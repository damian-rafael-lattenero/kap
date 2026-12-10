package kap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.time.ExperimentalTime

/** Admissions allowed per window. Positive by construction. */
inline value class PermitCount(val value: Int) {
    init { require(value >= 1) { "permits must be >= 1, was $value" } }
}

/** The sliding window's length. Strictly positive. */
inline value class RateWindow(val value: Duration) {
    init { require(value > Duration.ZERO) { "per must be positive, was $value" } }
}

/**
 * # The rate limiter — admission as a lawful value
 *
 * A [RateLimiter] answers one question: "may THIS caller proceed now, and if
 * not, how long must it wait?" It is the bot-shaped sibling of [Schedule]
 * (which composes retries): where a Schedule decides the cadence of an
 * effect's FAILURES, a RateLimiter decides the cadence of its ADMISSIONS —
 * the outbound side that keeps a Telegram/LLM API from answering 429.
 *
 * | Value | Denotes |
 * |---|---|
 * | `RateLimiter(PermitCount(n), RateWindow(per))` | at most `n` admissions in any window of `per` |
 * | `RateLimiter.Unbounded` | always admits, consumes nothing — the identity of `and` |
 * | `RateLimiter.Never` | never admits — the annihilator of `and`, the identity of `or` |
 * | `a and b` | both gates in sequence — the composite never exceeds either bound |
 * | `a or b` | the first gate to admit wins — the composite admits at least as often as the freer one |
 *
 * The identities/annihilators mirror [Schedule]'s lattice read backwards:
 * `never` (the smallest policy) annihilates `and` and is `or`'s identity;
 * `unbounded` (the largest) is `and`'s identity and annihilates `or`. The
 * capacity law is exact by absorption: any admission through `a and b` or
 * `a or b` consumed from `a` or `b`, so each constituent's window bound
 * still holds for the composite. Pinned in `RateLimiterLawsTest.kt`.
 *
 * Admission consumes a token AT the moment of grant — a retried call burns
 * a token per attempt, which is the honest accounting for API protection.
 */
sealed interface RateLimiter {

    /** Consumes one admission, suspending until a token is granted. */
    suspend fun acquire()

    /** Both gates in sequence: `a` admits, then `b`. See the module doc. */
    infix fun and(other: RateLimiter): RateLimiter = Both(this, other)

    /** The first gate to admit wins (a [race]); the loser is cancelled. */
    infix fun or(other: RateLimiter): RateLimiter = EitherGate(this, other)

    /** Always admits, consumes nothing — the identity of [and]. */
    data object Unbounded : RateLimiter {
        override suspend fun acquire() {}
    }

    /** Never admits — the annihilator of [and], the identity of [or]. */
    data object Never : RateLimiter {
        override suspend fun acquire() {
            // a waiter escapes only by cancellation — the sacred channel
            awaitCancellation()
        }
    }
}

/**
 * At most [permits] admissions in any window of [per] — the sliding-window
 * log: the deque of recent admission marks; a caller is admitted when the
 * log holds fewer than [permits] live marks, otherwise it waits exactly the
 * time until the oldest mark leaves the window.
 *
 * Fairness rides kotlinx's FIFO-fair [Mutex]: a waiter that wakes from its
 * wait re-joins the queue in arrival order, so earlier callers never starve.
 *
 * The wait edge is injectable ([waitFn]) — production sleeps with [delay];
 * a test advances the injected clock in lockstep and pins the whole
 * admission history deterministically (the fleet's clock law).
 */
class Window internal constructor(
    val permits: PermitCount,
    private val per: RateWindow,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val waitFn: suspend (Duration) -> Unit = { delay(it) },
) : RateLimiter {

    private val windowMs: Long = per.value.inWholeMilliseconds

    // admission marks under the FIFO mutex — never @Volatile RMW (detekt)
    private val mutex = Mutex()
    private val admissions = ArrayDeque<TimeMark>()

    override suspend fun acquire() {
        converge(Unit) {
            val wait = mutex.withLock {
                // The expired prefix leaves the window; repeat is bounded by its size.
                val expired = admissions.takeWhile { it.elapsedNow().inWholeMilliseconds >= windowMs }.size
                repeat(expired) { admissions.removeFirst() }
                if (admissions.size < permits.value) {
                    admissions.addLast(timeSource.markNow())
                    null // admitted
                } else {
                    per.value - admissions.first().elapsedNow()
                }
            }
            if (wait == null) {
                Convergence.Stop(Unit)
            } else {
                waitFn(wait)
                Convergence.Next(Unit)
            }
        }
    }
}

/**
 * Both gates in sequence: `a` admits, then `b`. The composite's admission
 * count is bounded by each constituent (absorption), and `a and Unbounded
 * ≡ a`, `a and Never ≡ Never`.
 */
private class Both(val a: RateLimiter, val b: RateLimiter) : RateLimiter {
    override suspend fun acquire() {
        a.acquire()
        b.acquire()
    }
}

/**
 * The first gate to admit wins — a [race] over the two acquires; the loser
 * is cancelled without consuming a token (consumption happens AT grant).
 * `a or Unbounded ≡ Unbounded`, `a or Never ≡ a`.
 */
private class EitherGate(val a: RateLimiter, val b: RateLimiter) : RateLimiter {
    override suspend fun acquire() {
        race(Kap { a.acquire() }, Kap { b.acquire() }).evalGraph()
    }
}

/**
 * At most [permits] admissions in any window of [per]. [timeSource] and
 * [waitFn] are the injected clock and wait edges (see [Window]).
 */
fun RateLimiter(
    permits: PermitCount,
    per: RateWindow,
    timeSource: TimeSource = TimeSource.Monotonic,
    waitFn: suspend (Duration) -> Unit = { delay(it) },
): RateLimiter = Window(permits, per, timeSource, waitFn)

/**
 * Gates this computation behind [limiter]: one token is consumed BEFORE the
 * operand runs — a retried call burns a token per attempt, the honest
 * accounting for API protection.
 *
 * ```
 * Kap { tg.sendMessage(chat, text) }
 *     .rateLimited(RateLimiter(PermitCount(30), RateWindow(1.seconds)))   // Telegram's 1 msg/s floor
 *     .retry(Schedule.exponential<Throwable>(Delay(1.seconds)))
 * ```
 */
fun <A> Kap<A>.rateLimited(limiter: RateLimiter): Kap<A> = Kap {
    limiter.acquire()
    with(this@rateLimited) { execute() }
}
