package kap.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

class BlockingIoInSuspendTest {

    private val rule = BlockingIoInSuspend(Config.empty)

    @Test
    fun `flags DriverManager inside a suspend function`() {
        val findings = rule.lint(
            """
            suspend fun load() {
                val conn = DriverManager.getConnection(url)
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `flags the blocking file constructors`() {
        val findings = rule.lint(
            """
            suspend fun read() {
                val lock = RandomAccessFile(path, "rw")
                val input = FileInputStream(path)
            }
            """.trimIndent(),
        )

        assertEquals(2, findings.size)
    }

    @Test
    fun `does not flag suspending collaborators`() {
        val findings = rule.lint(
            """
            suspend fun load() {
                val row = repository.load(sql)
                val body = api.fetch(url)
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }

    @Test
    fun `non-suspend code never flags`() {
        val findings = rule.lint(
            """
            fun load() {
                val conn = DriverManager.getConnection(url)
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }
}
