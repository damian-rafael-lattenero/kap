package kap.fs

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * The whole-file write that cannot tear: every generation of [path] is
 * either the old one or the new one, never a half-written file.
 *
 * Denotation: [write] replaces the file ATOMICALLY — a crash mid-write
 * leaves the previous generation intact, and concurrent writers each land a
 * whole generation (the tmp carries the pid, so two writers never rename
 * over each other's tmp — the ENOENT the fleet paid for on 20/10 18:10).
 *
 * Absorbed verbatim from the fleet: the tg-offset cursor (a truncated write
 * once replayed 24 h of updates) and the outbox queue write the same shape.
 */
object AtomicFile {

    /** pid-suffixed tmp, fsync, atomic replace — the [AtomicFile] contract. */
    fun write(path: File, bytes: ByteArray) {
        path.parentFile?.mkdirs()
        val tmp = File("${path.path}.tmp.${ProcessHandle.current().pid()}")
        FileOutputStream(tmp).use { fos ->
            fos.write(bytes)
            fos.flush()
            fos.fd.sync()
        }
        Files.move(tmp.toPath(), path.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    }

    /** UTF-8 convenience for [write]. */
    fun writeText(path: File, text: String) {
        write(path, text.toByteArray(Charsets.UTF_8))
    }
}
