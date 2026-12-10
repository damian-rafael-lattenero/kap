package kap

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/**
 * The schedule roles denote exactly the states the algebra can mean: an
 * attempt index, a repeat count and a quiet window are never negative, a wait
 * is never negative (an infinite wait is the observational stop), a growth
 * factor is strictly positive, and a jitter spread lies in `[0, 1]`.
 *
 * These tests pin the acceptance boundary of every schedule value type and its
 * message once; the retired factory-level `require`s (delays, debounce,
 * jittered, delayBy) are covered by the same construction, which now happens
 * before the factory ever runs.
 */
class ScheduleRolesTest {

    @Test
    fun `attempt index rejects a negative attempt with its exact message`() {
        assertRejects("attempt index must be >= 0, was -1") { AttemptIndex(-1) }
    }

    @Test
    fun `repeat count rejects a negative count with its exact message`() {
        assertRejects("repeat count must be >= 0, was -1") { RepeatCount(-1) }
    }

    @Test
    fun `delay rejects a negative wait with its exact message`() {
        assertRejects("delay must be >= 0, was -1ns") { Delay((-1).nanoseconds) }
    }

    @Test
    fun `max delay rejects a negative cap with its exact message`() {
        assertRejects("max delay must be >= 0, was -1ns") { MaxDelay((-1).nanoseconds) }
    }

    @Test
    fun `time budget rejects a negative budget with its exact message`() {
        assertRejects("time budget must be >= 0, was -1ns") { TimeBudget((-1).nanoseconds) }
    }

    @Test
    fun `total delay rejects a negative sum with its exact message`() {
        assertRejects("total delay must be >= 0, was -1ns") { TotalDelay((-1).nanoseconds) }
    }

    @Test
    fun `backoff factor rejects a non-positive multiplier with its exact message`() {
        assertRejects("backoff factor must be > 0, was 0.0") { BackoffFactor(0.0) }
    }

    @Test
    fun `jitter factor rejects a spread above one with its exact message`() {
        assertRejects("jitter factor must be in [0.0, 1.0], was 1.5") { JitterFactor(1.5) }
    }

    @Test
    fun `quiet window rejects a negative window with its exact message`() {
        assertRejects("quiet window must be >= 0, was -1") { QuietWindow(-1) }
    }

    @Test
    fun `infinite waits and budgets are legal values, not stops by construction`() {
        assertEquals(Duration.INFINITE, Delay(Duration.INFINITE).value)
        assertEquals(Duration.INFINITE, MaxDelay(Duration.INFINITE).value)
        assertEquals(Duration.INFINITE, TimeBudget(Duration.INFINITE).value)
    }

    @Test
    fun `the zero and boundary values are legal`() {
        assertEquals(0, AttemptIndex(0).value)
        assertEquals(0, RepeatCount(0).value)
        assertEquals(Duration.ZERO, Delay(Duration.ZERO).value)
        assertEquals(0, QuietWindow(0).value)
        assertEquals(1.0, JitterFactor(1.0).value)
    }

    private fun assertRejects(expectedMessage: String, block: () -> Any?) {
        val error = assertFailsWith<IllegalArgumentException> { block() }
        assertEquals(expectedMessage, error.message)
    }
}
