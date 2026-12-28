# Verification — failsafe-lib/failsafe, dev.failsafe:failsafe:3.3.2

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. A failure recorded through a stale `ClosedState` reopens a half-open breaker (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Racing code re-read in `sources/`. Agent's classic/sc/jmm traces read. `classic` re-run: FAIL, same trace. Contract quoted. #408 read (GET): it reports this race. Code byte-identical on `master`. Explanation and story checked. |
| F2. Time-based breaker: `getFailureCount()` sees a later failure, then `getSuccessCount()` misses the earlier success (agent: BY-DESIGN) | **REAL-BUG** (BUG-JMM-WEAK, medium; models disagree) | Graph re-read. `jmm` re-run: FAIL, same graph. `sc` and `classic` re-run: PASS. AArch64 litmus checked against `herd/README.md`, §B1 and the JDK 17 `aarch64.ad` monitor code: faithful. All herd files re-run. 2 JAM21 control litmus tests plus a JAM21 run without `volint` in `push`: the Never comes from that rule. Javadoc and docs site: no caveat that allows the outcome. Explanation and story written. |
| F3. `Bulkhead`: a `tryAcquirePermit(Duration)` that gives up leaves its waiter queued, and the next release is lost (agent: BUG-SC) | **REAL-BUG** (BUG-SINGLE-THREAD, high) | Re-classified: one thread is enough. New plain JUnit test (no Lincheck, one thread, real JVM): FAIL through the `Bulkhead` API and through `Failsafe.with(bulkhead)`. #393, #395 and #400 read (GET). Code byte-identical on `master`. Explanation and story rewritten for one thread. |

## F1. CircuitBreaker: a failure recorded through a stale `ClosedState` reopens a half-open breaker

**Source.** I re-derived every step from `sources/dev/failsafe/internal/`:
- `CircuitBreakerImpl.recordExecutionFailure` is `state.get().recordFailure(context)` (`CircuitBreakerImpl.java:193`).
  It reads the state with a volatile read and then calls a method on that object.
- `CircuitState.recordFailure` is `synchronized` on the state object (`CircuitState.java:52-56`).
  It calls `stats.recordFailure()`, then `checkThreshold`, then `releasePermit`.
- Nothing checks that the object is still current once its monitor is held.
- `ClosedState.checkThreshold` (`ClosedState.java:46-53`) calls `breaker.open(context)` when its own window holds
  `failureThreshold` failures.
- `transitionTo` (`CircuitBreakerImpl.java:162-179`) compares only the kind of the current state with the target
  (line 164), and then installs a new `OpenState` (line 171).
- With `withFailureThreshold(2)` the closed window is a `CountingCircuitStats` of size 2. A third failure in a full
  window of failures replaces a failure (`setNext`, `CountingCircuitStats.java:116`, `127-128`): `failures` stays 2.
- `OpenState.tryAcquirePermit` with zero delay half-opens at once (`OpenState.java:33-35`).
  The `HalfOpenState` has a fresh window and 2 permits (`HalfOpenState.java:27-29`).
  One failure there is below the threshold of 2 (line 81).

The agent's classic trace (`out/logs/FindingCircuitBreakerStaleClosedStateTest.classic.log`) and my re-run show the
same order of steps:
1. T2 holds `ClosedState#1`'s monitor and is inside `breaker.open`.
2. T1 reads `ClosedState#1` and blocks on its monitor ("lock is already acquired").
3. T2 sets `OpenState#1`, then `tryAcquirePermit` half-opens (`HalfOpenState#1`) and returns `true`.
4. T1 records into `ClosedState#1`'s full window (`setNext(false): 0`). `checkThreshold` calls `breaker.open`, and
   `transitionTo` replaces `HalfOpenState#1` with `OpenState#2`.
5. `getState()` returns `OPEN`.

Every sequential order of the three parallel calls ends `HALF_OPEN`. I checked all three by hand:
- T1's failure first or second: it is the 2nd or 3rd failure while the breaker is closed or open, and
  `tryAcquirePermit` half-opens afterwards.
- T1's failure last: it is the first failure of the half-open state, which is below 2.

This is a plain interleaving on locks and volatile accesses.
No §B1/§B3 shape applies:
- the breaker is created in the test constructor;
- the only static state is the enum switch map, which the warm-up initialises and which is read-only;
- there is no reflection and no JDK-internal racing read.

**Contract.**
- "This class is threadsafe." (`CircuitBreaker.java:48`).
- "In the *half-open* state a configurable number of trial executions will be allowed, after which the circuit
  breaker will transition back to *closed* or *open* depending on how many were successful."
  (`CircuitBreaker.java:29-32`).
- "If a success threshold is not configured, the `failureThreshold` will also be used when the circuit breaker is in
  a HALF_OPEN state to determine whether to transition back to OPEN or CLOSED." (`CircuitBreakerBuilder.java:126-128`).

The breaker leaves HALF_OPEN for OPEN although no trial result has come back.

**Evidence.** `classic` FAIL. Re-run in `out/verify-logs/FindingCircuitBreakerStaleClosedStateTest.classic.log`:
5.7 s, same results table (`getState(): OPEN`, `tryAcquirePermit(): true`) and same trace.
The agent's `sc` and `jmm` also FAIL.

**Upstream.** Known: #408 (open, opened 2026-12-01, no comments), "Circuit breaker leaves its state machine when
executions overlap a state change". It describes this race: "`CircuitBreakerImpl` reads the current state object with
`state.get()` and then calls a method on it. When the breaker moves to another state between the read and the call
[…] the old state object still acts: […] it moves the breaker by results that belong to a state that is gone."
Its case 3 has the same steps. An execution reads the closed state and waits for its monitor while two other failures
open the breaker. It then "records its failure in the old closed state object, which holds the two old failures.
`ClosedState.checkThreshold` calls `breaker.open(context)`".
In #408 the newer state is a re-closed breaker; in F1 it is a half-open one. The effect is the same: the breaker
moves to OPEN on a result that its current state never counted.
The issue's first suggested fix ("`transitionTo` gets the state object that asks, and returns when `state.get()` is
another one") would also cover F1. `master` (ed3f927) has byte-identical `CircuitBreakerImpl`, `CircuitState`,
`ClosedState`, `OpenState` and `HalfOpenState`.

**Severity: high.** The breaker ends in the wrong state. It rejects every execution for another delay, and the trial
permit that `tryAcquirePermit` had just granted counts for nothing: its result goes to an `OpenState`, which ignores
results. A core operation (the state transition, and the `tryAcquirePermit` calls that follow) gives the wrong result.

**Explanation/story.** I checked `explanations/F1.md` and `stories/F1.json`. Every line number matches `sources/`,
and the order of the steps matches the classic trace. I made no changes. `--check-story`: 0 problems.

## F2. Time-based CircuitBreaker: `getSuccessCount()` misses a success recorded before the failure that `getFailureCount()` returned

**Source.**
- `TimedCircuitStats.Stat.successes/failures` are plain `int` fields (`TimedCircuitStats.java:61-63`).
- `recordSuccess`/`recordFailure` update the bucket and `summary` under the stats monitor (`synchronized`, lines
  135-138 and 141-144). They are reached through `CircuitState.recordSuccess/recordFailure`, which also hold the state's
  monitor (`CircuitState.java:52-62`).
- `getFailureCount` (line 153) and `getSuccessCount` (line 164) read `summary.failures`/`summary.successes` without
  any monitor.
- `CircuitBreakerImpl.getFailureCount/getSuccessCount` (`CircuitBreakerImpl.java:79`, `89`) first do two volatile
  reads: `state.get()`, then `CircuitState.stats` (`CircuitState.java:34`, `47`). The scenario writes neither field.
- The count-based twin declares the same counters `volatile` (`CountingCircuitStats.java:30-31`).
- The rate getters of `TimedCircuitStats` are `synchronized` (lines 157, 168).

The jmm graph, in the agent's log and in my re-run (`out/verify-logs/FindingTimedStatsTornReadTest.jmm.log`), matches:
- T1:14 reads `failures = 1`, `rf: T0:95` (line 143);
- T1:28 reads `successes = 0`, `rf: T-1:0`, although T0:39 (`successes = 1`, line 137) is po-before T0:95;
- between them are only T1:22/T1:24, volatile reads that see Init.

Only two threads are involved, so this is not relayed visibility.
The reads are not inside JDK classes, and there is no read-back of the thread's own write.
The writer's stores are ordered (unlock/lock between them). The reader's two plain loads are not.

**Models.**

| File | Model | Result |
|---|---|---|
| `herd/TimedStatsTornRead.litmus` (agent) | Arm, C2 (writer `STR; CASL; CASAL; STR`, reader `LDAR; LDAR; LDR; LDAR; LDAR; LDR`) | **Sometimes** (4 of 12) |
| `herd/TimedStatsTornRead.x86-litmus` (agent) | x86-TSO | Never |
| `herd/TimedStatsTornRead.java.litmus` (agent) | JAM21 | **Never** |
| `herd/TimedStatsTornReadOneVolatile.java.litmus` (agent control: one volatile read per getter) | JAM21 | Sometimes |
| `herd/verify/TimedStatsTornReadNoTrailingVolatile.java.litmus` (new: drops only the last volatile read) | JAM21 | Sometimes |
| `herd/verify/TimedStatsTornReadSplitPair.java.litmus` (new: same reads, the second getter's plain load moved between its two volatile reads) | JAM21 | Sometimes |
| `herd/TimedStatsTornRead.java.litmus` under `herd/verify/jam21-push-without-volint.cat` (new: `let push = spush` instead of `spush \| volint`) | JAM21 without `volint` in `push` | Sometimes |

The AArch64 file is faithful.
- JDK 17's C2 `aarch64_enc_fast_lock` uses `cmpxchg(... /*acquire*/ true, /*release*/ true ...)`, which is `CASAL`
  with LSE. `aarch64_enc_fast_unlock` uses `/*acquire*/ false, /*release*/ true`, which is `CASL`. I checked both in
  openjdk/jdk17u `aarch64.ad`.
- Biased locking is off by default on JDK 17.
- Volatile loads are `LDAR` (`herd/README.md`).
- No escaping object is allocated between the two stores, so §B1's `DMB ISHST` does not apply. It would only order
  the writer more, and `[L];po;[A]` already orders the writer.
- One monitor location stands in for the two nested monitors. That changes nothing, because any release followed by
  an acquire is ordered.
- The outcome rests on the reader alone: `LDAR` does not order the earlier `LDR failures` before the later
  `LDR successes`.
- The `summary` load is an address dependency after the `LDAR`, so leaving it out changes nothing.

The interpreter and C1 emit a full `membar` before each volatile load on AArch64 (JDK-8179954, in
`templateTable_aarch64.cpp` and `c1_LIRGenerator_aarch64.cpp`, `volatile_field_load`), which forbids the outcome.
So it needs a C2-compiled reader.

JAM21's Never comes from its push rule for volatile accesses that are followed by another volatile access.
`volint = [V];po;[V]` puts the reader's third volatile read (`state` in `getSuccessCount`) into `domain(push)`.
`pushto` must then order it against the writer's CAS read, consistently with `po;rf;po` through the plain `f`
accesses. That forces the CAS before it, and `pushto;push;[acq];po` orders the writer's `s` store before the reader's
`s` load.
Each control breaks one link, and each gives Sometimes:
- no volatile access after that read;
- the plain load placed before the read's volatile successor;
- `volint` removed from `push`.

This is the case of addendum §B1: JAM21 Never only by that rule, Arm Sometimes, x86 Never. The hardware model
decides, and the outcome can happen on Arm.

**Evidence.** In `out/verify-logs/`:
- `jmm` FAIL (`FindingTimedStatsTornReadTest.jmm.log`, 4.1 s, `getFailureCount(): 1`, `getSuccessCount(): 0`);
- `sc` PASS (3.8 s);
- `classic` PASS (14.2 s; the agent had not run it).

Arm model *Sometimes* for C2's instructions. Not reproducible on x86 (TSO keeps load order). No jcstress: this is not
store buffering.

**Contract.** The agent called it BY-DESIGN because these are "statistics". The documentation does not say so.
- "This class is threadsafe." (`CircuitBreaker.java:48`).
- `getFailureCount`: "Returns the number of failures recorded in the current state when the state is CLOSED or
  HALF_OPEN." (`CircuitBreaker.java:172`).
- `getSuccessCount`: "Returns the number of successes recorded in the current state when the state is CLOSED or
  HALF_OPEN." (`CircuitBreaker.java:193`).
- The only qualification is "For time based thresholds, the number of failures may vary within the failure
  thresholding period" (lines 176-177). That is the sliding window dropping old buckets, not a stale or approximate
  value.
- The docs site (failsafe-lib/failsafe.dev `circuit-breaker.md:115`, https://failsafe.dev/circuit-breaker/#metrics)
  says only "CircuitBreaker can provide metrics for the current state that the breaker is in, including execution
  count, success count, failure count…".
- I searched `sources/` for "approximat", "best effort", "eventually", "stale", "snapshot" and "consisten": no hits.

No order of the four calls gives `getSuccessCount() = 0` after `getFailureCount() = 1`. The success was recorded
before that failure, so `getSuccessCount` returns a wrong count of the current state. Nothing in the documentation
allows a transiently wrong count, and the volatile counters of `CountingCircuitStats` show the intended visibility.
By the brief's rule this is a REAL-BUG with `"models_disagree": true`.
The breaker's own decisions are not affected: `checkThreshold` reads the counters under the state's monitor after the
recording thread's own update.

**Upstream.** Not found. I searched the issues for TimedCircuitStats, getFailureCount, getSuccessCount, volatile and
visibility. #390 and #409 touch `TimedCircuitStats` but not visibility. The fields are still plain on `master`
(byte-identical).

**Severity: medium.** A status method (`getSuccessCount`, and `getFailureCount` in the mirror case) is wrong for a
while. Thresholds and transitions are unaffected.

**Explanation/story.** The agent wrote none (it had classed F2 BY-DESIGN). I wrote `explanations/F2.md` and
`stories/F2.json`. `--check-story`: 0 problems.

## F3. Bulkhead: a `tryAcquirePermit(Duration)` that gives up leaves its waiter queued, and the next `releasePermit` hands the permit to it

**Source.**
- With no free permit, `acquirePermitAsync` returns `futures.add()` (`BulkheadImpl.java:88-95`).
- `FutureLinkedList.add` removes a node only from the future's `whenComplete` (`FutureLinkedList.java:42-45`).
- `tryAcquirePermit(Duration)` waits with `future.get(maxWaitTime)` (`BulkheadImpl.java:77`). On `TimeoutException` it
  returns `false` (lines 79-80) and neither completes nor cancels the future.
- `releasePermit` (lines 98-107) increments `permits`, polls the first future (the abandoned one), decrements `permits`
  again and completes the future. Nobody waits on it.
- `BulkheadExecutor.preExecute` calls `tryAcquirePermit(maxWaitTime)` for every execution (`BulkheadExecutor.java:50`).
  On rejection, neither `onSuccess` nor `onFailure` runs; they hold the only `releasePermit` calls (lines 95 and 100).
- `maxWaitTime` defaults to `Duration.ZERO` (`BulkheadConfig.java:32`).

**Class: BUG-SINGLE-THREAD**, not BUG-SC. The sequence needs one thread:
`tryAcquirePermit()` → true, `tryAcquirePermit(ZERO)` → false, `releasePermit()`, `tryAcquirePermit()` → false.
The agent's own test says the defect is sequential, and its explicit `PermitCounterSpec` is needed only because the
default specification (the class itself) has the defect.
I re-ran it without concurrency and without Lincheck: `tests/VerifyBulkheadSingleThreadTest.kt`, a plain JUnit
test on one thread on the real JVM.
- `sequential`: FAIL, `tryAcquirePermit()=true tryAcquirePermit(ZERO)=false releasePermit() then tryAcquirePermit() x3
  = [false, false, false]` (`out/verify-logs/VerifyBulkheadSingleThreadTest.sequential.log`).
- `executor` (`Bulkhead.builder(1).withMaxWaitTime(ZERO)`, `Failsafe.with(bulkhead).run {}`): FAIL. With the permit
  held, `run` is rejected with `BulkheadFullException`, as it should be. After `releasePermit()`, three more `run`
  calls all throw `BulkheadFullException` (`out/verify-logs/VerifyBulkheadSingleThreadTest.executor.log`).

The agent's Lincheck tests (classic/sc/jmm FAIL) show the same loss with a concurrent caller.
I checked the agent's `PermitCounterSpec` on the single-threaded prefix: it returns the documented results. No
checker artefact is involved.

**Contract.**
- "A bulkhead allows you to restrict concurrent executions as a way of preventing system overload."
  (`Bulkhead.java:23`).
- "This class is threadsafe." (line 25).
- `releasePermit`: "Releases a permit to execute." (line 115).
- `tryAcquirePermit(Duration)`: "Tries to acquire a permit … waiting up to the `maxWaitTime` until they are available"
  (lines 104-105).

A permit given back by its holder is never available again.

**Upstream.** Known and not fixed.
- #393 (open, opened 2025-03-23 by Techdaan), "Bulkhead(Executor) does not always release permits". The same root
  cause: the future stays in the `FutureLinkedList` and "over time new permits cannot be issued".
- PR #395 (open, opened 2025-08-29, not merged), "Fix bulkhead race condition", says it fixes #393.
- PR #400 ("fix(bulkhead): release permits granted to abandoned waiters", "Fixes #393") was closed on 2026-08-29
  without merge.
- `master` (ed3f927) `BulkheadImpl` and `FutureLinkedList` are byte-identical to 3.3.2. No newer release than 3.3.2
  (tags).

**Severity: high.** A resource leaks: each acquisition that gives up loses one permit for good. With
`maxConcurrency` 1, every later `tryAcquirePermit` returns false and every later execution fails with
`BulkheadFullException`, as the reproducer shows. By reading the code, a later `acquirePermit()` with no timeout would
block forever.

**Explanation/story.** I rewrote `explanations/F3.md` and `stories/F3.json` for the one-thread sequence that the
re-run shows. All line numbers are re-checked. `--check-story`: 0 problems.

## Runs made

I made 7 `hunt-*` calls, all with `HUNT_LOG_DIR=repos/failsafe/out/verify-logs`. No jcstress.

| Call | Result |
|---|---|
| `hunt-compile repos/failsafe repos/failsafe/tests/VerifyBulkheadSingleThreadTest.kt` | compiled 1 file |
| `hunt-run … VerifyBulkheadSingleThreadTest sequential 120` | FAIL (0.5 s) |
| `hunt-run … VerifyBulkheadSingleThreadTest executor 120` | FAIL (0.2 s) |
| `hunt-run … FindingCircuitBreakerStaleClosedStateTest classic 120` | FAIL (5.7 s) |
| `hunt-run … FindingTimedStatsTornReadTest jmm 120` | FAIL (4.1 s) |
| `hunt-run … FindingTimedStatsTornReadTest sc 120` | PASS (3.8 s) |
| `hunt-run … FindingTimedStatsTornReadTest classic 120` | PASS (14.2 s) |

herd7 (free):
- `bin/hunt-herd` on the agent's three AArch64/JAM21 files and on the two new JAM21 controls;
- `herd7 -model x86tso-mixed.cat` on the agent's x86 file;
- `herd7 -model herd/verify/jam21-push-without-volint.cat -I herd/jam` on the agent's JAM21 file.

The results are in the F2 table.
