package kap

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

// ── Process roles: the lifecycle's own types ─────────────────────────────
//
// Each role denotes exactly what the lifecycle may mean: a non-blank identity,
// a bounded restart budget, a convergence-obeying delay, a finite cadence and
// a non-negative count. The meaning is the sentence above each type; the
// `require` is that sentence, executable.

/** A supervised process's identity. Non-blank. */
inline value class ProcessName(val value: String) {
    init { require(value.isNotBlank()) { "process name must not be blank" } }
}

/** Restarts allowed before exhaustion. Zero means no restarts. */
inline value class MaxRestarts(val value: Int) {
    init { require(value >= 0) { "maxRestarts must be >= 0, was $value" } }
}

/** The wait before a restart. Strictly positive (the convergence law). */
inline value class RestartDelay(val value: Duration) {
    init { require(value > Duration.ZERO) { "restart delay must be strictly positive, was $value" } }
}

/** Heartbeat cadence. Zero disables the heartbeat; INFINITE is not a cadence. */
inline value class HeartbeatInterval(val value: Duration) {
    init {
        require(value >= Duration.ZERO && value.isFinite()) {
            "heartbeat interval must be finite and >= 0, was $value"
        }
    }
}

/** Restarts performed so far. Non-negative. */
inline value class RestartCount(val value: Int) {
    init { require(value >= 0) { "restart count must be >= 0, was $value" } }
}

// ── RestartPolicy: the convergence law as a value ────────────────────────

/**
 * The restart half of a [Process]: the delay schedule between restarts plus
 * the hard cap on restart count.
 *
 * **Convergence law.** Every restart waits a strictly positive delay and the
 * restart count is finite: a body that fails instantly can never hot-loop.
 * The role types carry the law — [RestartDelay] cannot be zero, [MaxRestarts]
 * cannot be negative — and the private constructor keeps schedule and cap
 * together, so an unlawful policy cannot be expressed.
 *
 * ```
 * val policy = RestartPolicy.exponential(base = RestartDelay(500.milliseconds), maxRestarts = MaxRestarts(4))
 * // A failing body restarts at +0.5s, +1.5s, +3.5s, then the 4th failure exhausts.
 * ```
 */
class RestartPolicy private constructor(
    internal val schedule: Schedule<Throwable>,
    /** Maximum restarts before the process is declared exhausted. */
    val maxRestarts: MaxRestarts,
) {
    companion object {
        /** Default cap: eight restarts under exponential backoff is minutes of trying. */
        val DEFAULT_MAX_RESTARTS: MaxRestarts = MaxRestarts(8)

        /**
         * Restarts with a fixed [delay] between attempts. [delay] must be positive.
         *
         * @param delay the wait before each restart; strictly positive (convergence law).
         * @param maxRestarts the cap on restarts before exhaustion.
         * @return a policy restarting after exactly [delay] every time.
         */
        fun constant(
            delay: RestartDelay,
            maxRestarts: MaxRestarts = DEFAULT_MAX_RESTARTS,
        ): RestartPolicy = RestartPolicy(Schedule.spaced(Delay(delay.value)), maxRestarts)

        /**
         * Restarts with exponential backoff starting from [base], multiplied by
         * [factor] each restart, capped at [max]. [base] must be positive.
         *
         * @param base the wait before the first restart; strictly positive (convergence law).
         * @param factor the multiplier applied per restart; `BackoffFactor(2.0)` doubles each wait.
         * @param max the cap on a single wait; defaults to no cap.
         * @param maxRestarts the cap on restarts before exhaustion.
         * @return a policy restarting under exponential backoff.
         */
        fun exponential(
            base: RestartDelay = RestartDelay(100.milliseconds),
            factor: BackoffFactor = BackoffFactor(2.0),
            max: MaxDelay = MaxDelay(Duration.INFINITE),
            maxRestarts: MaxRestarts = DEFAULT_MAX_RESTARTS,
        ): RestartPolicy = RestartPolicy(
            Schedule.exponential(Delay(base.value), factor, max),
            maxRestarts,
        )
    }
}

// ── Process: a supervised loop with a heartbeat ──────────────────────────

/**
 * A long-lived supervised computation: the body runs; **normal completion
 * finishes the process**, a failure restarts it according to a
 * [RestartPolicy], and exhausting the policy fails [ProcessHandle.await]
 * with [ProcessExhaustedException]. While the process is alive a heartbeat
 * beats at its own cadence, independent of the body's progress — a body
 * that is stuck mid-cycle still has a live heartbeat, so the beat answers
 * "is the process there", never "did the cycle finish" (the supervisor
 * that killed a healthy-but-slow poller taught exactly this lesson).
 *
 * A [Process] is a description; nothing runs until [startIn] interprets it
 * in a scope. Cancellation is sacred: `stop()`, or the death of the owning
 * scope, ends the process without counting as a failure and without
 * triggering a restart. Observability callbacks ([onRestart], [onHeartbeat]
 * of [process]) are transparent — they cannot change the lifecycle.
 *
 * ```
 * val poller = Kap { pollOnce() }
 *     .repeat(Schedule.spaced(Delay(500.milliseconds)))
 *     .process(
 *         name = ProcessName("tg-poller"),
 *         restart = RestartPolicy.exponential(
 *             base = RestartDelay(1.seconds),
 *             maxRestarts = MaxRestarts(5),
 *         ),
 *         heartbeatEvery = HeartbeatInterval(5.seconds),
 *         onHeartbeat = { touchHbFile() },
 *     )
 *
 * coroutineScope {
 *     val handle = poller.startIn(this)
 *     awaitShutdownSignal()
 *     handle.stop()
 * }
 * ```
 */
// The parameter list IS the API (SPEC-5.0 names every one of them); no config object.
@Suppress("LongParameterList")
class Process<A> internal constructor(
    /** The process name, surfaced by the [ProcessHandle] and every terminal exception. */
    val name: ProcessName,
    private val body: Kap<A>,
    private val restart: RestartPolicy,
    private val heartbeatEvery: HeartbeatInterval,
    private val onRestart: suspend (attempt: AttemptIndex, error: Throwable, nextDelay: Delay) -> Unit,
    private val onHeartbeat: suspend () -> Unit,
    private val timeSource: TimeSource,
) {

    /**
     * Starts the process as a child of [scope] and returns its handle
     * immediately. The process lives exactly as long as the scope allows:
     * cancelling the scope ends it, structured-concurrency style. The
     * returned computation never escapes its scope — there is no daemon.
     *
     * The heartbeat beats at [Process.heartbeatEvery] (immediately at start,
     * then every period) while the process is alive, including during the
     * body's execution and during restart delays. `HeartbeatInterval(ZERO)`
     * disables it and [ProcessHandle.heartbeatAge] reports
     * [Duration.INFINITE].
     *
     * @param scope the scope the process lives in; cancelling it ends the process.
     * @return the live handle: stop, await, restart counters, heartbeat age.
     */
    fun startIn(scope: CoroutineScope): ProcessHandle<A> {
        val outcome = CompletableDeferred<Result<A>>()
        val restarts = MutableStateFlow(RestartCount(0))
        val lastBeat = MutableStateFlow<TimeMark?>(null)
        val stopRequested = MutableStateFlow(false)

        val job = scope.launch {
            val beatJob = startHeartbeat(lastBeat)
            try {
                supervise(outcome, restarts)
            } catch (ce: CancellationException) {
                val terminal: Throwable =
                    if (stopRequested.value) ProcessStoppedException(name) else ce
                outcome.complete(Result.failure(terminal))
            } finally {
                beatJob?.cancel()
            }
        }
        // The scope may die without stop() and without the body failing;
        // await() must not hang in that case.
        job.invokeOnCompletion { reason ->
            if (!outcome.isCompleted) {
                outcome.complete(
                    Result.failure(
                        reason ?: CancellationException("process '${name.value}' ended with its scope"),
                    ),
                )
            }
        }
        return RunningProcess(name, job, outcome, restarts, lastBeat, stopRequested, heartbeatEvery.value > ZERO)
    }

    private fun CoroutineScope.startHeartbeat(lastBeat: MutableStateFlow<TimeMark?>): Job? =
        if (heartbeatEvery.value > ZERO) {
            launch {
                converge(Unit) {
                    ensureActive()
                    lastBeat.value = timeSource.markNow()
                    tryBeat()
                    delay(heartbeatEvery.value)
                    Convergence.Next(Unit)
                }
            }
        } else {
            null
        }

    /** Runs the body, restarts it per policy, completes [outcome] with the terminal result. */
    // The supervisor sees every failure by definition — same contract as retry's catch.
    // delay/execute suspend inside inline lambdas; the TR pass cannot see it (CircuitBreaker precedent).
    @Suppress("TooGenericExceptionCaught", "RedundantSuspendModifier")
    private suspend fun CoroutineScope.supervise(
        outcome: CompletableDeferred<Result<A>>,
        restarts: MutableStateFlow<RestartCount>,
    ) = superviseFrom(0, outcome, restarts)

    /**
     * One supervised run: the body's outcome completes the process, or the
     * policy decides the next attempt. The recursion is bounded by
     * [RestartPolicy.maxRestarts], so it is finite by construction.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun CoroutineScope.superviseFrom(
        attempt: Int,
        outcome: CompletableDeferred<Result<A>>,
        restarts: MutableStateFlow<RestartCount>,
    ) {
        try {
            val value = with(body.isolated()) { execute() }
            outcome.complete(Result.success(value))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            val decision = restart.schedule.decide(AttemptIndex(attempt), e)
            val terminal = terminalOf(attempt, decision, e)
            if (terminal != null) {
                outcome.complete(Result.failure(terminal))
                return
            }
            if (decision is Schedule.Decision.Continue) {
                notifyRestart(AttemptIndex(attempt + 1), e, decision.delay)
                if (decision.delay.value > ZERO) delay(decision.delay.value)
            }
            // counted when the restart runs, not when scheduled
            restarts.value = RestartCount(restarts.value.value + 1)
            superviseFrom(attempt + 1, outcome, restarts)
        }
    }

    /** Exhaustion or a Done schedule ends the process; null means "restart after the delay". */
    private fun terminalOf(attempt: Int, decision: Schedule.Decision, e: Throwable): Throwable? =
        when {
            attempt >= restart.maxRestarts.value -> ProcessExhaustedException(name, RestartCount(attempt), e)
            decision is Schedule.Decision.Done -> e
            else -> null
        }

    // Transparency law: observability hooks never change the lifecycle.
    // The only exception to the swallow: a CancellationException — it is the
    // scope's own cancellation speaking through the hook, and error-semantics
    // Law 1 says CE is never caught by ANY operator. The hook's own failure
    // is still swallowed; the caller's cancellation always propagates.
    private suspend fun tryBeat() {
        try {
            onHeartbeat()
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            // the beat never kills anything
        }
    }

    private suspend fun notifyRestart(attempt: AttemptIndex, error: Throwable, nextDelay: Delay) {
        try {
            onRestart(attempt, error, nextDelay)
        } catch (e: CancellationException) {
            throw e
        } catch (_: RuntimeException) {
            // observability only: the restart proceeds
        }
    }
}

// ── Handle: stop, await, health ──────────────────────────────────────────

/**
 * The live handle of a started [Process]. Obtained from [Process.startIn].
 */
interface ProcessHandle<out A> {
    /** The process name. */
    val name: ProcessName

    /** Restarts performed so far; collect the flow for live updates. */
    val restarts: StateFlow<RestartCount>

    /** True while the process exists (running the body or waiting out a restart delay). */
    val isAlive: Boolean

    /**
     * Stops the process. Idempotent. Not a failure: no restart is triggered,
     * exhaustion never fires, and a pending [ProcessHandle.await] throws
     * [ProcessStoppedException].
     */
    fun stop()

    /**
     * Suspends until the process finishes: its value on normal completion,
     * [ProcessExhaustedException] when the restart policy gave up (cause =
     * the last failure), [ProcessStoppedException] after [stop], the
     * cancellation of the owning scope otherwise.
     */
    suspend fun await(): A

    /**
     * Age of the last heartbeat beat, per the [Process]'s time source.
     * [Duration.INFINITE] when the heartbeat is disabled or no beat has
     * landed yet.
     */
    fun heartbeatAge(): Duration

    /**
     * The heartbeat as events: one emission per beat (the first at start,
     * then every `heartbeatEvery`), the event companion of [heartbeatAge] —
     * await a beat instead of polling the age. Conflated, like the beat
     * itself: a slow collector may see fewer emissions, always including the
     * latest. Empty when the heartbeat is disabled; an implementation without
     * a heartbeat emits nothing.
     */
    val beats: Flow<Unit> get() = emptyFlow()
}

private class RunningProcess<out A>(
    override val name: ProcessName,
    private val job: Job,
    private val outcome: CompletableDeferred<Result<A>>,
    override val restarts: StateFlow<RestartCount>,
    private val lastBeat: StateFlow<TimeMark?>,
    private val stopRequested: MutableStateFlow<Boolean>,
    private val heartbeatEnabled: Boolean,
) : ProcessHandle<A> {

    override val isAlive: Boolean get() = job.isActive

    override fun stop() {
        stopRequested.value = true
        job.cancel(CancellationException("process '${name.value}' stopped"))
    }

    override suspend fun await(): A =
        outcome.await().fold(
            onSuccess = { it },
            onFailure = { throw it },
        )

    override fun heartbeatAge(): Duration =
        lastBeat.value?.elapsedNow() ?: Duration.INFINITE

    override val beats: Flow<Unit> =
        if (heartbeatEnabled) lastBeat.filterNotNull().map { } else emptyFlow()
}

// ── Terminal exceptions ──────────────────────────────────────────────────

/**
 * Thrown by [ProcessHandle.await] when the body failed and the
 * [RestartPolicy] allowed no further restart. [cause] is the last failure.
 */
class ProcessExhaustedException(
    name: ProcessName,
    val restarts: RestartCount,
    cause: Throwable,
) : RuntimeException(
    "process '${name.value}' exhausted its restart policy after ${restarts.value} restarts",
    cause,
)

/** Thrown by [ProcessHandle.await] after [ProcessHandle.stop]. */
class ProcessStoppedException(
    name: ProcessName,
) : RuntimeException("process '${name.value}' stopped")

// ── Builder ──────────────────────────────────────────────────────────────

/**
 * Lifts this computation into a supervised, named [Process] — the SPEC-5.0
 * milestone 4.2 first cut: a repeated `Kap` with a restart policy, health,
 * and a handle with `stop()`. Nothing runs until [Process.startIn].
 *
 * Semantics:
 * - the body **completing normally finishes the process** (transient
 *   semantics: a long-lived service body should not return);
 * - a failure restarts after the policy's delay, up to its cap, then
 *   [ProcessHandle.await] throws [ProcessExhaustedException];
 * - `stop()` and scope cancellation are never failures (no restart, no
 *   exhaustion);
 * - the heartbeat beats at [heartbeatEvery] independent of body progress
 *   (`HeartbeatInterval(ZERO)` disables it);
 * - [onRestart]/[onHeartbeat] are transparent observers.
 *
 * @param name process name, surfaced in the handle and terminal exceptions.
 * @param restart delays between restarts and the restart cap; the role types
 *   enforce the convergence law (positive delays, non-negative cap).
 * @param heartbeatEvery beat period while the process is alive;
 *   `HeartbeatInterval(ZERO)` disables.
 * @param onRestart observer invoked before each restart delay (attempt
 *   number, the failure, the delay about to be waited). It MAY suspend: a
 *   blocking observer belongs behind `withContext`/`Kap.blocking`, never on
 *   the loop's thread.
 * @param onHeartbeat observer invoked on every beat. Same rule: it MAY
 *   suspend, and blocking IO must not run on the process loop's thread.
 * @param timeSource injectable time source for [ProcessHandle.heartbeatAge].
 */
// The parameter list IS the API (SPEC-5.0 names every one of them); no config object.
@Suppress("LongParameterList")
fun <A> Kap<A>.process(
    name: ProcessName,
    restart: RestartPolicy = RestartPolicy.exponential(),
    heartbeatEvery: HeartbeatInterval = HeartbeatInterval(1.seconds),
    onRestart: suspend (attempt: AttemptIndex, error: Throwable, nextDelay: Delay) -> Unit = { _, _, _ -> },
    onHeartbeat: suspend () -> Unit = {},
    timeSource: TimeSource = TimeSource.Monotonic,
): Process<A> = Process(name, this, restart, heartbeatEvery, onRestart, onHeartbeat, timeSource)
