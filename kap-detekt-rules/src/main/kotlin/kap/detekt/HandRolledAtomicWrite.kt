package kap.detekt

import com.intellij.psi.util.PsiTreeUtil
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * Flags a hand-rolled atomic write: `StandardCopyOption.ATOMIC_MOVE` (the
 * rename half) or `fd.sync()` (the durability half) outside `kap.fs`.
 *
 * The whole-file write that cannot tear is one abstraction:
 * [kap.fs.AtomicFile] — pid-suffixed tmp, `fsync`, then `ATOMIC_MOVE`. Every
 * copy of that dance drifts: one forgets the fsync (a truncated write once
 * replayed 24 h of updates), another renames over a concurrent writer's tmp.
 * The fleet paid for both; kap-fs owns the law now.
 *
 * <noncompliant>
 * fun save(path: Path, bytes: ByteArray) {
 *     val tmp = path.resolveSibling(path.name + ".tmp")
 *     FileOutputStream(tmp.toFile()).use { it.write(bytes); it.fd.sync() }
 *     Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE)
 * }
 * </noncompliant>
 *
 * <compliant>
 * fun save(path: File, bytes: ByteArray) = kap.fs.AtomicFile.write(path, bytes)
 * </compliant>
 *
 * Skipped inside `kap.fs` itself (the implementation is the reference). The
 * rule is syntactic and per-file.
 */
class HandRolledAtomicWrite(config: Config) : Rule(
    config,
    "Hand-rolled atomic write (ATOMIC_MOVE / fd.sync): use kap.fs.AtomicFile — " +
        "pid-suffixed tmp, fsync and atomic replace in one tested law.",
) {

    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        if (file.packageFqName.asString() == KAP_FS) return

        file.collectDescendantsOfType<KtNameReferenceExpression>()
            .filter { it.getReferencedName() == ATOMIC_MOVE }
            .forEach { report(Finding(Entity.from(it), description)) }

        file.collectDescendantsOfType<KtCallExpression>()
            .filter { it.calleeExpression?.text == SYNC && it.hasFdReceiver() }
            .forEach { report(Finding(Entity.from(it), description)) }
    }

    private fun KtCallExpression.hasFdReceiver(): Boolean =
        PsiTreeUtil.getParentOfType(this, KtQualifiedExpression::class.java)
            ?.receiverExpression?.text?.endsWith(".fd") == true

    private companion object {
        const val KAP_FS = "kap.fs"
        const val ATOMIC_MOVE = "ATOMIC_MOVE"
        const val SYNC = "sync"
    }
}
