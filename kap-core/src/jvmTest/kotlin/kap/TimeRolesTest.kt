package kap

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The construction laws of the time and attempt roles: each type rejects the
 * values its denotation cannot mean, and the message is pinned so a caller can
 * match it.
 */
class TimeRolesTest {

    @Test
    fun `timeout rejects a negative bound and keeps zero and infinite`() {
        assertEquals(
            "timeout must be >= 0, was -1s",
            assertFailsWith<IllegalArgumentException> { Timeout((-1).seconds) }.message,
        )
        assertEquals(Duration.ZERO, Timeout(Duration.ZERO).value)
        assertEquals(Duration.INFINITE, Timeout(Duration.INFINITE).value)
    }

    @Test
    fun `fixed delay rejects a negative wait`() {
        assertEquals(
            "delay must be >= 0, was -1s",
            assertFailsWith<IllegalArgumentException> { FixedDelay((-1).seconds) }.message,
        )
        assertEquals(Duration.ZERO, FixedDelay(Duration.ZERO).value)
    }

    @Test
    fun `max attempts rejects zero`() {
        assertEquals(
            "maxAttempts must be >= 1, was 0",
            assertFailsWith<IllegalArgumentException> { MaxAttempts(0) }.message,
        )
        assertEquals(1, MaxAttempts(1).value)
    }

    @Test
    fun `attempt rejects a negative number`() {
        assertEquals(
            "attempt must be >= 0, was -1",
            assertFailsWith<IllegalArgumentException> { Attempt(-1) }.message,
        )
        assertEquals(0, Attempt(0).value)
    }

    @Test
    fun `elapsed time rejects a negative measurement`() {
        assertEquals(
            "elapsed time must be >= 0, was -1s",
            assertFailsWith<IllegalArgumentException> { ElapsedTime((-1).seconds) }.message,
        )
        assertEquals(Duration.ZERO, ElapsedTime(Duration.ZERO).value)
    }
}
