package kap

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

/**
 * The construction laws of the lifecycle roles: each type rejects the values
 * its denotation cannot mean, and the message is pinned once so a caller can
 * match it.
 */
class ProcessRolesTest {

    @Test
    fun `process name rejects a blank identity`() {
        assertEquals(
            "process name must not be blank",
            assertFailsWith<IllegalArgumentException> { ProcessName(" ") }.message,
        )
        assertEquals("poller", ProcessName("poller").value)
    }

    @Test
    fun `child name rejects a blank identity`() {
        assertEquals(
            "supervised child name must not be blank",
            assertFailsWith<IllegalArgumentException> { ChildName(" ") }.message,
        )
        assertEquals("bridge", ChildName("bridge").value)
    }

    @Test
    fun `max restarts rejects a negative budget`() {
        assertEquals(
            "maxRestarts must be >= 0, was -1",
            assertFailsWith<IllegalArgumentException> { MaxRestarts(-1) }.message,
        )
        assertEquals(0, MaxRestarts(0).value)
    }

    @Test
    fun `restart delay rejects a zero wait`() {
        assertEquals(
            "restart delay must be strictly positive, was 0s",
            assertFailsWith<IllegalArgumentException> { RestartDelay(ZERO) }.message,
        )
        assertEquals(1.seconds, RestartDelay(1.seconds).value)
    }

    @Test
    fun `heartbeat interval rejects a negative cadence`() {
        assertEquals(
            "heartbeat interval must be finite and >= 0, was -1s",
            assertFailsWith<IllegalArgumentException> { HeartbeatInterval((-1).seconds) }.message,
        )
        assertEquals(ZERO, HeartbeatInterval(ZERO).value)
    }

    @Test
    fun `heartbeat interval rejects an infinite cadence`() {
        assertEquals(
            "heartbeat interval must be finite and >= 0, was Infinity",
            assertFailsWith<IllegalArgumentException> { HeartbeatInterval(Duration.INFINITE) }.message,
        )
    }

    @Test
    fun `restart count rejects a negative count`() {
        assertEquals(
            "restart count must be >= 0, was -1",
            assertFailsWith<IllegalArgumentException> { RestartCount(-1) }.message,
        )
        assertEquals(0, RestartCount(0).value)
    }
}
