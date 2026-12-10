package kap.fs

import java.io.File
import java.io.IOException
import kotlin.time.Duration

/** Epoch milliseconds from the wall clock. Non-negative. */
inline value class EpochMillis(val value: Long) {
    init { require(value >= 0) { "epoch millis must be >= 0, was $value" } }
}

/** Age after which a beat is stale. Non-negative. */
inline value class StaleAfter(val value: Duration) {
    init { require(value >= Duration.ZERO) { "stale age must be >= 0, was $value" } }
}

/**
 * The mtime IS the clock: a liveness file whose last beat is the file's
 * modification time. A watcher (a healer script, a watchdog) reads staleness
 * from the mtime; the beat itself never raises — a missed beat is the
 * healer's signal, not the component's failure.
 *
 * Absorbed verbatim from the fleet daemon's `touch` (the hb-* family: one
 * file per component, one beat regardless of cycle progress).
 */
class Heartbeat(private val file: File) {

    /** One beat. IOException is silent-by-design: [beat] never raises. */
    fun beat() {
        try {
            file.parentFile?.mkdirs()
            file.writeText(".")
        } catch (_: IOException) {
            // silent-by-design: a missed beat is the healer's signal, not ours
        }
    }

    /** The last beat's mtime in epoch millis, or null when no beat ever landed. */
    fun lastBeatMillis(): EpochMillis? = if (file.exists()) EpochMillis(file.lastModified()) else null

    /**
     * True when no beat landed within [olderThan] (or none ever landed).
     * [nowMillis] is injected at the edge so a test pins time instead of
     * sleeping.
     */
    fun isStale(
        olderThan: StaleAfter,
        nowMillis: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): Boolean {
        val last = lastBeatMillis() ?: return true
        return nowMillis.value - last.value >= olderThan.value.inWholeMilliseconds
    }
}
