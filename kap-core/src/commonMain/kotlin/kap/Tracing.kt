package kap

import kotlin.time.Duration
import kotlin.time.TimeSource

/** A named operation for tracing, coroutine names and logs. Non-blank. */
inline value class OperationName(val value: String) {
    init {
        require(value.isNotBlank()) { "operation name must not be blank" }
    }
}

// ── traced: observability hook ──────────────────────────────────────────

/**
 * Wraps this computation with lifecycle hooks for observability.
 *
 * No logging framework is coupled — callers connect their own metrics,
 * tracing, or logging via the callback parameters.
 *
 * ```
 * kap(::Dashboard)
 *     .with { fetchUser().traced(OperationName("user"), tracer) }
 *     .with { fetchConfig().traced(OperationName("config"), tracer) }
 *     .with { fetchCart().traced(OperationName("cart"), tracer) }
 * ```
 *
 * [kotlinx.coroutines.CancellationException] is reported via [onError]
 * and re-thrown — cancellation always propagates.
 */
fun <A> Kap<A>.traced(
    name: OperationName,
    onStart: (OperationName) -> Unit = {},
    onSuccess: (OperationName, Duration) -> Unit = { _, _ -> },
    onError: (OperationName, Duration, Throwable) -> Unit = { _, _, _ -> },
): Kap<A> = Kap {
    onStart(name)
    val mark = TimeSource.Monotonic.markNow()
    try {
        val result = with(this@traced) { execute() }
        onSuccess(name, mark.elapsedNow())
        result
    } catch (e: Throwable) {
        onError(name, mark.elapsedNow(), e)
        throw e
    }
}

// ── KapTracer: structured observability ─────────────────────────

/**
 * Structured observability interface for [Kap] tracing.
 *
 * Implement this to integrate with your metrics/tracing system:
 *
 * ```
 * val tracer = KapTracer { event ->
 *     when (event) {
 *         is TraceEvent.Started -> logger.info("${event.name.value} started")
 *         is TraceEvent.Succeeded -> metrics.timer(event.name.value).record(event.duration)
 *         is TraceEvent.Failed -> logger.error("${event.name.value} failed", event.error)
 *     }
 * }
 *
 * kap(::Result)
 *     .with { fetchUser().traced(OperationName("user"), tracer) }
 *     .with { fetchCart().traced(OperationName("cart"), tracer) }
 * ```
 */
fun interface KapTracer {
    fun onEvent(event: TraceEvent)
}

/**
 * Lifecycle events emitted by [traced].
 */
sealed class TraceEvent {
    abstract val name: OperationName

    data class Started(override val name: OperationName) : TraceEvent()
    data class Succeeded(override val name: OperationName, val duration: Duration) : TraceEvent()
    data class Failed(override val name: OperationName, val duration: Duration, val error: Throwable) : TraceEvent()
}

/**
 * Wraps this computation with a structured [KapTracer].
 *
 * Convenience overload that delegates to the three-callback [traced] variant.
 */
fun <A> Kap<A>.traced(name: OperationName, tracer: KapTracer): Kap<A> =
    traced(
        name = name,
        onStart = { tracer.onEvent(TraceEvent.Started(it)) },
        onSuccess = { n, d -> tracer.onEvent(TraceEvent.Succeeded(n, d)) },
        onError = { n, d, e -> tracer.onEvent(TraceEvent.Failed(n, d, e)) },
    )
