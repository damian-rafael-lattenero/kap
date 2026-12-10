package kap.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

class HandRolledTimeoutTest {

    private val rule = HandRolledTimeout(Config.empty)

    @Test
    fun `flags the bespoke deadline converter`() {
        val findings = rule.lint(
            """
            suspend fun ask(): String = try {
                withTimeout(budget) { engine.ask(prompt) }
            } catch (e: TimeoutCancellationException) {
                "timeout"
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `no timeout call in the file, no finding`() {
        val findings = rule.lint(
            """
            suspend fun ask(): String = try {
                engine.ask(prompt)
            } catch (e: TimeoutCancellationException) {
                "timeout"
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }

    @Test
    fun `other catches never flag`() {
        val findings = rule.lint(
            """
            suspend fun ask(): String = try {
                withTimeout(budget) { engine.ask(prompt) }
            } catch (e: IllegalStateException) {
                "failed"
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }
}
