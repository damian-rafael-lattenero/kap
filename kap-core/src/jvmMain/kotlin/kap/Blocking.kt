package kap

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * The one edge for a **blocking** call: cancellation interrupts the thread.
 *
 * `withContext(Dispatchers.IO) { jdbc.query() }` suspends the coroutine but the
 * blocked thread keeps running — cancellation only takes effect when the call
 * returns. [runInterruptible] sets the thread's interrupt flag instead, so a
 * driver or library that honours interruption aborts the call. kap's `timeout`
 * and `withTimeout` around this [Kap] then actually stop the work, and a
 * cancelled graph no longer leaks a worker until the call happens to finish.
 *
 * ```
 * val user = Kap.blocking { users.findById(id) }.timeout(Timeout(2.seconds))
 * ```
 *
 * The call runs on [dispatcher] (`Dispatchers.IO` by default). Use this only
 * for APIs that respond to [Thread.interrupt] — JDBC, sockets, NIO channels,
 * blocking queues. CPU work belongs in a plain `Kap { … }` on
 * `Dispatchers.Default`; suspending clients (Ktor, coroutine-aware drivers)
 * need neither.
 */
fun <A> Kap.Companion.blocking(
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: () -> A,
): Kap<A> = Kap { runInterruptible(dispatcher) { block() } }
