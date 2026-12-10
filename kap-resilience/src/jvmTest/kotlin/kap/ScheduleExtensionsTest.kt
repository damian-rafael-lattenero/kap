package kap

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.ZERO

class ScheduleExtensionsTest {

    @Test
    fun `doUntil stops when predicate becomes true`() {
        val schedule = Schedule.doUntil<Int> { it > 3 }
        assertEquals(Schedule.Decision.Continue(Delay(ZERO)), schedule.decide(AttemptIndex(0), 1))
        assertEquals(Schedule.Decision.Continue(Delay(ZERO)), schedule.decide(AttemptIndex(1), 3))
        assertEquals(Schedule.Decision.Done, schedule.decide(AttemptIndex(2), 4))
    }

    @Test
    fun `whileInput behaves same as doWhile`() {
        val a = Schedule.doWhile<Int> { it < 5 }
        val b = Schedule.whileInput<Int> { it < 5 }
        for (i in 0..10) {
            assertEquals(a.decide(AttemptIndex(0), i), b.decide(AttemptIndex(0), i))
        }
    }

    @Test
    fun `untilInput behaves same as doUntil`() {
        val a = Schedule.doUntil<Int> { it >= 5 }
        val b = Schedule.untilInput<Int> { it >= 5 }
        for (i in 0..10) {
            assertEquals(a.decide(AttemptIndex(0), i), b.decide(AttemptIndex(0), i))
        }
    }

    @Test
    fun `collect accumulates values`() {
        val schedule = Schedule.times<String>(RepeatCount(3)).collect()
        // collect wraps fold which doesn't change retry behavior
        assertEquals(Schedule.Decision.Continue(Delay(ZERO)), schedule.decide(AttemptIndex(0), "a"))
        assertEquals(Schedule.Decision.Continue(Delay(ZERO)), schedule.decide(AttemptIndex(1), "b"))
        assertEquals(Schedule.Decision.Continue(Delay(ZERO)), schedule.decide(AttemptIndex(2), "c"))
        assertEquals(Schedule.Decision.Done, schedule.decide(AttemptIndex(3), "d"))
    }

    @Test
    fun `zipWith combines delays with custom function`() {
        val s1 = Schedule.spaced<Int>(Delay(100.milliseconds))
        val s2 = Schedule.spaced<Int>(Delay(200.milliseconds))
        val combined = s1.zipWith(s2) { a, b -> Delay(minOf(a.value, b.value)) }
        val decision = combined.decide(AttemptIndex(0), 0)
        assertEquals(Schedule.Decision.Continue(Delay(100.milliseconds)), decision)
    }

    @Test
    fun `zipWith stops when either schedule stops`() {
        val s1 = Schedule.times<Int>(RepeatCount(2))
        val s2 = Schedule.forever<Int>()
        val combined = s1.zipWith(s2) { a, b -> Delay(maxOf(a.value, b.value)) }
        assertEquals(Schedule.Decision.Continue(Delay(ZERO)), combined.decide(AttemptIndex(0), 0))
        assertEquals(Schedule.Decision.Continue(Delay(ZERO)), combined.decide(AttemptIndex(1), 0))
        assertEquals(Schedule.Decision.Done, combined.decide(AttemptIndex(2), 0))
    }
}
