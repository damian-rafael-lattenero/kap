package kap

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The construction laws of the concurrency and operation-name roles: each type
 * rejects the values its denotation cannot mean, and the message is pinned so a
 * caller can match it.
 */
class ConcurrencyRolesTest {

    @Test
    fun `concurrency rejects zero and accepts one`() {
        assertEquals(
            "concurrency must be >= 1, was 0",
            assertFailsWith<IllegalArgumentException> { Concurrency(0) }.message,
        )
        assertEquals(1, Concurrency(1).value)
    }

    @Test
    fun `operation name rejects blank names`() {
        assertEquals(
            "operation name must not be blank",
            assertFailsWith<IllegalArgumentException> { OperationName("") }.message,
        )
        assertFailsWith<IllegalArgumentException> { OperationName("   ") }
        assertEquals("fetchUser", OperationName("fetchUser").value)
    }
}
