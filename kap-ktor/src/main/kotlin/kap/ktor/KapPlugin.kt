package kap.ktor

import io.ktor.server.application.*
import io.ktor.util.*
import kap.KapTracer
import kap.TraceEvent
import kap.CircuitBreaker
import kap.CircuitName
import kap.MaxFailures
import kap.RetryAfter
import kotlin.time.Duration.Companion.seconds

/** Failures that open a plugin-registered breaker by default. */
private const val DEFAULT_MAX_FAILURES = 5

/** Open-state cooldown, in seconds, of a plugin-registered breaker by default. */
private const val DEFAULT_RETRY_AFTER_SECONDS = 30

/** Open-state cooldown of a plugin-registered breaker by default. */
private val DEFAULT_RETRY_AFTER = RetryAfter(DEFAULT_RETRY_AFTER_SECONDS.seconds)

/**
 * KAP plugin configuration for Ktor.
 */
class KapConfig {
    /**
     * Default tracer attached to all KAP operations in routes.
     * Override to integrate with your observability stack.
     */
    var tracer: KapTracer = KapTracer { }

    /**
     * Named circuit breakers shared across routes.
     */
    internal val circuitBreakers = mutableMapOf<CircuitName, CircuitBreaker>()

    /**
     * Register a named circuit breaker. The [name] doubles as the breaker's
     * [CircuitBreaker.name], so rejections and state transitions carry it.
     */
    fun circuitBreaker(
        name: CircuitName,
        maxFailures: MaxFailures = MaxFailures(DEFAULT_MAX_FAILURES),
        retryAfter: RetryAfter = DEFAULT_RETRY_AFTER,
        onStateChange: (CircuitBreaker.State, CircuitBreaker.State) -> Unit = { _, _ -> }
    ) {
        circuitBreakers[name] = CircuitBreaker(
            maxFailures = maxFailures,
            retryAfter = retryAfter,
            onStateChange = onStateChange,
            name = name,
        )
    }
}

/**
 * KAP Ktor plugin. Install to get shared configuration, circuit breakers, and tracing.
 *
 * ```kotlin
 * install(Kap) {
 *     tracer = KapTracer { event ->
 *         when (event) {
 *             is TraceEvent.Started -> logger.info("${event.name.value} started")
 *             is TraceEvent.Succeeded -> logger.info("${event.name.value} in ${event.duration}")
 *             is TraceEvent.Failed -> logger.error("${event.name.value} failed", event.error)
 *         }
 *     }
 *     circuitBreaker(CircuitName("user-api"), maxFailures = MaxFailures(5), retryAfter = RetryAfter(30.seconds))
 *     circuitBreaker(CircuitName("payment-api"), maxFailures = MaxFailures(3), retryAfter = RetryAfter(60.seconds))
 * }
 * ```
 */
val Kap = createApplicationPlugin(name = "Kap", createConfiguration = ::KapConfig) {
    val config = pluginConfig
    application.attributes.put(KapConfigKey, config)
}

internal val KapConfigKey = AttributeKey<KapConfig>("KapConfig")

/**
 * Access the installed KAP configuration.
 */
val ApplicationCall.kapConfig: KapConfig
    get() = application.attributes[KapConfigKey]

/**
 * Access the default tracer from the KAP plugin.
 */
val ApplicationCall.kapTracer: KapTracer
    get() = kapConfig.tracer

/**
 * Get a named circuit breaker registered in the KAP plugin.
 *
 * @throws IllegalArgumentException if the circuit breaker is not registered.
 */
fun ApplicationCall.circuitBreaker(name: CircuitName): CircuitBreaker =
    kapConfig.circuitBreakers[name]
        ?: throw IllegalArgumentException(
            "CircuitBreaker '${name.value}' not registered. " +
                "Available: ${kapConfig.circuitBreakers.keys.map { it.value }}"
        )

/** The same plugin under a name that does not collide with [kap.Kap] when both packages are star-imported (4.1.0). */
val KapPlugin get() = Kap
