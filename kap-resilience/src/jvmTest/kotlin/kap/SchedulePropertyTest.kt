package kap

import io.kotest.property.Arb
import io.kotest.property.arbitrary.int
import io.kotest.property.arbitrary.long
import io.kotest.property.checkAll
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * Property-based tests verifying Schedule composition invariants.
 *
 * These tests use random inputs via Kotest to ensure schedule combinators
 * satisfy their algebraic contracts under all conditions.
 */
class SchedulePropertyTest {

    private val err = RuntimeException("test")

    // ════════════════════════════════════════════════════════════════════════
    // recurs: produces exactly n Continue decisions followed by Done
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `recurs(n) produces exactly n Continue then Done`() = runTest {
        checkAll(Arb.int(0..20)) { n ->
            val schedule = Schedule.times<Throwable>(RepeatCount(n))
            repeat(n) { attempt ->
                assertIs<Schedule.Decision.Continue>(schedule.decide(AttemptIndex(attempt), err),
                    "attempt $attempt of recurs($n) should Continue")
            }
            assertIs<Schedule.Decision.Done>(schedule.decide(AttemptIndex(n), err),
                "attempt $n of recurs($n) should be Done")
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // and: both must agree to continue, uses max delay
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `and stops when either schedule says Done`() = runTest {
        checkAll(Arb.int(0..10), Arb.int(0..10)) { n1, n2 ->
            val s1 = Schedule.times<Throwable>(RepeatCount(n1))
            val s2 = Schedule.times<Throwable>(RepeatCount(n2))
            val combined = s1 and s2
            val minN = minOf(n1, n2)

            // Should continue for min(n1, n2) attempts
            repeat(minN) { attempt ->
                assertIs<Schedule.Decision.Continue>(combined.decide(AttemptIndex(attempt), err),
                    "and($n1,$n2) at attempt $attempt should Continue")
            }
            // Should stop at min(n1, n2)
            assertIs<Schedule.Decision.Done>(combined.decide(AttemptIndex(minN), err),
                "and($n1,$n2) at attempt $minN should be Done")
        }
    }

    @Test
    fun `and uses max delay of both schedules`() = runTest {
        checkAll(Arb.long(1L..1000L), Arb.long(1L..1000L)) { d1, d2 ->
            val s1 = Schedule.spaced<Throwable>(Delay(d1.milliseconds))
            val s2 = Schedule.spaced<Throwable>(Delay(d2.milliseconds))
            val combined = s1 and s2

            val decision = combined.decide(AttemptIndex(0), err)
            assertIs<Schedule.Decision.Continue>(decision)
            assertEquals(maxOf(d1, d2).milliseconds, decision.delay.value,
                "and should use max delay of $d1 and $d2")
        }
    }

    @Test
    fun `and is commutative for delay`() = runTest {
        checkAll(Arb.long(1L..500L), Arb.long(1L..500L), Arb.int(0..5)) { d1, d2, attempt ->
            val s1 = Schedule.spaced<Throwable>(Delay(d1.milliseconds)) and Schedule.times(RepeatCount(10))
            val s2 = Schedule.spaced<Throwable>(Delay(d2.milliseconds)) and Schedule.times(RepeatCount(10))

            val forward = (s1 and s2).decide(AttemptIndex(attempt), err)
            val reverse = (s2 and s1).decide(AttemptIndex(attempt), err)

            // Both should produce the same decision type and delay
            assertEquals(forward::class, reverse::class)
            if (forward is Schedule.Decision.Continue && reverse is Schedule.Decision.Continue) {
                assertEquals(forward.delay, reverse.delay)
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // or: either can continue, uses min delay
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `or continues when either schedule says Continue`() = runTest {
        checkAll(Arb.int(0..10), Arb.int(0..10)) { n1, n2 ->
            val s1 = Schedule.times<Throwable>(RepeatCount(n1))
            val s2 = Schedule.times<Throwable>(RepeatCount(n2))
            val combined = s1 or s2
            val maxN = maxOf(n1, n2)

            // Should continue for max(n1, n2) attempts
            repeat(maxN) { attempt ->
                assertIs<Schedule.Decision.Continue>(combined.decide(AttemptIndex(attempt), err),
                    "or($n1,$n2) at attempt $attempt should Continue")
            }
            // Should stop at max(n1, n2)
            assertIs<Schedule.Decision.Done>(combined.decide(AttemptIndex(maxN), err),
                "or($n1,$n2) at attempt $maxN should be Done")
        }
    }

    @Test
    fun `or uses min delay of both schedules`() = runTest {
        checkAll(Arb.long(1L..1000L), Arb.long(1L..1000L)) { d1, d2 ->
            val s1 = Schedule.spaced<Throwable>(Delay(d1.milliseconds))
            val s2 = Schedule.spaced<Throwable>(Delay(d2.milliseconds))
            val combined = s1 or s2

            val decision = combined.decide(AttemptIndex(0), err)
            assertIs<Schedule.Decision.Continue>(decision)
            assertEquals(minOf(d1, d2).milliseconds, decision.delay.value,
                "or should use min delay of $d1 and $d2")
        }
    }

    @Test
    fun `or is commutative for delay`() = runTest {
        checkAll(Arb.long(1L..500L), Arb.long(1L..500L), Arb.int(0..5)) { d1, d2, attempt ->
            val s1 = Schedule.spaced<Throwable>(Delay(d1.milliseconds))
            val s2 = Schedule.spaced<Throwable>(Delay(d2.milliseconds))

            val forward = (s1 or s2).decide(AttemptIndex(attempt), err)
            val reverse = (s2 or s1).decide(AttemptIndex(attempt), err)

            assertEquals(forward::class, reverse::class)
            if (forward is Schedule.Decision.Continue && reverse is Schedule.Decision.Continue) {
                assertEquals(forward.delay, reverse.delay)
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // jittered: delay is within bounds
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `jittered delay is within factor bounds`() = runTest {
        checkAll(Arb.long(10L..1000L), Arb.int(0..10)) { baseMs, attempt ->
            val base = baseMs.milliseconds
            val factor = 0.5
            val seeded = Random(attempt.toLong() * 31 + baseMs)
            val schedule = Schedule.spaced<Throwable>(Delay(base)).jittered(JitterFactor(factor), seeded)

            val decision = schedule.decide(AttemptIndex(attempt), err)
            assertIs<Schedule.Decision.Continue>(decision)
            val minExpected = base * (1.0 - factor)
            val maxExpected = base * (1.0 + factor)
            assertTrue(decision.delay.value >= minExpected,
                "jittered delay ${decision.delay} should be >= $minExpected (base=$base, factor=$factor)")
            assertTrue(decision.delay.value <= maxExpected,
                "jittered delay ${decision.delay} should be <= $maxExpected (base=$base, factor=$factor)")
        }
    }

    @Test
    fun `jittered preserves Done from underlying schedule`() = runTest {
        checkAll(Arb.int(0..5)) { n ->
            val schedule = Schedule.times<Throwable>(RepeatCount(n)).jittered()
            // After n attempts, should be Done regardless of jitter
            assertIs<Schedule.Decision.Done>(schedule.decide(AttemptIndex(n), err))
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // fold: does not change retry behavior
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `fold does not change retry decisions`() = runTest {
        checkAll(Arb.int(0..10), Arb.int(0..15)) { n, attempt ->
            val base = Schedule.times<Throwable>(RepeatCount(n))
            val folded = base.fold(0) { acc, _ -> acc + 1 }

            val baseDecision = base.decide(AttemptIndex(attempt), err)
            val foldedDecision = folded.decide(AttemptIndex(attempt), err)

            assertEquals(baseDecision::class, foldedDecision::class,
                "fold should not change decision type at attempt $attempt for recurs($n)")
            if (baseDecision is Schedule.Decision.Continue && foldedDecision is Schedule.Decision.Continue) {
                assertEquals(baseDecision.delay, foldedDecision.delay,
                    "fold should not change delay")
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // exponential: delays grow correctly
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `exponential delays double each attempt`() = runTest {
        checkAll(Arb.long(1L..100L)) { baseMs ->
            val base = baseMs.milliseconds
            val schedule = Schedule.exponential<Throwable>(Delay(base))

            var expected = base
            repeat(5) { attempt ->
                val decision = schedule.decide(AttemptIndex(attempt), err)
                assertIs<Schedule.Decision.Continue>(decision)
                assertEquals(expected, decision.delay.value,
                    "exponential at attempt $attempt with base $base")
                expected *= 2
            }
        }
    }

    @Test
    fun `exponential respects max cap`() = runTest {
        checkAll(Arb.long(1L..50L), Arb.long(100L..500L)) { baseMs, maxMs ->
            val base = baseMs.milliseconds
            val max = maxMs.milliseconds
            val schedule = Schedule.exponential<Throwable>(Delay(base), max = MaxDelay(max))

            repeat(20) { attempt ->
                val decision = schedule.decide(AttemptIndex(attempt), err)
                assertIs<Schedule.Decision.Continue>(decision)
                assertTrue(decision.delay.value <= max,
                    "exponential delay ${decision.delay} should be <= max $max at attempt $attempt")
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // fibonacci: delays follow fibonacci sequence
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `fibonacci produces non-decreasing delays`() = runTest {
        checkAll(Arb.long(1L..100L)) { baseMs ->
            val base = baseMs.milliseconds
            val schedule = Schedule.fibonacci<Throwable>(Delay(base))

            var prevDelay = 0.milliseconds
            repeat(10) { attempt ->
                val decision = schedule.decide(AttemptIndex(attempt), err)
                assertIs<Schedule.Decision.Continue>(decision)
                assertTrue(decision.delay.value >= prevDelay,
                    "fibonacci delay at attempt $attempt should be >= previous ($prevDelay)")
                prevDelay = decision.delay.value
            }
        }
    }

    @Test
    fun `fibonacci respects max cap`() = runTest {
        checkAll(Arb.long(1L..50L), Arb.long(100L..500L)) { baseMs, maxMs ->
            val base = baseMs.milliseconds
            val max = maxMs.milliseconds
            val schedule = Schedule.fibonacci<Throwable>(Delay(base), max = MaxDelay(max))

            repeat(20) { attempt ->
                val decision = schedule.decide(AttemptIndex(attempt), err)
                assertIs<Schedule.Decision.Continue>(decision)
                assertTrue(decision.delay.value <= max,
                    "fibonacci delay ${decision.delay} should be <= max $max at attempt $attempt")
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // linear: delays grow linearly
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `linear delays grow by base each attempt`() = runTest {
        checkAll(Arb.long(1L..100L)) { baseMs ->
            val base = baseMs.milliseconds
            val schedule = Schedule.linear<Throwable>(Delay(base))

            repeat(5) { attempt ->
                val decision = schedule.decide(AttemptIndex(attempt), err)
                assertIs<Schedule.Decision.Continue>(decision)
                val expected = base * (attempt + 1)
                assertEquals(expected, decision.delay.value,
                    "linear at attempt $attempt with base $base")
            }
        }
    }

    // ════════════════════════════════════════════════════════════════════════
    // zipWith: custom delay merge
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `zipWith applies custom delay merge`() = runTest {
        checkAll(Arb.long(1L..500L), Arb.long(1L..500L)) { d1, d2 ->
            val s1 = Schedule.spaced<Throwable>(Delay(d1.milliseconds))
            val s2 = Schedule.spaced<Throwable>(Delay(d2.milliseconds))
            // Sum delays instead of max/min
            val combined = s1.zipWith(s2) { a, b -> Delay(a.value + b.value) }

            val decision = combined.decide(AttemptIndex(0), err)
            assertIs<Schedule.Decision.Continue>(decision)
            assertEquals((d1 + d2).milliseconds, decision.delay.value)
        }
    }
}
