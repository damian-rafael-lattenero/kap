package kap.fs

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class HeartbeatTest {

    private fun tempDir(): File = Files.createTempDirectory("kap-fs-test").toFile()

    @Test
    fun `a beat creates the file with its mtime as the clock`() {
        val hb = Heartbeat(File(tempDir(), "hb-test"))
        val before = System.currentTimeMillis()

        hb.beat()
        val last = hb.lastBeatMillis()

        assertTrue(last != null && last.value >= before - 1000, "the mtime is the clock")
    }

    @Test
    fun `stale is decided by the injected now, not by sleeping`() {
        val hb = Heartbeat(File(tempDir(), "hb-test"))
        hb.beat()

        val fresh = hb.isStale(olderThan = StaleAfter(1.minutes), nowMillis = EpochMillis(System.currentTimeMillis()))
        val stale = hb.isStale(
            olderThan = StaleAfter(1.minutes),
            nowMillis = EpochMillis(System.currentTimeMillis() + 2.minutes.inWholeMilliseconds),
        )

        assertTrue(!fresh, "a just-taken beat is fresh within the window")
        assertTrue(stale, "beyond the window the beat is stale")
    }

    @Test
    fun `no beat ever landed reads stale`() {
        val hb = Heartbeat(File(tempDir(), "hb-never"))
        assertTrue(hb.isStale(olderThan = StaleAfter(10.seconds)), "an absent beat file is stale")
    }

    @Test
    fun `a failed beat never raises`() {
        val dir = tempDir()
        File(dir, "nested").createNewFile() // the parent path is a REGULAR FILE: mkdirs cannot win
        val hb = Heartbeat(File(dir, "nested/hb-test"))

        hb.beat() // must not throw — a missed beat is the healer's signal

        assertEquals(null, hb.lastBeatMillis())
    }
}
