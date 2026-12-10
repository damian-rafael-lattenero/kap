package kap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** `process`: the supervised loop (SPEC-5.0 milestone 4.2), proven under virtual time. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ProcessTest {

    @Test
    fun `normal completion finishes the process without restarts`() = runTest {
        var runs = 0
        val handle = Kap { runs += 1; "done" }
            .process(name = ProcessName("once"), heartbeatEvery = HeartbeatInterval(ZERO))
            .startIn(this)
        assertEquals("done", handle.await())
        assertEquals(1, runs)
        assertEquals(0, handle.restarts.value.value)
        assertFalse(handle.isAlive)
    }

    @Test
    fun `a failure restarts on the policy cadence in virtual time`() = runTest {
        var runs = 0
        val start = currentTime
        val handle = Kap { runs += 1; throw IllegalStateException("boom-$runs") }
            .process(
                name = ProcessName("flaky"),
                restart = RestartPolicy.exponential(
                    base = RestartDelay(100.milliseconds),
                    maxRestarts = MaxRestarts(2),
                ),
                heartbeatEvery = HeartbeatInterval(ZERO),
            )
            .startIn(this)
        val exhausted = assertFailsWith<ProcessExhaustedException> { handle.await() }
        assertEquals(3, runs)                    // initial run + 2 restarts
        assertEquals(2, handle.restarts.value.value)
        assertEquals(300, currentTime - start)   // delays: 100 ms + 200 ms
        assertEquals("boom-3", exhausted.cause?.message)
    }

    @Test
    fun `a recovering body restarts and completes with the value`() = runTest {
        var runs = 0
        val handle = Kap { runs += 1; if (runs == 1) throw IllegalStateException("first") else "recovered" }
            .process(
                name = ProcessName("recovery"),
                restart = RestartPolicy.constant(RestartDelay(50.milliseconds)),
                heartbeatEvery = HeartbeatInterval(ZERO),
            )
            .startIn(this)
        assertEquals("recovered", handle.await())
        assertEquals(2, runs)
        assertEquals(1, handle.restarts.value.value)
    }

    @Test
    fun `stop is prompt, idempotent and not a failure`() = runTest {
        var runs = 0
        var bodyFinallyRan = 0
        val handle = Kap {
            runs += 1
            try {
                delay(60.seconds)
            } finally {
                bodyFinallyRan += 1
            }
            "never"
        }.process(
            name = ProcessName("stopped"),
            restart = RestartPolicy.constant(RestartDelay(1.seconds)),
            heartbeatEvery = HeartbeatInterval(ZERO),
        ).startIn(this)

        delay(1.seconds)   // the body is mid-run
        handle.stop()
        handle.stop()      // idempotent
        assertFailsWith<ProcessStoppedException> { handle.await() }
        assertEquals(1, runs)
        assertEquals(0, handle.restarts.value.value)   // stopping never restarts
        assertEquals(1, bodyFinallyRan)          // the body was cancelled, not abandoned
        assertFalse(handle.isAlive)
    }

    @Test
    fun `stop during the restart delay prevents the next run`() = runTest {
        var runs = 0
        val handle = Kap { runs += 1; throw IllegalStateException("x") }
            .process(
                name = ProcessName("mid-delay"),
                restart = RestartPolicy.constant(RestartDelay(1.seconds), maxRestarts = MaxRestarts(10)),
                heartbeatEvery = HeartbeatInterval(ZERO),
            )
            .startIn(this)

        delay(500.milliseconds)   // run 0 failed at t=0; the restart delay runs until t=1 s
        handle.stop()
        delay(5.seconds)          // nothing may restart now
        assertEquals(1, runs)
        assertEquals(0, handle.restarts.value.value)
        assertFailsWith<ProcessStoppedException> { handle.await() }
    }

    @Test
    fun `cancellation of the owning scope ends the process without restarts`() = runTest {
        var runs = 0
        val scopeJob = Job()
        val processScope = CoroutineScope(coroutineContext + scopeJob)
        val handle = Kap { runs += 1; throw IllegalStateException("x") }
            .process(
                name = ProcessName("scoped"),
                restart = RestartPolicy.constant(RestartDelay(1.seconds)),
                heartbeatEvery = HeartbeatInterval(ZERO),
            )
            .startIn(processScope)

        delay(100.milliseconds)   // run 0 failed; inside the restart delay
        scopeJob.cancel()
        delay(2.seconds)
        assertEquals(1, runs)
        assertFailsWith<CancellationException> { handle.await() }
    }

    @Test
    fun `the heartbeat beats at its period while the body is mid-cycle and stops with the process`() = runTest {
        var beats = 0
        val handle = Kap { delay(3.5.seconds); "slow" }
            .process(
                name = ProcessName("slow-beat"),
                restart = RestartPolicy.constant(RestartDelay(1.seconds)),
                heartbeatEvery = HeartbeatInterval(1.seconds),
                onHeartbeat = { beats += 1 },
            )
            .startIn(this)

        assertEquals("slow", handle.await())
        assertEquals(4, beats)   // t = 0, 1, 2, 3 — the beat never waits for body progress
        advanceTimeBy(10.seconds)
        assertEquals(4, beats)   // no beat after the process finished
    }

    @Test
    fun `the heartbeat hook may suspend without stopping the beats`() = runTest {
        val beats = java.util.concurrent.atomic.AtomicInteger(0)
        val handle = Kap { delay(3.5.seconds); "slow" }
            .process(
                name = ProcessName("suspending-beat"),
                restart = RestartPolicy.constant(RestartDelay(1.seconds)),
                heartbeatEvery = HeartbeatInterval(1.seconds),
                onHeartbeat = { delay(10.milliseconds); beats.incrementAndGet() },
            )
            .startIn(this)

        assertEquals("slow", handle.await())
        assertEquals(4, beats.get())   // t = 0, 1.01, 2.02, 3.03 — the hook's suspension counts
    }

    @Test
    fun `a disabled heartbeat reports INFINITE age`() = runTest {
        var beats = 0
        val handle = Kap { "quick" }
            .process(
                name = ProcessName("no-hb"),
                heartbeatEvery = HeartbeatInterval(ZERO),
                onHeartbeat = { beats += 1 },
            )
            .startIn(this)
        assertEquals("quick", handle.await())
        assertEquals(0, beats)
        assertEquals(Duration.INFINITE, handle.heartbeatAge())
    }

    @Test
    fun `heartbeatAge reflects the last beat`() = runTest {
        val handle = Kap { delay(3.seconds); "x" }
            .process(
                name = ProcessName("aged"),
                heartbeatEvery = HeartbeatInterval(1.seconds),
                timeSource = testScheduler.timeSource,
            )
            .startIn(this)
        delay(2_500.milliseconds)
        assertEquals(500.milliseconds, handle.heartbeatAge())   // beat at t=2 s, now t=2.5 s
        handle.await()
    }

    @Test
    fun `beats emits one event per heartbeat`() = runTest {
        val handle = Kap { delay(3.5.seconds); "slow" }
            .process(
                name = ProcessName("beat-events"),
                restart = RestartPolicy.constant(RestartDelay(1.seconds)),
                heartbeatEvery = HeartbeatInterval(1.seconds),
            )
            .startIn(this)
        val events = mutableListOf<Unit>()
        val collector = launch { handle.beats.take(3).toList(events) }
        advanceTimeBy(3.seconds)
        runCurrent()
        assertEquals(3, events.size)   // t = 0, 1, 2 — the beat event names the beat
        collector.join()
        assertEquals("slow", handle.await())
    }

    @Test
    fun `a disabled heartbeat has no beat events`() = runTest {
        val handle = Kap { "quick" }
            .process(name = ProcessName("no-beat-events"), heartbeatEvery = HeartbeatInterval(ZERO))
            .startIn(this)
        assertTrue(handle.beats.toList().isEmpty())
        assertEquals("quick", handle.await())
    }

    @Test
    fun `observability hooks are transparent`() = runTest {
        var runs = 0
        var beats = 0
        val handle = Kap { runs += 1; if (runs == 1) throw IllegalStateException("first") else "ok" }
            .process(
                name = ProcessName("transparent"),
                restart = RestartPolicy.constant(RestartDelay(10.milliseconds)),
                onRestart = { _, _, _ -> throw IllegalStateException("restart observer must not matter") },
                onHeartbeat = { beats += 1; throw IllegalStateException("beat observer must not matter") },
            )
            .startIn(this)
        assertEquals("ok", handle.await())
        assertEquals(2, runs)
        assertTrue(beats >= 1, "the beat kept beating despite its observer throwing")
    }
}
