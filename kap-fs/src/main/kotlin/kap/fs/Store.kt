package kap.fs

import kap.Kap
import kap.blocking
import kap.catchingResult
import kap.evalGraph
import kap.evalSettled
import java.io.File
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * The durable cell: one value at [path], read and updated under the
 * cross-process flock, written atomically, decoded/encoded by [codec].
 *
 * Denotation: `read()` answers the last whole generation (or null when the
 * file is absent or corrupt); `update(f)` runs the read-modify-write under
 * the flock and writes the next value atomically — a crash mid-write leaves
 * the previous generation intact, and two processes never interleave their
 * RMW. This is the shape every cursor/offset/outbox in the fleet hand-rolled;
 * it lives here once, with the laws.
 *
 * ```
 * val cursor = Store(offsetPath, jsonCodec)
 * val offset = cursor.update { (it ?: 0L) + 1 }   // the RMW is serialised
 * ```
 *
 * The file work rides `Kap.blocking` (interruptible fsync); cancellation of a
 * caller propagates — `update`'s RMW is never abandoned half-way as a value.
 */
class Store<T>(
    private val path: File,
    private val codec: Codec<T>,
    private val deadline: LockDeadline = LockDeadline(DEFAULT_DEADLINE),
    private val poll: PollInterval = PollInterval(DEFAULT_POLL),
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {

    /** The boundary codec: text on disk, a domain value in memory. */
    interface Codec<T> {
        fun decode(text: String): T
        fun encode(value: T): String
    }

    private val lockPath: File = path.resolveSibling("${path.name}.lock")

    /**
     * The last whole generation, or null when the file is absent or its text
     * does not decode. A corrupt file is a domain default, not a crash —
     * [update] then starts from null, exactly like the first write.
     */
    suspend fun read(): T? = Kap.blocking { readTextOrNull() }
        .evalSettled()
        .getOrNull()
        ?.let { text -> decodeOrNull(text) }

    /**
     * The serialised read-modify-write: [transform] sees the current value
     * (null when absent/corrupt) and answers the next one; **null means "don't
     * write"** and the file keeps its generation. Returns what it answered.
     *
     * @throws FlockTimeoutException when the deadline expires with the lock
     *   held elsewhere (the flock law).
     */
    suspend fun update(transform: (T?) -> T?): T? = modify(transform).second

    /**
     * The atomic read-and-replace: [transform] sees the current value and
     * answers the next one (null = don't write); the call returns the
     * generation it **replaced**. A queue drain lives here — read the box,
     * leave it empty, answer what was taken — with one lock acquisition and
     * no window between the read and the clear.
     */
    suspend fun swap(transform: (T?) -> T?): T? = modify(transform).first

    private suspend fun modify(transform: (T?) -> T?): Pair<T?, T?> =
        Flock(lockPath, timeSource).withLock(deadline, poll) {
            val current = Kap.blocking { readTextOrNull() }.evalSettled().getOrNull()
                ?.let { text -> decodeOrNull(text) }
            val next = transform(current)
            if (next != null) {
                val text = codec.encode(next)
                Kap.blocking { AtomicFile.writeText(path, text) }.evalGraph()
            }
            current to next
        }

    private fun readTextOrNull(): String? =
        if (path.exists()) path.readText() else null

    private fun decodeOrNull(text: String): T? =
        catchingResult { codec.decode(text) }.getOrNull()

    private companion object {
        val DEFAULT_DEADLINE: Duration = 10.seconds
        val DEFAULT_POLL: Duration = 100.milliseconds
    }
}
