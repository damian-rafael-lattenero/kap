package kap

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.updateAndGet

/**
 * A **time-varying value**: one current state, readable without suspension and
 * observable as a [KapStream] of states. This is the FRP `Behavior` — the
 * missing third of the fleet's state vocabulary:
 *
 * - [Ref] / `SyncCell` hold a value, but nobody can observe a change;
 * - [KapStream] carries events, but has no current value to read;
 * - `Behavior` is both: the value is always readable ([current]) and every
 *   change is a stream ([updates]).
 *
 * It is the lawful home of the "state that folds events" pattern the bots
 * hand-roll as `MutableStateFlow` plus a mutex: the fold stays pure, the
 * holder is a `Behavior`, and the stream is the fold's materialized
 * accumulator.
 *
 * ```
 * val card = Behavior.of(RenderState.empty)
 * card.update { state -> reduce(state, event) }       // the fold's step, atomic
 * card.updates().mapKap { state -> Kap { render(state) } }.drainTo(phone)
 * ```
 *
 * Writes are non-suspending (a callback, a tap handler or a plain thread can
 * write); reads are non-suspending; collectors are ordinary [KapStream]
 * collections in their own structured scope. Equal values are one state: an
 * update that stores an equal value emits nothing.
 *
 * ## Laws
 *
 * 1. **Current-first.** A fresh collection of [updates] emits [current] as its
 *    first element, then every subsequent state. The value exists without a
 *    collector, and a new collector starts from the value of its subscription.
 * 2. **Atomic writes.** [set], [update], [getAndUpdate] and [modify] are
 *    non-suspending atomic steps: concurrent updates never lose a write;
 *    [update] returns the value it installed, [getAndUpdate] the value it
 *    replaced, [modify] the result its winning transform produced (the [Ref] /
 *    `SyncCell` contract).
 * 3. **Distinct states.** Equal values are one state: storing an equal value
 *    emits nothing.
 * 4. **Conflation without losing the last.** A slow collector may miss
 *    intermediate states, but it always observes the latest one: the current
 *    value is never lost, only superseded.
 * 5. **Cancellation is local.** Cancelling a collector cancels that
 *    collection only; the value keeps changing and other collectors keep
 *    receiving.
 *
 * ## Contract on the transform
 *
 * Like [Ref.update], the transform passed to [update]/[getAndUpdate] must be
 * pure and fast: under contention it is retried against the newly observed
 * value, so it must not depend on side effects or on running exactly once.
 *
 * @param A the type of the state; immutable values are the honest choice.
 */
class Behavior<A> private constructor(
    private val state: MutableStateFlow<A>,
) {

    /** The value at this instant. Never suspends, never blocks a writer. */
    val current: A get() = state.value

    /** Replaces the value. An equal value is the same state and emits nothing. */
    fun set(value: A) {
        state.value = value
    }

    /**
     * Atomically transforms the value with [transform] and returns the **new**
     * value. The transform is retried when a concurrent writer wins the race
     * (the [Ref.update] contract).
     */
    fun update(transform: (A) -> A): A = state.updateAndGet(transform)

    /**
     * Atomically transforms the value with [transform] and returns the
     * **previous** value — the read-then-write pair in one step.
     */
    fun getAndUpdate(transform: (A) -> A): A = state.getAndUpdate(transform)

    /**
     * Atomically transforms the value with [transform] and returns the
     * **second component** of its pair — the read-modify-write-with-a-result
     * of [Ref.modify] / `SyncCell.modify` on the observable value. The
     * transform receives the value it observed and answers the next value plus
     * the caller's result; a concurrent writer forces a retry, so it must be
     * pure and fast (the [update] contention contract). A result computed
     * against a losing observation is discarded with it.
     */
    fun <B> modify(transform: (A) -> Pair<A, B>): B {
        while (true) {
            val current = state.value
            val (next, result) = transform(current)
            if (state.compareAndSet(current, next)) return result
        }
    }

    /**
     * The value over time: a cold stream over the hot state. A fresh
     * collection emits [current] first and then every subsequent distinct
     * state, conflated (a slow collector sees the latest, never a stale one).
     */
    fun updates(): KapStream<A> = KapStream.from(state)

    companion object {
        /** Creates a behavior holding [initial]. */
        fun <A> of(initial: A): Behavior<A> = Behavior(MutableStateFlow(initial))
    }
}
