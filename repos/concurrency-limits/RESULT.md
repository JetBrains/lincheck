# Netflix/concurrency-limits — com.netflix.concurrency-limits:concurrency-limits-core:0.5.4

JDK 17. 0.5.4 is the newest release on Maven Central (`maven-metadata.xml`, checked 2026-12-08), and the six
source files behind the results (`LifoBlockingLimiter`, `AbstractPartitionedLimiter`, `SimpleLimiter`,
`AbstractLimiter`, `WindowedLimit`, `ImmutablePercentileSampleWindow`) are identical on the `master` branch
(compared with `curl` of `raw.githubusercontent.com`).

## Scope
The library has no relaxed-order accesses at all: the grep of `GUIDE.md` §3a finds no `lazySet`, `putOrdered*`,
`set/getRelease/Opaque/Acquire`, `Unsafe` or `VarHandle`; every shared field is `volatile`, an `Atomic*`, or used under
`synchronized`, a `ReentrantLock`, a `Semaphore` or a `CountDownLatch`. So `sc` and `jmm` cannot differ (§3a item 4),
and the tests aim at plain interleaving bugs in the check-then-act steps of the limiters, each with one custom scenario.

Chosen (4 structures):
- `limiter.LifoBlockingLimiter` (over a `SimpleLimiter` with a `SettableLimit` of 1): its failed attempt on the
  delegate and its entry into the backlog are separate steps, and a release looks at the backlog only once.
- `limiter.BlockingLimiter`, same scenario: the control for the first one; it attempts and waits under one monitor.
- `limiter.AbstractPartitionedLimiter` (through a trivial concrete builder): the global-limit check reads the
  in-flight count, which is raised only later.
- `limit.WindowedLimit` with `limit.window.PercentileSampleWindowFactory` (`ImmutablePercentileSampleWindow`): the
  "immutable" window writes the sample into an `AtomicLongArray` shared by all later windows, inside the
  `AtomicReference.updateAndGet` function.

The threading contract is implicit: the limiters exist to be called by concurrent requests (`Limiter`, Javadoc of
`acquire`: "Acquire a token from the limiter. … If acquired the caller must call one of the Listener methods when the
operation has been completed to release the count", `Limiter.java:53-55`; `WindowedLimit.onSample`: "Other threads
are free to continue. They will continue to accumulate against 'sample'", `WindowedLimit.java:142-144`).
All objects are built in the test class constructor, which Lincheck runs outside the analysed code, with a constant
`nanoClock`, a fresh no-op `MetricRegistry` (`tests/Support.kt`) and no shared singletons inside the operations.

Left out:
- `SimpleLimiter` on its own: admission is one `Semaphore.tryAcquire` (`SimpleLimiter.java:56`); it is exercised as
  the delegate in two tests. A random-scenario harness would have to keep acquired listeners in a shared container
  whose own non-atomic steps make false failures.
- The limit algorithms (`AIMDLimit`, `VegasLimit`, `GradientLimit`, `Gradient2Limit`, `SettableLimit`, `FixedLimit`):
  their state changes run inside `AbstractLimit`'s `synchronized onSample`/`setLimit` (`AbstractLimit.java:33`, `:44`);
  outside the monitor only the volatile `limit` and statistics getters without any promise are read.
- `WindowedLimit` with the default average window: the windows are immutable (final fields) and swapped through an
  `AtomicReference`; budget.
- `executors.BlockingAdaptiveExecutor`: a thread pool (out of scope for the checker).

## Results
Custom scenarios only (`randomScenarios = 0`, up to 10,000 invocations); `hunt-run-class` with 120 s per checker.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingLifoLostWakeupTest | com.netflix.concurrency.limits.limiter.LifoBlockingLimiter | acquireFirst; acquireSecond ∥ releaseFirst | FAIL (hung) | FAIL (hung) | FAIL (hung) | BUG-SC (F1) |
| BlockingLimiterWakeupTest | com.netflix.concurrency.limits.limiter.BlockingLimiter | acquireFirst; acquireSecond ∥ releaseFirst | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| FindingPartitionedOverLimitTest | com.netflix.concurrency.limits.limiter.AbstractPartitionedLimiter | acquire ∥ acquire | FAIL | FAIL | FAIL | BUG-SC (F2), known upstream |
| PercentileWindowLostSampleTest | com.netflix.concurrency.limits.limit.window.ImmutablePercentileSampleWindow (via limit.WindowedLimit) | prefill; sample(2) ∥ sample(3); flush | FAIL | FAIL (tool gap) | FAIL (tool gap) | BY-DESIGN (F3); sc/jmm: TOOL-GAP (F4) |

## Findings

### F1. `LifoBlockingLimiter` loses the wakeup of a request that enters the backlog while the last token is released — BUG-SC
- Test: `tests/FindingLifoLostWakeupTest.kt`; logs: `out/logs/FindingLifoLostWakeupTest.{classic,sc,jmm}.log`
  (all three FAIL with "The execution has hung"; classic 13 s, sc 25 s, jmm 35 s).
  Explanation: `explanations/F1.md`, state story: `stories/F1.json`.
- Scenario and results (limit 1, backlog timeout one hour):

  | Thread 1 | Thread 2 |
  |---|---|
  | acquireFirst(): true | |
  | acquireSecond(): \<hung\> | releaseFirst(): true |

  The classic interleaving: Thread 1's `delegate.acquire("c")` is rejected and it reads `backlogCounter.get(): 0`;
  switch; Thread 2 releases the token, and its `unblock()` finds `backlog.isEmpty(): true`; Thread 1 then adds its
  holder (`backlog.addFirst`) and parks in `event.await(3600000, MILLISECONDS)` for good
  (`FindingLifoLostWakeupTest.classic.log:33-55`). Under `sc`/`jmm`: "All unfinished threads are in deadlock".
- Explanation: `tryAcquire` asks the delegate (`LifoBlockingLimiter.java:182`), checks and raises `backlogCounter`
  (lines 188, 194), and only then enqueues its holder under `lock` (lines 198–200) and waits on the holder's latch
  (line 202). A release returns the token to the delegate (`SimpleLimiter.java:101-102`) and calls `unblock()` once
  (line 248), which hands a token only to a holder already in the backlog (lines 225–240). A release that falls
  between line 182 and line 199 finds the backlog empty; the request then waits for a release that has already
  happened, until the next release or its timeout. At the timeout it returns the holder's unset listener,
  `Optional.empty()` (lines 205–210): rejected although the token is free. No reordering is needed; all accesses are
  locked or atomic. `BlockingLimiter` tries and waits inside one `synchronized (lock)` (`BlockingLimiter.java:80-100`)
  and passes the same scenario under `classic`.
- Contract: `Limiter.acquire` "Returns an Optional.empty() if the limit has been exceeded" (`Limiter.java:53`, and
  `@return` at line 58); class comment of `LifoBlockingLimiter`: "blocks the caller when the limit has been reached …
  favors availability over latency by not fast failing requests when the limit has been reached"
  (`LifoBlockingLimiter.java:29-31`).
- Effect in production: the request waits its whole backlog timeout (default 1 s, `LifoBlockingLimiter.java:43`) and
  is rejected, unless another release happens first; most visible at low traffic or with a small limit.
- Hardware: not applicable (interleaving bug); the `classic` checker runs the real code on real memory.
- Upstream: not found (issue/PR search on github.com for "LifoBlockingLimiter", "lifo", "unblock", "wakeup",
  "backlog"). PR #179 (merged) fixed a different race of this class, a token lost when the wait times out just as
  `unblock()` hands it over.
- Confidence: high. The interleaving is short and the code path is read line by line; the outcome needs no relaxed
  memory. Only the size of the real-world effect (how often no second release follows) is not measured.

### F2. `AbstractPartitionedLimiter` admits more requests than the global limit — BUG-SC (known upstream)
- Test: `tests/FindingPartitionedOverLimitTest.kt`; logs: `out/logs/FindingPartitionedOverLimitTest.{classic,sc,jmm}.log`
  (all three FAIL, "Invalid execution results"). Explanation: `explanations/F2.md`, state story: `stories/F2.json`.
- Scenario and results (global limit 1, one partition `a` with 100%, so the partition limit is 1):

  | Thread 1 | Thread 2 |
  |---|---|
  | acquire(): true | acquire(): true |

  Sequentially the second `acquire` is rejected.
- Explanation: `acquire` checks `getInflight() >= getLimit()` (`AbstractPartitionedLimiter.java:240`); below the limit
  it calls `partition.acquire()`, which raises the busy count without a check (lines 246, 140). The in-flight count is
  raised only in `createListener()` (line 265, `AbstractLimiter.java:161`). Both threads read in-flight 0 before either
  raises it (classic interleaving: Thread 2 reads `getInflight(): 0`, switch, Thread 1 runs its whole `acquire`, Thread 2
  continues; `FindingPartitionedOverLimitTest.classic.log:24-42`), so both are admitted: 2 in flight under a limit
  of 1, and partition `a` holds 2 of its 1 slots.
- Contract: the comment at `AbstractPartitionedLimiter.java:234-237`: bursting over a partition's limit is allowed
  "only if there is spare global capacity"; README (Percentage): "Here we guarantee specific types of requests get a
  certain percentage of the concurrency limit."
- Hardware: not applicable (interleaving bug).
- Upstream: known and open — issue #234 "Respect Global Limits When Acquiring a Partitioned Listener" ("A critical
  race condition in AbstractPartitionedLimiter allows multiple concurrent requests to circumvent the global concurrency
  limit") and draft PR #233 "Fix Race Condition in AbstractPartitionedLimiter That Allows Exceeding Global Limit"
  (opened 2026-03-11, not merged). The code on `master` is unchanged.
- Confidence: high (already acknowledged upstream; reproduced here with a two-request scenario).

### F3. `ImmutablePercentileSampleWindow.addSample` loses a concurrent RTT sample and counts another twice — BY-DESIGN
- Test: `tests/PercentileWindowLostSampleTest.kt`; log: `out/logs/PercentileWindowLostSampleTest.classic.log`.
- Scenario and results (p95 window with room for 16; eight samples of 1 ms in the window; then a closing 1 ms sample):

  | Thread 1 | Thread 2 |
  |---|---|
  | prefill(): void | |
  | sample(2): void | sample(3): void |
  | flush(): 3000000 | |

  Expected 2000000: the sorted samples are {1 ms × 9, 2 ms, 3 ms}, index round(11 × 0.95) − 1 = 9.
- Explanation: `WindowedLimit.onSample` adds the sample with `sample.updateAndGet(current -> current.addSample(...))`
  (`WindowedLimit.java:139`). `addSample` writes the sample into the `AtomicLongArray` that the window shares with every
  later window, `observedRtts.set(sampleCount, rtt)` (`ImmutablePercentileSampleWindow.java:60`), before the CAS of
  `updateAndGet`. In the classic interleaving Thread 2 reads the window with 8 samples, Thread 1 adds 2 ms to slot 8 and
  wins the CAS, Thread 2 overwrites slot 8 with 3 ms, loses the CAS and adds 3 ms again at slot 9: the 2 ms sample is
  gone and the window's p95 is 3 ms.
- Contract: `SampleWindow`: "Implementations of this interface are being used to track immutable samples in an
  AtomicReference" (`SampleWindow.java:19`); `AtomicReference.updateAndGet` requires a side-effect-free function.
  But the design was chosen on purpose: in the review of PR #119, which introduced the shared array (released in
  0.3.1), the maintainer wrote "It's OK if there's a race in updating the next element as such races can be considered
  noise." The window is a statistic; so BY-DESIGN.
- Hardware: not applicable. Upstream: known and accepted (PR #119). Confidence: high.

### F4. `sc`/`jmm` failure of `PercentileWindowLostSampleTest` — LINCHECK-FALSE-POSITIVE (tool)
- Logs: `out/logs/PercentileWindowLostSampleTest.{sc,jmm}.log`. Both report `flush(): 3000000` like F3, but for another
  execution: slots 8 and 9 hold 2 ms and 3 ms (no sample is lost, `…sc.log:322`, `:356`), then
  `Arrays.sort(LongArray#2)` (`:509`) and the read `LongArray#2[9] ➜ 3000000` (`:513`) — the unsorted value.
  `ImmutablePercentileSampleWindow.getTrackedRttNanos` sorts its copy with `Arrays.sort` (line 85), whose writes the
  event-structure checker does not see (`java.util.Arrays` is not instrumented, `GUIDE.md` §5, defect L21).
  So the `sc`/`jmm` verdict on this test says nothing; F3 rests on the `classic` run alone.

## Tool gaps and limitations met
- `Arrays.sort` on a primitive array is not modelled by the event-structure checker: later reads see the unsorted
  contents (F4). Known (GUIDE §5); no new reproducer written (scout mode).
- `BlockingLimiterWakeupTest`: `sc` and `jmm` hit the 120 s timeout without a report (the log ends after the scenario).
  The code waits with `Object.wait(timeout)` in a `synchronized` loop that reads `Instant.now()`; likely the known
  slowness of monitor-heavy code under the event-structure checker (L26). Not investigated; `classic` passes in 43 s.
- `classic` reports the hang of F1 as "livelock due to non-terminating loops": the parked thread is woken spuriously by
  the model and re-parks in `AbstractQueuedSynchronizer.acquire` 51 times (loop bound 50, defect L32's report wording);
  `sc`/`jmm` call the same state a deadlock. Both mean that the waiter never gets the latch.
- `[WARN] Failed to get object field offset for field arg$1` appears in every log (captured fields of lambdas);
  harmless here.

## Notes
- Budget: 6 `hunt-*` calls (1 fetch, 1 compile, 4 `hunt-run-class`). No herd7 or jcstress: no candidate is
  `jmm`-only.
- F1 and the `BlockingLimiter` control use an explicit sequential specification (`BlockingAcquireSpec` in
  `tests/Support.kt`): run sequentially with `acquireSecond` before `releaseFirst`, the real limiter would block the
  verifier for an hour. In this scenario a correct limiter always ends with `acquireSecond` = true (the release is part
  of the scenario and the timeout is an hour), which is what the specification says. F1's failure is a hang and does not
  depend on the specification.
- Seen while reading, not tested:
  - `LifoBlockingLimiter.tryAcquire` checks `backlogCounter.get() >= backlogSize` (line 188) and increments it later
    (line 194): concurrent requests can exceed the "maximum number of blocked threads" (Javadoc, line 52) by the number
    of racing threads. Same check-then-act shape as F2.
  - `AbstractLimiter`'s constructor registers `this::onNewLimit` with the limit (`AbstractLimiter.java:134`) before the
    subclass has set `SimpleLimiter.semaphore` (`SimpleLimiter.java:47`) or `AbstractPartitionedLimiter.partitions`
    (line 201); a limit change on another thread during construction would call `onNewLimit` on a half-built limiter
    (null field). No contract covers sharing a `Limit` during construction.
- The first run did not test this library; it carries no copy of a structure tested in the first run.
