package kap.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtCatchClause
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * Flags `catch (e: TimeoutCancellationException)` in a file that also calls
 * `withTimeout`/`withTimeoutOrNull` — the bespoke deadline-to-domain-error
 * converter.
 *
 * A timeout IS cancellation, and kap names the two lawful shapes: the deadline
 * whose failure is a value ([kap.Kap.timeoutAsFailure]) and the one with a
 * fallback ([kap.Kap.timeout]). Hand-written catch arms drift: one forgets
 * to distinguish a timeout from an external cancel, another forgets the
 * `isActive` guard before mapping, a third maps the timeout twice.
 *
 * <noncompliant>
 * suspend fun ask(): Reply = try {
 *     withTimeout(budget) { engine.ask(prompt) }
 * } catch (e: TimeoutCancellationException) {
 *     Reply.Failed("timeout")
 * }
 * </noncompliant>
 *
 * <compliant>
 * fun ask(): Kap<Reply> =
 *     Kap { engine.ask(prompt) }.timeoutAsFailure(Timeout(budget))
 *         .recover { Reply.Failed(it.message ?: "failed") }
 * </compliant>
 *
 * Legitimate uses remain: a test that asserts the timeout type, and an edge
 * that must tell a timeout apart from an external cancel before translating.
 * The finding is a review prompt, and the rule is syntactic — it fires when
 * the file uses `withTimeout` and catches the exact type.
 */
class HandRolledTimeout(config: Config) : Rule(
    config,
    "withTimeout + catch(TimeoutCancellationException): the bespoke deadline " +
        "converter. Prefer kap timeoutAsFailure (failure as value) or timeout " +
        "(fallback); keep the explicit catch only at an edge that maps types.",
) {

    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        val usesWithTimeout = file.text.contains(WITH_TIMEOUT) ||
            file.text.contains(WITH_TIMEOUT_OR_NULL)
        if (!usesWithTimeout) return

        file.collectDescendantsOfType<KtCatchClause>()
            .filter { it.catchParameter?.typeReference?.text == TIMEOUT_CE }
            .forEach { report(Finding(Entity.from(it), description)) }
    }

    private companion object {
        const val WITH_TIMEOUT = "withTimeout("
        const val WITH_TIMEOUT_OR_NULL = "withTimeoutOrNull("
        const val TIMEOUT_CE = "TimeoutCancellationException"
    }
}
