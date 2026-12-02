# Built with KAP: agent-brain

[agent-brain](https://github.com/damian-rafael-lattenero/agent-brain) is the
reference production consumer of KAP: a Kotlin service that indexes documents,
serves hybrid retrieval, extracts and reconciles durable memories, and records
its own evals. It is not a demo — every operator command, worker cycle and HTTP
request below runs against the owner's live data.

## What KAP carries

| Concern | KAP value | Evidence in agent-brain |
|---|---|---|
| Resource graph | `Resource.zip` / `bracket` | database, HTTP clients, providers and the HTTP engine release in reverse order on success, failure and cancellation |
| Supervised cycles | `Process`, `RestartPolicy` | the bus tailer, memory worker and correction worker restart under one process scope |
| Cadence as policy | `Schedule` | quiet-window drains and worker intervals are values, not `while` counters |
| Provider resilience | `timeoutAsFailure`, `retry`, `withCircuitBreaker` | one embedding pipeline shared by indexing, memory and evals |
| Backpressured streams | `KapStream`, `Backpressure` | the file tailer is a cold polling source with exact backpressure and a resumable byte floor |
| Typed builders | `@KapTypeSafe` / `kap(...)` | readiness checks, status surfaces and multi-source reads |
| Observable state | `Behavior`, `Ref` / `SyncCell`, `Meter` | worker counters and live process state without a second monitoring system |
| File-effect laws | `kap-fs` | atomic offsets and heartbeats on the bus and worker edges |
| Error channel | `kap-arrow` / `Raise` | validation and extraction boundaries keep ordinary failures as values |

## The production changes that came from the dogfooding

The 2026-12 evidence pass did not add a KAP abstraction for its own sake. It
used the existing operators to fix two real consumer failures:

1. **A near-duplicate contradiction was merged into the stale row before the
   verdict judge saw it.** agent-brain now inserts candidate rows provisionally,
   reconciles the full `[0.80, 1.0]` similarity band against the existing
   `VerdictJudge`, and keeps a durable pending queue when the chat provider is
   down. The old row is invalidated, not deleted; retrieval serves the update.
2. **The HTTP engine had no Resource release.** agent-brain now acquires the
   Ktor engine with `start(wait = false)`, releases it with bounded grace and
   timeout, and registers a JVM shutdown hook for SIGTERM. A loopback test
   proves acquisition answers `/health` and release frees the port.

## Receipts, not adjectives

- The KAP JVM suite for `kap-core`, `kap-resilience`, `kap-stream`,
  `kap-arrow`, `kap-fs`, `kap-ksp`, `kap-ktor`, `kap-micrometer`,
  `kap-detekt-rules` and `kap-kotest` is green.
- agent-brain's full JVM suite is green after the changes.
- The production-retrieval ground truth passed a **41/41** audit: every expected
  document exists and owns its needles.
- Three policy-lane runs measured target recall **13, 15, 14** of 41; evidence
  support@5 was **27, 26, 26** of 41. The gate stays 0.6 because the canonical
  target metric has not reached it; that is a recorded blocker, not a relaxed
  threshold.
- Reranking, wider candidate depth and broad lexical OR were measured and
  rejected because all three lowered canonical target recall.
- Memory ability suites pass separately: multi-session **3/3**, temporal **2/2**,
  abstention **2/2**. Abstention has its own metric, so an empty result is never
  mistaken for a pass.

## Why this is the useful kind of reference

The value is not a screenshot of a green pipeline. It is the pair of things a
library buyer can check:

- the runtime contract — cancellation, backpressure, lifecycle, errors as
  values — is exercised by code that has to serve real data;
- the measurements include the negative results, so the abstraction is not
  defended by success stories alone.

KAP's claim is that composition, laws and typed effects reduce the number of
states a production service can enter. agent-brain is the place where that
claim pays rent.
