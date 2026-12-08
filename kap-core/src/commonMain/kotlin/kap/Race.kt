package kap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope

// ── race: first to *succeed* wins, loser is cancelled ───────────────────

/**
 * Runs [fa] and [fb] concurrently; the first to **succeed** wins, the loser is cancelled.
 *
 * If the first to complete fails (non-cancellation), the other racer is given a
 * chance to finish. Only when **both** fail does the exception propagate
 * (the second failure is added as a suppressed exception on the first).
 *
 * Uses [Result]-wrapping internally so that a successful completion is never
 * lost due to a concurrent failure arriving at `select` first.
 *
 * The winner is tracked explicitly via `select` clause pairing to avoid
 * race conditions between `select` completion and `isCompleted` checks.
 *
 * ```
 * race(
 *     fa = Kap { fetchFromPrimary() },
 *     fb = Kap { fetchFromFallback() }
 * )
 * ```
 */
@OptIn(ExperimentalCoroutinesApi::class)
fun <A> race(fa: Kap<A>, fb: Kap<A>): Kap<A> = Kap {
    supervisorScope {
        val da = async { runCatching { with(fa) { execute() } } }
        val db = async { runCatching { with(fb) { execute() } } }
        try {
            val (first, other) = select<Pair<Result<A>, Deferred<Result<A>>>> {
                da.onAwait { it to db }
                db.onAwait { it to da }
            }
            first.getOrNull()?.let { return@supervisorScope it }
            val second = other.await()
            second.getOrElse { secondError ->
                val firstError = first.exceptionOrNull()
                    ?: IllegalStateException("race: failed branch reported no exception")
                firstError.addSuppressed(secondError)
                throw firstError
            }
        } catch (e: CancellationException) {
            throw e
        } finally {
            da.cancel()
            db.cancel()
        }
    }
}

/**
 * N-way race — runs all [computations] concurrently, the first to **succeed** wins,
 * all losers are cancelled.
 *
 * Failed racers are discarded as long as at least one is still running.
 * Only when **all** fail does the last exception propagate (prior failures
 * are added as suppressed exceptions).
 *
 * Each `select` round explicitly tracks which deferred completed, avoiding
 * race conditions between completion detection and list mutation.
 *
 * Cancellation edge: a racer's cancellation is **terminal for the whole race**
 * (never collected into the losers' errors) — this includes a
 * `TimeoutCancellationException` raised by a `withTimeout` INSIDE that racer.
 * To time out one racer without ending the race, put the timeout around the
 * race itself, or `.settled()` that racer so its timeout becomes a failure
 * value the race can discard.
 */
/**
 * One select round of the N-way race: a success returns, a failure is
 * collected, and the last remaining failure is thrown. Recursion is bounded by
 * the number of racers, so there is no stack risk.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun <A> awaitFirstSuccess(
    pending: MutableSet<Deferred<Result<A>>>,
    errors: MutableList<Throwable>,
): A {
    val (result, winner) = select<Pair<Result<A>, Deferred<Result<A>>>> {
        pending.forEach { d -> d.onAwait { it to d } }
    }
    val success = result.getOrNull()
    if (success != null) return success
    val error = result.exceptionOrNull()
        ?: IllegalStateException("raceN: failed racer reported no exception")
    if (error is CancellationException) throw error
    errors.add(error)
    pending.remove(winner)
    if (pending.isEmpty()) {
        val primary = errors.first()
        errors.drop(1).forEach { primary.addSuppressed(it) }
        throw primary
    }
    return awaitFirstSuccess(pending, errors)
}

@OptIn(ExperimentalCoroutinesApi::class)
fun <A> raceN(vararg computations: Kap<A>): Kap<A> {
    require(computations.isNotEmpty()) { "raceN requires at least one computation" }
    if (computations.size == 1) return computations[0]
    return Kap {
        supervisorScope {
            val deferreds: List<Deferred<Result<A>>> =
                computations.map { c -> async { runCatching { with(c) { execute() } } } }
            try {
                awaitFirstSuccess(deferreds.toMutableSet(), mutableListOf())
            } finally {
                deferreds.forEach { it.cancel() }
            }
        }
    }
}

/**
 * Races all computations in this collection; the first to **succeed** wins,
 * the losers are cancelled (see [raceN] for the failure semantics).
 */
fun <A> Iterable<Kap<A>>.raceAll(): Kap<A> =
    raceN(*toList().toTypedArray())

// ── extension: race as instance method ──────────────────────────────────

/**
 * Races this computation against [other]; the first to **succeed** wins,
 * the loser is cancelled.
 *
 * Extension sugar for `race(this, other)`.
 *
 * ```
 * Kap { fetchFromPrimary() }
 *     .raceAgainst(Kap { fetchFromReplica() })
 * ```
 */
fun <A> Kap<A>.raceAgainst(other: Kap<A>): Kap<A> =
    race(this, other)
