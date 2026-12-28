# prometheus/client_java — io.prometheus:prometheus-metrics-core:1.10.0

## Scope
Three structures of `io.prometheus.metrics.core.metrics`, taken in the order of the brief's starting points:

1. `Buffer` is the handoff between observations and a collection.
   Observations are counted on 8 striped `AtomicLong`s whose bit 63 marks an active collection.
   An observation that sees the bit goes into the generation's buffer under `appendLock`, and the collector waits
   until the counted observations are done, then replays the buffered ones (`Buffer.java`, lines 100–160, 185–260).
   `Buffer` is package-private.
   It was tested once through `Summary` (`SummaryBufferTest`, which timed out: a full `Summary.collect()` is too
   expensive under every checker).
   It was then tested through `SummaryLikePoint`, a copy of `Summary.DataPoint`'s use of `Buffer`
   (`Summary.java`, lines 183–245, without quantiles and exemplars), placed in the library's package
   (`BufferHandoffTest.kt`).
2. `Histogram.DataPoint`'s native buckets: an observation that creates one bucket too many halves the resolution
   inside `Buffer.run` (`Histogram.java`, lines 459–491), while other observations are buffered and replayed.
3. `StatefulMetric`, the base class of every metric: its data-point map and the volatile shortcut `noLabels`,
   racing `clear()` (`StatefulMetric.java`, lines 39–42, 149–163). It was tested through an unlabelled `Counter`.

Left out:
- `exemplars.ExemplarSampler`: its rate limit is driven by `Scheduler`, a static single-thread
  `ScheduledExecutorService` (`util/Scheduler.java`, lines 31–32, 325 of `ExemplarSampler.java`).
  The checker cannot control that thread (addendum B3).
  By code reading, its exemplars are published through plain `Exemplar[]` slots.
  That is safe, because `Exemplar` has only final fields and `Labels` final arrays (fetched model sources,
  `upstream/Exemplar.java`, `upstream/Labels.java`).
- The native-histogram reset path (`Histogram.java`, lines 427–457) has the same problem:
  `resetDurationExpired` is set by a `Scheduler` task.
- Summary quantiles: `SlidingWindow` uses `synchronized` methods only (`SlidingWindow.java`, lines 83, 88).
  `CKMSQuantiles` is reached under `Buffer.run`, so it is covered by the `Buffer` handoff and was not tested on its
  own.
- Counter and Gauge values (`LongAdder`, `DoubleAdder`, `AtomicLong`) hold nothing beyond the JDK classes.
  The classic histogram buckets use the same `Buffer` handoff as `Summary`.

No structure of the first run (JCTools, Agrona, ConcurrentLinkedHashMap copies, …) is carried by this library.

## Results
All tests use one custom scenario (no random scenarios) and run on JDK 17, with a checker timeout of 120 s.
`Model.SC` and `Model.JMM` are the event-structure checkers; classic is `Lincheck.runConcurrentTest`.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SummaryBufferTest | io.prometheus.metrics.core.metrics.Buffer (via Summary) | collect;collect ‖ observe(1), and collect ‖ observe(1);observe(2); collect after; 3000 invocations | TIMEOUT | TIMEOUT | TIMEOUT | NO-FINDING (inconclusive) |
| io.prometheus.metrics.core.metrics.BufferHandoffTest | io.prometheus.metrics.core.metrics.Buffer (via SummaryLikePoint) | collect;collect ‖ observe(2), and collect ‖ observe(2);observe(4); collect after; 2000 invocations | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| io.prometheus.metrics.core.metrics.BufferHandoffOneCollectTest | io.prometheus.metrics.core.metrics.Buffer (via SummaryLikePoint) | collect ‖ observe(2); collect after; 1000 invocations | not run | PASS | TIMEOUT | NO-FINDING |
| io.prometheus.metrics.core.metrics.BufferStripedActivationTest | io.prometheus.metrics.core.metrics.Buffer (via SummaryLikePoint) | collect ‖ observe(2) ‖ observe(4); collect after; 3000 invocations | PASS | not run | not run | NO-FINDING |
| HistogramNativeScaleDownTest | io.prometheus.metrics.core.metrics.Histogram$DataPoint | init observe(8), observe(16); observe(64) ‖ observe(32); collect after; 1000 invocations | PASS | not run | not run | NO-FINDING |
| FindingHistogramReplaySkipsScaleDownTest | io.prometheus.metrics.core.metrics.Histogram$DataPoint | init observe(2^-4), observe(2^-5); observe(2^-8) ‖ observe(2^-10); collect after; 3000 invocations | FAIL | TIMEOUT¹ | TIMEOUT¹ | BUG-SC (F1) |
| FindingCounterClearRaceTest | io.prometheus.metrics.core.metrics.StatefulMetric (via Counter) | inc ‖ clear; inc, collect after; 3000 invocations | FAIL | FAIL² | FAIL² | BUG-SC (F2); TOOL-GAP for sc/jmm |
| FindingCounterClearOrphanTest | io.prometheus.metrics.core.metrics.StatefulMetric (via Counter) | inc (NPE swallowed) ‖ clear; inc, collect after; 3000 invocations | FAIL | not run | not run | BUG-SC (F2) |

¹ The sc and jmm logs belong to the first version of the test, with the values 128, 256; 1024 ‖ 16384.
The current version (small values, `loopIterationsBeforeThreadSwitch = 40`) ran only under classic, because the
budget was spent.
Both checkers spend the time in `Buffer.run` (see the tool gaps).

² The sc and jmm failures are checker crashes, not results: "Check failed" in
`EventStructure.addObjectAllocationEvent` at `Arrays.asList` (see the tool gaps).

`BufferStripedActivationTest` was run under classic only, on purpose: it checks real-time order, and the
event-structure checkers verify against causal order (addendum B2).
The suspicion it tests turned out to be ruled out by the code: two observers on different stripes, one after the
other, split by a collection.
The activation loop (`Buffer.java`, lines 209–216) runs under `appendLock`, which an observer that sees the active
bit must take before it can finish.

## Findings

### F1. Histogram: a replayed observation creates a native bucket but never triggers the scale-down, so the bucket limit is exceeded — BUG-SC
- Test: `tests/FindingHistogramReplaySkipsScaleDownTest.kt`,
  log: `out/logs/FindingHistogramReplaySkipsScaleDownTest.classic.log`.
  Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and observed results (native-only, schema 0, at most 2 buckets, label value "a"):

  | Thread 1 | Thread 2 |
  |---|---|
  | observe(0.0625): void | |
  | observe(0.03125): void | |
  | observe(0.00390625): void | observe(9.765625E-4): void |
  | collect(): s=-1 z=0 b=[-5:1,-4:1,-2:2] n=4 sum=0.0986328125 | |

  The test prints the sequential results (the `PROM_PROBE` lines of the log).
  Both orders of the four observations end at `s=-2 z=0 b=[-2:2,-1:2] n=4 sum=0.0986328125`.
  The observed state has three buckets at schema −1 where the limit is two, and no sequential order reaches it.
- Explanation:
  `observe` checks the bucket limit only on the direct path (`Histogram.java`, lines 245–247:
  `if (!buffer.append(value)) { … maybeResetOrScaleDown(value, nativeBucketCreated); }`).
  `observeWithExemplar` (lines 260–262) is the same.
  While a `Buffer.run` is active, an observation that sees the active bit on its stripe (`Buffer.java`, line 104,
  `incrementAndGet`) is stored in the generation's buffer under `appendLock` (lines 118–156), and `append`
  returns `true`.
  The collector replays it at the end of the run through `observeFunction`, a `Consumer<Double>`
  (line 197, replay loop at lines 251–253).
  `Histogram` passes `this::doObserve` (`Histogram.java`, line 489 for `maybeScaleDown`, line 335 for a scrape,
  line 440 for a reset), so the `boolean` "new bucket created" that `doObserve` returns (line 292) is dropped.
  In the failing run, Thread 2's 2^-10 creates the third bucket and halves the resolution in `buffer.run`
  (line 468, `doubleBucketWidth`, `nativeSchema--` at line 602), while Thread 1's 2^-8 is buffered.
  The replay puts 2^-8 into the new bucket −4 at schema −1, and nothing checks the bucket count again.
  This is a plain interleaving: every shared access involved is volatile (`activeGeneration`), atomic (the
  stripes, `LongAdder`/`DoubleAdder`) or under a lock (`appendLock`, `observationLock`, `runLock`).
  It needs no weak-memory behaviour.
- Contract: `Histogram.Builder.nativeMaxNumberOfBuckets`, `Histogram.java`, lines 959–961:
  "If the number of native buckets exceeds the maximum, the nativeInitialSchema is decreased, i.e. the resolution
  of the histogram is decreased to reduce the number of buckets".
  `maybeResetOrScaleDown`, line 418: "Makes sure that the number of native buckets does not exceed
  nativeMaxBuckets."
- Hardware: not applicable.
  The failure is an interleaving and needs no CPU reordering, so there is nothing for jcstress to show beyond
  timing.
- Upstream: not found.
  Issues and PRs were searched with GET requests for replay, `nativeBucketCreated`, `doubleBucketWidth`,
  `maybeScaleDown` and native buckets.
  `Histogram.java` and `Buffer.java` on `main` on 2026-12-08 are identical to the 1.10.0 sources.
- Confidence:
  - High that the behaviour is real: classic interleaving on the real classes, and sequential results computed
    by the test itself.
  - Medium on severity: count and sum stay correct.
    Only the bucket limit is exceeded, until a later direct observation creates another bucket and scales the
    histogram down.
  - What would raise it: a maintainer's statement that the limit is meant to hold after every observation, or a
    real-JVM stress run (scrapes racing observers at the limit).
    sc and jmm were not run on the final version.

### F2. `StatefulMetric.getNoLabels` racing `clear()`: `inc()` throws `NullPointerException`, or caches a removed data point so later increments are never collected — BUG-SC
- Tests and logs:
  - `tests/FindingCounterClearRaceTest.kt`, log `out/logs/FindingCounterClearRaceTest.classic.log`.
  - `tests/FindingCounterClearOrphanTest.kt`, log `out/logs/FindingCounterClearOrphanTest.classic.log`.
  - Explanation: `explanations/F2.md`, story: `stories/F2.json` (the orphan run).
- Scenario and observed results (unlabelled `Counter`), first symptom (`FindingCounterClearRaceTest`):

  | Thread 1 | Thread 2 |
  |---|---|
  | inc(): NullPointerException #1 | clear(): void |
  | inc(): void | |
  | collect(): [1.0] | |

  `#1: java.lang.NullPointerException: Cannot invoke "io.prometheus.metrics.core.metrics.Counter$DataPoint.inc(long)"
  because "<local12>" is null at io.prometheus.metrics.core.metrics.Counter.inc(Counter.java:59)`.

  Second symptom (`FindingCounterClearOrphanTest`, where the racing `inc` swallows the NPE):

  | Thread 1 | Thread 2 |
  |---|---|
  | incIgnoringNpe(): void | clear(): void |
  | inc(): void | |
  | collect(): [0.0] | |

  Sequentially the counter shows `[1.0]` (inc, clear, inc; `PROM_PROBE` line) or `[2.0]` (clear, inc, inc).
  It never shows 0 after an increment that follows `clear()`.
- Explanation:
  `getNoLabels` reads the volatile `noLabels` (`StatefulMetric.java`, line 158), may store `labelValues()` into it
  (line 160), and reads it again for the return (line 162).
  `clear()` runs `data.clear()` and then `noLabels = null` (lines 150–151).
  If `clear()` runs between lines 160 and 162, `getNoLabels` returns `null` and `Counter.inc` throws at
  `Counter.java`, line 59.
  If `clear()` runs after `computeIfAbsent` has put the data point into `data` (line 132) and before line 160, the
  field ends up holding a data point that is no longer in the `ConcurrentHashMap`.
  Every later `inc()` goes there, and `collect()` (lines 56–58) finds the map empty, creates a fresh data point and
  reports 0, until the next `clear()`.
  This is a plain interleaving of volatile and `ConcurrentHashMap` accesses.
- Contract: Prometheus guidelines for client libraries, `docs/instrumenting/writing_clientlibs.md`, line 69 (prometheus/docs, copy in `upstream/writing_clientlibs.md`):
  "Client libraries MUST be thread safe."
  `StatefulMetric.clear`, line 148: "Reset the metric (remove all data points)." It puts no restriction on
  concurrent use.
- Hardware: not applicable (an interleaving bug).
- Upstream: known.
  prometheus/client_java#2751 (opened 2026-12-07, open) reports it, and PR #2752 (open) proposes a fix.
  `StatefulMetric.java` on `main` was still unchanged when checked.
- Confidence: high.

## Tool gaps and limitations met
1. **Event-structure replay crash at `Arrays.asList`** (sc and jmm, `FindingCounterClearRaceTest`).
   `java.lang.IllegalStateException: Check failed` is thrown in
   `EventStructure.addObjectAllocationEvent(EventStructure.kt:1355)`, called from `Arrays$ArrayList.<init>` in
   `StatefulMetric.labelValues` (line 119).
   Follow-ups show "Expected to replay event … but got ActorLabel(… End …)" and "… but got ThreadFinish".
   The allocation inside uninstrumented `java.util.Arrays` makes the replay diverge (close to L15/L29).
   Every unlabelled metric's first `inc()` goes through this path.
2. **`IllegalAccessError` for a public method declared in a package-private class.**
   It happened when `StatefulMetric.Builder.withoutExemplars()` was called from instrumented default-package test
   code: "failed to access class StatefulMetric$Builder from class PromSupportKt".
   It was avoided by disabling exemplars through `PrometheusProperties` (`tests/PromSupport.kt`, `freshConfig()`).
   The log of that run was overwritten by the rerun of `SummaryBufferTest`.
3. **Classic false PASS from the loop bound (L24b).**
   In the first version of `FindingHistogramReplaySkipsScaleDownTest` (values 128, 256; 1024 ‖ 16384), the `frexp`
   loop of `findBucketIndex` runs more than 10 times, and classic passed.
   With powers of two below 0.5 (at most 9 iterations) and `loopIterationsBeforeThreadSwitch = 40`, classic fails.
   The PASS log was overwritten by the FAIL run.
4. **Event-structure checkers too slow for `Buffer.run` (L26)**: three `ReentrantLock`s, 8 striped `AtomicLong`s
   and a `Thread.yield()` spin.
   Every sc and jmm run whose parallel part reaches `Buffer.run` timed out at 120 s, with one exception:
   sc of the one-collection scenario (`BufferHandoffOneCollectTest`) passed in 115 s.

Met and avoided, not counted: the "hash code 1 becomes 0" pitfall (GUIDE-RUN2 §6).
The metrics under test use the label value "a", and the finding's bucket indexes are negative (never the `Integer`
key 1).
The empty label list of an unlabelled counter has the hash code 1.
The traces show it hashed as 0, which is harmless here because every lookup computes the same hash.

## Notes
- JDK 17. All 18 `hunt-*` calls of the budget were used.
  The verifier should rerun `FindingHistogramReplaySkipsScaleDownTest` under sc and jmm, which will probably time
  out like every `Buffer.run` scenario.
- Overwritten logs:
  - the `IllegalAccessError` run of `SummaryBufferTest`;
  - the first classic PASS of `FindingHistogramReplaySkipsScaleDownTest`.
  - The `.sc.log` and `.jmm.log` of `FindingHistogramReplaySkipsScaleDownTest` belong to its first version.
- `System.nanoTime()` is constant under the checkers (1337 in the traces), so `Buffer.run`'s spin-wait timeout
  (line 222) never fires in a test.
  A collector therefore waits until all counted observations are done, as in a fast real run.
- Untested remark from code reading, not a candidate:
  - When an observer waiting for buffer space is interrupted (`Buffer.java`, lines 138–141), `append` returns
    `false` after the stripe was already counted, and the caller then observes directly during the active
    generation.
  - Whether the collector's `count.sum() == expectedCount` check then waits for the right number of observations
    needs a full buffer (`maxBufferSize`) plus an interrupt.
    That is beyond a model-checking scenario.
- Same pattern as F1, also untested: the re-observation after a reset (`Histogram.java`, lines 447–456) skips the
  bucket check too.
  It follows a reset that has cleared all buckets, so it cannot exceed the limit by itself.
