package kap.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

class RunBlockingInSuspendTest {

    private val rule = RunBlockingInSuspend(Config.empty)

    @Test
    fun `flags runBlocking inside a suspend function`() {
        val findings = rule.lint(
            """
            suspend fun report(): Int {
                return runBlocking { compute() }
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `flags the fully qualified call`() {
        val findings = rule.lint(
            """
            suspend fun report(): Int {
                return kotlinx.coroutines.runBlocking { compute() }
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `the process edge stays legal`() {
        val findings = rule.lint(
            """
            fun main() {
                runBlocking { compute() }
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }

    @Test
    fun `other calls in suspend code never flag`() {
        val findings = rule.lint(
            """
            suspend fun report(): Int = compute()
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }
}
