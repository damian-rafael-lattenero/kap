package kap

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

/**
 * The construction laws of the stream roles: a mailbox name is non-blank, an
 * item budget is strictly positive (with INFINITE as the documented sentinel),
 * and a poll's item count is non-negative. The messages are pinned so a caller
 * can match them.
 */
class StreamRolesTest {

    @Test
    fun `mailbox name rejects blank names`() {
        assertEquals(
            "mailbox name must not be blank",
            assertFailsWith<IllegalArgumentException> { MailboxName("") }.message,
        )
        assertFailsWith<IllegalArgumentException> { MailboxName("  ") }
        assertEquals("stream-effects", MailboxName("stream-effects").value)
    }

    @Test
    fun `item budget rejects zero and negative, and keeps infinite as the sentinel`() {
        assertEquals(
            "item budget must be strictly positive, was 0s",
            assertFailsWith<IllegalArgumentException> { ItemBudget(ZERO) }.message,
        )
        assertFailsWith<IllegalArgumentException> { ItemBudget((-1).seconds) }
        assertEquals(Duration.INFINITE, ItemBudget(Duration.INFINITE).value)
        assertEquals(1.seconds, ItemBudget(1.seconds).value)
    }

    @Test
    fun `total items rejects a negative count`() {
        assertEquals(
            "Progress.total must be >= 0, was -1",
            assertFailsWith<IllegalArgumentException> { TotalItems(-1) }.message,
        )
        assertEquals(0, TotalItems(0).value)
        assertEquals(7, TotalItems(7).value)
        assertTrue(Progress.Quiet.state is ProgressState.Quiet)
    }
}
