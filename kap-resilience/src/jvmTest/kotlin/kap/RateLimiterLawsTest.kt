package kap

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.ExperimentalTime

/**
 * The RateLimiter laws under the injected clock (no sleeps — the wait edge
 * advances the fake clock in lockstep with the waits, so the admission
 * history is deterministic):
 *
 * 1. **Capacity.** `of(n, per)` never admits more than n in any window.
 * 2. **The lattice identities/annihilators** — as admission equivalence over
 *    the same arrival sequence: `l and Unbounded ≡ l`,
 *    `l and Never ≡ Never`, `l or Unbounded ≡ Unbounded`, `l or Never ≡ l`.
 * 3. **FIFO fairness.** Waiters are admitted in arrival order.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTime::class)
class RateLimiterLawsTest {

    /** The fake clock: atomic, advanced by the wait edge in lockstep. */
    private class ManualTime : AbstractLongTimeSource(DurationUnit.MILLISECONDS) {
        private val nowMs = AtomicLong(0)
        fun advanceBy(ms: Long) = nowMs.addAndGet(ms)
        public override fun read(): Long = nowMs.get()
    }

    /** A limiter whose wait edge advances [clock] — no yield: the mutex serializes every waiter's clock math. */
    private fun manual(permits: PermitCount, per: RateWindow, clock: ManualTime): RateLimiter =
        RateLimiter(permits, per, clock) { clock.advanceBy(it.inWholeMilliseconds) }

    /** Runs the SAME 10-arrival sequence, stamping each admission's clock value. */
    private suspend fun arrivals(limiter: RateLimiter, clock: ManualTime): List<Long> {
        val out = mutableListOf<Long>()
        repeat(10) {
            limiter.acquire()
            out.add(clock.read())
        }
        return out
    }

    @Test
    fun `law 1 - capacity - at most n admissions in any window`() = runTest {
        val clock = ManualTime()
        val limiter = manual(PermitCount(3), RateWindow(1.seconds), clock)

        val admitted = arrivals(limiter, clock)

        for (n in 3 until admitted.size) {
            assertTrue(
                admitted[n] - admitted[n - 3] >= 1000,
                "the window bound must hold between admissions $n and ${n - 3}",
            )
        }
        assertEquals(0L, admitted[2], "the first `permits` arrivals wait for nothing")
        assertEquals(1000L, admitted[3], "admission 4 waits exactly one window")
    }

    @Test
    fun `law 2a - l and Unbounded admits exactly like l`() = runTest {
        val plain = ManualTime()
        val composed = ManualTime()
        assertEquals(
            arrivals(manual(PermitCount(3), RateWindow(1.seconds), plain), plain),
            arrivals(manual(PermitCount(3), RateWindow(1.seconds), composed) and RateLimiter.Unbounded, composed),
        )
    }

    @Test
    fun `law 2b - l and Never never admits - the withTimeout escape is cancellation`() = runTest {
        val clock = ManualTime()
        val limiter = manual(PermitCount(3), RateWindow(1.seconds), clock) and RateLimiter.Never

        assertFailsWith<CancellationException> {
            withTimeout(100.milliseconds) {
                limiter.acquire()
            }
        }
    }

    @Test
    fun `law 2c - l or Unbounded admits every arrival, the window bound still holds`() = runTest {
        val clock = ManualTime()
        val limiter = manual(PermitCount(3), RateWindow(1.seconds), clock) or RateLimiter.Unbounded

        val admitted = arrivals(limiter, clock)

        assertEquals(10, admitted.size, "every arrival is admitted")
        for (n in 3 until admitted.size) {
            assertTrue(
                admitted[n] - admitted[n - 3] >= 1000,
                "absorption: the composite cannot exceed the constituent's window bound",
            )
        }
    }

    @Test
    fun `law 2d - l or Never admits exactly like l`() = runTest {
        val plain = ManualTime()
        val composed = ManualTime()
        assertEquals(
            arrivals(manual(PermitCount(3), RateWindow(1.seconds), plain), plain),
            arrivals(manual(PermitCount(3), RateWindow(1.seconds), composed) or RateLimiter.Never, composed),
        )
    }

    @Test
    fun `law 3 - FIFO - waiters are admitted in arrival order`() = runTest {
        // the injected clock makes the pile-up deterministic: every waiter's
        // clock math serializes on the FIFO mutex, and the wait edge never
        // yields — nobody's advance can jump the queue. (The real-time
        // 50 ms version mixed runTest's virtual delay with the real clock:
        // a spin loop whose admit order was scheduling-dependent — it
        // inverted on a loaded CI runner.)
        val clock = ManualTime()
        val limiter = manual(PermitCount(1), RateWindow(1.seconds), clock)
        val order = mutableListOf<Int>()
        val first = CompletableDeferred<Unit>()

        val jobs = (0 until 3).map { i ->
            launch {
                if (i == 0) first.complete(Unit) else first.await()
                limiter.acquire()
                order.add(i)
            }
        }
        jobs.joinAll()

        assertEquals(listOf(0, 1, 2), order, "admission order must follow arrival order")
    }

    @Test
    fun `invalid rate-limit roles are rejected with their messages`() {
        val permits = assertFailsWith<IllegalArgumentException> { PermitCount(0) }
        assertEquals("permits must be >= 1, was 0", permits.message)

        val per = assertFailsWith<IllegalArgumentException> { RateWindow(Duration.ZERO) }
        assertEquals("per must be positive, was 0s", per.message)
    }
}
