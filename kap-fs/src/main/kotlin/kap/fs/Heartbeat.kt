package kap.fs

import java.io.File
import java.io.IOException
import kotlin.time.Duration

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
    fun lastBeatMillis(): Long? = if (file.exists()) file.lastModified() else null

    /**
     * True when no beat landed within [olderThan] (or none ever landed).
     * [nowMillis] is injected at the edge so a test pins time instead of
     * sleeping.
     */
    fun isStale(olderThan: Duration, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val last = lastBeatMillis() ?: return true
        return nowMillis - last >= olderThan.inWholeMilliseconds
    }
}
