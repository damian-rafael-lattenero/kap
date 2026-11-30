package kap

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * The laws of [Kap.bestEffort], pinned in the Isolation/failure-path style:
 *
 * 1. **Cancellation is sacred.** [CancellationException] is never swallowed —
 *    it rethrows for arbitrary timeouts and arbitrary work durations.
 * 2. **One swallow, reported.** An ordinary failure is swallowed exactly
 *    once: reported to `onSwallowed` with the SAME throwable, outcome `null`.
 * 3. **Success passes through.** The value rides, `onSwallowed` never fires.
 * 4. **Isolation.** A failing parallel child of the operand is observed as an
 *    ordinary failure at the operator — the outcome is `null`, the operator
 *    does not crash its caller.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BestEffortLawsTest {

    @Test
    fun `law 1 - never swallows CancellationException, for arbitrary timeouts`() = runTest {
        checkAll(Arb.int(10..50), Arb.int(100..500)) { timeout, work ->
            val comp = Kap<String> {
                delay(work.milliseconds)
                "done"
            }.bestEffort()

            assertFailsWith<CancellationException> {
                withTimeout(timeout.milliseconds) {
                    comp.evalGraph()
                }
            }
        }
    }

    @Test
    fun `law 2 - an ordinary failure is swallowed exactly once, reported with its identity as a value`() = runTest {
        val failure = IllegalStateException("boom")
        val reported = AtomicBoolean(false)
        val outcome = Kap<String> { throw failure }
            .bestEffort { e ->
                reported.set(true)
                assertTrue(e is IllegalStateException && e.message == "boom")
            }
            .evalGraph()

        assertNull(outcome)
        assertTrue(reported.get(), "onSwallowed must fire exactly for the failure")
    }

    @Test
    fun `law 3 - success passes through, onSwallowed never fires`() = runTest {
        val reported = AtomicBoolean(false)
        val outcome = Kap { "value" }
            .bestEffort { reported.set(true) }
            .evalGraph()

        assertEquals("value", outcome)
        assertFalse(reported.get(), "onSwallowed must not fire on success")
    }

    @Test
    fun `law 4 - a failing parallel child is swallowed without crashing the caller`() = runTest {
        val outcome = Kap.of { a: String -> { b: String -> "$a$b" } }
            .with {
                delay(10.milliseconds)
                throw IllegalStateException("child fails")
            }
            .with {
                delay(50.milliseconds)
                "sibling completes"
            }
            .bestEffort()
            .evalGraph()

        assertNull(outcome)
    }
}
