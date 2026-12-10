package kap.fs

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * The flock laws, on real file locks under virtual time: sequential
 * acquisition, cross-process mutual exclusion, the deadline verdict, and
 * the block's own failure releasing the lock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FlockTest {

    private fun tempDir(): File = Files.createTempDirectory("kap-fs-test").toFile()

    @Test
    fun `sequential acquisition - release lands after every block`() = runTest {
        val path = File(tempDir(), "state.lock")
        val flock = Flock(path)

        val first = flock.withLock(LockDeadline(1.seconds)) { "one" }
        val second = flock.withLock(LockDeadline(1.seconds)) { "two" }

        assertEquals("one", first)
        assertEquals("two", second)
    }

    @Test
    fun `a non-busy failure of the block propagates and releases the lock`() = runTest {
        val path = File(tempDir(), "state.lock")
        val flock = Flock(path)

        assertFailsWith<IllegalStateException> {
            flock.withLock(LockDeadline(1.seconds)) { throw IllegalStateException("the block's own failure") }
        }

        assertEquals("re-acquired", flock.withLock(LockDeadline(1.seconds)) { "re-acquired" })
    }

    @Test
    fun `mutual exclusion - the contender times out while the holder keeps the lock`() = runTest {
        val path = File(tempDir(), "state.lock")
        val holder = Flock(path)
        val contender = Flock(path)
        val started = CompletableDeferred<Unit>()

        val held = launch {
            holder.withLock(LockDeadline(2.seconds)) {
                started.complete(Unit)
                delay(400.milliseconds)
                "held"
            }
        }
        started.await()
        val contenderResult = async {
            runCatching { contender.withLock(LockDeadline(100.milliseconds)) { "should never run" } }
        }
        val verdict = contenderResult.await()

        assertTrue(verdict.isFailure, "the contender must not acquire while held")
        held.join()
    }
}
