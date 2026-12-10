package kap.detekt

import dev.detekt.api.Config
import dev.detekt.api.Entity
import dev.detekt.api.Finding
import dev.detekt.api.Rule
import org.jetbrains.kotlin.psi.KtBinaryExpressionWithTypeRHS
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.psiUtil.collectDescendantsOfType

/**
 * Flags every `as` / `as?` cast.
 *
 * A cast is a runtime assertion the compiler cannot check: `x as T` throws
 * [ClassCastException] with no context, `x as? T` silently answers null and
 * the caller's null-handling was never the domain question. Neither names
 * WHY the value is a T — the invariant lives in a comment, and the next
 * change breaks it silently.
 *
 * The safe shapes, in order of preference:
 * - an `is` check with a smart cast: `when (v) { is T -> v.field }`, or an
 *   early `if (v !is T) return default`;
 * - a typed parse at the boundary (a decoder that returns the domain type,
 *   `Result`, or `null` by contract), so the rest of the code carries the
 *   type in its signature;
 * - model the choice as a sum type and let exhaustiveness prove the branch.
 *
 * Upcasts need no syntax in Kotlin (assignment to a supertype is implicit),
 * so banning `as` costs nothing: every use is a downcast or an unchecked
 * assertion.
 *
 * <noncompliant>
 * val box = parent as? KtQualifiedExpression
 * val right = (either as Either.Right).value
 * </noncompliant>
 *
 * <compliant>
 * val parentNode = parent
 * if (parentNode !is KtQualifiedExpression) return false
 * parentNode.receiverExpression
 * </compliant>
 *
 * The rule is syntactic and per-file; it does not attempt type resolution,
 * so an `as`-style import alias is never flagged (it is not a
 * [KtBinaryExpressionWithTypeRHS]).
 */
class NoDowncast(config: Config) : Rule(
    config,
    "`as`/`as?` downcast: a runtime assertion the compiler cannot check. " +
        "Use an `is` check with a smart cast, a typed parse at the boundary, " +
        "or a sum type — never a cast.",
) {

    override fun visitKtFile(file: KtFile) {
        super.visitKtFile(file)
        file.collectDescendantsOfType<KtBinaryExpressionWithTypeRHS>()
            .forEach { report(Finding(Entity.from(it), description)) }
    }
}
