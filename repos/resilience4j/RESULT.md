# resilience4j/resilience4j — io.github.resilience4j:resilience4j-{core,circularbuffer,ratelimiter,circuitbreaker,bulkhead}:2.4.0

JDK 17. 2.4.0 (2026-03-14) is the latest release.
The run was cut short by the coordinator because of machine contention:
the table says exactly which runs happened, several planned runs are "not run".

## Scope
Chosen, most relaxed-memory-relevant first:

- `core.EventProcessor` — the event publisher behind CircuitBreaker, RateLimiter and Bulkhead.
  The only plain field I found in the five modules that is written under a lock and read with no synchronization
  at all (`consumerRegistered`, the "has consumers" flag). → F1.
- `circularbuffer.ConcurrentEvictingQueue` — plain ring-buffer fields under a `StampedLock` with optimistic reads.
  "This class IS thread-safe, and does NOT accept null elements."
- `core.metrics.LockFreeFixedSizeSlidingWindowMetrics`, `LockFreeSlidingTimeWindowMetrics` — lock-free lists built from
  volatile fields and `VarHandle` CAS (cannot differ between sc and jmm, but new code from 2024). → F3, F4.
  `CircuitBreakerConfig.SlidingWindowSynchronizationStrategy.LOCK_FREE`:
  "This option is preferable in cases of high concurrency".
- `ratelimiter.internal.AtomicRateLimiter` — `AtomicReference` to an immutable state.
  "A RateLimiter instance is thread-safe can be used to decorate multiple requests." → F2.
- Written and compiled but not run: `FixedSizeSlidingWindowMetrics`, `SlidingTimeWindowMetrics` (ReentrantLock),
  `SemaphoreBulkhead` without events (a Semaphore wrapper),
  `CircuitBreakerStateMachine` (CLOSED accounting and the CLOSED → OPEN transition only).

Left out:

- `ConcurrentEvictingQueue.iterator()` and everything built on it (`toStream`):
  "This iterator implementation NOT allow removes and co-modifications."
- `RateLimiter.Metrics` getters ("Estimates count of available permissions"), `getNumberOfNotPermittedCalls` (LongAdder).
- `SemaphoreBasedRateLimiter`, `FixedThreadPoolBulkhead` — own scheduler / thread pool.
- `InMemoryRegistryStore` — a thin `ConcurrentHashMap` wrapper.
- CircuitBreaker explicit transitions, HALF_OPEN records and `getState()` in parallel:
  the state machine swaps its state object after the one-shot `AtomicBoolean` guard,
  and the code comments accept records landing in the previous state
  ("the onError event should still be recorded, even if it happened after the state transition",
  `CircuitBreakerStateMachine.java:758-760`), so a linearizability test of those would fail by design.

## Results
Options: 2 threads × 2 operations, 1 before, 1 after unless noted;
`N×M` = N random scenarios × up to M executions each. Custom scenarios run up to 10 000 executions.
"checker error" = the event-structure checker threw internally, so the FAIL is not a verdict on the library.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingEventProcessorFlagTest | io.github.resilience4j.core.EventProcessor | custom scenario | PASS | PASS | FAIL | BUG-JMM-WEAK (F1) |
| FindingBulkheadEventFlagTest | io.github.resilience4j.bulkhead.internal.SemaphoreBulkhead | F1 through the Bulkhead API, custom scenario | PASS | PASS | FAIL (checker error) | TOOL-GAP (G2); `scWithoutWarmUp`: FAIL (checker error, G3) |
| EventProcessorTest | io.github.resilience4j.core.EventProcessor | onEvent, registerConsumer, hasConsumers, publish | not run | TIMEOUT (30×3000, 280 s) | TIMEOUT (30×3000, 280 s) | inconclusive; the reduced 12×1000 version was not run |
| FindingRateLimiterConfigLostUpdateTest | io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter | custom scenario | PASS (false negative, G1) | FAIL (checker error, G2) | not run | BUG-SC (F2), shown by jcstress only |
| AtomicRateLimiterTest | io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter | acquirePermission, reservePermission, drainPermissions, nextCycle | not run | no verdict (checker error caused by the test, run stopped) | not run | WRONG-TEST, not fixed (Notes) |
| FindingLockFreeCountWindowOfOneTest | io.github.resilience4j.core.metrics.LockFreeFixedSizeSlidingWindowMetrics (window 1) | custom single-thread scenario | FAIL | FAIL | FAIL | BUG-SC, sequential (F3); `publicApiReproducer`: PASS = NPE thrown |
| LockFreeFixedSizeSlidingWindowMetricsTest | io.github.resilience4j.core.metrics.LockFreeFixedSizeSlidingWindowMetrics (window 2) | record, getSnapshot | PASS (15×2000) | FAIL (checker error, G2) | FAIL (checker error, G2) | NO-FINDING (classic only); sc/jmm TOOL-GAP |
| LockFreeSlidingTimeWindowMetricsTest | io.github.resilience4j.core.metrics.LockFreeSlidingTimeWindowMetrics (window 2 s) | record, getSnapshot, advanceOneSecond | FAIL (15×2000) | FAIL (checker error, G2) | not run | BUG-SC candidate (F4), known upstream; sc TOOL-GAP |
| ConcurrentEvictingQueueTest | io.github.resilience4j.circularbuffer.ConcurrentEvictingQueue (capacity 2) | offer, poll, peek, size, clear, toArray; 2 before | not run | PASS (30×3000: 407 s; 15×1500: 127 s) | TIMEOUT (30×3000, 420 s); not run at 15×1500 | NO-FINDING under sc; jmm inconclusive |
| FixedSizeSlidingWindowMetricsTest | io.github.resilience4j.core.metrics.FixedSizeSlidingWindowMetrics | record, getSnapshot | not run | not run | not run | — |
| SlidingTimeWindowMetricsTest | io.github.resilience4j.core.metrics.SlidingTimeWindowMetrics | record, getSnapshot, advanceOneSecond | not run | not run | not run | — |
| SemaphoreBulkheadTest | io.github.resilience4j.bulkhead.internal.SemaphoreBulkhead | tryAcquirePermission, releasePermission, onComplete, availableConcurrentCalls | not run | not run | not run | — |
| CircuitBreakerStateMachineTest | io.github.resilience4j.circuitbreaker.internal.CircuitBreakerStateMachine | tryAcquirePermission, onSuccess, onError | not run | not run | not run | — (sc/jmm would hit G2) |
| ToolGapClassicUpdateAndGetTest | java.util.concurrent.atomic.AtomicReference (get + updateAndGet) | custom scenario | PASS (wrong) | FAIL (correct) | not run | TOOL-GAP (G1) |
| ToolGapClassicSetControlTest | java.util.concurrent.atomic.AtomicReference (get + set) | custom scenario | FAIL (correct) | not run | not run | control for G1 |
| ToolGapJdkAllocatedValueTest | field holding `java.time.Duration.ofSeconds(..)` | custom scenario | PASS | FAIL (checker error) | not run | TOOL-GAP (G2) |
| ToolGapClonedArrayValueTest | field holding `array.clone()` | custom scenario | not run | FAIL (checker error) | not run | TOOL-GAP (G2) |
| ToolGapEnumValuesTest | `SomeEnum.values()[i]` | custom scenario | PASS | FAIL (checker error) | not run | TOOL-GAP (G3) |

jcstress (`jcstress/RateLimiterConfigLostUpdate.java`, x86-64, 2 CPUs, `-m quick`): lost update observed, see F2.

## Findings

### F1. `EventProcessor.hasConsumers()` may turn back to `false`: an event is dropped after an earlier one was delivered — BUG-JMM-WEAK
- Test: `tests/FindingEventProcessorFlagTest.kt`, log: `out/logs/FindingEventProcessorFlagTest.jmm.log`
  (classic PASS, sc PASS, jmm FAIL).
- Scenario and results (`publish()` = `if (processor.hasConsumers()) processor.processEvent(event)`,
  returns the number of consumers reached):

  | Thread 1 | Thread 2 |
  |---|---|
  | onEvent(): void | publish(): 1 |
  | | publish(): 0 |

- Explanation.
  `EventProcessor.onEvent` (`EventProcessor.java:84-93`) takes `lock`, adds the consumer to the
  `CopyOnWriteArraySet` (line 88, a volatile write of the array, event `T0:35`),
  then executes `this.consumerRegistered = true` (line 89, **plain** write, `T0:37`) and unlocks.
  `registerConsumer` does the same at line 56.
  `hasConsumers()` (`EventProcessor.java:35-37`) returns the field without the lock (**plain** read).
  In the failing execution the publisher's first `hasConsumers()` reads `true` from `T0:37` (`T1:10`);
  `processEvent` then reads the set (volatile read `T1:19`, `rf: T0:35`), which orders only the events up to
  `T0:35` before the publisher — the flag write comes after it;
  the second `hasConsumers()` reads `false` from the initial value (`T1:75`, `rf: T-1:0`).
  Nothing orders the flag write before either read (a data race),
  so the JMM lets every plain read choose independently between the racing write and the previous value:
  a stale plain read with read-read incoherence, i.e. a missing `volatile`.
  Under SC the flag is monotonic and the outcome is impossible.
  No fence or unmodelled API is involved (plain field, `ReentrantLock`, copy-on-write set).
- Contract.
  `EventProcessor` has no Javadoc in 2.4.0; it is the event publisher of the components documented as
  "A CircuitBreaker instance is thread-safe can be used to decorate multiple requests."
  (`CircuitBreaker.java:38`; the same sentence in `RateLimiter.java:43` and `Bulkhead.java:40`),
  and all of them publish with exactly this guard:
  `SemaphoreBulkhead.java:248-252`, `AtomicRateLimiter.java:168,416`,
  `CircuitBreakerStateMachine.java:371,408,419`, `SemaphoreBasedRateLimiter.java:208,256`,
  `FixedThreadPoolBulkhead.java:233`.
  Upstream master now documents the method as giving
  "accurate information about the current state, rather than relying on a flag that might become stale".
- Hardware: not a store-buffering pattern.
  Two reads of one field going backwards need the compiler to reuse an older load; x86 hardware cannot do it.
  No jcstress run.
- Upstream: no issue about the visibility of the field found.
  The flag was removed on master by commit `b999ae190e` (PR #2335, 2026-04-20):
  `hasConsumers()` now reads the collections. Not released; 2.4.0 has the race.
- The same scenario through the public Bulkhead API (`tests/FindingBulkheadEventFlagTest.kt`) passes classic and sc;
  under jmm the checker dies on tool gap G2 (every event stores `ZonedDateTime.now()`), so there is no verdict there.
- Confidence: high that the race exists and that the JMM allows the outcome;
  low that HotSpot on x86 shows it (C2 would have to hoist the flag load across the volatile accesses of a publish).
  A run on a weaker JIT/architecture, or a reviewer's reading of lines 33-37 and 89, would settle it.

### F2. `AtomicRateLimiter.changeLimitForPeriod` and `changeTimeoutDuration` overwrite each other (lost update) — BUG-SC, shown on hardware only
- Test: `jcstress/RateLimiterConfigLostUpdate.java`, log: `out/logs/jcstress.RateLimiterConfigLostUpdate.log`.
  Lincheck test `tests/FindingRateLimiterConfigLostUpdateTest.kt`: classic PASS, sc checker error, jmm not run —
  **not verified by either checker**, both because of tool gaps:
  classic has no switch point at `AtomicReference.updateAndGet` (G1),
  the event-structure checker cannot replay `RateLimiterConfig.Builder` (G2).
- Scenario: limiter with `limitForPeriod = 2`, `timeoutDuration = 0`;
  one thread calls `changeLimitForPeriod(5)`, another `changeTimeoutDuration(7 ns)`;
  after both returned the config is read.

  | limitForPeriod, timeout ns | Samples | Share | Meaning |
  |---|---|---|---|
  | 5, 7 | 141,553,262 | 98.35% | both changes in effect |
  | 2, 7 | 1,173,709 | 0.82% | `changeLimitForPeriod` lost |
  | 5, 0 | 1,202,757 | 0.84% | `changeTimeoutDuration` lost |

- Explanation.
  Both methods build the new config from a state read **outside** the CAS loop
  (`AtomicRateLimiter.java:90` and `:104`: `RateLimiterConfig.from(state.get().config)…build()`)
  and then install it unconditionally (`:93` and `:107`:
  `state.updateAndGet(currentState -> new State(newConfig, currentState.activeCycle, …))`).
  Two calls that read the same old config each write a config containing only their own change;
  the later `updateAndGet` wins. A plain interleaving, all accesses are volatile.
- Contract: "A RateLimiter instance is thread-safe can be used to decorate multiple requests." (`RateLimiter.java:43`);
  "Dynamic rate limiter configuration change. This method allows to change timeout duration of current limiter."
  (`RateLimiter.java:622-628`, likewise `:631-637` for the limit).
  A completed change that silently disappears is not allowed by either sentence.
- Hardware: reproduced on this x86-64 machine,
  2,376,466 of 143,929,728 samples (1.65%) across all jcstress configurations.
- Upstream: not found
  (searched issues and PRs for both method names; the hits #1396, #2030, #1492, #1368 are judged by title only).
  The methods are identical on master.
  `SemaphoreBasedRateLimiter.changeTimeoutDuration/changeLimitForPeriod` have the same get-then-set shape (not tested).
- Confidence: high.

### F3. `LockFreeFixedSizeSlidingWindowMetrics` with a window of one call throws `NullPointerException` on the second `record` — BUG-SC (sequential)
- Test: `tests/FindingLockFreeCountWindowOfOneTest.kt`
  (explicit one-line sequential specification: a window of one call returns that call).
  Logs: `out/logs/FindingLockFreeCountWindowOfOneTest.{classic,sc,jmm}.log` (all FAIL) and
  `…publicApiReproducer.log` (plain JUnit, PASS = the exception was thrown).
- Scenario and results, one thread:

  | Thread 1 |
  |---|
  | record(0): calls=1 failed=0 slow=0 slowFailed=0 ms=1 |
  | record(1): NullPointerException |

  Through the public API: a CLOSED `CircuitBreakerStateMachine` built with
  `slidingWindow(1, 1, COUNT_BASED, LOCK_FREE)`; the second `onSuccess` throws
  `NullPointerException: Cannot read field "next" because "head" is null`
  at `LockFreeFixedSizeSlidingWindowMetrics.record(LockFreeFixedSizeSlidingWindowMetrics.java:101)`.
- Explanation.
  With one node, head and tail are the same node, so `headNext = head.next` (`:101`) is `null` when it is read;
  after the append (`:130`) the code swings the head to that stale value
  (`:136`, `HEAD.weakCompareAndSet(this, head, headNext)`), i.e. `headRef = null`.
  The next `record` dereferences it at `:100-101`. No concurrency is needed.
- Contract: `CircuitBreakerConfig.Builder.slidingWindow`: "The {@code slidingWindowSize} must be greater than 0."
  (`CircuitBreakerConfig.java:636`), so 1 is legal; only TIME_BASED + LOCK_FREE + size 1 is rejected (`:681-683`).
  HALF_OPEN always uses a count-based window of `permittedNumberOfCallsInHalfOpenState` calls
  (`CircuitBreakerMetrics.java:77-81`), documented as "The size must be greater than 0." (`CircuitBreakerConfig.java:603`);
  with LOCK_FREE and the value 1 a second record into the same half-open state would fail the same way
  (needs two late completions; not tested).
- Hardware: not applicable (deterministic).
- Upstream: the time-based sibling is known (#2334, #2379) and was closed by rejecting the configuration (PR #2358).
  The count-based class has the identical defect, no issue found; master differs only by an added back-off.
- Confidence: high.
  The classic log is from the first revision of the test (`Outcome.values()[i]` instead of `outcomeOf(i)`),
  sc/jmm/publicApiReproducer from the final one.

### F4. `LockFreeSlidingTimeWindowMetrics` advances the window one slice too far from a stale tail: a recorded call leaves the window early — BUG-SC, candidate, not verified beyond the classic checker
- Test: general test `LockFreeSlidingTimeWindowMetricsTest` in `tests/SlidingWindowMetricsTests.kt` (window 2 s),
  log: `out/logs/LockFreeSlidingTimeWindowMetricsTest.classic.log` (random scenario, with the full interleaving).
  **Missing**: a minimized `Finding…Test` with a custom scenario (not written, wrap-up);
  sc and jmm cannot run this class (G2); no hardware reproduction.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | advanceOneSecond(): void | |
  | advanceOneSecond(): void | |
  | record(2, 3): calls=1 failed=0 slow=1 slowFailed=0 ms=3 | record(1, 3): calls=1 failed=1 slow=0 slowFailed=0 ms=3 |
  | advanceOneSecond(): void | |

  Each `record` reports only itself. In every sequential order one of the two snapshots has `calls=2`:
  the first call is recorded at t = 2 s and must still be inside a 2-second window at t = 3 s.
- Explanation.
  Thread 2 reads `tailRef` in `advanceTimeSlice` (`LockFreeSlidingTimeWindowMetrics.java:126`) and is preempted.
  Thread 1 records at t = 2 s, which advances the window by two slices (tail: second 1, time 2 s), and moves the clock to 3 s.
  Thread 2 continues with its stale tail (second 1, time 0, already processed):
  `now = 3 s` (`:129`), `nextSecond = 0`, `nextTime = 2 s` (`:153-163`), `updateWindow(0, 2 s)` (`:168`).
  The guard `if (second != nextSecond || time < tailTimeSlice.time) return;` (`:195`) lets it through:
  the second index has wrapped around and the time is equal, not smaller.
  Thread 2 appends another slice with time 2 s (`:209-213`) without the current slice being marked processed;
  its next regular advance to 3 s then discards the slice that holds thread 1's call (`:200-201`).
  All accesses are volatile or CAS; this is a plain interleaving (ABA on the slice index).
- Contract: class Javadoc, `LockFreeSlidingTimeWindowMetrics.java:35-41`:
  "The algorithm needs to ensure that only one thread succeeds in advancing the time slice,
  i.e. a single time slice is advanced not multiple." and
  "It also needs to ensure that no stats updates are lost by updating a time slice in the past."
- Hardware: not attempted (needs a thread to straddle a slice boundary after an idle period of at least the window).
- Upstream: **known** — issue #2574 (open, 2026-10-26) describes the same guard and the same wrap-around with window 3;
  fix PR #2575 is open, not merged. Found here independently, before reading the issue.
- Confidence: high that the behaviour is real (mature checker, trace explained line by line, independent upstream report);
  the formal §6 minimization is what is missing.

## Tool gaps and limitations met
- **G1, classic checker**: no switch point at the function-update methods of JDK atomics
  (`updateAndGet`, `getAndUpdate`, …), so a race between `get()` and `updateAndGet()` is invisible
  (`ToolGapClassicUpdateAndGetTest`: classic PASS, sc FAIL; control with `set()`: classic FAIL).
- **G2, event-structure checker**: internal error
  "Expected to replay event with label … Write(X::f, N) but got Write(X::f, M)" when the checked code writes to a field
  a fresh object not created by an instrumented `new`:
  `Duration.ofSeconds(..)`, `ZonedDateTime.now()`, and `array.clone()` (GUIDE §5 lists `clone()` as fine).
  Blocks sc/jmm for both lock-free metrics (`PackedAggregation.copy`), the rate-limiter config changes,
  every event-publishing path and the circuit breaker's `OpenState`.
- **G3, event-structure checker**: `NullPointerException` in `getArrayAccessMemoryLocation` (`MemoryLocation.kt:69`)
  on reading an element of an array the checker has not registered:
  `SomeEnum.values()[i]` (`ToolGapEnumValuesTest`), and a JDK class initializer running inside checked code
  (`java.time.ZoneId.<clinit>`, `FindingBulkheadEventFlagTest.scWithoutWarmUp`), after which the class is unusable in that JVM.
- **Lambda capturing the test instance** (known pitfall): `NullPointerException` in `getFieldAccessMemoryLocation`
  (`MemoryLocation.kt:61`), replay errors, then the run makes no progress until its timeout (`AtomicRateLimiterTest`, sc).
- **Speed with locks**: 30×3000 does not fit into 420 s for the `StampedLock` queue under jmm
  and into 280 s for `EventProcessor` (ReentrantLock + copy-on-write set) under sc and jmm.
- `[WARN] Failed to get object field offset for field arg$1` for the library's capturing lambdas; no effect seen.
- Machine contention: script calls waited up to about 10 minutes; the runs marked "not run" were dropped for that reason.

## Notes
- `AtomicRateLimiterTest` is a wrong test as it stands (comment at the top of the file):
  its clock lambda captures the test instance. The single sc run was stopped after the checker errors
  (`out/logs/AtomicRateLimiterTest.sc.stopped.log`, no verdict line). Not fixed, not rerun.
  `parkNanos(1)` in the limiter's CAS back-off therefore remains untested under the checkers.
- First version of the metrics tests used `Metrics.Outcome.values()[i]` — the checker cannot run it (G3);
  replaced by `outcomeOf(i)`. `out/logs/LockFreeSlidingTimeWindowMetricsTest.jmm.enum-values-revision.log`
  is from that first version.
- Logs renamed after the fact so that the options are visible:
  `ConcurrentEvictingQueueTest.sc.30x3000.log`, `.sc.15x1500.log`, `.jmm.30x3000.log`,
  `EventProcessorTest.{sc,jmm}.30x3000.log`. `out/summary.txt` lists every verdict line with its log.
- `FindingBulkheadEventFlagTest` calls `ZonedDateTime.now()` before starting the checker (warm-up against G3).
- The finding tests do not assert their failure: a FAIL of `jmm` (F1) or of all three (F3) is the expected result.
- `upstream/` holds unmodified copies of seven files from upstream master, fetched for the upstream checks.
- Seen while reading, not tested:
  the Javadoc of `ConcurrentEvictingQueue` calls `modificationsCount` volatile, the field is plain
  (it is only read inside optimistic or locked sections);
  `CircuitBreakerMetrics.java:197` gives the lock-free time window `Clock.SYSTEM` instead of the configured clock.
