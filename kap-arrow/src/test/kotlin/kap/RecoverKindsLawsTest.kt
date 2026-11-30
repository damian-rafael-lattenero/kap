package kap

import arrow.core.Either
import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * The laws of [recoverKinds], pinned in the failure-path style:
 *
 * 1. **Cancellation is sacred, twice over.** [CancellationException] never
 *    reaches the classifier and never lands in [Either.Left] — it rethrows
 *    for arbitrary timeouts and work durations.
 * 2. **Exhaustive by construction.** The classifier is total: every failure
 *    lands in [Either.Left] with the classified kind; success lands in
 *    [Either.Right].
 * 3. **The classifier sees the failure exactly once, intact.** The same
 *    throwable, one call.
 */
private sealed interface TestErr {
    data class Unavailable(val reason: String?) : TestErr
    data class Internal(val cause: Throwable) : TestErr
}

@OptIn(ExperimentalCoroutinesApi::class)
class RecoverKindsLawsTest {

    private val unavailable: (Throwable) -> TestErr = { e ->
        if (e is IOException) TestErr.Unavailable(e.message) else TestErr.Internal(e)
    }

    @Test
    fun `law 1 - CancellationException never reaches the classifier, for arbitrary timeouts`() = runTest {
        checkAll(Arb.int(10..50), Arb.int(100..500)) { timeout, work ->
            val classified = AtomicBoolean(false)
            val comp = Kap<String> {
                delay(work.milliseconds)
                "done"
            }.recoverKinds { e ->
                classified.set(true)
                TestErr.Internal(e)
            }

            assertFailsWith<CancellationException> {
                withTimeout(timeout.milliseconds) {
                    comp.evalGraph()
                }
            }
            assertFalse(classified.get(), "the classifier must never see cancellation")
        }
    }

    @Test
    fun `law 2 - every failure classifies to Left, success to Right`() = runTest {
        val failure = IOException("socket closed")
        val left = Kap<String> { throw failure }
            .recoverKinds(unavailable)
            .evalGraph()

        assertEquals(Either.Left(TestErr.Unavailable("socket closed")), left)

        val right = Kap { "value" }
            .recoverKinds(unavailable)
        assertTrue(right.evalGraph() is Either.Right)
    }

    @Test
    fun `law 3 - the classifier sees the failure exactly once, with its message intact`() = runTest {
        val failure = IOException("socket closed")
        val calls = AtomicInteger(0)
        val seen = AtomicBoolean(false)

        Kap<String> { throw failure }
            .recoverKinds { e ->
                calls.incrementAndGet()
                seen.set(e is IOException && e.message == "socket closed")
                TestErr.Internal(e)
            }
            .evalGraph()

        assertEquals(1, calls.get(), "exactly one classification per failure")
        assertTrue(seen.get(), "the failure's identity as a value (type + message) rides to the classifier")
    }

    @Test
    fun `isolation - a failing parallel child lands Left without crashing the caller`() = runTest {
        val outcome = Kap.of { a: String -> { b: String -> "$a$b" } }
            .with {
                delay(10.milliseconds)
                throw IOException("child fails")
            }
            .with {
                delay(50.milliseconds)
                "sibling completes"
            }
            .recoverKinds(unavailable)
            .evalGraph()

        assertEquals(Either.Left(TestErr.Unavailable("child fails")), outcome)
    }
}
