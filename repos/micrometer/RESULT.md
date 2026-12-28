# micrometer-metrics/micrometer — io.micrometer:micrometer-core:1.18.0

## Scope
Micrometer's meters are recorded from application threads, while a poller thread and a publishing thread read and roll
them over. Four structures were tested, all with plain interleaving and relaxed-memory risks visible in the source:

- `distribution.TimeWindowMax`: the decaying maximum behind `max()` of every step, cumulative and Dropwizard timer
  and distribution summary. It rotates a ring of `AtomicLong` buckets with a CAS on a `rotating` flag.
- `step.StepValue`, through `StepLong`: the step roll-over behind `StepCounter` and the other step meters of the push
  registries (CAS on `lastInitPos`, volatile `previous`).
- `distribution.StepBucketHistogram`: the `StepValue` subclass for delta histograms (read and reset of an
  `AtomicLongArray`). Used upstream by the SignalFx registry.
- `composite.CompositeMeterRegistry` with `composite.AbstractCompositeMeter`: a registry added while meters are created
  and incremented. `MeterRegistry.getOrCreateMeter` is on this path.

The tests drive time with a hand-moved clock (`ManualClock` in `tests/Support.kt`): a step or expiry of 1 ms, and
`tick()` moves the clock by 1 ms.

Left out:
- `AbstractTimeWindowHistogram` and its subclasses `TimeWindowPercentileHistogram` and
  `TimeWindowFixedBoundaryHistogram`: by reading, `rotate()` has the shape of F1
  (`AbstractTimeWindowHistogram.java:203-235`, the elapsed time computed at line 204, before the CAS at line 210). Not
  tested because of the 4-structure budget. `HdrTimeWindowHistogram` also depends on HdrHistogram, a separate library.
- `TimeWindowSum` reads `System.currentTimeMillis()` directly (`TimeWindowSum.java:46, 77`), so a test cannot control
  its time.
- `StepTuple2`, `StepDouble` and the step function meters: they build on the `StepValue` pattern of F2 and were not
  tested separately.
- `MeterRegistry.getOrCreateMeter`/`remove` on their own: compared by reading with the first run's Dropwizard
  findings. F67's shape is absent: a lost creation race re-checks `meterMap` under `meterMapLock`
  (`MeterRegistry.java:711-714`), and `remove` takes the same lock (lines 837-857). F86's exact shape is absent too:
  the meter-added listeners (lines 738-740) and the meter-removed listeners (lines 851-853) both run under
  `meterMapLock`, so they cannot be notified out of order. F4 is the related shape that is present: the composite
  builds its view from two sources, the listener and a scan of `meterMap`, and the two are not updated atomically.
  The unguarded `preFilterIdToMeterMap.get` (line 689, documented at lines 108-113) falls back to the
  `ConcurrentHashMap` lookup when it misses, so a racy miss only costs the slow path.

## Results
Random tests: 8 scenarios × 1000 invocations, 2 threads × 2 operations, 1 before, 1 after. Finding tests: one custom
scenario, 10,000 invocations. Checker timeout 120 s, JDK 17.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| TimeWindowMaxTest | io.micrometer.core.instrument.distribution.TimeWindowMax | record(v), poll(), tick() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingTimeWindowMaxDoubleRotateTest | io.micrometer.core.instrument.distribution.TimeWindowMax | custom: record(5), tick(); poll() ‖ poll() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| StepValueTest | io.micrometer.core.instrument.step.StepValue (StepLong) | add(v), poll(), tick() | FAIL | FAIL | FAIL | BUG-SC (F2) for classic and sc; the jmm failure is LINCHECK-FALSE-POSITIVE (F6) |
| FindingStepValueStalePollTest | io.micrometer.core.instrument.step.StepValue (StepLong) | custom: add(5), tick(); poll() ‖ poll() | FAIL | FAIL | FAIL | BUG-SC (F2) |
| StepBucketHistogramTest | io.micrometer.core.instrument.distribution.StepBucketHistogram | record(v), snapshot(), tick() | FAIL | FAIL | FAIL | BUG-SC (F2's window in the subclass) |
| FindingStepBucketHistogramLostCountTest | io.micrometer.core.instrument.distribution.StepBucketHistogram | custom: record(5), tick(); snapshot() ‖ record(5); tick(), snapshot() | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingCompositeAddLostChildTest | io.micrometer.core.instrument.composite.CompositeMeterRegistry | custom: inc() ‖ addR2(); r2Count() | FAIL | CRASH | CRASH | BUG-SC (F4); sc/jmm: TOOL-GAP |
| FindingCompositeChildrenPublicationTest | io.micrometer.core.instrument.composite.AbstractCompositeMeter (through CompositeMeterRegistry.add) | custom: inc(); addR2() ‖ inc(); r1Count() | TIMEOUT | CRASH | CRASH | TOOL-GAP |
| io.micrometer.core.instrument.composite.FindingCompositeChildrenDirectAddTest | io.micrometer.core.instrument.composite.AbstractCompositeMeter (CompositeCounter) | custom: addR2() ‖ inc(); r1Count() | PASS | PASS | FAIL | BUG-JMM-WEAK (F5) |

In the CRASH cells, the experimental checker failed with internal errors (see Tool gaps). The status the scripts
print for them is `FAIL`.

## Findings

### F1. `TimeWindowMax` rotates twice for one elapsed step, so `poll()` returns 0 while a sample still counts — BUG-SC
- Test: `tests/FindingTimeWindowMaxDoubleRotateTest.kt`, log: `out/logs/FindingTimeWindowMaxDoubleRotateTest.classic.log`
  (`.sc.log` and `.jmm.log` give the same result). Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and results (ring of 2 buckets, rotation every 1 ms):

  | Thread 1 | Thread 2 |
  |---|---|
  | record(5): void | |
  | tick(): void | |
  | poll(): 5 | poll(): 0 |

  Random test (`TimeWindowMaxTest`, all three checkers): `record(3), tick()`, then `poll(): 0` ‖ `record(3)`.
- Explanation: `rotate()` computes `timeSinceLastRotateMillis` from the volatile `lastRotateTimestampMillis`
  (`TimeWindowMax.java:131-132`, field at line 46). Only then does it take the `rotating` flag with
  `rotatingUpdater.compareAndSet` (line 138). Inside `synchronized (this)` it never re-reads the timestamp
  (lines 144-164). Thread 2 is switched out between lines 132 and 138. Thread 1 rotates once (clears bucket 0,
  `currentBucket` = 1, timestamp = 1) and frees the flag (line 168). Thread 2 then wins the CAS and rotates again with
  its stale elapsed time: it clears bucket 1, which holds the sample (line 157), and sets the timestamp to 2, one step
  ahead of the clock (line 162). The CAS only excludes overlapping rotations, not a rotation that starts after another
  one has finished.
- Contract: `DistributionStatisticConfig.java:408-413`: "Samples are accumulated to such statistics in ring buffers
  which rotate after this expiry, with a buffer length of bufferLength, hence complete expiry happens after this
  expiry * buffer length." With an expiry of 1 ms and 2 buckets, the sample of time 0 counts until time 2. At time 1,
  `poll()` returned 0.
- Hardware: an interleaving bug that needs no reordering. Not store buffering, so no jcstress run.
- Upstream: not found. Searched for TimeWindowMax, rotate race and concurrent rotation. #2647 and PR #7754 (closed,
  not merged) concern long idle gaps. `TimeWindowMax.java` on main is identical to 1.18.0.
- Confidence: high. The window is short (a thread delayed between two adjacent lines while another completes a
  rotation), but recording threads and the publisher all call `rotate()` at every boundary.

### F2. `StepValue.poll()` returns the value of the step before the last completed one while another thread rolls over — BUG-SC
- Test: `tests/FindingStepValueStalePollTest.kt`, log: `out/logs/FindingStepValueStalePollTest.classic.log` (sc and
  jmm give the same result). Explanation: `explanations/F2.md`, story: `stories/F2.json`.
- Scenario and results (step 1 ms):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(5): void | |
  | tick(): void | |
  | poll(): 0 | poll(): 5 |

  The random tests show the same: `StepValueTest` (classic, sc: `poll(): 0` ‖ `poll(): 3`) and
  `StepBucketHistogramTest` (all three checkers: `snapshot(): [0, 0]` ‖ `snapshot(): [1, 0]`).
- Explanation: `rollCount` (`StepValue.java:68-79`) first moves `lastInitPos` with a CAS (line 71). Then it takes and
  resets the finished step's value (line 72; for `StepLong`, `current::sumThenReset`, `StepLong.java:33`). Only then
  does it store the volatile `previous` (line 77, field at line 40). A concurrent `poll()` after the CAS sees
  `lastInitPos` at the new step, skips the roll-over (lines 70-71) and returns `previous` (line 86) before line 77
  runs. It gets the value of the step before. Plain interleaving: one thread switch between lines 71 and 77.
- Contract: `StepValue.java:24-26`: "Tracks 'values' for periods (steps) of time. The previous step's value is
  obtained by calling poll." `StepValue.java:82`: "@return The value for the last completed interval."
  `StepCounter.java:23-25`: "count() will report the number of events in the last complete interval". Concurrent
  polls are normal. `StepMeterRegistry.java:126-129` schedules `pollMetersToRollover` (lines 191-196), which calls
  `count()` on every meter at each step start. The publishing thread (`PushMeterRegistry.java:112-116`) and user code
  read the same meters. A publish that falls into the window sends the value of the step before, and the finished
  step is never sent.
- Hardware: interleaving bug, not SB; no jcstress.
- Upstream: not found. Searched for StepValue, rollCount, step race and poll concurrency. Main is identical to 1.18.0.
  The same window was reported in this run for Netflix Spectator's `StepLong` (`repos/spectator`, F1); Micrometer's
  `StepValue` follows that design.
- Confidence: high that it happens. The poller runs 1 ms into the step (`StepMeterRegistry.java:198-202`) and the
  publish 2 ms plus a random offset into it (`PushMeterRegistry.java:167-175`). So the publisher hits the window only
  when the poller thread is delayed inside `rollCount`.

### F3. `StepBucketHistogram` loses a sample recorded while the step rolls over — BUG-SC
- Test: `tests/FindingStepBucketHistogramLostCountTest.kt`, log:
  `out/logs/FindingStepBucketHistogramLostCountTest.classic.log` (sc and jmm give the same result). Explanation:
  `explanations/F3.md`, story: `stories/F3.json`.
- Scenario and results (step 1 ms, buckets 10 and 20; 5 counts in the bucket "≤ 10"):

  | Thread 1 | Thread 2 |
  |---|---|
  | record(5): void | |
  | tick(): void | |
  | snapshot(): [1, 0] | record(5): void |
  | tick(): void | |
  | snapshot(): [0, 0] | |

  The second sample had to appear in one of the two steps (`[2, 0]` then `[0, 0]`, or `[1, 0]` then `[1, 0]`).
- Explanation: `valueSupplier` (`StepBucketHistogram.java:63-72`) holds `synchronized (fixedBoundaryHistogram)`
  around two passes. `getCountAtBuckets()` reads each count with `values.get(i)` (`FixedBoundaryHistogram.java:89`),
  then `reset()` writes `values.set(i, 0)` (lines 45-49). `recordLong` (`StepBucketHistogram.java:48-50`) calls
  `FixedBoundaryHistogram.record`, which does `values.incrementAndGet(index)` (line 54) without the lock. An
  increment between the read and the reset is erased without being read. A per-bucket `getAndSet(i, 0)` would not
  lose it. `StepLong` avoids the problem with `LongAdder.sumThenReset`.
- Contract: `StepBucketHistogram.java:26-28`: "A Histogram implementation which inherits the behaviour of step meters,
  i.e. read and reset behaviour". `StepValue.java:82`: "The value for the last completed interval."
- Hardware: interleaving bug, not SB; no jcstress.
- Upstream: not found (searched for StepBucketHistogram; #4954, #3774 and #3845 are unrelated). Main is identical
  to 1.18.0.
- Confidence: medium. The loss is real and plain. But the contract does not promise exact bucket counts in so many
  words, and the maintainers may accept a rare lost sample in a histogram (addendum B4).

### F4. A registry added to a `CompositeMeterRegistry` while another thread creates a meter never gets that meter — BUG-SC
- Test: `tests/FindingCompositeAddLostChildTest.kt`, log: `out/logs/FindingCompositeAddLostChildTest.classic.log`.
  Explanation: `explanations/F4.md`, story: `stories/F4.json`.
- Scenario and results (composite with `r1`; `r2` added in parallel):

  | Thread 1 | Thread 2 |
  |---|---|
  | inc(): void | addR2(): void |
  | r2Count(): null | |

  `inc()` is `composite.counter("c").increment()`, `addR2()` is `composite.add(r2)`, and `r2Count()` is the count of
  `c` in `r2` (`null`: `r2` has no meter `c`).
- Explanation: `getOrCreateMeter` creates the meter under `meterMapLock` (`MeterRegistry.java:711, 729`). It runs the
  meter-added listeners (lines 738-740) before `meterMap.put` (line 741). The composite's listener links the meter to
  `nonCompositeDescendants` under `registriesLock` (`CompositeMeterRegistry.java:68-71`). `add(registry)` takes
  `registriesLock` (lines 147-156). Its `updateDescendants` links the new registry only to the meters that
  `getMeters()` returns (lines 229-233; `getMeters` reads `meterMap` without `meterMapLock`, `MeterRegistry.java:420`).
  Then it publishes the new `nonCompositeDescendants` (line 238). Classic trace: thread 1's listener links the meter
  to `{r1}` and thread 1 is switched out inside `meterMap.put`. Thread 2's `add(r2)` then finds no meters. The meter
  is linked to neither side, and nothing repairs it: `updateDescendants` runs only when the set of registries changes.
- Contract: the reference documentation, `docs/modules/ROOT/pages/concepts/registry.adoc` on the default branch.
  Line 68: "It is OK to add registries _after_ meters have been created with code like `Metrics.counter(...)`. These
  meters are added to each registry, as it is bound to the global composite." Line 34: "The simple registry counter
  is incremented, along with counters for any other registries in the composite." The note at line 37 advises
  registering meters after configuration, but it only says that recordings made before the add are not reflected.
  So does the warning at `CompositeMeterRegistry.java:142-145`.
- Hardware: interleaving bug, not SB; no jcstress.
- Upstream: issue #280 (2017, "Race condition in CompositeMeterRegistry#add") reported this race and was closed by
  commit b432595. PR #1628 (2019, the fix of #1622 "Lost Counter increments when registering Counters from multiple
  threads...") moved `meterMap.put` after the listeners, the order that leaves this window. No open issue found.
  Main has the same code.
- Confidence: high. In applications this needs a registry added at runtime (for example to `Metrics.globalRegistry`)
  while another thread registers a meter.

### F5. `CompositeCounter.increment()` throws `NullPointerException` while a registry is linked in — BUG-JMM-WEAK
- Test: `tests/FindingCompositeChildrenDirectAddTest.kt` (package `io.micrometer.core.instrument.composite`,
  because `CompositeMeter` is package-private), log:
  `out/logs/io.micrometer.core.instrument.composite.FindingCompositeChildrenDirectAddTest.jmm.log`. Explanation:
  `explanations/F5.md`, story: `stories/F5.json`. Litmus tests: `herd/CompositeChildrenPublish*.litmus`.
- Scenario and results (composite counter `c` with its child in `r1`; `r2` already holds a counter `c`):

  | Thread 1 | Thread 2 |
  |---|---|
  | addR2(): void | inc(): NullPointerException |
  | r1Count(): 1.0 | |

  The exception is "Cannot invoke `Counter.increment(double)` because `<local32>` is null", at
  `CompositeCounter.java:32`. classic and sc pass the scenario.
- Explanation: `AbstractCompositeMeter.add` (`AbstractCompositeMeter.java:76-88`) copies `children` into a new
  `IdentityHashMap` (line 79) and puts the new child (line 80). The JDK's `put` writes the key slot, the value slot
  and `size` with plain stores (`IdentityHashMap.java:449-451` in the JDK 17 trace). Then `add` stores the map in the
  plain field `children` (line 81; declared plain at line 37). The `childrenGuard` CAS (lines 77, 85) only keeps
  writers apart. `CompositeCounter.increment` (`CompositeCounter.java:30-34`) reads `children` plainly
  (`AbstractCompositeMeter.java:50`) and iterates the values. In the jmm execution the reader sees the new map
  (`children` read from `T0:222`, `size` = 2 from `T0:221`), both slots of `r1` (from `T0:196`, `T0:197`) and the key
  `r2` (from `T0:219`). But it reads the value slot next to `r2` from the array's allocation (`T0:100`), not from the
  store of `c2` (`T0:220`). The iterator returns `null` (`IdentityHashMap.java:835`), and `c.increment(amount)` throws.
  The same reordering can hide the slots of an existing child; then `increment` silently skips it. This is unsafe
  publication through a data race.
- Contract: `registry.adoc` (as above) line 34, "The simple registry counter is incremented, along with counters for
  any other registries in the composite.", and line 68: adding registries after meters are created is supported. An
  `increment()` that throws `NullPointerException` into application code breaks the evident contract of
  `Counter.increment`.
- Hardware: not store buffering; it needs store-store reordering on the writer. HotSpot's allocation barrier
  (addendum B1) does not help: the last allocation, the map copy, comes before the `put`, and no barrier separates the
  slot stores from the `children` store. herd7:
  - `herd/CompositeChildrenPublish.java.litmus` (JAM21): Sometimes.
  - `herd/CompositeChildrenPublish.litmus` (AArch64: CASAL, DMB ISHST, STR slot, STR children, STLR guard; reader LDR
    with an address dependency): Sometimes.
  - `herd/CompositeChildrenPublish.x86-litmus` (x86-TSO): Never.
  - With `children` volatile (`herd/CompositeChildrenPublishVolatile.java.litmus`, `.litmus`): Never under JAM21 and
    Arm.

  So it cannot reproduce on this x86-64 machine. No jcstress run, because the candidate is not SB.
- Upstream: not found. Searched for AbstractCompositeMeter, children visibility and composite NullPointerException.
  The field is plain on main and in v1.14.0 to v1.17.0 (`upstream/AbstractCompositeMeter-v1.1*.java`). #6846 (the
  switch to `IdentityHashMap` for JIT) and #7345 (spin locks) do not discuss visibility.
- Confidence: medium. JAM21 and the Arm model allow it, but no hardware reproduction exists. Raising it needs a
  jcstress run on AArch64 or a review by the maintainers. The fix is to make `children` volatile, as the
  `...Volatile` litmus tests show.

### F6. `StepValueTest` jmm: a `LongAdder` add lost inside `Striped64` — LINCHECK-FALSE-POSITIVE
- Log: `out/logs/StepValueTest.jmm.log`. Scenario: `tick()`; then `add(3), add(3)` ‖ `add(3), add(4)`; then
  `poll(): 9` (expected 13).
- Thread 0 creates `Cell#8` with value 3 (`T0:44`, `T0:45`, `Striped64.java:126`). It takes `cellsBusy` with a CAS
  (`T0:52`) and stores the cell in a slot with a plain write (`T0:57`, `Striped64.java:248`). Thread 1 reads the cell,
  reads its value as the allocation's 0 (`T1:45`, `LongAdder.java:90`), and its `CAS(0, 4)` succeeds (`T1:50`). The
  coherence order `T0:44 -> T1:50 -> T0:45` lets the constructor's write of 3 overwrite the add. This is open defect
  L11 ("a CAS reads the default 0 of a freshly attached `Cell`") together with L10, the same report as
  `repos/jdk` `FindingLongAdderLostAddTest`. Not a Micrometer finding.

## Tool gaps and limitations met
1. **New: `IdentityHashMap.NULL_KEY` crashes the snapshot tracker.** All three checkers failed after the first
   invocation with `NullPointerException at SnapshotTracker.restoreValues(SnapshotTracker.kt:118)`. The tracker
   records the static `IdentityHashMap.NULL_KEY`, which `maskNull`/`unmaskNull` read. It keeps that object as a key of
   its own `IdentityHashMap`, where the key reads back as `null`. javap shows these two methods as the only readers of
   `NULL_KEY`. Workaround: a guarantee that runs `java.util.IdentityHashMap.maskNull`/`unmaskNull` as ignored sections
   (`ignoreIdentityHashMapNullKey()` in `tests/Support.kt`, inline in the F5 test). Logs:
   `out/logs/toolgap-identityhashmap-nullkey/`. This is not in `LINCHECK-OPEN-DEFECTS.md`. Every
   `CompositeMeterRegistry` and `IdentityHashMap` test meets it.
2. **Replay error in `MeterRegistry.getMeters` (sc, jmm).** The experimental checker fails with
   `Expected to replay event with label [..] Alloc(UnmodifiableRandomAccessList@109) but got Write(ArrayList@108::a, 106)`
   inside `getMeters()` (`Arrays.asList` and `Collections.unmodifiableList`, `MeterRegistry.java:416-420`), which
   `updateDescendants` calls, and then with `Check failed.` errors. This is the `Arrays$ArrayList` allocation-replay
   shape noted under L20/L15. As a result, F4 has no sc/jmm verdict and the full `CompositeMeterRegistry.add` path had
   to be cut for F5 (`FindingCompositeChildrenDirectAddTest` calls `AbstractCompositeMeter.add` directly).
3. **sc: `NullPointerException` in `ExecutionImpl.add` (`Execution.kt:198`)** at thread start, followed by "The
   execution has hung" for both threads (`out/logs/FindingCompositeChildrenPublicationTest.sc.log`).
4. **L32 false hang (classic).** The `registriesLock` spin (`CompositeMeterRegistry.java:195-206`) was reported as a
   livelock. Meanwhile the lock holder's `IdentityHashMap` scans (64-slot tables, 32 iterations each) were preempted
   as "active lock detected". The composite tests raise `loopIterationsBeforeThreadSwitch = 100` and
   `loopBound = 500` (`longFiniteLoops()` in `tests/Support.kt`). Logs of the run without it:
   `out/logs/run2-nullkey-workaround/`.
5. **L10/L11 `LongAdder` false positive** under jmm (F6).
6. **classic TIMEOUT.** classic did not finish the full-path publication scenario (`FindingCompositeChildrenPublicationTest`,
   with the raised loop bounds) within 120 s.

## Notes
- Hunt calls: 17 of 18 used (fetch, compiles, and the runs that produced `out/logs/`). One jcstress run was allowed
  and none was used: no candidate is store buffering.
- JDK 17. `micrometer-core` 1.18.0 with `micrometer-commons`, `micrometer-observation`, HdrHistogram 2.2.2 and
  jspecify. No slf4j, so Micrometer logs through `java.util.logging`.
- The composite tests switch the JUL root logger to `OFF` and run the registry code once in a companion `init`
  (`MicrometerWarmUp` in `tests/Support.kt`). This keeps class initialisers and the static `WarnThenDebugLogger`
  state of `CompositeMeterRegistry.add` (lines 142-145) out of the explored executions.
- `FindingCompositeAddLostChildTest` ran three times: without the `NULL_KEY` guarantee (crash), with it but with the
  default loop bounds (classic false hang), and in its final form. The logs of the first two are kept in the
  subdirectories named above. A random `CompositeMeterRegistryTest` was written but never run (budget, and the
  replay error of gap 2 would hit it). It was deleted.
- `FindingCompositeChildrenPublicationTest` is kept as the evidence for gaps 2, 3 and 6. Its jmm run crashed before
  any verdict.
- Every main-branch file compared (`upstream/main-*.java`: `TimeWindowMax`, `StepValue`, `StepBucketHistogram`,
  `FixedBoundaryHistogram`, `MeterRegistry`, `CompositeMeterRegistry`, `AbstractCompositeMeter`,
  `AbstractTimeWindowHistogram`) is byte-identical to the 1.18.0 source. The latest releases are 1.18.0, 1.17.3 and
  1.16.9 (2026-11-19).
