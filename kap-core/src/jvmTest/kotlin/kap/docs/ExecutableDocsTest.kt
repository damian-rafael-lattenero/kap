package kap.docs

import kap.docs.snippets.concurrency.main as concurrencyMain
import kap.docs.snippets.race.main as raceMain
import kap.docs.snippets.settled.main as settledMain
import kap.docs.snippets.timeout.main as timeoutMain
import kap.docs.snippets.traverse.main as traverseMain
import kap.docs.snippets.zip.main as zipMain
import java.io.ByteArrayOutputStream
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * The executable-docs contract: every `<!-- verify Name -->` block in
 * `docs/guide/executable-snippets.md` must (a) carry the exact body of the
 * compiled snippet `snippets/Name.kt` and (b) print the pinned output when
 * that snippet runs.
 *
 * The doc is the deliverable, so the doc is the oracle: the test never
 * rewrites it, it fails when code and prose disagree. A snippet is a real
 * compiled source — no compiler at test time, no eval, no reflection — and
 * its `main` is the one coroutine root a program has.
 */
class ExecutableDocsTest {

    private data class Snippet(val name: String, val run: () -> Unit)

    private val snippets = listOf(
        Snippet("TimeoutSnippet") { timeoutMain() },
        Snippet("RaceSnippet") { raceMain() },
        Snippet("TraverseSnippet") { traverseMain() },
        Snippet("ZipSnippet") { zipMain() },
        Snippet("SettledSnippet") { settledMain() },
        Snippet("ConcurrentTraverseSnippet") { concurrencyMain() },
    )

    @Test
    fun `every verified doc block matches its compiled snippet and pinned output`() {
        val doc = Files.readString(docFile())
        for (snippet in snippets) {
            val (code, output) = verifiedBlock(doc, snippet.name)
            val source = Files.readString(snippetFile(snippet.name))
            assertEquals(sourceBody(source), code, "doc code drifted from ${snippet.name}.kt")
            assertEquals(output, captureStdout(snippet.run), "pinned output drifted for ${snippet.name}")
        }
    }

    /** One `<!-- verify Name --> … <!-- /verify Name -->` region: the kotlin fence and the output fence. */
    private fun verifiedBlock(doc: String, name: String): Pair<String, String> {
        val region = doc.substringAfter("<!-- verify $name -->")
            .substringBefore("<!-- /verify $name -->")
        val codeFence = "```kotlin"
        val codeStart = region.indexOf(codeFence)
        val codeEnd = region.indexOf("```", codeStart + codeFence.length)
        val outputFence = region.indexOf("```", codeEnd + 3)
        val outputStart = region.indexOf("\n", outputFence) + 1
        val outputEnd = region.indexOf("```", outputStart)
        if (codeStart < 0 || codeEnd < 0 || outputFence < 0 || outputStart < 0 || outputEnd < 0) {
            fail("malformed verified block for $name in ${docFile()}")
        }
        return region.substring(codeStart + codeFence.length, codeEnd).trim() to
            region.substring(outputStart, outputEnd).trim()
    }

    /** The snippet without its package/import preamble — the part the doc carries. */
    private fun sourceBody(source: String): String =
        source.lines()
            .dropWhile { line -> line.startsWith("package ") || line.startsWith("import ") || line.isBlank() }
            .joinToString("\n")
            .trim()

    private fun captureStdout(block: () -> Unit): String {
        val original = System.out
        val buffer = ByteArrayOutputStream()
        System.setOut(PrintStream(buffer, true, Charsets.UTF_8))
        return try {
            block()
            buffer.toString(Charsets.UTF_8).trim()
        } finally {
            System.setOut(original)
        }
    }

    private fun docFile(): Path =
        listOf(
            Path.of("..", "docs", "guide", "executable-snippets.md"),
            Path.of("docs", "guide", "executable-snippets.md"),
        ).first { Files.exists(it) }

    private fun snippetFile(name: String): Path =
        Path.of("src", "jvmTest", "kotlin", "kap", "docs", "snippets", "$name.kt")
}
