package kap.fs

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AtomicFileTest {

    private fun tempDir(): File = Files.createTempDirectory("kap-fs-test").toFile()

    @Test
    fun `a write lands whole and readable`() {
        val dir = tempDir()
        val file = File(dir, "state.json")

        AtomicFile.writeText(file, "first")

        assertEquals("first", file.readText())
    }

    @Test
    fun `an overwrite leaves the new generation and no tmp litter`() {
        val dir = tempDir()
        val file = File(dir, "state.json")
        AtomicFile.writeText(file, "old generation")

        AtomicFile.writeText(file, "new generation")

        assertEquals("new generation", file.readText())
        assertTrue(
            dir.listFiles().orEmpty().none { it.name.contains(".tmp.") },
            "no tmp litter survives a completed write",
        )
    }
}
