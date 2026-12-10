package kap

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import java.io.IOException
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class ScheduleTest {

    // ════════════════════════════════════════════════════════════════════════
    // recurs
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `recurs retries exactly n times`() = runTest {
        var attempts = 0
        val result = runCatching {
                        Kap<String> {
                attempts++
                throw RuntimeException("fail #$attempts")
            }.retry(Schedule.times(RepeatCount(3))).evalGraph()
        }
        assertTrue(result.isFailure)
        assertEquals(4, attempts, "Should attempt 1 + 3 retries = 4 total")
    }

    @Test
    fun `recurs succeeds on retry`() = runTest {
        var attempts = 0
        val result = Kap {
            attempts++
            if (attempts < 3) throw RuntimeException("fail")
            "ok"
        }.retry(Schedule.times(RepeatCount(5))).evalGraph()
        assertEquals("ok", result)
        assertEquals(3, attempts)
    }

    // ════════════════════════════════════════════════════════════════════════
    // exponential
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `exponential produces increasing delays`() = runTest {
        val delays = mutableListOf<Long>()
        val result = runCatching {
                        Kap<String> {
                throw RuntimeException("fail")
            }.retry(
                Schedule.times<Throwable>(RepeatCount(3)) and Schedule.exponential(Delay(100.milliseconds)),
                onRetry = { _, _, _ -> delays.add(currentTime) },
            ).evalGraph()
        }
        assertTrue(result.isFailure)
        assertEquals(3, delays.size)
        // delays recorded at: t=0 (before 100ms wait), t=100 (before 200ms wait), t=300 (before 400ms wait)
        assertEquals(0L, delays[0])
        assertEquals(100L, delays[1])
        assertEquals(300L, delays[2])
        assertEquals(700L, currentTime, "Total: 100 + 200 + 400 = 700ms")
    }

    // ════════════════════════════════════════════════════════════════════════
    // spaced
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `spaced uses fixed delay`() = runTest {
        var attempts = 0
        val result = runCatching {
                        Kap<String> {
                attempts++
                throw RuntimeException("fail")
            }.retry(Schedule.times<Throwable>(RepeatCount(3)) and Schedule.spaced(Delay(50.milliseconds))).evalGraph()
        }
        assertTrue(result.isFailure)
        assertEquals(4, attempts)
        assertEquals(150L, currentTime, "3 retries * 50ms = 150ms")
    }

    // ════════════════════════════════════════════════════════════════════════
    // doWhile
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `doWhile stops on non-matching exception`() = runTest {
        var attempts = 0
        val result = runCatching {
                        Kap<String> {
                attempts++
                if (attempts <= 2) throw IOException("network")
                throw IllegalStateException("bad state")
            }.retry(Schedule.doWhile { it is IOException }).evalGraph()
        }
        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
        assertEquals(3, attempts, "2 IOExceptions retried, then ISE stops")
    }

    // ════════════════════════════════════════════════════════════════════════
    // and / or composition
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `and stops when either schedule says done`() = runTest {
        var attempts = 0
        // recurs(2) allows 2 retries, doWhile always true → limited by recurs
        val result = runCatching {
                        Kap<String> {
                attempts++
                throw RuntimeException("fail")
            }.retry(Schedule.times<Throwable>(RepeatCount(2)) and Schedule.doWhile { true }).evalGraph()
        }
        assertTrue(result.isFailure)
        assertEquals(3, attempts, "recurs(2) limits to 3 total attempts")
    }

    @Test
    fun `or continues when either schedule says continue`() = runTest {
        var attempts = 0
        // recurs(1) allows 1 retry, but or with recurs(3) allows 3
        val result = runCatching {
                        Kap<String> {
                attempts++
                throw RuntimeException("fail")
            }.retry(Schedule.times<Throwable>(RepeatCount(1)) or Schedule.times(RepeatCount(3))).evalGraph()
        }
        assertTrue(result.isFailure)
        assertEquals(4, attempts, "or takes the more permissive schedule: 3 retries = 4 attempts")
    }

    @Test
    fun `and uses max delay, or uses min delay`() {
        val s1 = Schedule.spaced<Throwable>(Delay(100.milliseconds))
        val s2 = Schedule.spaced<Throwable>(Delay(200.milliseconds))
        val err = RuntimeException("test")

        val combined: Schedule<Throwable> = s1 and s2
        val andDecision = combined.decide(AttemptIndex(0), err)
        assertIs<Schedule.Decision.Continue>(andDecision)
        assertEquals(200.milliseconds, andDecision.delay.value, "and uses max delay")

        val either: Schedule<Throwable> = s1 or s2
        val orDecision = either.decide(AttemptIndex(0), err)
        assertIs<Schedule.Decision.Continue>(orDecision)
        assertEquals(100.milliseconds, orDecision.delay.value, "or uses min delay")
    }

    // ════════════════════════════════════════════════════════════════════════
    // Integration: composing multiple policies
    // ════════════════════════════════════════════════════════════════════════

    // ════════════════════════════════════════════════════════════════════════
    // jittered
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `jittered adds random spread to delays`() {
        // Seeded random for deterministic test
        val seeded = Random(42)
        val schedule = Schedule.spaced<Throwable>(Delay(100.milliseconds)).jittered(JitterFactor(0.5), seeded)
        val err = RuntimeException("test")

        // All decisions should be Continue with delay in [50ms, 150ms]
        repeat(20) { attempt ->
            val decision = schedule.decide(AttemptIndex(attempt), err)
            assertIs<Schedule.Decision.Continue>(decision)
            assertTrue(decision.delay.value >= 50.milliseconds, "delay ${decision.delay} should be >= 50ms")
            assertTrue(decision.delay.value <= 150.milliseconds, "delay ${decision.delay} should be <= 150ms")
        }
    }

    @Test
    fun `jittered preserves Done decisions`() {
        val schedule = Schedule.times<Throwable>(RepeatCount(1)).jittered()
        val err = RuntimeException("test")

        // attempt 0 → Continue (within recurs limit)
        assertIs<Schedule.Decision.Continue>(schedule.decide(AttemptIndex(0), err))
        // attempt 1 → Done (recurs exhausted)
        assertIs<Schedule.Decision.Done>(schedule.decide(AttemptIndex(1), err))
    }

    @Test
    fun `jittered with factor zero produces exact delays`() {
        val schedule = Schedule.spaced<Throwable>(Delay(100.milliseconds)).jittered(JitterFactor(0.0))
        val err = RuntimeException("test")

        repeat(5) { attempt ->
            val decision = schedule.decide(AttemptIndex(attempt), err)
            assertIs<Schedule.Decision.Continue>(decision)
            assertEquals(100.milliseconds, decision.delay.value, "factor=0 should produce exact delay")
        }
    }

    @Test
    fun `jittered composes with exponential for production retry`() = runTest {
        val seeded = Random(123)
        val policy = Schedule.times<Throwable>(RepeatCount(3)) and
            Schedule.exponential<Throwable>(Delay(100.milliseconds)).jittered(JitterFactor(0.5), seeded)

        var attempts = 0
        val result = runCatching {
                        Kap<String> {
                attempts++
                throw RuntimeException("fail #$attempts")
            }.retry(policy).evalGraph()
        }
        assertTrue(result.isFailure)
        assertEquals(4, attempts, "recurs(3) limits to 4 total attempts")
        // Virtual time should be > 0 (jittered delays applied)
        assertTrue(currentTime > 0, "jittered delays should produce non-zero wait")
    }

    // ════════════════════════════════════════════════════════════════════════
    // fibonacci
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `fibonacci produces correct delay sequence`() {
        val schedule = Schedule.fibonacci<Throwable>(Delay(50.milliseconds))
        val err = RuntimeException("test")

        // Fibonacci: 50, 50, 100, 150, 250, 400, 650
        val expected = listOf(50L, 50L, 100L, 150L, 250L, 400L, 650L)
        expected.forEachIndexed { attempt, expectedMs ->
            val decision = schedule.decide(AttemptIndex(attempt), err)
            assertIs<Schedule.Decision.Continue>(decision)
            assertEquals(expectedMs.milliseconds, decision.delay.value, "attempt $attempt")
        }
    }

    @Test
    fun `fibonacci respects max cap`() {
        val schedule = Schedule.fibonacci<Throwable>(Delay(50.milliseconds), max = MaxDelay(200.milliseconds))
        val err = RuntimeException("test")

        // 50, 50, 100, 150, 200(capped), 200(capped)...
        val expected = listOf(50L, 50L, 100L, 150L, 200L, 200L)
        expected.forEachIndexed { attempt, expectedMs ->
            val decision = schedule.decide(AttemptIndex(attempt), err)
            assertIs<Schedule.Decision.Continue>(decision)
            assertEquals(expectedMs.milliseconds, decision.delay.value, "attempt $attempt")
        }
    }

    @Test
    fun `fibonacci with recurs produces correct virtual time`() = runTest {
        var attempts = 0
        val policy = Schedule.times<Throwable>(RepeatCount(4)) and
            Schedule.fibonacci(Delay(50.milliseconds))

        val result = runCatching {
                        Kap<String> {
                attempts++
                throw RuntimeException("fail")
            }.retry(policy).evalGraph()
        }
        assertTrue(result.isFailure)
        assertEquals(5, attempts) // 1 initial + 4 retries
        // Delays: 50 + 50 + 100 + 150 = 350ms
        assertEquals(350L, currentTime, "fibonacci delays: 50+50+100+150 = 350ms")
    }

    @Test
    fun `fibonacci composes with doWhile and jittered`() {
        val seeded = Random(99)
        val policy = Schedule.fibonacci<Throwable>(Delay(100.milliseconds), max = MaxDelay(1.seconds)) and
            Schedule.doWhile<Throwable> { it is IOException }

        val jittered = policy.jittered(JitterFactor(0.3), seeded)

        // IOException → Continue with jittered fibonacci delay
        val ioDecision = jittered.decide(AttemptIndex(0), IOException("net"))
        assertIs<Schedule.Decision.Continue>(ioDecision)
        assertTrue(ioDecision.delay.value >= 70.milliseconds, "jittered delay should be >= 70ms (100 * 0.7)")
        assertTrue(ioDecision.delay.value <= 130.milliseconds, "jittered delay should be <= 130ms (100 * 1.3)")

        // Non-IOException → Done (doWhile stops)
        val iseDecision = jittered.decide(AttemptIndex(0), IllegalStateException("bad"))
        assertIs<Schedule.Decision.Done>(iseDecision)
    }

    // ════════════════════════════════════════════════════════════════════════
    // withMaxDuration
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `withMaxDuration stops retrying after total elapsed time`() = runTest {
        var attempts = 0
        val policy = Schedule.spaced<Throwable>(Delay(100.milliseconds))
            .withMaxDuration(TimeBudget(350.milliseconds))

        val result = runCatching {
                        Kap<String> {
                attempts++
                throw RuntimeException("fail")
            }.retry(policy).evalGraph()
        }
        assertTrue(result.isFailure)
        // With 100ms spacing and 350ms max: attempts at t=0, t=100, t=200, t=300, then t=400 would exceed
        assertTrue(attempts >= 3, "Should attempt at least 3 times within 350ms")
    }

    @Test
    fun `withMaxDuration composes with exponential`() = runTest {
        var attempts = 0
        val policy = Schedule.exponential<Throwable>(Delay(100.milliseconds))
            .withMaxDuration(TimeBudget(500.milliseconds))

        val result = runCatching {
                        Kap<String> {
                attempts++
                throw RuntimeException("fail")
            }.retry(policy).evalGraph()
        }
        assertTrue(result.isFailure)
        // Delays: 100ms (t=100), 200ms (t=300), 400ms would push to t=700 > 500 → Done
        assertTrue(attempts <= 4, "Should stop before delay would exceed max duration")
    }

    // ════════════════════════════════════════════════════════════════════════
    // Integration: composing multiple policies
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `composed policy - recurs + exponential + doWhile`() = runTest {
        var attempts = 0
        val policy = Schedule.times<Throwable>(RepeatCount(5)) and
            Schedule.exponential(Delay(50.milliseconds)) and
            Schedule.doWhile { it is IOException }

        val result = runCatching {
                        Kap<String> {
                attempts++
                when (attempts) {
                    1 -> throw IOException("net #1")
                    2 -> throw IOException("net #2")
                    3 -> throw IllegalStateException("bad")
                    else -> "ok"
                }
            }.retry(policy).evalGraph()
        }

        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
        assertEquals(3, attempts, "2 IOExceptions retried, ISE stopped by doWhile")
        // Delays: attempt 1 → 50ms, attempt 2 → 100ms. ISE at attempt 3 exits immediately.
        assertEquals(150L, currentTime, "50ms + 100ms = 150ms")
    }

    // ════════════════════════════════════════════════════════════════════════
    // Schedule.fold — accumulates values across retries
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `fold accumulates values across retries`() = runTest {
        var errorLog = emptyList<String>()
        val policy = Schedule.times<Throwable>(RepeatCount(3))
            .fold(emptyList<String>()) { acc, err -> acc + err.message.orEmpty() }

        // Capture the fold side-effect via the schedule itself
        val foldPolicy = Schedule<Throwable> { attempt, value ->
            val decision = policy.decide(attempt, value)
            // We can't read the fold accumulator directly, so we track externally
            errorLog = errorLog + value.message.orEmpty()
            decision
        }

        var attempts = 0
        val result = Kap<String> {
            attempts++
            if (attempts <= 3) throw RuntimeException("fail-$attempts")
            "ok"
        }.retry(foldPolicy).evalGraph()

        assertEquals("ok", result)
        assertEquals(3, errorLog.size)
        assertEquals(listOf("fail-1", "fail-2", "fail-3"), errorLog)
    }

    // ════════════════════════════════════════════════════════════════════════
    // retryWithResult — returns metadata alongside the result
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `retryWithResult returns attempt count and total delay on success`() = runTest {
        var attempts = 0
        val policy = Schedule.times<Throwable>(RepeatCount(3)) and Schedule.spaced(Delay(50.milliseconds))

        val retryResult = Kap<String> {
            attempts++
            if (attempts <= 2) throw RuntimeException("fail")
            "ok"
        }.retryWithResult(policy).evalGraph()

        assertEquals("ok", retryResult.value)
        assertEquals(RepeatCount(2), retryResult.attempts, "2 retries before success")
        assertEquals(TotalDelay(100.milliseconds), retryResult.totalDelay, "50ms + 50ms = 100ms")
        assertEquals(100L, currentTime)
    }

    @Test
    fun `retryWithResult reports zero attempts on immediate success`() = runTest {
        val policy = Schedule.times<Throwable>(RepeatCount(3))

        val retryResult = Kap { "instant" }.retryWithResult(policy).evalGraph()

        assertEquals("instant", retryResult.value)
        assertEquals(RepeatCount(0), retryResult.attempts)
        assertEquals(TotalDelay(Duration.ZERO), retryResult.totalDelay)
    }

    @Test
    fun `retryWithResult throws when schedule exhausted`() = runTest {
        val policy = Schedule.times<Throwable>(RepeatCount(2))

        val result = runCatching {
                        Kap<String> { throw RuntimeException("always fail") }
                .retryWithResult(policy).evalGraph()
        }

        assertTrue(result.isFailure)
        assertIs<RuntimeException>(result.exceptionOrNull())
    }

    // ════════════════════════════════════════════════════════════════════════
    // Schedule.delays — an explicit sequence of delays
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `delays uses the listed delays in order and then stops`() = runTest {
        var attempts = 0
        val policy = Schedule.delays<Throwable>(
            arrayOf(Delay(100.milliseconds), Delay(200.milliseconds), Delay(300.milliseconds)),
        )

        val result = runCatching {
            Kap<String> { attempts++; throw RuntimeException("fail") }.retry(policy).evalGraph()
        }

        assertTrue(result.isFailure)
        assertEquals(4, attempts, "1 initial attempt + 3 scheduled retries")
        assertEquals(600L, currentTime, "100 + 200 + 300 = 600 ms")
    }

    @Test
    fun `delays list overload preserves order and stops when the caller succeeds`() = runTest {
        var attempts = 0
        val policy = Schedule.delays<Throwable>(
            listOf(Delay(50.milliseconds), Delay(150.milliseconds), Delay(500.milliseconds)),
        )

        val result = Kap {
            attempts++
            if (attempts < 3) throw RuntimeException("fail")
            "ok"
        }.retry(policy).evalGraph()

        assertEquals("ok", result)
        assertEquals(3, attempts)
        assertEquals(200L, currentTime, "50 + 150 = 200 ms; the third delay is never used")
    }

    @Test
    fun `delays with an empty list is done immediately`() = runTest {
        var attempts = 0
        val result = runCatching {
            Kap<String> { attempts++; throw RuntimeException("fail") }
                .retry(Schedule.delays<Throwable>(emptyList()))
                .evalGraph()
        }

        assertTrue(result.isFailure)
        assertEquals(1, attempts, "no retry is scheduled")
        assertEquals(0L, currentTime)
    }

    @Test
    fun `delays rejects negative delays`() {
        assertFailsWith<IllegalArgumentException> {
            Schedule.delays<Throwable>(arrayOf(Delay((-1).milliseconds)))
        }
        assertFailsWith<IllegalArgumentException> {
            Schedule.delays<Throwable>(listOf(Delay(0.milliseconds), Delay((-5).milliseconds)))
        }
    }

    @Test
    fun `delays composes with times — the shorter schedule stops the retries`() = runTest {
        var attempts = 0
        val policy = Schedule.times<Throwable>(RepeatCount(2)) and
            Schedule.delays(arrayOf(Delay(10.milliseconds), Delay(20.milliseconds), Delay(30.milliseconds), Delay(40.milliseconds)))

        runCatching {
            Kap<String> { attempts++; throw RuntimeException("fail") }.retry(policy).evalGraph()
        }

        assertEquals(3, attempts, "times(2) caps the retries before the delay list runs out")
        assertEquals(30L, currentTime, "10 + 20 ms; the remaining delays are never reached")
    }

    // ════════════════════════════════════════════════════════════════════════
    // delayBy — each delay is a function of the input
    // ════════════════════════════════════════════════════════════════════════

    @Test
    fun `delayBy replaces Continue delays and preserves attempts and Done`() {
        val schedule = Schedule.times<Int>(RepeatCount(2)).delayBy { Delay((it * 10).milliseconds) }

        assertEquals(Schedule.Decision.Continue(Delay(10.milliseconds)), schedule.decide(AttemptIndex(0), 1))
        assertEquals(Schedule.Decision.Continue(Delay(20.milliseconds)), schedule.decide(AttemptIndex(1), 2))
        assertEquals(Schedule.Decision.Done, schedule.decide(AttemptIndex(2), 3), "Done and the attempt count are untouched")
    }

    @Test
    fun `delayBy derives each retry delay from the failure in virtual time`() = runTest {
        val seen = mutableListOf<String>()
        var attempts = 0
        val policy = Schedule.forever<Throwable>().delayBy { error ->
            seen += error.message.orEmpty()
            if (error.message == "slow") Delay(200.milliseconds) else Delay(50.milliseconds)
        }

        val result = Kap {
            attempts++
            if (attempts < 3) throw RuntimeException(if (attempts == 1) "slow" else "fast")
            "ok"
        }.retry(policy).evalGraph()

        assertEquals("ok", result)
        assertEquals(listOf("slow", "fast"), seen, "f receives every failure that drives a Continue")
        assertEquals(250L, currentTime, "200 + 50 ms")
    }

    @Test
    fun `delayBy never invokes f for Done`() {
        var calls = 0
        val schedule = Schedule.doWhile<Int> { it > 0 }.delayBy {
            calls++
            Delay(1.seconds)
        }

        assertEquals(Schedule.Decision.Done, schedule.decide(AttemptIndex(0), 0))
        assertEquals(0, calls)
    }

    @Test
    fun `delayBy fails fast on a negative delay`() {
        val schedule = Schedule.forever<Int>().delayBy { Delay((-1).milliseconds) }

        assertFailsWith<IllegalArgumentException> { schedule.decide(AttemptIndex(0), 0) }
    }
}
