package kap.fs

import kap.Delay
import kap.Kap
import kap.Schedule
import kap.TimeBudget
import kap.evalGraph
import kap.retry
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * The busy signal as a VALUE: another process holds the flock right now.
 * The retry policy polls it away — this exception never reaches a caller;
 * it only ever escapes wrapped as [FlockTimeoutException] at the deadline.
 */
private class FlockBusy(path: File) : IOException("flock busy: $path")

/** How long to wait for the lock. Non-negative; zero means one attempt. */
inline value class LockDeadline(val value: Duration) {
    init { require(value >= Duration.ZERO) { "lock deadline must be >= 0, was $value" } }
}

/** Wait between lock attempts. Strictly positive. */
inline value class PollInterval(val value: Duration) {
    init { require(value > Duration.ZERO) { "poll interval must be positive, was $value" } }
}

/**
 * Deadline exhaustion of a [Flock] wait — an [IOException] subtype, the
 * busy poll's verdict: the lock is held by another process, or a caller
 * NESTED two flocks on the same path (flock is not reentrant across fds —
 * the fleet's 15:47 self-deadlock lesson).
 */
class FlockTimeoutException(
    val path: File,
    val deadline: LockDeadline,
    cause: Throwable,
) : IOException("flock timeout (${deadline.value}): $path — lock held by another process (possible nesting)", cause)

/**
 * Cross-process mutual exclusion on a sidecar lock file: [Flock.withLock]
 * holds an OS-level flock while [Flock.withLock]'s block runs, and the WAIT
 * for the lock is schedule algebra, not a loop — busy is an exception a
 * [Schedule] polls away at [Flock.withLock]'s poll cadence until the
 * [Flock.withLock] deadline.
 *
 * Denotation: `withLock(deadline) { work }` = "run work under exclusive
 * access; a contended wait retries as policy; the deadline is an ordinary
 * [FlockTimeoutException], never a freeze". The block runs OUTSIDE any
 * hold of another flock — flock is not reentrant across fds.
 *
 * The per-process [Mutex] keeps the file lock a CROSS-process concern: a
 * second concurrent call in THIS process suspends on it instead of crashing
 * with OverlappingFileLockException (the JVM's channel locks are
 * per-JVM-global).
 *
 * Absorbed verbatim from the fleet outbox's updateCrossProcess
 * (tryLock → busy exception → `doWhile { busy } and spaced(poll)
 * .withMaxDuration(TimeBudget(deadline))` → wrapped verdict).
 */
class Flock(
    private val path: File,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {

    private val jvmLock = Mutex()

    /**
     * Runs [block] holding the exclusive flock on the sidecar `path.lock`
     * file. A contended wait retries every [poll] until [deadline]; a
     * non-busy failure of [block] propagates immediately (the schedule's
     * gate) and releases the lock.
     *
     * @throws FlockTimeoutException when the deadline expires with the lock
     *   still held elsewhere — including a nested [Flock.withLock] on the
     *   same path from this process.
     */
    suspend fun <A> withLock(
        deadline: LockDeadline,
        poll: PollInterval = PollInterval(100.milliseconds),
        block: suspend () -> A,
    ): A {
        path.parentFile?.mkdirs()
        return jvmLock.withLock {
            RandomAccessFile(path, "rw").use { raf ->
                try {
                    Kap {
                        val lock = raf.channel.tryLock() ?: throw FlockBusy(path)
                        try {
                            block()
                        } finally {
                            lock.release()
                        }
                    }.retry(busySchedule(poll, deadline)).evalGraph()
                } catch (e: FlockBusy) {
                    throw FlockTimeoutException(path, deadline, e)
                }
            }
        }
    }

    /**
     * The flock wait as schedule algebra: only the busy signal retries (a
     * failure of the block rethrows immediately — the gate), at the poll
     * cadence, for at most the deadline.
     */
    private fun busySchedule(poll: PollInterval, deadline: LockDeadline): Schedule<Throwable> =
        Schedule.doWhile<Throwable> { it is FlockBusy } and
            Schedule.spaced<Throwable>(Delay(poll.value)).withMaxDuration(TimeBudget(deadline.value), timeSource)
}
