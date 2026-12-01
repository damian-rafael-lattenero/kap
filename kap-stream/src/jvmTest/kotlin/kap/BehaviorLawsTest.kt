package kap

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

/**
 * The [Behavior] laws, proven under virtual time (and real threads for the
 * atomicity law):
 *
 * 1. **Current-first.** A fresh collection emits the current value first.
 * 2. **Atomic writes.** Concurrent updates never lose a write; `update`
 *    returns the installed value, `getAndUpdate` the replaced one.
 * 3. **Distinct states.** Storing an equal value emits nothing.
 * 4. **Conflation.** A slow collector may skip intermediate states but never
 *    the latest.
 * 5. **Cancellation is local.** A cancelled collector leaves the value hot and
 *    the next collector current.
 */
class BehaviorLawsTest {

    // ── 1. current-first ────────────────────────────────────────────────

    @Test
    fun `a fresh collection sees the current value first`() = runTest {
        checkAll(Arb.int(-100..100)) { initial ->
            val behavior = Behavior.of(initial)

            assertEquals(initial, behavior.updates().asFlow().first())
        }
    }

    @Test
    fun `each change is observed in order`() = runTest {
        val behavior = Behavior.of(0)
        val seen = mutableListOf<Int>()
        val collector = launch { behavior.updates().asFlow().take(3).toList(seen) }

        testScheduler.runCurrent()
        behavior.set(1)
        testScheduler.runCurrent()
        behavior.set(2)
        testScheduler.runCurrent()
        collector.join()

        assertEquals(listOf(0, 1, 2), seen)
    }

    // ── 2. atomic writes ────────────────────────────────────────────────

    @Test
    fun `concurrent updates never lose a write`() = runTest {
        checkAll(Arb.int(1..8), Arb.int(1..16)) { writers, updatesPerWriter ->
            val behavior = Behavior.of(0)
            coroutineScope {
                repeat(writers) {
                    launch(Dispatchers.Default) {
                        repeat(updatesPerWriter) { behavior.update { count -> count + 1 } }
                    }
                }
            }

            assertEquals(writers * updatesPerWriter, behavior.current)
        }
    }

    @Test
    fun `update returns the installed value and getAndUpdate the replaced one`() = runTest {
        val behavior = Behavior.of(1)

        assertEquals(2, behavior.update { it + 1 })
        assertEquals(2, behavior.current)
        assertEquals(2, behavior.getAndUpdate { it + 1 })
        assertEquals(3, behavior.current)
    }

    @Test
    fun `modify stores the next value and returns the result its transform produced`() = runTest {
        val behavior = Behavior.of(1)

        val result = behavior.modify { current -> (current + 1) to "was $current" }

        assertEquals("was 1", result)
        assertEquals(2, behavior.current)
    }

    @Test
    fun `modify results are the values it observed, exactly once`() = runTest {
        val behavior = Behavior.of(0)
        val seen = mutableListOf<Int>()

        repeat(20) { seen += behavior.modify { current -> (current + 1) to current } }

        assertEquals((0 until 20).toList(), seen)
        assertEquals(20, behavior.current)
    }

    @Test
    fun `concurrent modify never loses an update`() = runTest {
        checkAll(Arb.int(1..8), Arb.int(1..16)) { writers, updatesPerWriter ->
            val behavior = Behavior.of(0)
            coroutineScope {
                repeat(writers) {
                    launch(Dispatchers.Default) {
                        repeat(updatesPerWriter) { behavior.modify { count -> (count + 1) to Unit } }
                    }
                }
            }

            assertEquals(writers * updatesPerWriter, behavior.current)
        }
    }

    // ── 3-4. distinct states and conflation ─────────────────────────────

    @Test
    fun `equal values are one state`() = runTest {
        val behavior = Behavior.of(1)
        val seen = mutableListOf<Int>()
        val collector = launch { behavior.updates().asFlow().take(2).toList(seen) }

        testScheduler.runCurrent()
        behavior.set(1) // equal to the current value: no state change, no emission
        testScheduler.runCurrent()
        behavior.set(2)
        testScheduler.runCurrent()
        collector.join()

        assertEquals(listOf(1, 2), seen)
    }

    @Test
    fun `a slow collector may skip intermediate states but never the last`() = runTest {
        val behavior = Behavior.of(0)
        val seen = mutableListOf<Int>()
        val collector = launch {
            behavior.updates().asFlow().collect { value ->
                delay(100.milliseconds)
                seen += value
            }
        }

        testScheduler.runCurrent() // the collector takes 0 and stalls
        behavior.set(1)
        behavior.set(2)
        behavior.set(3)
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent() // 0 appended; the collector takes the conflated 3
        testScheduler.advanceTimeBy(100)
        testScheduler.runCurrent() // 3 appended
        collector.cancelAndJoin()

        assertEquals(listOf(0, 3), seen)
    }

    // ── 5. cancellation is local ────────────────────────────────────────

    @Test
    fun `cancelling a collector leaves the value hot and the next collector current`() = runTest {
        val behavior = Behavior.of(0)
        val collector = launch { behavior.updates().asFlow().collect { } }

        testScheduler.runCurrent()
        collector.cancelAndJoin()
        behavior.set(5)

        assertEquals(5, behavior.current)
        assertEquals(5, behavior.updates().asFlow().first())
    }

    @Test
    fun `the value changes without a collector`() = runTest {
        val behavior = Behavior.of(0)

        behavior.set(1)
        behavior.update { it + 1 }

        assertEquals(2, behavior.current)
    }
}
