package kap.ktor

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.test.runTest
import kap.RepeatCount
import kap.Schedule
import kap.evalGraph
import kap.retry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * [kapCall]'s contract on the mock engine: one call = one plan; the
 * composed retry turns a failure into policy; [KapHttp.cioClient] builds a
 * real CIO client with the three bounds installed.
 */
class KapHttpTest {

    @Test
    fun `kapCall wraps one call - the body rides`() = runTest {
        val engine = MockEngine { respondOk("the body") }
        HttpClient(engine).use { client ->
            val body = client
                .kapCall { url("https://example.test/thing") }
                .evalGraph()
                .bodyAsText()
            assertEquals("the body", body)
        }
    }

    @Test
    fun `a transport failure composes with a retry schedule`() = runTest {
        var calls = 0
        val engine = MockEngine { request ->
            calls++
            if (calls < 2) error("route down")
            respondOk("second try")
        }
        HttpClient(engine).use { client ->
            val body = client
                .kapCall { url("https://example.test/thing") }
                .retry(Schedule.times<Throwable>(RepeatCount(2)))
                .evalGraph()
                .bodyAsText()
            assertEquals("second try", body)
            assertEquals(2, calls)
        }
    }

    @Test
    fun `the three HTTP bounds reject non-positive values with their exact messages`() {
        assertEquals(
            "request timeout must be positive, was 0s",
            assertFailsWith<IllegalArgumentException> { RequestTimeout(Duration.ZERO) }.message,
        )
        assertEquals(
            "socket timeout must be positive, was -1s",
            assertFailsWith<IllegalArgumentException> { SocketTimeout((-1).seconds) }.message,
        )
        assertEquals(
            "connect timeout must be positive, was 0s",
            assertFailsWith<IllegalArgumentException> { ConnectTimeout(Duration.ZERO) }.message,
        )
    }
}
