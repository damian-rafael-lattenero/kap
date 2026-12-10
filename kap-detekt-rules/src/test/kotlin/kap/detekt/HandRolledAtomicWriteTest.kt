package kap.detekt

import dev.detekt.api.Config
import dev.detekt.test.lint
import kotlin.test.Test
import kotlin.test.assertEquals

class HandRolledAtomicWriteTest {

    private val rule = HandRolledAtomicWrite(Config.empty)

    @Test
    fun `flags ATOMIC_MOVE`() {
        val findings = rule.lint(
            """
            fun save(path: Path, tmp: Path) {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE)
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `flags fd sync`() {
        val findings = rule.lint(
            """
            fun save(fos: FileOutputStream) {
                fos.fd.sync()
            }
            """.trimIndent(),
        )

        assertEquals(1, findings.size)
    }

    @Test
    fun `the kap-fs implementation itself is the reference`() {
        val findings = rule.lint(
            """
            package kap.fs

            fun save(path: Path, tmp: Path) {
                Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE)
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }

    @Test
    fun `plain writes never flag`() {
        val findings = rule.lint(
            """
            fun save(path: File, text: String) {
                path.writeText(text)
            }
            """.trimIndent(),
        )

        assertEquals(0, findings.size)
    }
}
