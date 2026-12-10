package kap.fs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The construction laws of the fs time roles: a lock deadline may be zero
 * (one attempt), a poll interval may not, and the epoch-millis and stale-age
 * roles reject the values their denotation cannot mean.
 */
class FsRolesTest {

    @Test
    fun `lock deadline rejects a negative wait and keeps zero`() {
        assertEquals(
            "lock deadline must be >= 0, was -1s",
            assertFailsWith<IllegalArgumentException> { LockDeadline((-1).seconds) }.message,
        )
        assertEquals(Duration.ZERO, LockDeadline(Duration.ZERO).value)
    }

    @Test
    fun `poll interval rejects zero`() {
        assertEquals(
            "poll interval must be positive, was 0s",
            assertFailsWith<IllegalArgumentException> { PollInterval(Duration.ZERO) }.message,
        )
        assertEquals(1.seconds, PollInterval(1.seconds).value)
    }

    @Test
    fun `epoch millis rejects a negative instant`() {
        assertEquals(
            "epoch millis must be >= 0, was -1",
            assertFailsWith<IllegalArgumentException> { EpochMillis(-1L) }.message,
        )
        assertEquals(0L, EpochMillis(0L).value)
    }

    @Test
    fun `stale age rejects a negative window`() {
        assertEquals(
            "stale age must be >= 0, was -1s",
            assertFailsWith<IllegalArgumentException> { StaleAfter((-1).seconds) }.message,
        )
        assertEquals(Duration.ZERO, StaleAfter(Duration.ZERO).value)
    }
}
