# open-telemetry/opentelemetry-java — io.opentelemetry:opentelemetry-sdk-metrics:1.68.0 (+ opentelemetry-sdk-common:1.68.0, opentelemetry-sdk-testing:1.68.0)

JDK 17. All `hunt-*` calls of the budget (18) were used: 1 fetch, 6 compiles, 11 runs.

## Scope
The synchronous metric storages of `io.opentelemetry.sdk.metrics.internal.state`, where recording threads and the
collecting thread meet without a lock, and the explicit-bucket histogram handle, which has its own lock-free
record/collect protocol. The storages are package-private, so the tests live in their package and build them with the
SDK's own factory, `DefaultSynchronousMetricStorage.create` (`DefaultSynchronousMetricStorage.java:65-86`), with a
test `MetricReader` that only supplies the temporality and the memory mode, a fixed clock, no exemplars, and
attributes created before the run. Collection is driven through `storage.collect(...)` directly: in the SDK it is
only reached through `SdkMeter.collectAll`, which serializes it (`SdkMeter.java:142-143`,
"// Collections across all readers are sequential" + `synchronized (collectLock)`), so `collect` is a
`nonParallelGroup = "collector"` operation. `InMemoryMetricReader` was fetched but not used: it only forwards to
`SdkMeterProvider`, which would add the meter, registry and lock code to every checked execution.

1. `DeltaSynchronousMetricStorage` (DELTA temporality), both memory modes. Recorders count themselves into the
   current `AggregatorHolder` (`newSeriesGate`, even/odd protocol, lines 379-426) and into each series
   (`DeltaAggregatorHandle.state`, line 482, methods 529-583); `collect()` locks the holder (225), installs a new one (244), waits
   for in-flight recorders (252-263), drains each series, and in `IMMUTABLE_DATA` returns drained handles to a pool
   (321) that new series take from (146); in `REUSABLE_DATA` it ping-pongs between two maps (234-237, 329-331).
   Series bound through the new bound-instrument API (`bind`, lines 164-214) are carried into the new holder and
   collected by rotating their accumulator (`collectBound`, 348-377). The only plain field of the protocol is
   `DeltaAggregatorHandle.handle` (465), written by the collector before a `state` RMW (366-368) and read by
   recorders after one (500-504). Property checked: no measurement is lost or counted twice.
2. `CumulativeSynchronousMetricStorage` with `DoubleExplicitBucketHistogramAggregator.Handle` (CUMULATIVE: nothing
   gates recorders, `collect()` aggregates while recordings continue). The handle's striped started-counter with a
   collect bit (`DoubleExplicitBucketHistogramAggregator.java:100-115`, `doRecordDouble` 197-226,
   `doAggregateThenMaybeResetDoubles` 254-330) must keep an observation from being split across collections
   ("This prevents an observation's writes from being split across collections", lines 110-111).
   `AggregatorHandle` is documented `@ThreadSafe`: "It must be thread-safe and avoid locking when possible"
   (`AggregatorHandle.java:21-30`).
3. `io.opentelemetry.sdk.common.CompletableResultCode` (from the brief): succeed/fail race, `whenComplete`
   ("Actions are guaranteed to be called only once", line 205), `ofAll` ("completes after all the provided
   CompletableResultCodes complete. If any of the results fail, the result will be failed", 54-55).
   Sources read from the v1.68.0 tag on GitHub (`scratch-src/`), the jar from `lib/`.

The sum aggregator handles (`LongSumAggregator.Handle`, a `LongAdder`) are exercised through structure 1.
Left out:
- exemplar reservoirs (`ReservoirCell`: every method `synchronized`; `FixedSizeExemplarReservoir`: volatile
  `storage` initialised under a lock; sampling is best effort, "we could still be sampling exemplars during this
  process", `FixedSizeExemplarReservoir.java` in `doCollectAndReset`) — no contract to check, lock-based;
- `DoubleBase2ExponentialHistogramAggregator.Handle` (record and aggregate are both `synchronized`), the last-value
  aggregators (one volatile field), `AsynchronousMetricStorage`/`SdkObservableMeasurement` (used only by the
  collecting thread under `collectLock`), `PeriodicMetricReader` (scheduled executor), `MetricStorageRegistry`
  (`synchronized`).

No relaxed-memory candidate could exist outside two places: the plain `DeltaAggregatorHandle.handle` (covered by
`DeltaStorageRotationTest` scenario 1 under `jmm`) and JDK internals (`ConcurrentHashMap`, `LongAdder`,
`ConcurrentLinkedQueue`); every other shared access of these structures is volatile, atomic or locked.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| DeltaStorageTest | io.opentelemetry.sdk.metrics.internal.state.DeltaSynchronousMetricStorage (IMMUTABLE_DATA) | add (unbound) / addBound / bindAdd / collect; 5 custom scenarios, 400 invocations each | PASS (105 s) | TIMEOUT (180 s, in scenario 1) | TIMEOUT (180 s, in scenario 1) | NO-FINDING (classic) |
| DeltaStorageRotationTest | same | addBound ‖ collect; add ‖ collect; ≤ 100 executions each | not run | not run | TIMEOUT (540 s): scenario 1 (bound rotation) PASS, scenario 2 unfinished | NO-FINDING (partial) |
| DeltaStorageReusableTest | same (REUSABLE_DATA) | add / addBound / bindAdd / collect; 3 custom scenarios, 400 each | PASS (169 s) | not run | not run | NO-FINDING (classic) |
| DeltaStorageRandomTest | same (IMMUTABLE_DATA), two series | 6 random 2×2+1 + one 3-thread custom, 300 each | FAIL (scenario 7) | not run | not run | BY-DESIGN (C1); WRONG-TEST spec |
| DeltaStorageReusableRandomTest | same (REUSABLE_DATA), two series | as above | not run | not run | not run | — (same over-strong spec) |
| DeltaSeriesRandomTest | same (IMMUTABLE_DATA), one series | add / bindAdd / collect; 6 random 2×2+1 + 2 custom (one 3-thread), 300 each | PASS (222 s) | not run | not run | NO-FINDING |
| DeltaSeriesReusableRandomTest | same (REUSABLE_DATA), one series | as above | PASS (208 s) | not run | not run | NO-FINDING |
| FindingDeltaCrossSeriesCutTest | same (IMMUTABLE_DATA) | collect ‖ addB, addBoundA; collect after | not run | not run | not run | BY-DESIGN (C1) |
| CumulativeHistogramTest | io.opentelemetry.sdk.metrics.internal.state.CumulativeSynchronousMetricStorage + io.opentelemetry.sdk.metrics.internal.aggregator.DoubleExplicitBucketHistogramAggregator.Handle | record / collect; 3 custom scenarios, 300 each | PASS (91 s) | TIMEOUT (180 s, in scenario 1) | TIMEOUT (180 s, in scenario 1) | NO-FINDING (classic) |
| CumulativeHistogramProbeTest | same | record ‖ collect; record, record ‖ collect; ≤ 100 executions each | not run | not run | PASS (293 s) | NO-FINDING |
| CompletableResultCodeTest | io.opentelemetry.sdk.common.CompletableResultCode | succeed/fail/whenComplete/ofAll; states in the post part; 4 custom scenarios, 500 each | not run | not run (jmm passed) | PASS (25 s) | NO-FINDING |

A `jmm` PASS with an invocation cap (100 or 500) does not say whether the scenario was exhausted (the logs carry no
statistics). `classic` PASS = no failure in the stated number of invocations per scenario.

## Findings
No bug candidate. One classic failure, classified BY-DESIGN:

### C1. A delta collection reports a thread's later measurement on a bound series but not its earlier one on an unbound series — BY-DESIGN
- Test: `tests/DeltaStorageRandomTest.kt` (class `DeltaStorageRandomTest`), log:
  `out/logs/io.opentelemetry.sdk.metrics.internal.state.DeltaStorageRandomTest.classic.log` (FAIL in random scenario 7,
  minimized by Lincheck; full interleaving and detailed trace in the log). Minimized test written for the verifier:
  `tests/FindingDeltaCrossSeriesCutTest.kt` (not run: budget).
- Scenario and results (Lincheck's minimization; series a is bound before the test, `add(1, 0)` records 1 into the
  new unbound series b, `addBound(0)` records 1 into a):

  | Thread 1 | Thread 2 |
  |---|---|
  | collect(): a=1 b=0 | add(1, 0): void |
  | | addBound(0): void |

  Thread 2 records b before a, yet the collection contains a's measurement and not b's. No order of atomic
  operations gives that, but b's measurement is not lost: it is in the next interval.
- Explanation (from the trace): the collector locks the old holder's gate (`holder.lockForCollectAndAwait()`,
  `DeltaSynchronousMetricStorage.java:225`). Thread 2's `add` of the new series b fails `tryAcquireForNewSeries`
  (398-405) and loops in `acquireHandleForRecord` (85-95) until the collector installs the new holder (244); it then
  creates b's handle in the new holder, i.e. in the next interval. Thread 2's `addBound` goes straight to a's handle
  (`DeltaAggregatorHandle.recordLong`, 496-508), which does not look at the holder; the collector rotates a's
  accumulator only later, in `collectBound` (307, 348-377), so a's measurement is in this interval. The cut point of
  unbound series is the holder swap, the cut point of a bound series is its own rotation; a collection is therefore
  not an atomic cut across series once bound instruments are used. Without bound series the holder gate is a single
  cut for every series. All accesses involved are atomic; this is an interleaving result (classic), not a
  relaxed-memory one.
- Contract: none found that promises an atomic cut across series. The code states the design choice:
  "Bound handles are handled separately below with a tight per-handle lock window so that recording to a bound series
  never blocks for the duration of the whole collection" (`DeltaSynchronousMetricStorage.java:249-251`). Per series,
  the property that does matter — every measurement reported exactly once — passed every run
  (`DeltaSeriesRandomTest`, `DeltaSeriesReusableRandomTest` and the custom scenarios). The bound-instrument API is in
  `opentelemetry-api-incubator` (PR #8527, merged 2026-07-23); its description does not discuss collection
  consistency.
- Effect for a user: in one export interval, a bound counter can count events whose preceding unbound counter
  increments are only exported in the next interval (e.g. `errors` ahead of `requests`).
- Hardware: not applicable (no relaxed-memory pattern).
- Upstream: not found (GitHub search for bound-instrument issues; the core API was rate-limited, the PR page was read
  over HTTP). The same structure is on `main`: the bound-handle scan and the per-handle rotation are unchanged apart
  from formatting and a new `contextScopedAttributesFilter` parameter.
- Confidence: high that the behaviour is real and reproducible under plain interleavings; medium that it is by
  design — the maintainers may want collections to be consistent cuts, in which case it is a defect of the bound path.

## Tool gaps and limitations met
- T1. Speed of the event-structure checker on the storage code (LINCHECK-OPEN-DEFECTS L26): `sc` and `jmm` did not
  finish the first scenario of `DeltaStorageTest` (one recording ‖ one `collect()`, one `collect()` after, ≤ 400
  executions) in 180 s, nor that of `CumulativeHistogramTest`; with a cap of 100 executions, `jmm` passed the bound
  rotation scenario but did not finish `add(1, 2) ‖ collect()` in the remaining time of 540 s. Each `collect()` runs
  several `ConcurrentHashMap.forEach` passes over 16 bins, allocates a holder and a map, and spin-waits with
  `Thread.yield()`; recorders retry in a loop while the holder is locked. `classic` itself managed only 10–20
  invocations per second. The histogram probe without a collection after the parallel part passed `jmm` (293 s).
- T2. `classic` stops after one invocation when a loop of ≥ 10 iterations runs in the initial part (L24(b)):
  the first `DeltaStorageReusableTest` had a `collect()` in the initial part of every scenario
  (`ConcurrentHashMap.forEach` visits 16 bins) and "passed" in 33.7 s
  (`out/logs/v1-init-collect/…DeltaStorageReusableTest.classic.log`); with the first collection moved into the
  constructor the same number of scenarios and invocations took 168.7 s. Consistent with L24(b), not verified (the
  log has no invocation count). All later tests keep the initial part free of such loops.
- No checker crash. The precautions taken: all objects under test built in the test constructor; named classes
  instead of lambdas for the attribute filter, the clock and the completion action; every code path run once in
  `StorageFixture.warmUp()` before Lincheck starts, so that class initialisers (`EmptyMetricData.INSTANCE`, AutoValue
  classes) never run inside checked code; attribute hash codes filled in before the run.

## Notes
- WRONG-TEST, fixed: the sequential specification of `DeltaStorageRandomTest` (the test class itself, with two
  series) treated a collection as an atomic cut across series; C1 shows that this is more than the storage promises.
  The per-series versions are `DeltaSeriesRandomTest` / `DeltaSeriesReusableRandomTest`. The custom scenarios of
  `DeltaStorageTest` and `DeltaStorageReusableTest` never record two different series in one thread, so their
  specification does not depend on a cross-series cut.
- Superseded runs, logs kept: `out/logs/v1-3000inv/` — the first `DeltaStorageTest` (3 custom scenarios with two
  operations per thread, 3000 invocations each): TIMEOUT at 150 s under all three checkers, in scenario 1.
  `out/logs/v1-init-collect/` — the first `DeltaStorageReusableTest` (see T2). Both test files were then edited in
  place; their headers describe the change.
- The `LongAdder` false positive of the first run (`repos/jdk`, F5) did not show up: in the custom scenarios only
  one thread records into a series, and the collector drains a `LongAdder` only when no recorder can reach it.
- `classic` was run explicitly for the interleaving suspicions (addendum B2); `jmm` passes were not followed by
  `sc` runs (a `jmm` pass covers `sc`).
- Collect results are strings (`a=<sum> b=<sum>`, `-` for no point) in the first tests and encoded numbers in the
  later ones, to keep string building out of the checked executions: `encodeSums` returns `100·a + b`, and
  `encodeHistogram` returns the digits count, sum (two digits), min, max, bucket (−∞, 4], bucket (4, +∞); `-1` means
  no data point (`tests/OtelSupport.kt`).
- `scratch-src/` holds sources of `opentelemetry-sdk-common` 1.68.0 (no sources jar was fetched for it) downloaded
  from the GitHub tag: `CompletableResultCode`, `ThrottlingLogger`, `RateLimiter`.
