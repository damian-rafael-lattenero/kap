package kap

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach

/**
 * One convergence step: carry the next state on, or stop with the final one.
 *
 * [Next] is the fold's continue; [Stop] is its terminal value, so a step that
 * ends the iteration never has to consult an outside flag.
 */
sealed interface Convergence<out S> {
    /** The iteration continues from [state]. */
    data class Next<S>(val state: S) : Convergence<S>

    /** The iteration ends; [state] is the fold's result. */
    data class Stop<S>(val state: S) : Convergence<S>
}

/**
 * The lawful iteration primitive: a suspend-capable fold whose step decides
 * whether the sequence continues.
 *
 * `converge(initial, step)` feeds the current state to [step]; [Convergence.Next]
 * continues from the carried state, [Convergence.Stop] ends the fold and
 * returns the final state. Every schedule-driven engine in KAP is this
 * denotation — retry, repeat, the process heartbeat, rate-limit admission and
 * the stream poll sources: the policy (the Schedule, the quiet window, the
 * remaining permits) lives inside the step's decision, never in a loop
 * variable.
 *
 * ## Laws
 *
 * 1. **Sequential.** One step at a time, in order; a step never overlaps the
 *    next, and the call is the only writer of the state.
 * 2. **Stack-safe and constant-memory.** Any number of steps — an unbounded
 *    sequence included — runs in constant stack and heap: the state travels
 *    through a conflated channel and the iteration is the channel's own
 *    consumption, not a call chain.
 * 3. **Stop is the value.** The fold returns exactly the state the stopping
 *    step carried; a [Convergence.Next] is never the result.
 * 4. **Structured.** Cancellation and a failing step close the channel and
 *    propagate untouched; no orphan coroutine or channel survives the fold.
 *
 * Enforced by `ConvergeLawsTest.kt` (step counts, 100k steps without a stack
 * overflow, first-step stop, failure and cancellation propagation).
 *
 * @param initial the first state.
 * @param step the decision: the next state, or the final one.
 * @return the final state, as carried by the stopping step.
 */
suspend fun <S> converge(initial: S, step: suspend (S) -> Convergence<S>): S {
    val current = SyncCell.of(initial)
    val states = Channel<S>(Channel.CONFLATED)
    states.trySend(initial)
    states.consumeEach { state ->
        when (val next = step(state)) {
            is Convergence.Next -> {
                current.set(next.state)
                states.trySend(next.state)
            }
            is Convergence.Stop -> {
                current.set(next.state)
                states.close()
            }
        }
    }
    return current.get()
}
