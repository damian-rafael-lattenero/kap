package kap.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

class NoDowncastTest {

    private val rule = NoDowncast(Config.empty)

    @Test
    fun `flags a safe cast`() {
        val findings = rule.lint(
            """
            fun box(parent: Any?): Boolean {
                val qualified = parent as? String
                return qualified != null
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `flags an unchecked cast`() {
        val findings = rule.lint(
            """
            fun value(either: Either): Int = (either as Right).value
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `flags a cast in an expression body`() {
        val findings = rule.lint(
            """
            fun text(node: Any): String = (node as Name).text
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `an is check with a smart cast never flags`() {
        val findings = rule.lint(
            """
            fun box(parent: Any?): Boolean {
                val qualified = when (parent) {
                    is String -> parent
                    else -> null
                }
                return qualified != null
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }

    @Test
    fun `an early return with a smart cast never flags`() {
        val findings = rule.lint(
            """
            fun text(node: Any): String {
                if (node !is Name) return ""
                return node.text
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }

    @Test
    fun `an import alias is not a cast`() {
        val findings = rule.lint(
            """
            import kotlin.collections.List as KList

            fun size(items: KList<Int>): Int = items.size
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }
}
