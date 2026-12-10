package kap

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch

/** A positive number of buffer slots. The only way to express a drop strategy's size. */
inline value class SlotCount(val value: Int) {
    init {
        require(value >= 1) { "slot count must be >= 1, was $value" }
    }
}

/** How many slots a Buffer may use: the runtime default, or an explicit positive count. */
sealed interface BufferCapacity {
    /** The runtime's own buffer size (kotlinx's `Channel.BUFFERED`). */
    data object Default : BufferCapacity

    /** An explicit, positive number of slots. */
    data class Slots(val count: SlotCount) : BufferCapacity

    companion object {
        /** [Slots] from a raw count, validated by [SlotCount]'s invariant. */
        fun slots(count: Int): BufferCapacity = Slots(SlotCount(count))
    }
}

/**
 * A **named** backpressure policy — the value that answers "what happens to an
 * element the consumer cannot take yet?". Every [KapStream] stage takes one;
 * the default is [Suspend], which is exact (nothing is ever dropped).
 *
 * | Strategy | Buffer | Drops | Never drops |
 * |---|---|---|---|
 * | [Suspend] | none | nothing | every element, exact order |
 * | [Buffer]`(n)` | `n` slots | nothing (the producer waits) | every element, exact order |
 * | [Conflate] | 1 slot, keep latest | every superseded element | the element buffered at completion |
 * | [DropOldest]`(n)` | `n` slots | the oldest buffered element on overflow | the most recent element |
 * | [DropLatest]`(n)` | `n` slots | the incoming element on overflow | the buffered (older) elements |
 * | [Latest]`(n)` | `n` slots, keep latest | everything older than the last `n` | the last `n` elements |
 *
 * All strategies preserve the upstream order among the elements they keep;
 * none reorders. Elements are never duplicated. A size is a [SlotCount], so it
 * is positive by construction; only [Buffer] also accepts
 * [BufferCapacity.Default] (the runtime's own buffer size).
 */
sealed interface Backpressure {
    /** Exact: the producer suspends until the consumer takes the element. Nothing is dropped. */
    data object Suspend : Backpressure

    /**
     * Exact with decoupling: up to [capacity] elements wait for the consumer,
     * and the producer suspends only when the buffer is full. Nothing is
     * dropped.
     */
    data class Buffer(val capacity: BufferCapacity = BufferCapacity.Default) : Backpressure

    /**
     * Keeps only the most recent element: while the consumer is busy, every
     * new element replaces the previous one. Same value as [Latest]`(1)`.
     */
    data object Conflate : Backpressure

    /**
     * A [capacity]-slot buffer that drops the **oldest** buffered element when
     * a new one arrives and the buffer is full — the producer never waits, and
     * the freshest data survives.
     */
    data class DropOldest(val capacity: SlotCount = SlotCount(1)) : Backpressure

    /**
     * A [capacity]-slot buffer that drops the **incoming** element when the
     * buffer is full — the producer never waits, and the oldest data survives.
     */
    data class DropLatest(val capacity: SlotCount = SlotCount(1)) : Backpressure

    /** Keeps the last [n] elements: everything older is dropped when a new element arrives. */
    data class Latest(val n: SlotCount = SlotCount(1)) : Backpressure
}

/** The kotlinx.channels capacity this [BufferCapacity] denotes: the runtime default or the count. */
internal fun BufferCapacity.channelSlots(): Int = when (this) {
    BufferCapacity.Default -> Channel.BUFFERED
    is BufferCapacity.Slots -> count.value
}

/**
 * Applies [strategy] to this flow as a real channel boundary (a producer
 * coroutine feeding a channel with the named capacity and overflow policy), so
 * the drop/keep semantics are exactly the documented ones and are not subject
 * to flow operator fusion.
 */
internal fun <A> Flow<A>.withBackpressure(strategy: Backpressure): Flow<A> = when (strategy) {
    Backpressure.Suspend -> this
    is Backpressure.Buffer -> decoupled(strategy.capacity.channelSlots(), BufferOverflow.SUSPEND)
    Backpressure.Conflate -> decoupled(1, BufferOverflow.DROP_OLDEST)
    is Backpressure.DropOldest -> decoupled(strategy.capacity.value, BufferOverflow.DROP_OLDEST)
    is Backpressure.DropLatest -> decoupled(strategy.capacity.value, BufferOverflow.DROP_LATEST)
    is Backpressure.Latest -> decoupled(strategy.n.value, BufferOverflow.DROP_OLDEST)
}

private fun <A> Flow<A>.decoupled(capacity: Int, overflow: BufferOverflow): Flow<A> = flow {
    coroutineScope {
        val channel = Channel<A>(capacity, overflow)
        val producer = launch {
            this@decoupled.collect { channel.send(it) }
            channel.close()
        }
        try {
            for (element in channel) emit(element)
        } finally {
            producer.cancel()   // downstream left early: cancel the producer, never abandon it
        }
    }
}
