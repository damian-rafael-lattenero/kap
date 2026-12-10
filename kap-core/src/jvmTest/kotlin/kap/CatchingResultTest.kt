package kap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `catchingResult` and `evalSettled` carry the same law as `catching`/`settled`:
 * an ordinary failure is a value, cancellation is control flow and is rethrown.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CatchingResultTest {

    @Test
    fun `catchingResult turns an ordinary failure into a value`() {
        val result = catchingResult { error("boom") }
        assertEquals("boom", result.exceptionOrNull()?.message)
    }

    @Test
    fun `catchingResult never catches cancellation`() {
        assertFailsWith<CancellationException> {
            catchingResult { throw CancellationException("cancel me") }
        }
    }

    @Test
    fun `evalSettled runs the graph and answers its value`() = runTest {
        assertEquals(42, Kap { 42 }.evalSettled().getOrNull())
    }

    @Test
    fun `evalSettled answers an ordinary failure as a value`() = runTest {
        val result = Kap<Int> { error("boom") }.evalSettled()
        assertEquals("boom", result.exceptionOrNull()?.message)
    }

    @Test
    fun `evalSettled rethrows cancellation`() = runTest {
        assertFailsWith<TimeoutCancellationException> {
            Kap { withTimeout(10) { delay(10_000) } }.evalSettled()
        }
    }
}
