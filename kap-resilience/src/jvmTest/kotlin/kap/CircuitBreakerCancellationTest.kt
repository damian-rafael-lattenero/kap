package kap

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

/**
 * A probe that is CANCELLED before it reports is not evidence about the
 * provider: it must release the HalfOpen admission. Measured 2026-12-15 in
 * agent-brain: a client disconnect during the single HalfOpen probe left
 * probeInFlight=true forever, so every later caller was rejected with "a probe
 * is already in flight" until the JVM restarted.
 */
class CircuitBreakerCancellationTest {

    private suspend fun halfOpen(timeSource: TestTimeSource): CircuitBreaker {
        val breaker = CircuitBreaker(
            maxFailures = MaxFailures(1),
            retryAfter = RetryAfter(1.seconds),
            timeSource = timeSource,
        )
        assertFailsWith<RuntimeException> {
            breaker.protect { throw RuntimeException("open") }
        }
        timeSource += 2.seconds
        assertEquals(CircuitBreaker.State.HalfOpen, breaker.observedState)
        return breaker
    }

    @Test
    fun `a cancelled probe through protect releases the HalfOpen admission`() = runTest {
        val breaker = halfOpen(TestTimeSource())
        val entered = CompletableDeferred<Unit>()
        val probe = launch {
            breaker.protect {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        probe.cancel()
        probe.join()
        assertEquals(CircuitBreaker.State.HalfOpen, breaker.currentState)
        assertEquals("ok", breaker.protect { "ok" })
    }

    @Test
    fun `a cancelled probe through withCircuitBreaker releases the HalfOpen admission`() = runTest {
        val breaker = halfOpen(TestTimeSource())
        val entered = CompletableDeferred<Unit>()
        val probe = launch {
            Kap { entered.complete(Unit); awaitCancellation() }.withCircuitBreaker(breaker).evalGraph()
        }
        entered.await()
        probe.cancel()
        probe.join()
        assertEquals(CircuitBreaker.State.HalfOpen, breaker.currentState)
        assertEquals("ok", Kap { "ok" }.withCircuitBreaker(breaker).evalGraph())
    }

    @Test
    fun `a cancelled probe does not count towards closing the circuit`() = runTest {
        val timeSource = TestTimeSource()
        val breaker = CircuitBreaker(
            maxFailures = MaxFailures(1),
            retryAfter = RetryAfter(1.seconds),
            successThreshold = SuccessThreshold(2),
            timeSource = timeSource,
        )
        assertFailsWith<RuntimeException> {
            breaker.protect { throw RuntimeException("open") }
        }
        timeSource += 2.seconds
        assertEquals("first", breaker.protect { "first" })
        assertEquals(CircuitBreaker.State.HalfOpen, breaker.currentState)
        val entered = CompletableDeferred<Unit>()
        val probe = launch {
            breaker.protect {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        probe.cancel()
        probe.join()
        assertEquals(CircuitBreaker.State.HalfOpen, breaker.currentState)
        // The cancelled probe dropped the streak: two fresh successes are needed again.
        assertEquals("second", breaker.protect { "second" })
        assertEquals(CircuitBreaker.State.HalfOpen, breaker.currentState)
        assertEquals("third", breaker.protect { "third" })
        assertEquals(CircuitBreaker.State.Closed, breaker.currentState)
    }
}
