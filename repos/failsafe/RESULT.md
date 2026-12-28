# failsafe-lib/failsafe — dev.failsafe:failsafe:3.3.2

JDK 17. 3.3.2 (jar built 2023-06-24; newest tag `failsafe-parent-3.3.2`) is the latest release; the classes tested here are unchanged on `master`
(byte-identical to `master` on 2026-12-08: `CircuitBreakerImpl`, `CircuitState`, `ClosedState`, `OpenState`,
`HalfOpenState`, `CountingCircuitStats`, `TimedCircuitStats`, `BulkheadImpl`, `FutureLinkedList`).
11 of the 18 `hunt-*` calls were used (1 fetch, 2 compiles, 8 `hunt-run-class` runs); no jcstress run.

## Scope
Failsafe's three stateful policies, the only shared mutable structures of the library.
All three are documented "This class is threadsafe." (`CircuitBreaker.java:48`, `Bulkhead.java:25`,
`RateLimiter.java:61`), and the maintainer states that "CircuitBreaker and all policies are threadsafe to _use_ in
executions" (issue #200). Their builders are documented as not thread-safe and are only used in the constructors.

- `dev.failsafe.internal.CircuitBreakerImpl` with `ClosedState` / `OpenState` / `HalfOpenState`: an
  `AtomicReference` to the current state object, per-state `synchronized` recording, an `AtomicInteger` of half-open
  permits. Tested in both thresholding modes:
  count based (`CountingCircuitStats`: volatile counters, a `BitSet` under the stats monitor) and
  time based (`TimedCircuitStats`: the counters are **plain** `int` fields written under the stats monitor and read
  by `getFailureCount`/`getSuccessCount`/`getExecutionCount` without it — the only plain cross-thread fields of the
  three policies, GUIDE §3a item 2).
  Operations are the calls `CircuitBreakerExecutor` makes (`tryAcquirePermit`, `recordSuccess`, `recordFailure`)
  and `getState`; the time-based test adds the two count getters.
- `dev.failsafe.internal.BulkheadImpl` (+ `internal.util.FutureLinkedList`): a `synchronized` permit counter and a
  list of waiting futures; `tryAcquirePermit()`, `tryAcquirePermit(Duration.ZERO)` (the default `maxWaitTime`, the
  call `BulkheadExecutor.preExecute` makes), `releasePermit()`.
- `dev.failsafe.internal.RateLimiterImpl` with `BurstyRateLimiterStats` and `SmoothRateLimiterStats` (both fully
  `synchronized`): the non-waiting `tryAcquirePermits(n)`, with a hand-moved stopwatch injected through the
  package-private `RateLimiterImpl(RateLimiterConfig, Stopwatch)` constructor.

Left out: the waiting variants (`acquirePermit*`, `tryAcquirePermit(Duration)` with a positive wait: they sleep or
block), `reservePermits` (returns a wait time), explicit `open()/close()/halfOpen()` in the random tests (they are in
the warm-up only), `getRemainingDelay`/rates (time- and statistics-valued),
`RetryPolicy`/`Fallback`/`Timeout` (immutable configuration; their executors and `FailsafeFuture`, `ExecutionImpl`,
`DelegatingScheduler` need thread pools and schedulers), and the `Execution` standalone API.
No copy of a structure tested in the first run is in this library.

Clocks: inside an execution Lincheck answers `System.nanoTime()` and `System.currentTimeMillis()` with the constant
1337 (seen in the traces). The circuit-breaker tests depend on time only through `OpenState`
(`nanoTime() - startTime >= delay`, both read inside the execution: zero delay is always over, one minute never) and
through `TimedCircuitStats` buckets (one-hour window: no bucket moves), so their results do not depend on the clock.

## Results
Random tests: 8 scenarios × up to 1000 executions, 2 threads × 2 operations, 1 or 2 before (as noted), 1 after,
no minimization. Custom scenarios: up to 10 000 executions. Timeout 120 s per checker; every run ended in 9–34 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| CircuitBreakerTest | dev.failsafe.internal.CircuitBreakerImpl (count based, threshold 2 of 2, zero delay) | tryAcquirePermit, recordSuccess, recordFailure, getState; 2 before | not run | not run | PASS | NO-FINDING (the random scenarios missed F1) |
| FindingCircuitBreakerStaleClosedStateTest | dev.failsafe.internal.CircuitBreakerImpl (same config) | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F1) |
| CircuitBreakerTimedStatsTest | dev.failsafe.internal.CircuitBreakerImpl (time based: 3 failures in 1 h; TimedCircuitStats) | custom scenario + tryAcquirePermit, recordSuccess, recordFailure, getState, getFailureCount, getSuccessCount | not run | PASS | FAIL (custom scenario) | BY-DESIGN (F2) |
| FindingTimedStatsTornReadTest | dev.failsafe.internal.TimedCircuitStats via CircuitBreaker | custom scenario | not run | PASS | FAIL | BY-DESIGN (F2) |
| BulkheadTest | dev.failsafe.internal.BulkheadImpl (maxConcurrency 2) | tryAcquirePermit, tryAcquirePermit(ZERO), releasePermit; 2 before | FAIL | FAIL | FAIL | BUG-SC (F3, the same defect seen through the default specification) |
| FindingBulkheadAbandonedWaiterTest | dev.failsafe.internal.BulkheadImpl (maxConcurrency 1) | custom scenario, explicit permit-counter specification | FAIL | FAIL | FAIL | BUG-SC (F3) |
| RateLimiterTest (removed) | dev.failsafe.internal.RateLimiterImpl (bursty + smooth, real stopwatch) | burstyTryAcquire(n), smoothTryAcquire(n) | FAIL | FAIL | FAIL | WRONG-TEST (clock, see Notes) |
| dev.failsafe.internal.RateLimiterManualClockTest | dev.failsafe.internal.RateLimiterImpl (BurstyRateLimiterStats 2 per 10 s, SmoothRateLimiterStats 1 per 10 s) | burstyTryAcquire(n), smoothTryAcquire(n), advance (5 s) | not run | not run | PASS | NO-FINDING |

## Findings

### F1. A failure recorded through a stale `ClosedState` reopens a half-open breaker — BUG-SC
- Test: `tests/FindingCircuitBreakerStaleClosedStateTest.kt`, logs:
  `out/logs/FindingCircuitBreakerStaleClosedStateTest.{classic,sc,jmm}.log`; `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (count based, `withFailureThreshold(2)`, `withDelay(Duration.ZERO)`; half-open capacity 2):

  | Thread 1 | Thread 2 |
  |---|---|
  | recordFailure(): void | |
  | recordFailure(): void | recordFailure(): void |
  | | tryAcquirePermit(): true |
  | getState(): OPEN | |

  Every order of the three parallel calls ends `HALF_OPEN`: thread 1's failure is the 2nd or 3rd failure of the
  closed breaker before `tryAcquirePermit` half-opens it, or the 1st failure of the half-open breaker (below its
  threshold of 2, `HalfOpenState.java:81`).
- Explanation (classic trace): `recordExecutionFailure` reads the state object (`state.get()`, volatile,
  `CircuitBreakerImpl.java:193`) and only then enters that object's monitor (`CircuitState.java:52`). Thread 2 holds
  the monitor of the closed state C1 while it records the second failure and opens the breaker
  (`ClosedState.java:48-53`, `CircuitBreakerImpl.java:162-171`); thread 1, which has read C1, waits for that monitor.
  Thread 2's `tryAcquirePermit` then half-opens the breaker (`OpenState.java:33-35`, new `HalfOpenState` with an
  empty window, `HalfOpenState.java:27-29`). Thread 1 enters C1, records its failure in C1's full window (still 2
  failures, `CountingCircuitStats.java:116-128`) and C1's `checkThreshold` calls `breaker.open`; `transitionTo`
  compares only the kind of the current state (`CircuitBreakerImpl.java:164`), so `HALF_OPEN` becomes `OPEN`.
  A plain interleaving on locks and volatile accesses: no memory-model effect.
- Contract: "This class is threadsafe." (`CircuitBreaker.java:48`); "In the half-open state a configurable number of
  trial executions will be allowed, after which the circuit breaker will transition back to closed or open
  depending on how many were successful." (`CircuitBreaker.java:29-32`); without a success threshold the failure
  threshold "will also be used when the circuit breaker is in a HALF_OPEN state" (`CircuitBreakerBuilder.java:126-128`).
- Hardware: not needed (interleaving bug, found by the classic checker).
- Upstream: known. Issue #408 (open, 2026-12-01) reports the same root cause — a state object that is no longer
  current still records results and moves the breaker — with four cases; its case 3 (a stale `ClosedState` opens a
  newer closed state after the breaker re-closed) is the closest to this one, which reopens a newer half-open state.
  Code unchanged on `master`.
- Confidence: high that the behaviour is real and contradicts the documented state machine. The window is between
  thread 1's `state.get()` and its `transitionTo`; the open → half-open step fits in it with a zero (or very short)
  delay or an explicit `halfOpen()`; with the default one-minute delay the late recorder would have to stall that long.

### F2. Time-based breaker: `getFailureCount()` sees a later failure, then `getSuccessCount()` misses the earlier success — BY-DESIGN
- Test: `tests/FindingTimedStatsTornReadTest.kt`, logs: `out/logs/FindingTimedStatsTornReadTest.{sc,jmm}.log`
  (first seen as the custom scenario of `CircuitBreakerTimedStatsTest`, `out/logs/CircuitBreakerTimedStatsTest.jmm.log`).
- Scenario and results (`withFailureThreshold(3, Duration.ofHours(1))`, stays closed):

  | Thread 1 | Thread 2 |
  |---|---|
  | recordSuccess(): void | getFailureCount(): 1 |
  | recordFailure(): void | getSuccessCount(): 0 |

- Explanation (jmm graph): `TimedCircuitStats.Stat.successes/failures` are plain `int`s (`TimedCircuitStats.java:61-63`), written by the `synchronized` `recordSuccess`/`recordFailure` (lines 135-144; T0:39 `successes=1`,
  T0:95 `failures=1`) and read without the monitor by `getFailureCount` (line 153, T1:14 reads 1, `rf: T0:95`) and
  `getSuccessCount` (line 164, T1:28 reads 0, `rf: T-1:0`). Between the two reads there are only volatile reads of
  `AtomicReference.value` and `CircuitState.stats` that no thread writes during the scenario, so nothing orders the
  reader's two plain loads: message passing with an unsynchronized reader. `sc` passes.
- Models: `herd/TimedStatsTornRead.litmus` (AArch64; writer `STR; CASL; CASAL; STR`, reader
  `LDAR; LDAR; LDR; LDAR; LDAR; LDR`): **Sometimes**. `herd/TimedStatsTornRead.java.litmus` (JAM21): **Never**, because
  JAM21 treats the two volatile reads in a row as a fence (addendum B1); with one volatile read in between
  (`herd/TimedStatsTornReadOneVolatile.java.litmus`) JAM21 answers Sometimes. `herd/TimedStatsTornRead.x86-litmus`
  (x86-TSO): Never. Models disagree; on the hardware models the outcome is possible on Arm, impossible on x86.
- Contract: the getters promise "the number of failures [successes] recorded in the current state"
  (`CircuitBreaker.java:171-180`, `192-199`) and nothing about a consistent snapshot across two calls; they are
  statistics (addendum B4). The breaker's own decisions read the counters under the state's monitor, after the
  recording thread's own update, so thresholds are not affected. Worth reporting as an inconsistency only:
  the count-based twin `CountingCircuitStats` declares the same counters `volatile` (`CountingCircuitStats.java:28-31`).
- Hardware: Arm only (load-load reordering of the reader); no jcstress run (not store buffering).
- Upstream: not found (issues #390 and PR #409 touch `TimedCircuitStats`, not visibility); fields still plain on `master`.
- Confidence: high that the outcome is allowed by the JLS and the Arm model; it is by design under this hunt's rules.

### F3. `Bulkhead`: a `tryAcquirePermit(Duration)` that gives up leaves its waiter queued and the next release is lost — BUG-SC
- Tests: `tests/FindingBulkheadAbandonedWaiterTest.kt` (explicit specification `PermitCounterSpec` in the same file),
  logs `out/logs/FindingBulkheadAbandonedWaiterTest.{classic,sc,jmm}.log`; also `tests/BulkheadTest.kt`,
  `out/logs/BulkheadTest.{classic,sc,jmm}.log`; `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (`Bulkhead.of(1)`):

  | Thread 1 | Thread 2 |
  |---|---|
  | tryAcquirePermit(): true | |
  | tryAcquirePermitZeroWait(): false | |
  | releasePermit(): void | tryAcquirePermit(): false |
  | tryAcquirePermit(): false | |

  The permit released by thread 1 must go to thread 2 or to the last call.
- Explanation: when no permit is free, `tryAcquirePermit(Duration)` queues a future (`BulkheadImpl.java:88-95`,
  `FutureLinkedList.java:42-54`; the list removes a future only when it completes, line 45) and waits on it
  (`BulkheadImpl.java:77`); on `TimeoutException` it returns `false` (lines 79-80) and leaves the future queued.
  `releasePermit` gives the permit to the first queued future (lines 99-104): the abandoned one, completed with
  nobody waiting, and `permits` stays 0. The defect is sequential: the default sequential specification (the class
  itself) has it too, so the finding test states the documented permit-counter behaviour as an explicit
  specification. `BulkheadTest` (default specification) fails for the same reason from the other side: a concurrent
  zero-time wait, queued before thread 1's abandoned waiter, gets the released permit, which no sequential order of
  the leaking implementation can produce (with a non-leaking counter the result is linearizable).
- Contract: "This class is threadsafe." (`Bulkhead.java:25`), a bulkhead restricts concurrent executions to
  `maxConcurrency`; `releasePermit` "Releases a permit to execute." (`Bulkhead.java:115`). Each timed-out
  `BulkheadExecutor.preExecute` (`BulkheadExecutor.java:50`) loses one permit for good.
- Hardware: not needed (sequential).
- Upstream: known. Issue #393 (open since 2025-03-23, "Bulkhead(Executor) does not always release permits"),
  PR #395 (open) and PR #400 (closed without merge, 2026-08-29) fix it; `master` is unchanged.
- Confidence: high.

## Tool gaps and limitations met
- `System.nanoTime()` / `System.currentTimeMillis()` are the constant 1337 inside executions, but real in the test
  constructor (which Lincheck runs before tracking): a time source read on both sides gave a negative elapsed time
  inside executions (`stopwatch.elapsedNanos(): -12116663110432` in `out/logs/RateLimiterTest.classic.log`).
  Known behaviour (noted by the rocketmq and dubbo agents); fixed in the test with a manual stopwatch.
- `[WARN] Failed to get object field offset for field arg$1/arg$2` for the `whenComplete` lambda of
  `FutureLinkedList.add` (hidden lambda class, defect L16); it did not disturb the `sc`/`jmm` runs, which reached the
  same verdict as `classic`.
- JAM21's volatile-read pair rule (addendum B1) made the JAM21 litmus of F2 answer Never where the Arm model answers
  Sometimes.

## Notes
- WRONG-TEST, fixed: `RateLimiterTest` used the limiters' real stopwatch (`RateLimiterStats.Stopwatch`, started in
  the constructor); with the 1337 clock stub inside executions the smooth limiter refused even its first permit
  under all three checkers. Replaced by `dev.failsafe.internal.RateLimiterManualClockTest`; the old file is deleted,
  its logs are kept.
- Every test class runs a warm-up (`tests/FailsafeWarmUp.kt`, or the companion of `RateLimiterManualClockTest`) before
  Lincheck starts, so that class initialisers (the enum switch map of `CircuitBreakerImpl`, `Durations`, `BitSet`,
  `CompletableFuture`) do not first run inside an execution.
- `CircuitBreakerTest` passing `jmm` with random scenarios is consistent with F1: none of the 8 random scenarios had
  the shape F1 needs (two failures while the third call half-opens). `sc`/`classic` were not run for it.
- Related upstream issue #391 (open): `HalfOpenState.releasePermit` adds permits for executions that got in while the
  breaker was closed (case 1 of #408); not tested here (needs `withSuccessThreshold` and a longer scenario).
