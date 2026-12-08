package kap

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.checkAll
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

/**
 * The stream algebra laws — `scan`, `merge` and `mapNotNullKap` — proven under
 * virtual time. They complete the KapStream set: fan-out existed (`mapKap`,
 * `flatMapKap`), fan-in and the running fold did not.
 *
 * 1. **Scan is the left fold, one state per input.** N inputs produce N
 *    states; the i-th output is `foldl operation initial (take i inputs)`;
 *    the seed is never emitted, and every collection starts from the seed.
 * 2. **Merge is a union.** Every element of every lane appears exactly once,
 *    each lane's own order is preserved, and no lane waits for a slower one.
 *    Completion waits for every lane; a failure fails the merge and cancels
 *    the siblings; cancelling the collection cancels every lane.
 * 3. **`mapNotNullKap` is `mapKap` plus the decline.** It drops exactly the
 *    `null` results, in upstream order, and a failing `Kap` fails the stream.
 */
class KapStreamAlgebraLawsTest {

    // ── scan ────────────────────────────────────────────────────────────

    @Test
    fun `scan emits one state per input and they are the left folds`() = runTest {
        checkAll(Arb.int(0..30)) { count ->
            val input = (1..count).toList()
            val states = KapStream.from(input.asFlow())
                .scan(0) { accumulator, value -> accumulator + value }
                .collectAsKap()
                .evalGraph()

            val expected = input.runningFold(0) { accumulator, value -> accumulator + value }.drop(1)
            assertEquals(expected, states, "scan emitted the wrong states for $count inputs")
        }
    }

    @Test
    fun `scan emits nothing for an empty stream`() = runTest {
        val states = KapStream.from(flowOf<Int>())
            .scan(0) { accumulator, value -> accumulator + value }
            .collectAsKap()
            .evalGraph()

        assertTrue(states.isEmpty(), "the seed was emitted as an element")
    }

    @Test
    fun `scan is cold - every collection starts from the initial value`() = runTest {
        val scanned = KapStream.from(flowOf(1, 2, 3))
            .scan(0) { accumulator, value -> accumulator + value }

        assertEquals(listOf(1, 3, 6), scanned.collectAsKap().evalGraph())
        assertEquals(listOf(1, 3, 6), scanned.collectAsKap().evalGraph(), "the accumulator leaked between collections")
    }

    // ── merge ───────────────────────────────────────────────────────────

    @Test
    fun `merge emits every element of every lane exactly once`() = runTest {
        checkAll(Arb.int(0..20), Arb.int(0..20)) { leftCount, rightCount ->
            val left = (1..leftCount).map { "l$it" }
            val right = (1..rightCount).map { "r$it" }
            val merged = KapStream.merge(
                KapStream.from(left.asFlow()),
                KapStream.from(right.asFlow()),
            ).collectAsKap().evalGraph()

            assertEquals(left.size + right.size, merged.size, "merge lost or duplicated elements")
            assertEquals((left + right).sorted(), merged.sorted())
        }
    }

    @Test
    fun `merge preserves each lane's own order`() = runTest {
        val left = (1..30).map { "l$it" }
        val right = (1..30).map { "r$it" }
        val merged = KapStream.merge(
            KapStream.from(left.asFlow()),
            KapStream.from(right.asFlow()),
        ).collectAsKap().evalGraph()

        assertEquals(left, merged.filter { it.startsWith("l") })
        assertEquals(right, merged.filter { it.startsWith("r") })
    }

    @Test
    fun `merge of no streams completes empty`() = runTest {
        val merged = KapStream.merge<Int>().collectAsKap().evalGraph()

        assertTrue(merged.isEmpty())
    }

    @Test
    fun `cancelling the collection cancels every lane`() = runTest {
        val closed = AtomicInteger(0)

        fun lane(): KapStream<Int> = KapStream.from(
            flow {
                try {
                    converge(Unit) {
                        emit(1)
                        delay(10.milliseconds)
                        Convergence.Next(Unit)
                    }
                } finally {
                    closed.incrementAndGet()
                }
            },
        )

        assertFailsWith<TimeoutCancellationException> {
            withTimeout(35.milliseconds) {
                KapStream.merge(lane(), lane()).asFlow().collect { }
            }
        }
        assertEquals(2, closed.get(), "a lane escaped the cancelled collection")
    }

    @Test
    fun `a failing lane fails the merge and cancels its siblings`() = runTest {
        val siblingClosed = AtomicBoolean(false)
        val sibling = KapStream.from(
            flow {
                try {
                    converge(Unit) {
                        emit(1)
                        delay(10.milliseconds)
                        Convergence.Next(Unit)
                    }
                } finally {
                    siblingClosed.set(true)
                }
            },
        )
        val failing = KapStream.from(
            flow<Int> {
                delay(25.milliseconds)
                throw IllegalStateException("boom")
            },
        )

        val error = assertFailsWith<IllegalStateException> {
            KapStream.merge(sibling, failing).collectAsKap().evalGraph()
        }
        assertEquals("boom", error.message)
        assertTrue(siblingClosed.get(), "the sibling lane was not cancelled by the failure")
    }

    // ── mapNotNullKap ───────────────────────────────────────────────────

    @Test
    fun `mapNotNullKap drops exactly the declined elements, in order`() = runTest {
        checkAll(Arb.int(0..40)) { count ->
            val input = (1..count).toList()
            val output = KapStream.from(input.asFlow())
                .mapNotNullKap { value -> Kap.of(if (value % 3 == 0) null else value) }
                .collectAsKap()
                .evalGraph()

            assertEquals(input.filter { it % 3 != 0 }, output)
        }
    }

    @Test
    fun `mapNotNullKap is mapKap plus the null drop`() = runTest {
        checkAll(Arb.int(0..40)) { count ->
            val input = (1..count).toList()
            val fused = KapStream.from(input.asFlow())
                .mapNotNullKap { value -> Kap.of(if (value % 2 == 0) value * 10 else null) }
                .collectAsKap()
                .evalGraph()
            val composed = KapStream.from(input.asFlow())
                .mapKap { value -> Kap.of(if (value % 2 == 0) value * 10 else null) }
                .asFlow()
                .filterNotNull()
                .toList()

            assertEquals(composed, fused, "mapNotNullKap and mapKap + filterNotNull diverged")
        }
    }

    @Test
    fun `a failing mapNotNullKap fails the stream`() = runTest {
        val error = assertFailsWith<IllegalStateException> {
            KapStream.from(flowOf(1, 2, 3))
                .mapNotNullKap { value -> if (value == 2) Kap { error("boom") } else Kap.of(value) }
                .collectAsKap()
                .evalGraph()
        }

        assertEquals("boom", error.message)
    }
}
