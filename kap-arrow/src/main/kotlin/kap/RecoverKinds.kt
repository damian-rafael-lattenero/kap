package kap

import arrow.core.Either
import kotlinx.coroutines.CancellationException

/**
 * Classifies this computation's failures into the caller's error kind [E]:
 * [Either.Left] with the classified kind, [Either.Right] with the value on
 * success.
 *
 * The one combinator for the CE-rethrow-then-redact catch ladders every edge
 * service hand-rolls (an MCP envelope mapping an IOException to
 * `brain_unavailable`, a poller mapping transport errors to park reasons).
 * The classifier is TOTAL — it returns [E], never `E?` — so the error ADT is
 * exhaustive by construction: an unclassified failure cannot exist.
 *
 * The law: [CancellationException] NEVER reaches the classifier — it
 * rethrows untouched, so a timeout kill is never a `Timeout` kind and
 * structured cancellation always propagates. Property-tested in
 * `RecoverKindsLawsTest.kt` alongside the sibling operators.
 *
 * The operand runs isolated (the Isolation law): a child failure becomes a
 * value at this operator; the operator is not cancelled and external
 * siblings are unaffected.
 *
 * ```
 * sealed interface BrainErr {
 *     data class Unavailable(val reason: String?) : BrainErr
 *     data class Internal(val cause: Throwable) : BrainErr
 * }
 * val doc: Either<BrainErr, Doc> = Kap { brain.query(q) }.recoverKinds { e ->
 *     when (e) {
 *         is IOException -> BrainErr.Unavailable(e.message)
 *         else -> BrainErr.Internal(e)
 *     }
 * }.evalGraph()
 * ```
 */
// The total classifier IS a catch-all by design: every non-cancellation
// failure must reach the caller's sealed error ADT.
@Suppress("TooGenericExceptionCaught")
fun <E, A> Kap<A>.recoverKinds(classify: (Throwable) -> E): Kap<Either<E, A>> = Kap {
    try {
        Either.Right(with(this@recoverKinds.isolated()) { execute() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Either.Left(classify(e))
    }
}
