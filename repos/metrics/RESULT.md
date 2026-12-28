# dropwizard/metrics — io.dropwizard.metrics:metrics-core:4.2.40

Scout pass: 9 of the 10 allowed `hunt-*` calls (1 `hunt-fetch`, 1 `hunt-compile`, 5 `hunt-run-class`, 2 `hunt-run`), no jcstress.
JDK 17 (the default). Library line numbers refer to `sources/com/codahale/metrics/` (the 4.2.40 sources jar),
JDK line numbers are the ones printed in the logs.
v4.2.40 is the latest 4.2.x release (2026-08-28); `MetricRegistry`, `SharedMetricRegistries` and
`SlidingTimeWindowMovingAverages` are byte-identical on the default branch `release/4.2.x` (copies in `upstream/core/`).

## Scope

Threading contract. The Javadoc of the tested classes says nothing about threads; the manual states it once for
the whole library (`docs/source/manual/core.rst:33`, copy in `upstream/docs/`):
"Like all Metrics classes, ``SharedMetricRegistries`` is fully thread-safe."
Any thread may call any method; there are no single-writer roles.

Where relaxed memory can matter (GUIDE §3a). The library has no relaxed access mode at all (no `lazySet`, `Unsafe`,
`VarHandle`; two field updaters on volatile fields). Non-volatile, non-final fields that threads share without a lock
exist in exactly one class, `SlidingTimeWindowMovingAverages`: `oldestBucketIndex` (:46), `currentBucketIndex` (:51),
`oldestBucketTime` (:62). Everything else is volatile, atomic, `synchronized` or final, so it can only have plain
interleaving bugs.

Chosen (three structures, the scout cap):

1. `com.codahale.metrics.SlidingTimeWindowMovingAverages`, used through `com.codahale.metrics.Meter` — §3a category 2.
2. `com.codahale.metrics.MetricRegistry` — category 4: check-then-act sequences over a `ConcurrentHashMap` and
   listener notifications.
3. `com.codahale.metrics.SharedMetricRegistries` — category 4; the class the manual names in its thread-safety sentence.

Tested only against what is promised: `Meter.getCount()` and the sliding-window "rates" (this implementation returns the
number of events in the last 60/300/900 one-second buckets, `SlidingTimeWindowMovingAverages.java:128-131`, 176-196);
each finding says which sentence of the documentation the outcome contradicts and where the documentation is silent.
No rate is read concurrently with a mark (summing 60 buckets is not atomic and is not claimed to be).

Left out, and why:

- `Counter`, `Histogram.getCount`, `Meter.getCount` on their own: one-line wrappers of the JDK's `LongAdder`
  (covered by the `jdk` repository; `sum()` is documented as "NOT an atomic snapshot").
- `Meter` with the default `ExponentialMovingAverages` / `EWMA`: volatile fields and `LongAdder` only; rates documented
  as exponentially weighted averages. Not tested (structure cap); see Notes for a source-level observation.
- The reservoirs — `LockFreeExponentiallyDecayingReservoir` (volatile + CAS + final + `ConcurrentSkipListMap`, random
  priorities, documented "looser guarantees"), `ExponentiallyDecayingReservoir` (read-write lock), `UniformReservoir`
  (`AtomicLong`, `AtomicLongArray`), `SlidingWindowReservoir` (`synchronized`), `SlidingTimeWindowReservoir`,
  `SlidingTimeWindowArrayReservoir` + `ChunkedAssociativeLongArray` (`synchronized`, soft references):
  no plain shared access, statistical snapshots, and every `getSnapshot()` goes through `Arrays.copyOf` / `toArray` /
  `Arrays.sort` in `UniformSnapshot` / `WeightedSnapshot`, which the event-structure checker cannot follow
  (known pitfalls; not tried).
- `CachedGauge` (`AtomicLong`, `AtomicReference` only), `DefaultSettableGauge` (one volatile field),
  `NoopMetricRegistry` (stateless).
- `InstrumentedExecutorService`, `InstrumentedScheduledExecutorService`, `InstrumentedThreadFactory`,
  `ScheduledReporter` and the reporters: thread pools and I/O.
- All other modules (`metrics-jmx`, `metrics-healthchecks`, `metrics-jvm`, …): not fetched.

## Results

Custom scenarios only (`iterations(0)`), at most 10 000 executions per scenario.
`hunt-run-class` ran `jmm`, then `sc` when `jmm` did not pass, then `classic` when `sc` did not pass either;
the two `classic` cells of the first and third row come from separate `hunt-run` calls.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SlidingWindowMeterStaleIndexTest | com.codahale.metrics.SlidingTimeWindowMovingAverages (through com.codahale.metrics.Meter) | two custom scenarios: tick, count ‖ mark; tick ‖ mark, mark; one-minute rate in the post part | PASS (10 000 + 10 000 interleavings, cap reached) | PASS (16 + 17 executions, exhausted) | FAIL (scenario 1, 2nd execution) | BY-DESIGN, provisional — relaxed-memory only, store buffering (F1) |
| SlidingWindowMeterTickOverlapTest | same, first 15 minutes of the meter | custom: tick ‖ tick; mark and one-minute rate in the post part | FAIL | FAIL | FAIL | BUG-SC, candidate (F2) |
| SlidingWindowMeterWipedWindowTest | same, meter older than 15 minutes, `Meter.mark()` only | custom: markAfter; markAfter ‖ markAfter; oneMinuteRate | FAIL | not run | not run | BUG-SC, candidate (F2) |
| com.codahale.metrics.SharedMetricRegistriesDefaultTest | com.codahale.metrics.SharedMetricRegistries | custom: setDefault ‖ tryGetDefault; tryGetDefault in the post part | FAIL | FAIL | FAIL | BUG-SC, candidate (F3) |
| MetricRegistryChildMirrorTest | com.codahale.metrics.MetricRegistry (a registry registered inside another one) | custom: counter; remove ‖ counter; mirrored in the post part | FAIL | FAIL | FAIL | BUG-SC, candidate (F4) |
| MetricRegistryGetOrAddVsRemoveTest | com.codahale.metrics.MetricRegistry | custom, 3 threads: counter ‖ counter ‖ remove | FAIL | FAIL | FAIL | BUG-SC, candidate, known upstream (F5) |

`sc` and `jmm` of `SlidingWindowMeterWipedWindowTest` were not run on purpose (known pitfall, see Tool gaps).
Every FAIL of `sc` / `classic` shows the same results table as the `jmm` FAIL of the same class.

## Findings

All five entries are *candidates* of a scouting pass; each states what is verified and what is not.

### F1. `Meter` + `SlidingTimeWindowMovingAverages`: a mark is counted in the bucket of the previous tick although the ticking thread still read a count of 0 afterwards — BY-DESIGN (provisional); relaxed-memory only, store buffering
- Test: `tests/SlidingTimeWindowMeterTests.kt`, class `SlidingWindowMeterStaleIndexTest`, scenario 1;
  logs `out/logs/SlidingWindowMeterStaleIndexTest.{jmm,sc,classic}.log`; litmus tests `herd/Stwma*.litmus`, `out/logs/herd.log`.
- Scenario and observed results (`jmm`):

  | Thread 1 | Thread 2 |
  |---|---|
  | tick(1): void | mark(1): void |
  | count(): 0 | |
  | oneMinuteRateAfter(59): 0 (post part) | |

  `tick(1)` moves the clock to second 1 and calls `tickIfNecessary()`, the first statement of `Meter.mark()` and of
  every rate getter (`Meter.java:69, 81, 87, 103`). `count(): 0` puts the mark after the count, hence after the tick:
  the event belongs to second 1 and is 59 seconds old when the one-minute rate is read, so every sequential order
  that has `count(): 0` ends with a rate of 1.
- Explanation (store buffering; the two stores are a plain write and a release-mode CAS):
  - thread 1: `lastTick.compareAndSet(..)` (`SlidingTimeWindowMovingAverages.java:105`, volatile; `T0:32`), then
    `currentBucketIndex = ..` (107, **plain** write; `T0:39 Write Plain …currentBucketIndex write=1`), then in `count()`
    `LongAdder.sum()` reads `Meter.count`'s `base` (`Meter.java:76` → `LongAdder.java:122`, volatile read;
    `T0:59 … base read=0`, `rf: T-1:0`, the initial value).
  - thread 2, `Meter.mark()`: reads `lastTick` (`:98`, volatile; `T1:10 read=1000000000`, `rf: T0:32`, so it does not
    tick itself), `count.add(1)` (`Meter.java:70` → `LongAdder.java:87` → `Striped64.casBase`, `Striped64.java:181`,
    `weakCompareAndSetRelease`; `T1:29 Write Release …base write=1`), then `update()` reads `currentBucketIndex`
    (`Meter.java:71` → `SlidingTimeWindowMovingAverages.java:93`, **plain** read; `T1:35 … read=0`, `rf: T-1:0`)
    and adds the event to bucket 0.
  - Each thread misses the other's store. The happens-before frontier of thread 2 contains `T0:32` (the CAS) but
    not `T0:39`: nothing orders a plain store after a CAS before another thread's later plain load.
  - The stale index is the one of the previous tick. In the scenario that is one second earlier; after an idle
    period of N seconds it is N seconds earlier, so the event is aged by N seconds.
- Contract — the documentation does **not** promise the property the test assumes (linearizable `mark` / `getCount` /
  rate). What the outcome would contradict if read strictly is the class Javadoc
  (`SlidingTimeWindowMovingAverages.java:12-16`): "The averages are unweighted, i.e. they include strictly only the
  events in the sliding time window, every event having the same weight", together with the manual's
  "Like all Metrics classes, … is fully thread-safe".
  Under plain interleavings a mark that *overlaps* a tick already lands in the old bucket, and that is linearizable;
  the relaxed-only part is that the mark is provably later than the tick. The effect is one misattributed event.
  Hence BY-DESIGN, provisional; it would be BUG-JMM-SB if the Javadoc sentence is taken as a promise.
- Hardware: jcstress not run (scout mode). Models: JAM21 allows the distilled shape (`StwmaTickSb.java.litmus`: Sometimes)
  and forbids it when the index is volatile (`StwmaTickSbVolatileIndex.java.litmus`: Never); the Arm model allows it
  with `CASAL`/`CASL` and with LL/SC (`StwmaTickSb-lse.litmus`, `-llsc.litmus`: Sometimes); herd7's x86-64 TSO model
  allows it (`StwmaTickSb-x86.litmus`, the locked instructions written as `XCHG`: Sometimes; `sc.cat`: Never).
  On real x86 the window is the life of one store-buffer entry: it needs the ticking thread to load `Meter.count`
  before its store of the index has drained, and its next locked instruction closes the window
  (in `Meter.mark()` that is `count.add`, right after the tick).
- Upstream: the race on `currentBucketIndex` is known — issue #3347 "SlidingTimeWindowMovingAverages data race"
  (2023-05-08, by the author of `LockFreeExponentiallyDecayingReservoir`), closed "not planned" by the stale bot on
  2023-11-19 without a maintainer comment; the code is unchanged on `release/4.2.x`.
- Verified: `jmm` FAIL, `sc` PASS (exhausted), `classic` PASS (cap reached); the execution explained from the graph and
  the source lines; JAM21, Arm and x86-TSO verdicts. Not verified: any hardware run.
  Scenario 2 of the class (thread 2 marks 1 and then 2 events during the tick; a rate of 1 would mean the first mark
  used the new bucket and the second the old one, i.e. read-read incoherence) passed `sc` and `classic` but was never
  reached by `jmm`, which stops at the first failing scenario; JAM21 allows the distilled shape
  (`StwmaBucketCorr.java.litmus`: Sometimes).
- Confidence: high that the models allow the outcome; high that its practical weight is negligible.
  A statement by the maintainers that per-second attribution is part of the contract would turn it into a bug;
  a jcstress run would only tell whether x86 hardware exhibits it.

### F2. `SlidingTimeWindowMovingAverages`: the bodies of two ticks overlap; the older tick stores a stale bucket index and, once the meter is older than 15 minutes, resets 899 of the 900 buckets — BUG-SC (candidate)
- Tests: `tests/SlidingTimeWindowMeterTests.kt`, classes `SlidingWindowMeterTickOverlapTest` and
  `SlidingWindowMeterWipedWindowTest`; logs `out/logs/SlidingWindowMeterTickOverlapTest.{jmm,sc,classic}.log`,
  `out/logs/SlidingWindowMeterWipedWindowTest.classic.log`.
- Cause: `tickIfNecessary()` lets exactly one thread per second win the CAS on `lastTick`
  (`SlidingTimeWindowMovingAverages.java:105`), but the winner then runs lines 106-108 and `cleanOldBuckets` (142-159)
  without a lock. The CAS orders the *decisions* "I tick second k" and "I tick second k+1", not the bodies.
- Scenario A, first 15 minutes (all three checkers), with `tick` as in F1:

  | Thread 1 | Thread 2 |
  |---|---|
  | tick(1): void | tick(1): void |
  | mark(4): void (post part) | |
  | oneMinuteRateAfter(59): 0 (post part) | |

  The clock shows second 2 when the 4 events are marked; 59 seconds later the rate has to be 4.
  `classic`: thread 2 wins the CAS for second 1 and is switched out before line 107; thread 1 ticks second 2
  completely (`currentBucketIndex = 2`); thread 2 resumes and stores `currentBucketIndex = 1`.
  `sc` graph: `currentBucketIndex: T-1:0 -> T1:37 (write=2) -> T0:39 (write=1)`.
  The stale index stays until the next tick; every mark of that second goes to the previous second's bucket.
  Under `jmm` the same result needs no overlap in time: the two plain writes are unordered and the post-part
  read takes the older one (`T0:87 … read=1`, `rf: T0:39`, with `T1:49` in its happens-before frontier).
- Scenario B, meter older than 15 minutes, through `Meter.mark()` only (`classic`):

  | Thread 1 | Thread 2 |
  |---|---|
  | markAfter(900, 5): void (initial part) | |
  | markAfter(1, 3): void | markAfter(1, 7): void |
  | oneMinuteRate(): 10 (post part) | |

  All 15 events are at most two seconds old; the rate has to be 15. Interleaving printed by `classic`
  (found on the 10th interleaving):
  thread 1 ticks second 901 — CAS (105), `currentBucketIndex = 1` (107), reads `oldestBucketTime` twice (145, 150),
  computes `newOldestIndex = 2` (151) — and is switched out;
  thread 2 runs `markAfter(1, 7)` completely: it ticks second 902, stores `oldestBucketTime` (152),
  `cleanBucketRange(1, 3)`, `oldestBucketIndex = 3` (158) and adds 7 events to bucket 2;
  thread 1 resumes: `oldestBucketTime = …` (152, now going backwards), reads `oldestBucketIndex ➜ 3` and calls
  `cleanBucketRange(3, 2)` (157). `fromIndex < toIndex` is false, so the wrap-around branch (166-172) resets buckets
  3..899 and 0..1 ("loop(898 iterations)", "loop(3 iterations)" in the log) — everything except the current bucket,
  including bucket 0 with the 5 events — and stores `oldestBucketIndex = 2` (158).
  From the source, not run: at the next tick the range `[2, 4)` is reset as well, which removes the remaining 10 events,
  so all three rates read 0 until new events arrive.
- Access modes: all accesses to `currentBucketIndex`, `oldestBucketTime`, `oldestBucketIndex` are plain
  (93, 107, 145, 148-152, 157, 158), but the bug is a plain interleaving; volatile fields would not remove it.
- Contract: the class Javadoc quoted in F1 ("include strictly only the events in the sliding time window, every event
  having the same weight") and the manual's "fully thread-safe". After scenario B, events that are two seconds old
  have weight 0. The documentation does not promise linearizable rates; scenario A alone (events counted one second
  early) would be within what a "moving average" tolerates, scenario B is not.
- Hardware: not a memory-model effect; any JVM. Scenario B needs the thread that ticks second k to be still between
  its read at line 150 and its read at line 157 when another thread completes the tick of second k+1
  (scenario A: between lines 105 and 107). The library compares against the start of the second
  (`age >= TICK_INTERVAL`, 100-104), so a first call late in second k followed by another thread's call just after the
  boundary is enough if the first thread is descheduled or delayed in between; both windows contain an allocation
  (a `Duration` in line 151, an `Instant` in line 106). Only meters older than 15 minutes clean buckets at all.
- Upstream: #3347 (see F1) describes stale reads of `currentBucketIndex` and proposes `volatile`; the overlap of two
  ticks and the reset of the ring are not mentioned there or elsewhere in the tracker
  (searches: "SlidingTimeWindowMovingAverages", "cleanOldBuckets", "currentBucketIndex", "data race").
- Verified: scenario A fails `classic`, `sc` and `jmm` with the same results; scenario B fails `classic`; both
  interleavings read from the `classic` traces and matched to the source lines.
  Not verified: scenario B under `sc` / `jmm` (not run, tool gap); the follow-up tick; any run on a real clock.
- Confidence: high that the interleavings exist; low that a given installation meets scenario B.
  A run on the real clock with the first thread held between lines 150 and 157 would raise it.

### F3. `SharedMetricRegistries.setDefault(name, registry)` returns the provided registry while a concurrent `tryGetDefault()` / `getDefault()` installs a different one as the default for good — BUG-SC (candidate)
- Test: `tests/SharedMetricRegistriesDefaultTest.kt` (package `com.codahale.metrics`);
  logs `out/logs/com.codahale.metrics.SharedMetricRegistriesDefaultTest.{jmm,sc,classic}.log`.
- Scenario and observed results (identical in all three logs):

  | Thread 1 | Thread 2 |
  |---|---|
  | setDefault(): the provided registry | tryGetDefault(): ANOTHER registry |
  | tryGetDefault(): ANOTHER registry (post part) | |

- Explanation (plain interleaving; every access is volatile or a `ConcurrentHashMap` operation):
  `setDefault` publishes the *name* first — `defaultRegistryName.compareAndSet(null, name)`
  (`SharedMetricRegistries.java:73`) — and adds the *registry* afterwards with `putIfAbsent` (74 → 37), ignoring the result.
  In between, `tryGetDefault()` reads the name (100) and calls `getOrCreate(name)` (102), which finds nothing (41),
  creates a new `MetricRegistry` (43) and adds it (44). `setDefault`'s `putIfAbsent` then returns that other registry
  (`classic` trace: `REGISTRIES.putIfAbsent("app", MetricRegistry#1): MetricRegistry#2`) and `setDefault` still
  returns the caller's registry (75). From then on `getDefault()` returns a registry the caller of `setDefault` does not
  have: metrics registered through one are invisible through the other.
  The one-argument `setDefault(String)` (60-63) does it in the safe order: registry first (`getOrCreate`), name second.
- Contract: Javadoc of `setDefault(String, MetricRegistry)` (65-71): "Sets the provided registry as the default one
  under the provided name"; manual: "Like all Metrics classes, ``SharedMetricRegistries`` is fully thread-safe."
  Caveat: the same method also leaves another registry as the default *sequentially* when one is already registered
  under the name (the ignored `putIfAbsent`); in the scenario none is.
- Hardware: not a memory-model effect; any JVM. One preemption between lines 73 and 74.
- Upstream: not found (searches: "SharedMetricRegistries", "setDefault", "tryGetDefault", "default registry race");
  PR #1094 "Make SharedMetricRegistries thread-safe" (2017) only turned the name into an `AtomicReference`.
- Verified: `classic`, `sc` and `jmm` FAIL with the same results; interleaving read from the `classic` trace and the
  `jmm` graph (`T0:11` CAS of the name, `T1:6` reads it, `T1:55` installs the other registry, `T0:36` fails its CAS on the bin).
  Not verified: nothing beyond this scenario (e.g. `getDefault()`, which only wraps `tryGetDefault()`, 86-92).
- Confidence: high that the behaviour is real; medium that upstream treats it as a bug rather than as misuse.
- Test set-up to check: the class is static, so every test instance resets it — `clear()` for the map and, for the
  name, an `AtomicReference` installed once through the package-private `setDefaultRegistryName(..)`
  ("Visible for testing") and set to `null` by each instance. The operations use the public API only.

### F4. `MetricRegistry`: a registry registered inside another one loses a live metric when `remove(name)` races with `counter(name)` — BUG-SC (candidate)
- Test: `tests/MetricRegistryTests.kt`, class `MetricRegistryChildMirrorTest`, scenario 1;
  logs `out/logs/MetricRegistryChildMirrorTest.{jmm,sc,classic}.log`.
- Scenario and observed results (identical in all three logs):

  | Thread 1 | Thread 2 |
  |---|---|
  | counter(): a Counter (initial part) | |
  | remove(): true | counter(): a Counter |
  | mirrored(): in child, NOT in parent (post part) | |

  `parent.register("child", child)` makes the parent mirror every metric `x` of the child as `child.x` through a
  listener (`MetricRegistry.java:107-160`). Sequentially the counter ends up in both registries or in neither.
- Explanation (plain interleaving): `remove` takes the metric out of the child's map (360) and notifies the listeners
  afterwards (362); `register` puts it into the map (164) and notifies afterwards (166); there is no common lock.
  `classic` trace: thread 1 `metrics.remove("hits"): Counter#1`, then, inside the notification, is switched out before
  the parent's entry is gone; thread 2 `metrics.get("hits"): null` (516), `putIfAbsent("hits", Counter#2): null` (164),
  `listener.onCounterAdded` → `register("child.hits", Counter#2)` (123) finds the old mirror entry and throws
  `IllegalArgumentException("A metric named child.hits already exists")` (168), which `getOrAdd` swallows (522-526)
  and returns `Counter#2`; thread 1 then removes `child.hits` from the parent (128).
  Result: the child holds a live counter that the parent, and every reporter attached to the parent, never sees.
  The printed switch is inside the parent's `remove`; by the same reasoning (not a printed interleaving) the window
  opens right after line 360, before any listener runs.
- Contract: weak. The feature is not described in the Javadoc or the manual; it was added for issue #1214, whose
  expected result is that every metric of the child appears in the parent. `addListener` (381-388) says listeners
  "will be notified on metric creation"; nothing says in which order relative to concurrent removals.
  The manual's blanket "fully thread-safe" is the only statement that covers it.
- Hardware: not a memory-model effect; any JVM.
- Upstream: not found (searches: "listener race remove register", "child registry remove", "MetricRegistryListener order").
- Verified: `classic`, `sc` and `jmm` FAIL with the same results; interleaving read from the `classic` trace.
  Not verified: scenario 2 of the class (`counter ‖ remove` on an empty registry, expected to leave a stale `child.hits`
  in the parent) — never reached, because every run stops at scenario 1; other listeners with the same exposure
  (`JmxReporter` lives in `metrics-jmx`, not fetched).
- Confidence: high that the behaviour is real; medium that upstream counts it as a bug.

### F5. `MetricRegistry.counter(name)` throws "… is already used for a different type of metric" when the counter is created and removed concurrently — BUG-SC (candidate, known upstream)
- Test: `tests/MetricRegistryTests.kt`, class `MetricRegistryGetOrAddVsRemoveTest`;
  logs `out/logs/MetricRegistryGetOrAddVsRemoveTest.{jmm,sc,classic}.log`.
- Scenario and observed results (identical in all three logs):

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | counter(): a Counter | counter(): hits is already used for a different type of metric | remove(): true |

- Explanation (plain interleaving): `getOrAdd` (`MetricRegistry.java:515-530`) is `get` (516), `register` → `putIfAbsent`
  (521 → 164) and, when that throws because another thread registered first (168), a second `get` (523).
  If the metric is removed between the failed `putIfAbsent` and the second `get`, `added` is `null`, the `isInstance`
  check (524) fails and line 529 throws an exception whose message is false: only counters were ever registered.
- Contract: Javadoc of `counter(String)` (185-190): "Return the {@link Counter} registered under this name; or create
  and register a new {@link Counter} if none is registered." — no exception is documented.
- Hardware: not a memory-model effect; any JVM.
- Upstream: **known**, not fixed — issue #982 "Make use of computeIfAbsent in MetricRegistry.getOrAdd to avoid potential
  concurrency issue" (2016-07-08, label `bug`, closed by the stale bot on 2019-09-19); it describes exactly this
  exception and names vert-x3/vertx-dropwizard-metrics#39 as a place where it was hit.
  The method is unchanged on `release/4.2.x`.
- Verified: `classic` (821st interleaving), `sc` and `jmm` (47th execution each) FAIL with the same results; upstream status.
- Confidence: high.

## Tool gaps and limitations met

- Known pitfall, avoided, not demonstrated: once the meter is older than 15 minutes every tick stores a
  `java.time.Instant` allocated inside the JDK into `oldestBucketTime` (`SlidingTimeWindowMovingAverages.java:149, 152`).
  The cleaning half of the only class with plain shared fields is therefore out of reach of `sc` / `jmm`;
  F2 scenario B has a `classic` result only, and no relaxed-memory scenario on `oldestBucketTime` / `oldestBucketIndex`
  could be written. `java.time` objects that stay in locals and arguments (lines 106, 134, 144-150) caused no error.
- Known pitfalls, avoided, not demonstrated: `getSnapshot()` of every reservoir (`Arrays.copyOf`, `toArray`,
  `Arrays.sort`, a lambda comparator in `WeightedSnapshot.java:42`).
- Loop bounds, from reading `BoundedLoopDetector` (not observed, the tests raise them): by default a loop is forced to
  switch threads every 10 iterations and is reported as a livelock after 50. Summing a one-minute rate walks 60 buckets
  (58 + 4 iterations in the `classic` trace) and the reset of F2 walks 899, so the three sliding-window classes set
  `loopBound(5000)` and `loopIterationsBeforeThreadSwitch(5000)`; with these no checker reported a livelock.
- The `sc` graph prints plain accesses as `Volatile` (`SlidingWindowMeterTickOverlapTest.sc.log`:
  `T0:39: Write Volatile …currentBucketIndex`; the `jmm` log has `Write Plain` for the same event). Access modes above
  are taken from `jmm` logs.
- A run stops at the first failing custom scenario, so the second scenario of `SlidingWindowMeterStaleIndexTest` (under
  `jmm`) and of `MetricRegistryChildMirrorTest` (under every checker) were never exercised.
- A `classic` PASS is a capped PASS: "Iteration finished: 10000 invocations run" for both scenarios of
  `SlidingWindowMeterStaleIndexTest` (visible only with `-Dlincheck.logLevel=INFO`).
- herd7's X86_64 parser rejects `lock cmpxchgl %ebx,(x)` ("unexpected '('"), also for the existing
  `repos/cassandra/herd/AccumulatorLostAdd-x86.litmus` with the same invocation; `StwmaTickSb-x86.litmus` uses `xchgl`.
- No error of the event-structure checker was met. These ran inside checked code under `sc` and `jmm`: static fields of
  a class with static state (`SharedMetricRegistries`), exceptions thrown and caught inside an operation, anonymous
  listener classes, `ConcurrentHashMap` (`get`, `putIfAbsent`, `remove`, `containsKey`), `CopyOnWriteArrayList`
  iteration, `LongAdder` (`add`, `sum`), `AtomicLong`, `AtomicReference`.

## Notes

- The `hunt-*` calls, in order: (1) `hunt-fetch`; (2) `hunt-compile`, four files, no error;
  (3) `hunt-run-class SlidingWindowMeterStaleIndexTest`; (4) `hunt-run SlidingWindowMeterWipedWindowTest classic`;
  (5) `hunt-run-class com.codahale.metrics.SharedMetricRegistriesDefaultTest`;
  (6) `hunt-run-class MetricRegistryChildMirrorTest`; (7) `hunt-run-class SlidingWindowMeterTickOverlapTest`;
  (8) `hunt-run-class MetricRegistryGetOrAddVsRemoveTest`; (9) `hunt-run SlidingWindowMeterStaleIndexTest classic`.
  Nothing was run twice; the tenth call was not used. All runs used `HUNT_JVM_ARGS="-Dlincheck.logLevel=INFO"`.
  The machine was idle: the compile and every run call returned within 11 seconds (no test method took longer than 9).
- herd7 needed no slot: `bin/hunt-herd` for the JAM21 and AArch64 tests, and `herd7 -model x86tso-mixed.cat` /
  `-model sc.cat` run directly for the x86-64 test (the script has no x86 mode). Results in `out/logs/herd.log`.
- There are no `Finding…Test.kt` files: each candidate's test is the custom-scenario class named in its entry and its
  `jmm` (or `classic`) method fails instead of asserting the failure. Renaming needs a compile and a run each.
- Time in the tests: `ManualClock` (`tests/MetricsSupport.kt`) is an `AtomicLong`; only the test moves it.
  `tick(s)` calls `MovingAverages.tickIfNecessary()` directly instead of a `Meter` method, so that the ticking thread
  touches no bucket; `SlidingWindowMeterWipedWindowTest` uses `Meter.mark()` and `Meter.getOneMinuteRate()` only.
- Every `@Test` method first runs the operations once on JUnit's own instance (`warmUp()`), so that all classes are
  initialized before the checker starts. The registry tests let each registry allocate its hash table in the
  constructor (one metric registered and removed), so that the scenarios do not start with a lazy table initialisation.
- One comment line in `tests/SlidingTimeWindowMeterTests.kt` (163-164) was reworded after the runs; no code and no
  line number changed.
- Source-level observations, **not** confirmed by any run (outside the three-structure cap):
  - `ExponentialMovingAverages.tickIfNecessary()` (66-90) has the structure of F2: a CAS on `lastTick` (72) followed by
    unlocked `EWMA.tick()` calls (81-86), and `EWMA.tick()` (95-105) is a read-modify-write of the volatile `rate`
    (99-100). Two overlapping ticks can lose one of the two updates — when it is the older one, the events of a
    five-second interval, which `sumThenReset()` (96) has already taken out of `uncounted`.
    This is the default `Meter` and the one inside `Timer`.
  - `UniformReservoir.update` increments `count` (50) before it stores the value (52); a `getSnapshot()` in between
    (63-67) contains a 0 that was never recorded. The snapshot is documented as a statistical sample.
- `upstream/core/`: unmodified copies of `MetricRegistry.java`, `SharedMetricRegistries.java`,
  `SlidingTimeWindowMovingAverages.java` from branch `release/4.2.x`; `upstream/docs/`: `core.rst` and
  `getting-started.rst` of the manual and the `README.md` of the same branch.
  Upstream facts (issues #3347, #982, #1214, PR #1094, vert-x3/vertx-dropwizard-metrics#39, release dates) were read
  through `gh api -X GET` on 2026-11-18.
