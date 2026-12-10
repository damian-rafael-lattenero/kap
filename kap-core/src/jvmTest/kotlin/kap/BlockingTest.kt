package kap

import java.util.concurrent.CountDownLatch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `Kap.blocking` is the one edge where cancellation interrupts the thread:
 * `withContext(Dispatchers.IO)` would leave the blocked worker running until the
 * call returns.
 */
class BlockingTest {

    @Test
    fun `blocking runs the call and returns its value`() = runTest {
        assertEquals(42, Kap.blocking { 42 }.evalGraph())
    }

    @Test
    fun `cancellation interrupts the blocked thread`() = runTest {
        val started = CompletableDeferred<Unit>()
        val interrupted = CompletableDeferred<Boolean>()
        val latch = CountDownLatch(1)

        val job = launch(Dispatchers.IO) {
            Kap.blocking {
                started.complete(Unit)
                try {
                    latch.await()
                } catch (e: InterruptedException) {
                    interrupted.complete(true)
                    throw e
                }
            }.evalGraph()
        }

        started.await()
        job.cancelAndJoin()

        assertTrue(interrupted.await(), "runInterruptible must interrupt the blocked thread")
        assertTrue(job.isCancelled, "the coroutine must end cancelled, not complete normally")
    }
}
