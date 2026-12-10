package kap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class TracingTest {

    @Test
    fun `traced reports start and success with duration`() = runTest {
        val events = mutableListOf<String>()

        val result = Kap.of(42).traced(
                name = OperationName("compute"),
                onStart = { events += "start:${it.value}" },
                onSuccess = { name, _ -> events += "success:${name.value}" },
                onError = { name, _, _ -> events += "error:${name.value}" },
            ).evalGraph()

        assertEquals(42, result)
        assertEquals(listOf("start:compute", "success:compute"), events)
    }

    @Test
    fun `traced reports error on failure`() = runTest {
        val events = mutableListOf<String>()

        val result = runCatching {
            Kap<String> { throw IllegalStateException("boom") }
                    .traced(
                        name = OperationName("failing"),
                        onStart = { events += "start:${it.value}" },
                        onSuccess = { name, _ -> events += "success:${name.value}" },
                        onError = { name, _, e -> events += "error:${name.value}:${e.message}" },
                    ).evalGraph()
        }

        assertTrue(result.isFailure)
        assertIs<IllegalStateException>(result.exceptionOrNull())
        assertEquals(listOf("start:failing", "error:failing:boom"), events)
    }

    @Test
    fun `traced re-throws CancellationException`() = runTest {
        val events = mutableListOf<String>()

        val result = runCatching {
            Kap<String> { throw CancellationException("cancelled") }
                    .traced(
                        name = OperationName("cancelled-op"),
                        onStart = { events += "start:${it.value}" },
                        onSuccess = { name, _ -> events += "success:${name.value}" },
                        onError = { name, _, _ -> events += "error:${name.value}" },
                    ).evalGraph()
        }

        assertTrue(result.isFailure)
        assertIs<CancellationException>(result.exceptionOrNull())
        assertEquals(listOf("start:cancelled-op", "error:cancelled-op"), events)
    }

    @Test
    fun `traced duration is non-negative`() = runTest {
        var recordedDuration: kotlin.time.Duration? = null

        Kap { delay(10.milliseconds); "done" }.traced(
                name = OperationName("timed"),
                onSuccess = { _, duration -> recordedDuration = duration },
            ).evalGraph()

        assertTrue(recordedDuration!! >= kotlin.time.Duration.ZERO)
    }

    @Test
    fun `KapTracer interface receives all events in order`() = runTest {
        val events = mutableListOf<TraceEvent>()
        val tracer = KapTracer { events += it }

        val result = Kap.of(99).traced(OperationName("op"), tracer).evalGraph()

        assertEquals(99, result)
        assertEquals(2, events.size)
        assertTrue(events[0] is TraceEvent.Started)
        assertEquals(OperationName("op"), events[0].name)
        assertTrue(events[1] is TraceEvent.Succeeded)
        assertEquals(OperationName("op"), events[1].name)
    }

    @Test
    fun `KapTracer reports failure event`() = runTest {
        val events = mutableListOf<TraceEvent>()
        val tracer = KapTracer { events += it }

        val result = runCatching {
            Kap<String> { throw RuntimeException("fail") }
                    .traced(OperationName("broken"), tracer).evalGraph()
        }

        assertTrue(result.isFailure)
        assertEquals(2, events.size)
        assertTrue(events[0] is TraceEvent.Started)
        val failed = events[1] as TraceEvent.Failed
        assertEquals(OperationName("broken"), failed.name)
        assertEquals("fail", failed.error.message)
    }

    @Test
    fun `traced works with with for parallel tracing`() = runTest {
        val started = mutableListOf<String>()
        val succeeded = mutableListOf<String>()

        val result = Kap.of { a: Int -> { b: Int -> a + b } }
                .with(
                    Kap.of(10).traced(
                        OperationName("left"),
                        onStart = { started += it.value },
                        onSuccess = { n, _ -> succeeded += n.value },
                    ),
                )
                .with(
                    Kap.of(20).traced(
                        OperationName("right"),
                        onStart = { started += it.value },
                        onSuccess = { n, _ -> succeeded += n.value },
                    ),
                ).evalGraph()

        assertEquals(30, result)
        assertTrue("left" in started)
        assertTrue("right" in started)
        assertTrue("left" in succeeded)
        assertTrue("right" in succeeded)
    }
}
