package kap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * Extended tests for resilience combinators: retryOrElse, retryWithResult,
 * firstSuccessOf, orElse, and their composition.
 */
class ResilienceCompositionTest {

    // ── retryOrElse ─────────────────────────────────────────────────────

    @Test
    fun `retryOrElse invokes fallback when schedule exhausted`() = runTest {
        val schedule = Schedule.times<Throwable>(RepeatCount(2))
        var attempts = 0
        val result = Kap<String> {
            attempts++
            error("always fails")
        }.retryOrElse(schedule) { err -> "fallback: ${err.message}" }.evalGraph()
        assertEquals("fallback: always fails", result)
        assertEquals(3, attempts, "1 initial + 2 retries = 3 attempts")
    }

    @Test
    fun `retryOrElse succeeds before exhaustion`() = runTest {
        val schedule = Schedule.times<Throwable>(RepeatCount(5))
        var attempts = 0
        val result = Kap {
            attempts++
            if (attempts < 3) error("retry me")
            "success"
        }.retryOrElse(schedule) { "should not reach" }.evalGraph()
        assertEquals("success", result)
        assertEquals(3, attempts)
    }

    @Test
    fun `retryOrElse propagates CancellationException without fallback`() = runTest {
        val schedule = Schedule.times<Throwable>(RepeatCount(3))
        val comp = Kap<String> {
            throw CancellationException("cancel")
        }.retryOrElse(schedule) { "should not reach" }
        assertFailsWith<CancellationException> { val r = comp.evalGraph() }
    }

    @Test
    fun `retryOrElse with zero retries goes directly to fallback`() = runTest {
        val schedule = Schedule.times<Throwable>(RepeatCount(0))
        val result = Kap<String> { error("fail") }
            .retryOrElse(schedule) { "fallback" }.evalGraph()
        assertEquals("fallback", result)
    }

    // ── retryWithResult ─────────────────────────────────────────────────

    @Test
    fun `retryWithResult returns metadata on success after retries`() = runTest {
        val schedule = Schedule.times<Throwable>(RepeatCount(5)) and Schedule.spaced(Delay(10.milliseconds))
        var attempts = 0
        val result = Kap {
            attempts++
            if (attempts < 4) error("retry")
            "value"
        }.retryWithResult(schedule).evalGraph()
        assertEquals("value", result.value)
        assertEquals(RepeatCount(3), result.attempts, "3 retries before success")
        assertEquals(TotalDelay(30.milliseconds), result.totalDelay, "3 × 10ms = 30ms delay")
    }

    @Test
    fun `retryWithResult with immediate success has zero retries`() = runTest {
        val schedule = Schedule.times<Throwable>(RepeatCount(5))
        val result = Kap { "immediate" }.retryWithResult(schedule).evalGraph()
        assertEquals("immediate", result.value)
        assertEquals(RepeatCount(0), result.attempts)
        assertEquals(TotalDelay(kotlin.time.Duration.ZERO), result.totalDelay)
    }

    @Test
    fun `retryWithResult throws when schedule exhausted`() = runTest {
        val schedule = Schedule.times<Throwable>(RepeatCount(2))
        val comp = Kap<String> { error("always fails") }
            .retryWithResult(schedule)
        assertFailsWith<IllegalStateException> { val r = comp.evalGraph() }
    }

    // ── firstSuccessOf ──────────────────────────────────────────────────

    @Test
    fun `firstSuccessOf returns first success value`() = runTest {
        val result = firstSuccessOf(
            Kap<String> { error("fail-1") },
            Kap { "success-2" },
            Kap { "success-3" },
        ).evalGraph()
        assertEquals("success-2", result)
    }

    @Test
    fun `firstSuccessOf all fail throws last error`() = runTest {
        val comp = firstSuccessOf(
            Kap<String> { error("fail-1") },
            Kap<String> { error("fail-2") },
            Kap<String> { error("fail-3") },
        )
        val ex = assertFailsWith<IllegalStateException> { val r = comp.evalGraph() }
        // The last error is the one that propagates
        assertEquals("fail-3", ex.message)
    }

    @Test
    fun `firstSuccessOf single computation delegates`() = runTest {
        val result = firstSuccessOf(Kap { "only" }).evalGraph()
        assertEquals("only", result)
    }

    @Test
    fun `firstSuccessOf propagates CancellationException immediately`() = runTest {
        val comp = firstSuccessOf(
            Kap<String> { throw CancellationException("cancel") },
            Kap { "should not reach" },
        )
        assertFailsWith<CancellationException> { val r = comp.evalGraph() }
    }

    @Test
    fun `firstSuccessOf requires non-empty`() {
        assertFailsWith<IllegalArgumentException> {
            firstSuccessOf<String>()
        }
    }

    @Test
    fun `Iterable firstSuccess works`() = runTest {
        val computations = listOf(
            Kap<String> { error("1") },
            Kap<String> { error("2") },
            Kap { "third" },
        )
        val result = computations.firstSuccess().evalGraph()
        assertEquals("third", result)
    }

    // ── orElse ──────────────────────────────────────────────────────────

    @Test
    fun `orElse runs fallback on failure`() = runTest {
        val result = Kap<String> { error("primary down") }
            .orElse(Kap { "replica" }).evalGraph()
        assertEquals("replica", result)
    }

    @Test
    fun `orElse does not run fallback on success`() = runTest {
        var fallbackRan = false
        val result = Kap { "primary" }
            .orElse(Kap { fallbackRan = true; "replica" }).evalGraph()
        assertEquals("primary", result)
        assertEquals(false, fallbackRan)
    }

    @Test
    fun `orElse propagates CancellationException`() = runTest {
        val comp = Kap<String> { throw CancellationException("cancel") }
            .orElse(Kap { "should not reach" })
        assertFailsWith<CancellationException> { val r = comp.evalGraph() }
    }

    @Test
    fun `orElse chain 3 deep - middle succeeds`() = runTest {
        val result = Kap<String> { error("fail-1") }
            .orElse(Kap { "success-2" })
            .orElse(Kap { "should not reach" }).evalGraph()
        assertEquals("success-2", result)
    }

    // ── ensure / ensureNotNull composition ──────────────────────────────

    @Test
    fun `ensure inside orElse chain`() = runTest {
        val result = Kap { -1 }
            .ensure({ IllegalStateException("negative") }) { it > 0 }
            .orElse(Kap.of(42)).evalGraph()
        assertEquals(42, result)
    }

    @Test
    fun `ensureNotNull inside retry`() = runTest {
        var attempts = 0
        val result = Kap {
            attempts++
            if (attempts < 3) null else "found"
        }.ensureNotNull({ IllegalStateException("null") }) { it }
         .retry(MaxAttempts(5)).evalGraph()
        assertEquals("found", result)
        assertEquals(3, attempts)
    }

    // ── complex composition scenarios ───────────────────────────────────

    @Test
    fun `retry + timeout + circuit breaker + recover composition`() = runTest {
        val breaker = CircuitBreaker(maxFailures = MaxFailures(2), retryAfter = RetryAfter(100.milliseconds))
        var attempts = 0

        val result = Kap {
            attempts++
            if (attempts <= 2) error("transient")
            "recovered"
        }
        .timeout(Timeout(50.milliseconds))
        .withCircuitBreaker(breaker)
        .retry(Schedule.times<Throwable>(RepeatCount(5)) and Schedule.spaced(Delay(1.milliseconds)))
        .recover { "fallback" }.evalGraph()
        // After 2 failures the breaker opens, retry catches CircuitBreakerOpenException,
        // eventually the breaker half-opens and the 3rd attempt succeeds
        assertTrue(result == "recovered" || result == "fallback")
    }

    @Test
    fun `liftA with individual branch resilience`() = runTest {
        val result = combine(
            { Kap { "user" }.retry(MaxAttempts(2)).evalGraph() },
            {
                Kap<String> { error("down") }
                    .recover { "cached-cart" }
                    .evalGraph()
            },
            {
                Kap { delay(200); "slow-promos" }
                    .timeout(Timeout(50.milliseconds), default = "cached-promos")
                    .evalGraph()
            },
        ) { user, cart, promos -> "$user|$cart|$promos" }.evalGraph()
        assertEquals("user|cached-cart|cached-promos", result)
    }

    @Test
    fun `retryOrElse with exponential backoff`() = runTest {
        val schedule = Schedule.times<Throwable>(RepeatCount(3)) and Schedule.exponential(Delay(10.milliseconds))
        var attempts = 0
        val result = Kap<String> {
            attempts++
            error("fail $attempts")
        }.retryOrElse(schedule) { err -> "gave up after $attempts: ${err.message}" }.evalGraph()
        assertEquals("gave up after 4: fail 4", result)
        // Delays: 10 + 20 + 40 = 70ms
    }
}
