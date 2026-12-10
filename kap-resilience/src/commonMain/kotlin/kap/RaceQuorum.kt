package kap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.supervisorScope

// ── raceQuorum: N-of-M quorum race ─────────────────────────────────────

/**
 * Quorum race — runs all [computations] concurrently and succeeds when
 * [required] of them succeed. Remaining racers are cancelled once the
 * quorum is reached.
 *
 * If fewer than [required] computations succeed (too many failures),
 * throws the last failure with all prior failures as suppressed exceptions.
 *
 * **Use cases:**
 * - Distributed reads: send 3 requests, need any 2 to agree (consistency quorum)
 * - Hedged requests: send to 3 replicas, take the fastest 2
 * - Redundancy: run 5 health checks, need 3 to pass
 *
 * ```
 * val (fast1, fast2) = raceQuorum(
 *     required = 2,
 *     Kap { fetchFromReplicaA() },
 *     Kap { fetchFromReplicaB() },
 *     Kap { fetchFromReplicaC() },
 * ).evalGraph()
 * ```
 *
 * @param required number of successes needed (must be in `1..computations.size`)
 * @param computations the competing computations
 * @return list of exactly [required] successful results (in completion order)
 * @throws IllegalArgumentException when [computations] is empty or [required]
 *   is outside `1..computations.size`
 * @throws Throwable the last failure, with the prior failures suppressed, when
 *   too many racers fail for the quorum to be reachable (a
 *   [kotlinx.coroutines.CancellationException] propagates un-suppressed)
 */
/**
 * One select round of the quorum race: successes accumulate until [required],
 * failures up to the allowance, and the round that crosses the allowance
 * throws. Recursion is bounded by the number of racers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun <A> awaitQuorum(
    pending: MutableSet<Deferred<Result<A>>>,
    successes: MutableList<A>,
    errors: MutableList<Throwable>,
    required: Int,
    maxFailuresAllowed: Int,
): List<A> {
    if (successes.size >= required || pending.isEmpty()) return successes
    val (result, winner) = select<Pair<Result<A>, Deferred<Result<A>>>> {
        pending.forEach { d -> d.onAwait { it to d } }
    }
    pending.remove(winner)
    val success = result.getOrNull()
    if (success != null) {
        successes.add(success)
    } else {
        val error = result.exceptionOrNull()
            ?: IllegalStateException("raceQuorum: failed racer reported no exception")
        if (error is CancellationException) throw error
        errors.add(error)
        if (errors.size > maxFailuresAllowed) {
            val primary = errors.last()
            errors.dropLast(1).forEach { primary.addSuppressed(it) }
            throw primary
        }
    }
    return awaitQuorum(pending, successes, errors, required, maxFailuresAllowed)
}

/**
 * One racer's outcome — the same law as core's `Race.kt`: an ordinary failure is
 * a value the quorum may discard, cancellation rethrows and is terminal.
 */
@Suppress("TooGenericExceptionCaught")
private inline fun <A> racerOutcome(block: () -> A): Result<A> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Throwable) {
    Result.failure(e)
}

@OptIn(ExperimentalCoroutinesApi::class)
fun <A> raceQuorum(required: Int, vararg computations: Kap<A>): Kap<List<A>> {
    require(computations.isNotEmpty()) { "raceQuorum requires at least one computation" }
    require(required in 1..computations.size) {
        "required must be in 1..${computations.size}, was $required"
    }
    if (required == computations.size) {
        return computations.toList().map { c -> c }.let { list ->
            Kap {
                list.map { c -> async { with(c) { execute() } } }.map { it.await() }
            }
        }
    }
    return Kap {
        supervisorScope {
            val deferreds: List<Deferred<Result<A>>> =
                computations.map { c -> async { racerOutcome { with(c) { execute() } } } }
            try {
                awaitQuorum(
                    pending = deferreds.toMutableSet(),
                    successes = mutableListOf(),
                    errors = mutableListOf(),
                    required = required,
                    maxFailuresAllowed = computations.size - required,
                )
            } finally {
                deferreds.forEach { it.cancel() }
            }
        }
    }
}

/**
 * Quorum race from a collection — runs all computations concurrently and
 * succeeds when [required] of them succeed.
 *
 * @param required number of successes needed (must be in `1..size`).
 * @return list of exactly [required] successful results (in completion order).
 * @see raceQuorum
 */
fun <A> Iterable<Kap<A>>.raceQuorum(required: Int): Kap<List<A>> =
    raceQuorum(required, *toList().toTypedArray())
