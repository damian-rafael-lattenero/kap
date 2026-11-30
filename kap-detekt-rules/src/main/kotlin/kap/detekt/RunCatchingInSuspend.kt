package kap.detekt

import com.intellij.psi.util.PsiTreeUtil
import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtNamedFunction

/**
 * Flags [runCatching] inside suspend code: on the JVM
 * [CancellationException][kotlinx.coroutines.CancellationException] extends
 * [RuntimeException], so `runCatching { … }` catches cancellation as an
 * ordinary `Result.failure` and structured concurrency can never cancel
 * through it — the laundering trap the fleet audit named ("runCatching used
 * to launder it").
 *
 * The lawful replacements: [kap.Kap.bestEffort], [kap.Kap.settled] and
 * [kap.Kap.recoverKinds] (all rethrow cancellation by construction), or an
 * explicit try/catch whose first arm rethrows CancellationException — the
 * sibling rule [CancellationArmBeforeCatchAll] guards that form.
 *
 * <noncompliant>
 * suspend fun persist(offset: Long) {
 *     runCatching { file.writeText(offset.toString()) }
 *         .onFailure { log.warn("persist failed", it) }
 * }
 * </noncompliant>
 *
 * <compliant>
 * suspend fun persist(offset: Long) {
 *     Kap { file.writeText(offset.toString()) }
 *         .bestEffort { log.warn("persist failed", it) }
 * }
 * </compliant>
 *
 * The rule is syntactic — it needs no type resolution. SCOPE: only calls
 * inside SUSPEND functions are flagged (the sibling rule's law: the trap
 * needs a suspension point for a CancellationException to flow through; a
 * `runCatching` in non-suspend code cannot legally receive one from
 * structured concurrency). Known limitations: a name reached through an
 * import alias is not recognized.
 */
class RunCatchingInSuspend(config: Config) : Rule(
    config,
    "runCatching in suspend code launders CancellationException — use " +
        "kap.Kap.bestEffort, kap.Kap.settled or kap.Kap.recoverKinds, or a " +
        "try/catch that rethrows CancellationException first.",
) {

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (!expression.isRunCatchingCall()) return
        if (!expression.isInsideSuspendFunction()) return
        report(Finding(Entity.from(expression), description))
    }

    private fun KtCallExpression.isRunCatchingCall(): Boolean =
        calleeExpression?.text == RUN_CATCHING

    /** Same suspend-context law as [CancellationArmBeforeCatchAll]: the nearest named function. */
    private fun KtCallExpression.isInsideSuspendFunction(): Boolean =
        PsiTreeUtil.getParentOfType(this, KtNamedFunction::class.java)
            ?.hasModifier(KtTokens.SUSPEND_KEYWORD) == true

    private companion object {
        const val RUN_CATCHING = "runCatching"
    }
}
