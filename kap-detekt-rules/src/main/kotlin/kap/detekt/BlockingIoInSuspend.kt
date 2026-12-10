package kap.detekt

import com.intellij.psi.util.PsiTreeUtil
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtQualifiedExpression

/**
 * Flags a **blocking** IO call inside suspend code: JDBC's
 * `DriverManager.getConnection`, `RandomAccessFile`, `FileInputStream`,
 * `FileOutputStream`.
 *
 * `withContext(Dispatchers.IO)` moves such a call to another thread but does
 * not make it cancellable: a cancelled graph waits until the driver returns,
 * and a `.timeout(...)` above it returns while the blocked thread keeps
 * working. The lawful edge is [kap.Kap.Companion.blocking], which wraps the
 * call in `runInterruptible`: cancellation interrupts the thread (for APIs
 * that honour interruption — JDBC drivers vary, sockets mostly do not).
 *
 * <noncompliant>
 * suspend fun load(): Row =
 *     withContext(Dispatchers.IO) { DriverManager.getConnection(url).use { it.query(sql) } }
 * </noncompliant>
 *
 * <compliant>
 * fun load(): Kap<Row> =
 *     Kap.blocking { DriverManager.getConnection(url).use { it.query(sql) } }
 * </compliant>
 *
 * The rule is syntactic: it flags the constructors and the `DriverManager`
 * receiver inside any suspend function. A runnable `IO`-dispatched library
 * that does not honour interruption (a socket read unblocked by `kill()`)
 * stays legal — the finding is a review prompt, not a proof of a bug.
 */
class BlockingIoInSuspend(config: Config) : Rule(
    config,
    "Blocking IO inside suspend code: cancellation cannot interrupt the call. " +
        "Wrap it in kap.Kap.blocking { … } (runInterruptible), or keep the " +
        "non-interruptible client behind a comment that says why.",
) {

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        val callee = expression.calleeExpression?.text ?: return
        if (!callee.isBlockingIo() && !expression.hasDriverManagerReceiver()) return
        if (!expression.isInsideSuspendFunction()) return
        report(Finding(Entity.from(expression), description))
    }

    private fun String.isBlockingIo(): Boolean = this in BLOCKING_CALLS

    private fun KtCallExpression.hasDriverManagerReceiver(): Boolean =
        (parent as? KtQualifiedExpression)
            ?.receiverExpression?.text == DRIVER_MANAGER

    /** The same suspend-context law as [RunCatchingInSuspend]: the nearest named function. */
    private fun KtCallExpression.isInsideSuspendFunction(): Boolean =
        PsiTreeUtil.getParentOfType(this, KtNamedFunction::class.java)
            ?.hasModifier(KtTokens.SUSPEND_KEYWORD) == true

    private companion object {
        const val DRIVER_MANAGER = "DriverManager"

        val BLOCKING_CALLS = setOf("RandomAccessFile", "FileInputStream", "FileOutputStream")
    }
}
