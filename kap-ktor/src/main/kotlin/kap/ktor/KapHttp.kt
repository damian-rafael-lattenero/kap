package kap.ktor

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.request
import io.ktor.client.statement.HttpResponse
import kap.Kap
import kotlin.time.Duration

/** HTTP request timeout. Strictly positive. */
inline value class RequestTimeout(val value: Duration) {
    init { require(value > Duration.ZERO) { "request timeout must be positive, was $value" } }
}

/** HTTP socket timeout. Strictly positive. */
inline value class SocketTimeout(val value: Duration) {
    init { require(value > Duration.ZERO) { "socket timeout must be positive, was $value" } }
}

/** HTTP connect timeout. Strictly positive. */
inline value class ConnectTimeout(val value: Duration) {
    init { require(value > Duration.ZERO) { "connect timeout must be positive, was $value" } }
}

/**
 * The HTTP client edge: a client whose every timeout is explicit, and one
 * call as a [Kap] plan that retries, breaks and times out like any other.
 *
 * Denotation: [cioClient] = "a client whose connect bound is structural";
 * [kapCall] = "request → response, failure an ordinary Kap failure with
 * the engine's cancellation riding the sacred channel untouched".
 */
object KapHttp {

    /**
     * A CIO [HttpClient] with ALL THREE bounds explicit — request, socket
     * and connect. There is no default: the request timeout does NOT cover
     * the connect phase (measured 17/11 on the fleet — with the network
     * route gone the CIO connect never expired, every poller cycle hung
     * past the watchdog, and a whole daemon restarted hourly just to
     * escape dead sockets). Mandatory parameters make the connect bound
     * structural: a client cannot silently omit it.
     */
    fun cioClient(
        requestTimeout: RequestTimeout,
        socketTimeout: SocketTimeout,
        connectTimeout: ConnectTimeout,
        configure: HttpClientConfig<*>.() -> Unit = {},
    ): HttpClient = HttpClient(CIO) {
        install(HttpTimeout) {
            requestTimeoutMillis = requestTimeout.value.inWholeMilliseconds
            socketTimeoutMillis = socketTimeout.value.inWholeMilliseconds
            connectTimeoutMillis = connectTimeout.value.inWholeMilliseconds
        }
        configure()
    }
}

/**
 * One HTTP call as a [Kap]: the plan runs [request] once; a transport
 * failure is an ordinary Kap failure, so `.retry(schedule)`,
 * `.withCircuitBreaker(breaker)` and `.timeoutAsFailure(...)` compose on
 * top of the same value. Cancellation rides the engine's own
 * CancellationException — the sacred channel, never converted.
 *
 * ```
 * val response: HttpResponse = client
 *     .kapCall { url("https://api.example.com/v1/thing") }
 *     .retry(Schedule.exponential<Throwable>(Delay(1.seconds)).withMaxDuration(TimeBudget(30.seconds)))
 *     .withCircuitBreaker(breaker)
 *     .evalGraph()
 * ```
 */
fun HttpClient.kapCall(prepare: HttpRequestBuilder.() -> Unit): Kap<HttpResponse> = Kap { request(prepare) }
