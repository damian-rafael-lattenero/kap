package kap.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

class RunCatchingInSuspendTest {

    private val rule = RunCatchingInSuspend(Config.empty)

    @Test
    fun `flags runCatching in a suspend function`() {
        val findings = rule.lint(
            """
            suspend fun run() {
                runCatching { work() }
                    .onFailure { log(it) }
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `flags the receiver form`() {
        val findings = rule.lint(
            """
            suspend fun run() {
                result.runCatching { transform() }
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `flags the fully qualified call`() {
        val findings = rule.lint(
            """
            suspend fun run() {
                kotlin.runCatching { work() }
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `flags every offender in the file`() {
        val findings = rule.lint(
            """
            suspend fun run() {
                runCatching { work() }
                other()
                runCatching { work() }
            }
            """.trimIndent(),
        )

        assertEquals(2, findings.size)
    }

    @Test
    fun `non-suspend code never flags - a runCatching there cannot legally receive CE`() {
        val findings = rule.lint(
            """
            fun run() {
                runCatching { work() }
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }

    @Test
    fun `other calls in suspend code never flag`() {
        val findings = rule.lint(
            """
            suspend fun run() {
                settled { work() }
                attempt()
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }
}
