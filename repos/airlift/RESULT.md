# airlift/airlift — io.airlift:concurrent:305, io.airlift:stats:305

JDK 21 (every script call was prefixed with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`).
The brief named release 464. Its class files are version 69 (Java 25), and JDK 21 cannot load them.
In the upstream `pom.xml`, `project.build.targetJdk` is 21 at tags `300` and `305`. It is 22 at tags `306` to `310`.
The tag `306` commit is "Bump java to 22 in release workflow".
A tag's pom still reads `N-SNAPSHOT`, because the release workflow sets the version, so tag `N` is the source of
release `N`.
So 305 is the newest release that loads on JDK 21. The fetched 305 jars are class version 65, which confirms it.
The 464 jars and sources were deleted from `lib/` and `sources/`; `coordinates.txt` lists only 305.

## Scope
`grep` finds no relaxed access mode in either module (no `lazySet`, `VarHandle`, `Unsafe`, opaque or release
accesses). Every structure is built from `synchronized`, `AtomicInteger`/`AtomicLong`/`AtomicReference` and
`ConcurrentLinkedQueue`. So the main place where relaxed memory matters is plain fields read without the common lock
(GUIDE §3a, item 2). Four structures were chosen:

- `io.airlift.stats.DecayCounter` (`@ThreadSafe`, `DecayCounter.java:24`). All methods are `synchronized` except
  `duplicate()` (lines 54-57). It reads the two plain state fields `count` and `landmarkInSeconds` without the monitor.
  `merge()` and `resetTo()` nest two monitors (lines 69-87, 107-113). Tested with two custom scenarios.
- `io.airlift.concurrent.DynamicSizeBoundQueue` (`@ThreadSafe`, line 51). An `AtomicLong` size reservation sits next
  to a `ConcurrentLinkedQueue`, and the two are updated in separate steps. Tested with two custom scenarios. Both aim
  at documented promises: "the queue will only block new elements if the total size has already been reached or
  exceeded" (lines 42-45), and `getSize()` "is guaranteed to be no larger than max size plus the size of one element if
  `forcePut` is not used" (lines 82-83).
- `io.airlift.concurrent.AsyncSemaphore` (`@ThreadSafe`): "Guarantees that no more than maxPermits of tasks will be
  run concurrently" (lines 37-42). It has one permit, a direct executor, and a submitter whose futures the test
  completes. The test checks two invariants after the parallel part: at most one task runs, and no queued task is lost.
- `io.airlift.concurrent.BoundedExecutor` (`@ThreadSafe`): "Guarantees that no more than maxThreads will be used to
  execute tasks" and "Tasks submitted to a BoundedExecutor is guaranteed to have those tasks handed to threads in that
  order" (lines 16-29). It has one thread and a direct core executor. The tasks append to a plain `ArrayList` and check
  for overlap.

Left out:
- `CounterStat` (three `DecayCounter`s and an `AtomicLong`; F1 and F2 apply to its `merge`/`resetTo`).
  Its Javadoc promises no consistency with concurrent `reset`/`resetTo` (lines 32-34).
- `Distribution`, `TimeDistribution` and `DistributionStat`. `Distribution` and `TimeDistribution` do everything
  under their own monitor; `DistributionStat` only delegates to four `Distribution`s. All of them read the system
  clock. `Distribution.duplicate()` calls `DecayCounter.duplicate()` under its own monitor, and that monitor also
  guards its private `DecayCounter`, so F1 does not reach it.
- `ExponentiallyDecayingSample`, `MeterStat` and `TimedStat` use `Math.random()` and `System.nanoTime()`. They are
  statistics with no exactness promise.
- `TDigest`, `QuantileDigest` and `HyperLogLog` are documented "NOT thread safe".
- `PauseMeter` runs a background thread and reads wall-clock time.
- `ExtendedSettableFuture` is a thin wrapper over Guava's `AbstractFuture`.
- `ThreadLocalCache` holds per-thread state only.
- `MoreFutures` and `Threads` are helpers.

## Results
Custom scenarios only (`randomScenarios = 0`), 3 000–5 000 invocations each. Every run is one `hunt-run-class` call
with a 120 s checker timeout. It runs `jmm` first, then `sc` only if `jmm` fails, then `classic` only if `sc` fails.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingDecayCounterDuplicateTest | io.airlift.stats.DecayCounter | init add(1), clock +50 s; add(1) ∥ duplicate().getCount(); getCount() after | FAIL (copy reads 1.0) | FAIL (0.1889) | FAIL (0.6235) | BUG-SC (F1) |
| FindingDecayCounterMergeDeadlockTest | io.airlift.stats.DecayCounter | init a.add(1), b.add(1); a.merge(b) ∥ b.merge(a); counts after | FAIL (deadlock) | FAIL (deadlock) | FAIL (deadlock) | BUG-SC (F2) |
| FindingDynamicSizeBoundQueueSizeTest | io.airlift.concurrent.DynamicSizeBoundQueue | maxSize 3, init offer(2); offer(2), getSize() ∥ offer(2) | PASS (blind spot, L24a) | FAIL (getSize 6 > 5) | FAIL | BUG-SC (F3) |
| FindingDynamicSizeBoundQueueOfferAfterPollTest | io.airlift.concurrent.DynamicSizeBoundQueue | maxSize 2, init offer(2); poll() ∥ poll(), offer(2) | FAIL | FAIL | FAIL | BUG-SC (F4) |
| AsyncSemaphoreTest | io.airlift.concurrent.AsyncSemaphore | 2 custom: create; submit, complete ∥ submit / complete ∥ submit; drain, state after | not run | not run | PASS | NO-FINDING |
| AsyncSemaphoreTest (first version) | io.airlift.concurrent.AsyncSemaphore | complete() returned "a running task was found" | FAIL | FAIL | FAIL | WRONG-TEST (fixed) |
| BoundedExecutorTest | io.airlift.concurrent.BoundedExecutor | 2 custom: execute(1) ∥ execute(2); execute(1), execute(3) ∥ execute(2); log after | not run | not run | PASS (65 s) | NO-FINDING |

No candidate fails only under `jmm`: all four reproduce with plain interleavings. So no herd7 litmus test and no
jcstress run were needed (GUIDE-RUN2 §2.3). The `jmm` run of F1 also found a third torn value, 0.6235: the copy
holds the new count and the old landmark. An interleaving cannot produce it, because `duplicate()` reads `count`
before `landmarkInSeconds`. It is the same defect.

## Findings

### F1. `DecayCounter.duplicate()` copies a torn state during a rescaling `add()` — BUG-SC
- Test: `tests/FindingDecayCounterDuplicateTest.kt`.
  Logs: `out/logs/FindingDecayCounterDuplicateTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F1.md`; story: `stories/F1.json`.
- Scenario and results (`classic`). The counter uses α = 1/60 (`ExponentialDecay.oneMinute()`) and a manual ticker:

  | Thread 1 | Thread 2 |
  |---|---|
  | add(1): void | |
  | advance50(): void | |
  | add(1): void | duplicateCount(): 1.0 |
  | count(): 1.434598208507078 | |

  Sequentially, `duplicateCount()` returns e^(−50/60) = 0.4346 (before the add) or 1.4346 (after it).
  `sc` observed 0.18887560283756183 and `jmm` 0.62347381134464. All three values are torn copies.
- Explanation (`sources/io/airlift/stats/DecayCounter.java`): the counter's value is the pair (`count`,
  `landmarkInSeconds`). `getCount()` returns `count / weight(alpha, now, landmarkInSeconds)` (line 119). Both are
  plain fields (lines 33-34).
  - `add()` is `synchronized` (line 59). When 50 s have passed since the landmark (line 63), it rescales: first
    `count = count / weight(...)` (line 92), then `landmarkInSeconds = newLandMark` (line 93). Then it adds the new
    value, `count += ...` (line 66).
  - `duplicate()` (lines 54-57) is not `synchronized`: `return new DecayCounter(count, alpha, ticker,
    landmarkInSeconds);`.
  - In the `classic` trace, thread 2 reads `count` = 1.0 before the add. Then the whole add runs. Then thread 2
    reads `landmarkInSeconds` = 50. The copy pairs the old count with the new landmark, and its `getCount()`
    returns 1.0.
  - Without the monitor there is no happens-before edge either, so under the JMM any mix of old and new values is
    allowed.
- Contract: the class is annotated `@ThreadSafe` (line 24, `com.google.errorprone.annotations.ThreadSafe`). Its other
  methods are all `synchronized`, and nothing documents `duplicate()` as unsafe or approximate. The value is not a
  statistical estimate: it is an exact function of the adds and the clock.
- Hardware: not needed (an interleaving bug).
- Upstream: fixed in release 436. Commit `3055f66d1c` (PR #2003, "Extract exponential decay into DecayConfig and
  DecayState", 2026-06-15) changed `public DecayCounter duplicate()` to `public synchronized DecayCounter duplicate()`.
  Tag 435 does not contain that commit (GitHub compare API), so release 435 still has the race. So does 305, the
  newest release that loads on JDK 21.
- Confidence: high that the race is real. The error is not a small staleness that a statistic could tolerate
  (addendum B4). The torn copy is off by the factor e^(α·Δt), where Δt is the time since the landmark. After 50 s, as in
  the test, the factor is 2.3; after 1 000 s with α = 1/60 it is about 1.7·10^7.
  The impact is limited to direct callers of `DecayCounter.duplicate()`: airlift's own `Distribution.duplicate()`
  calls it under a monitor that also guards every update.

### F2. `DecayCounter.merge()`: `a.merge(b)` and `b.merge(a)` deadlock — BUG-SC
- Test: `tests/FindingDecayCounterMergeDeadlockTest.kt`.
  Logs: `out/logs/FindingDecayCounterMergeDeadlockTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F2.md`; story: `stories/F2.json`.
- Scenario and results (all three checkers): `addA(1); addB(1)`, then `mergeBIntoA() ∥ mergeAIntoB()`. Both report
  `<hung>`, with "All unfinished threads are in deadlock".
- Explanation: `merge` is a `synchronized` method (line 69), so it holds `this`. Then it enters
  `synchronized (decayCounter)` (line 74). `a.merge(b)` locks a, then b. `b.merge(a)` locks b, then a.
  - The trace: thread 2 enters b's monitor, and thread 1 enters a's. Thread 1 blocks on b at line 74, and thread 2
    blocks on a at line 74.
  - `resetTo` (lines 107-113) nests the monitors the same way.
  - `CounterStat.merge`/`resetTo` (`CounterStat.java:52-59`, 81-87) call these methods for each of their three
    `DecayCounter`s, so two `CounterStat`s merged into each other deadlock too (not tested separately).
- Contract: `@ThreadSafe` (line 24); `merge` documents no lock-ordering rule.
- Hardware: not needed.
- Upstream: fixed in release 436, by the same commit `3055f66d1c` (PR #2003). `merge` now takes one monitor at a
  time, and the new code says why: "Holding only one monitor at a time avoids the deadlock that nested locking allows
  when a.merge(b) and b.merge(a) run concurrently." `resetTo` still nests the two monitors on `master`.
- Confidence: high that the deadlock is real. Its practical likelihood depends on callers merging two counters into
  each other at the same time.

### F3. `DynamicSizeBoundQueue.getSize()` exceeds its documented bound while an offer is being rejected — BUG-SC
- Test: `tests/FindingDynamicSizeBoundQueueSizeTest.kt`.
  Logs: `out/logs/FindingDynamicSizeBoundQueueSizeTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F3.md`; story: `stories/F3.json`.
- Scenario and results (`sc`), maxSize 3, element size = element value:

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(2): true | |
  | offer(2): true | offer(2): false |
  | size(): 6 | |

  Sequentially, exactly one of the two parallel offers succeeds and `getSize()` returns 4. The documented bound is
  3 + 2 = 5.
- Explanation (`sources/io/airlift/concurrent/DynamicSizeBoundQueue.java`). `tryAcquireSizeReservation` works in
  three steps (lines 108-131):
  - It checks `size.get() >= maxSize` (line 111).
  - Then it adds the element's size unconditionally with `getAndAccumulate` (lines 117 and 141).
  - Only then does it check the old value (line 126) and take its size back (line 127).
  - In the `sc` execution both threads pass the check with size 2. Thread 1 adds 2 → 4 and succeeds. Thread 2 adds
    2 → 6 and is about to fail. Thread 1's `getSize()` (line 87) reads 6 before thread 2's `addAndGet(-2)`.
    Coherence order of the counter in the graph: 0 → 2 → 4 → 6 → 4.
  - All accesses are atomic (`AtomicLong`), so this is a plain interleaving.
  - `classic` cannot reach it. It has no switch point before `AtomicLong.getAndAccumulate` (defect L24a, a known blind
    spot), so in `classic` the check and the add of one thread always run as one step.
- Contract: `getSize()`: "Gets the current size of the queue. The size is guaranteed to be no larger than max size plus
  the size of one element if `forcePut` is not used." (lines 81-84). The class doc says the same at lines 44-45.
- Hardware: not needed.
- Upstream: `DynamicSizeBoundQueue.java` on `master` is the same code (read on raw.githubusercontent.com,
  2026-12-08). The file's history has a single commit, `ba0dd78451` "Add DynamicSizeBoundQueue" (2023-11-08).
  The GitHub issue/PR search for `DynamicSizeBoundQueue` finds only PR #1104, which added the class: not found.
- Confidence: medium-high. The violation is transient: the elements actually stored never exceed the bound. It is the
  reported size that does, and the Javadoc states the bound for the reported size. The maintainers may decide to
  reword the Javadoc rather than change the code.

### F4. `DynamicSizeBoundQueue.offer()` rejects an element although a `poll()` just found the queue empty — BUG-SC
- Test: `tests/FindingDynamicSizeBoundQueueOfferAfterPollTest.kt`.
  Logs: `out/logs/FindingDynamicSizeBoundQueueOfferAfterPollTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F4.md`; story: `stories/F4.json`.
- Scenario and results (`classic`), maxSize 2:

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(2): true | |
  | poll(): 2 | poll(): null |
  | | offer(2): false |

  `poll(): null` in thread 2 means thread 1's poll came first, so the queue was empty and `offer(2)` had to succeed.
- Explanation: `poll()` (lines 217-227) first removes the element from the `ConcurrentLinkedQueue` (line 219), and
  only later subtracts its size (line 224).
  - In the trace, thread 1's `queue.poll()` has emptied the node with its CAS. Then thread 2 runs.
  - Thread 2's `poll()` finds no element and returns `null`.
  - Thread 2's `offer(2)` reads `size` = 2 ≥ maxSize at line 111 and returns `false` (lines 100-101).
  - Only then does thread 1 subtract 2.
- Contract: class Javadoc: "To prevent starvation for adding large elements, the queue will only block new elements if
  the total size has already been reached or exceeded." (lines 42-44). The queue was empty, yet the new element was
  rejected. The blocking variants are not affected for good: `poll` completes the dequeue future after the subtraction
  (line 225), and `put`/`offer(timeout)` register that future before they retry (lines 150-152, 170-172).
- Hardware: not needed.
- Upstream: unchanged on `master`; see F3.
- Confidence: high that the behaviour is real; medium that the maintainers read the sentence as a promise about
  concurrent `poll`/`offer` (addendum B4). The first run accepted the same symptom in JCTools (`MpscArrayQueue`, F1 of
  the first run) under a "false iff full" contract.

## Tool gaps and limitations met
- `classic` has no switch point before `AtomicLong.getAndAccumulate` (defect L24a). It gives a false PASS on F3,
  because the size check and the reservation of one thread become one step. `sc`/`jmm` find it.
- The record `DynamicSizeBoundQueue.ElementAndSize`: every run prints
  `[WARN] Failed to get object field offset for field element` / `... size`. The lambda capture fields of
  `AsyncSemaphore` print `... arg$1`. No run failed because of them.
- The `AsyncSemaphore` is created by an operation in the initial part, not in the test constructor. Its constructor
  builds the capturing method reference `this::runNext`, and the first run's Guava tests showed that such a lambda,
  created before the explored execution, is unknown to the checker (L16).

## Notes
- WRONG-TEST, fixed: the first `AsyncSemaphoreTest` made `complete()` return whether a running task was found. It
  failed under all three checkers, and the cause was the test. The semaphore had dequeued task 2, which had not
  reached the submitter yet, and nothing is promised about that moment. The final state of that run was correct
  (2 tasks started, no overlap). The fixed test checks only the invariants after a final `drain()`.
  Logs of the first version: `out/logs/AsyncSemaphoreTest.v1-wrong-test.{classic,sc,jmm}.log`.
- `AsyncSemaphoreTest` and `BoundedExecutorTest` passed `jmm`, so `sc` and `classic` were not run. Their results
  are end states after the parallel part, so the causal-order verification of the experimental checker (L23) does not
  weaken them.
- Later releases rewrote `DecayCounter`. They need Java 25: `targetJdk` is 25 at tags 400, 420 and 440 and on `master`. First came PR #2003
  (release 436). Then commit `d979dbca80` (PR #2088, 2026-08-03, "Make DecayCounter.add lock-free in the common
  case") replaced the monitor in `add` with a `LongAdder` and a volatile `pendingSecond`. That code would be a better
  relaxed-memory target, but it cannot be loaded on JDK 21 and was not tested.
- Upstream issue/PR search (GitHub search API, 2026-12-08): `DecayCounter` finds 13 PRs/issues and `deadlock merge` finds 7.
  None of them reports F1 or F2 on its own. They were fixed as part of the refactoring PR #2003. F3 and F4: not found.
- `BoundedExecutor` on `master` differs from 305 only by interrupt handling in `drainQueue` and a cached
  `drainQueueTask`. The `queueSize` hand-off is the same. `AsyncSemaphore` on `master` differs only in Javadoc
  indentation.
- No structure of this repository is a copy of one that the first run tested.
- `hunt-*` calls: 2 fetches (464, then 305), 2 compiles, 7 `hunt-run-class`.
