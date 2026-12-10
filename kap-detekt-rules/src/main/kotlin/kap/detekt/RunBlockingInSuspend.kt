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
 * Flags `runBlocking` inside a `suspend` function.
 *
 * `runBlocking` starts an event loop on the CALLER'S thread and blocks it
 * until the block ends. Inside a coroutine that thread is a dispatcher
 * worker: the loop steals it from every sibling, and a suspension inside the
 * block can deadlock against the very dispatcher it is blocking. The one
 * lawful home is the process edge — a non-suspend `main` that has no
 * coroutine world yet, or a CLI adapter that must bridge a legacy API.
 *
 * <noncompliant>
 * suspend fun report(): Report {
 *     return runBlocking { evalGraph() }   // the coroutine's thread is blocked
 * }
 * </noncompliant>
 *
 * <compliant>
 * suspend fun report(): Report = evalGraph()
 *
 * fun main() = runBlocking { report() }   // the edge owns the bridge
 * </compliant>
 *
 * The rule is syntactic and needs no type resolution: it matches the callee
 * text `runBlocking` inside the nearest suspend function. A `runBlocking` in
 * a non-suspend function is left alone (the edge is a review call, not a
 * violation); a name reached through an import alias is not recognized.
 */
class RunBlockingInSuspend(config: Config) : Rule(
    config,
    "runBlocking inside a suspend function blocks a dispatcher thread: move " +
        "the bridge to the process edge (a non-suspend main) or suspend the " +
        "function; never run an event loop inside a coroutine.",
) {

    override fun visitCallExpression(expression: KtCallExpression) {
        super.visitCallExpression(expression)
        if (expression.calleeExpression?.text != RUN_BLOCKING) return
        if (!expression.isInsideSuspendFunction()) return
        report(Finding(Entity.from(expression), description))
    }

    /** The same suspend-context law as [RunCatchingInSuspend]: the nearest named function. */
    private fun KtCallExpression.isInsideSuspendFunction(): Boolean =
        PsiTreeUtil.getParentOfType(this, KtNamedFunction::class.java)
            ?.hasModifier(KtTokens.SUSPEND_KEYWORD) == true

    private companion object {
        const val RUN_BLOCKING = "runBlocking"
    }
}
