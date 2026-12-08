package kap

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The convergence laws (kap-core, [converge]): a suspend fold whose step
 * decides when the sequence ends.
 *
 * 1. **Sequential and ordered.** The visited states are exactly the fold's
 *    left-to-right states, one step at a time, generated inputs included.
 * 2. **Stack-safe.** A hundred thousand steps run in constant stack and heap.
 * 3. **Stop is the value.** The fold returns the stopping step's state.
 * 4. **Structured.** A failing step and caller cancellation propagate, and
 *    nothing survives the fold.
 */
class ConvergeLawsTest {

    @Test
    fun `the visited states are the left folds and the stop state is the value`() = runTest {
        checkAll(Arb.int(0..60)) { count ->
            val seen = mutableListOf<Int>()
            val end = converge(0) { state ->
                seen += state
                if (state == count) Convergence.Stop(state) else Convergence.Next(state + 1)
            }
            assertEquals((0..count).toList(), seen, "the fold visited the wrong states for $count")
            assertEquals(count, end, "the stopping state is the fold's value")
        }
    }

    @Test
    fun `a hundred thousand steps run without a stack overflow`() = runTest {
        val end = converge(0) { state ->
            if (state == 100_000) Convergence.Stop(state) else Convergence.Next(state + 1)
        }
        assertEquals(100_000, end)
    }

    @Test
    fun `a failing step propagates and ends the fold`() = runTest {
        val error = assertFailsWith<IllegalStateException> {
            converge(0) { state ->
                if (state == 3) error("boom") else Convergence.Next(state + 1)
            }
        }
        assertEquals("boom", error.message)
    }

    @Test
    fun `cancelling the caller stops the fold`() = runTest {
        val started = CompletableDeferred<Unit>()
        val job = launch {
            converge(Unit) {
                started.complete(Unit)
                awaitCancellation()
            }
        }
        started.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled, "the fold outlived its caller's cancellation")
    }
}
