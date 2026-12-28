# apache/dubbo — org.apache.dubbo:dubbo-common:3.3.7, org.apache.dubbo:dubbo-metrics-api:3.3.7

Scouting pass: 10 `hunt-*` calls (the cap), three structures, JDK 17, no jcstress.
`out/summary.txt` lists every call with its verdict lines.
Everything in "Findings" is a *candidate*; each entry says what was verified and what was not.

## Scope
Dubbo has no relaxed access modes at all:
a grep over the 2,469 main Java files of the upstream tag `3.3.7` (all modules) for `lazySet`, `setRelease`,
`getAcquire`, `getOpaque`, `setOpaque`, `getPlain`, `setPlain`, `putOrdered`, `VarHandle` and `sun.misc.Unsafe` finds
nothing, `weakCompareAndSet` only appears as a delegating method of `AtomicPositiveInteger`,
and field updaters are used in four files.
Relaxed memory can therefore only matter through plain fields that are read or written outside a lock (GUIDE §3a.2).
The three structures were chosen from reading the 3.3.7 sources
(the sources jars; for the tested classes they are byte-identical to the upstream tag `3.3.7`):

1. **The time-window aggregates of `dubbo-metrics-api`** — `org.apache.dubbo.metrics.aggregate.SlidingWindow` with its
   `Pane`s, as used by `TimeWindowQuantile` (values are `DubboMergingDigest`s) and `TimeWindowCounter` (values are
   `LongAdder`s). A lock (`updateLock.tryLock()`), volatile pane bounds and a **plain** `Pane.value` that
   `TimeWindowQuantile` overwrites with a freshly built object; `DubboMergingDigest` is Dubbo's own fork of t-digest's
   `MergingDigest`, changed for thread safety by three upstream pull requests (#12223, #12712, #12913).
   Request threads write, the metrics scrape reads.
2. **`org.apache.dubbo.common.utils.LFUCache`** (dubbo-common; the store of the "lfu" result cache) —
   one `ReentrantLock`, but `put`/`get`/`remove` read the plain `node.value` after unlocking and `getSize()` reads the
   plain `curSize` without the lock.
3. **`org.apache.dubbo.common.reference.ReferenceCountedResource`** (dubbo-common) — a volatile counter driven through
   an `AtomicLongFieldUpdater` (GUIDE §3a.4: cannot differ between `sc` and `jmm`, tested for a plain interleaving bug).

Left out, with the reason:
`LRUCache`, `LRU2Cache` (every overridden method runs under one lock);
`ConcurrentHashSet`, `AtomicPositiveInteger`, `ConcurrentHashMapUtils`, `Holder`, `CacheableSupplier`,
`CallableSafeInitializer`, `Ring` (thin wrappers over JDK atomics and concurrent collections, volatile accesses only);
`SerializingExecutor`, `BatchExecutorQueue`, `ThreadlessExecutor` (flag-then-check protocols, but every access is
volatile or a `ConcurrentLinkedQueue` operation; they need executors and, for `ThreadlessExecutor`, `System.nanoTime`);
`HashedWheelTimer` (own worker thread, wall clock);
`MemoryLimiter`, `MemoryLimitedLinkedBlockingQueue`, `MemorySafeLinkedBlockingQueue` (need a
`java.lang.instrument.Instrumentation` or a background memory probe; blocking JDK queues);
`DynamicValues` (copy-on-write `String[]` behind a volatile field plus a `ConcurrentHashMap`, all writes under
`synchronized`; correct by reading, and over the cap of three structures);
`rpc.filter.tps.StatItem` (package-private, JDK atomics and wall clock);
`rpc.CancellationContext` (synchronized; one unsynchronized plain getter);
`ExpiringMap` (own thread, wall clock);
the lazily initialised caches of `URL`, `ExtensionLoader`, `ScopeModel`, the Triple REST metadata (need the framework;
see Notes for candidates found by reading).

Threading contracts: none of the tested classes has a Javadoc sentence about thread safety.
`TimeWindowQuantile` is documented as "Wrapper around TDigest.", `TimeWindowCounter` as "Wrapper around Counter like Long
and Integer.", `ReferenceCountedResource` as "inspired by Netty"; `LFUCache` has no class Javadoc.
What the tests assume is taken from how Dubbo itself uses the classes and from upstream pull requests and tests;
each finding quotes its source and says so where that is weaker than documentation.

## Results
Custom scenarios run up to 10,000 executions (`iterations(0)`); the random test runs 6 scenarios × 500 executions,
2 threads × 2 operations, 1 before, 1 after.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingQuantileReadDuringRolloverTest | org.apache.dubbo.metrics.aggregate.TimeWindowQuantile (SlidingWindow, Pane, DubboMergingDigest) | custom scenario: `add` ‖ `quantile` at a pane rollover | PASS | PASS | FAIL | JMM-SPEC-ONLY, provisional (F1) |
| FindingQuantilePanePublicationTest | same | custom scenario: `add` ‖ `add` at a pane rollover | PASS | TIMEOUT | TIMEOUT | no verdict (tool limitation) |
| FindingQuantileScrapeLosesSampleTest | org.apache.dubbo.metrics.aggregate.TimeWindowQuantile (DubboMergingDigest) | custom scenario, public API: `add` ‖ `quantile(1.0)`, then `quantile(1.0)` | FAIL | FAIL | FAIL | BUG-SC candidate (F2) |
| FindingCounterWindowRolloverTest | org.apache.dubbo.metrics.aggregate.TimeWindowCounter (SlidingWindow) | custom scenario: `increment` ‖ `increment` at a pane rollover, then `get` | FAIL | not run | not run | BUG-SC candidate (F3) |
| FindingRefCountResurrectionTest | org.apache.dubbo.common.reference.ReferenceCountedResource | custom scenario, 3 threads: `release` ‖ `retain` ‖ `retain`, then number of `destroy()` calls | FAIL | FAIL | FAIL | BUG-SC candidate, latent (F4) |
| LFUCacheTest | org.apache.dubbo.common.utils.LFUCache | put, get, remove (random) | not run | not run | PASS | NO-FINDING |
| LFUCacheSizeTest | org.apache.dubbo.common.utils.LFUCache | custom scenario: `put` ‖ `getSize`, `getSize` | not run | not run | not run | — (compiled, never run) |
| QuantileReadDuringRolloverLitmusTest | TimeWindowQuantile | outcome set of F1's program (`explore`) | — | not run | not run | — (compiled, never run) |

## Findings

### F1. `TimeWindowQuantile.quantile` can throw `NullPointerException` when it races with a pane rollover — JMM-SPEC-ONLY (provisional; BUG-JMM-WEAK by the letter of JLS §17.5, masked on HotSpot)
- Test: `tests/FindingQuantileReadDuringRolloverTest.kt`, log: `out/logs/FindingQuantileReadDuringRolloverTest.jmm.log`
  (`.sc.log`, `.classic.log`: PASS); litmus tests `herd/QuantilePanePublish*.litmus`.
- Scenario and observed results (one pane of 1000 ms; `add(t, x)` / `quantile(t)` are the bodies of
  `TimeWindowQuantile.add` / `quantile` with `currentPane(t)` / `values(t)` instead of the wall clock; both return
  nothing, so only an exception can fail the test):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(0, 1): void | |
  | add(1000, 2): void | quantile(1000): NullPointerException |

  Stack: `DubboMergingDigest.mergeNewValues` ← `compress` ← `centroids` ← `DubboAbstractTDigest.add` ← `quantile`.
- Explanation (event ids as in the graph, where `T0` runs the scenario's Thread 1 and `T1` its Thread 2).
  `add(1000, 2)` finds the pane of second 0, wins `updateLock.tryLock()` (`SlidingWindow.java:115`) and
  runs `DigestSlidingWindow.resetPaneTo` (`TimeWindowQuantile.java:72-76`):
  `pane.setStartInMs(startTime)` — **volatile** writes of `startInMs`/`endInMs` (`Pane.java:102-103`, `T0:153`, `T0:158`) —
  and then `pane.setValue(new DubboMergingDigest(compression))`: the constructor's **plain** write of the non-final
  field `unmergedWeight` (`DubboMergingDigest.java:98`, `T0:176`), followed by the **plain** write of `Pane.value`
  (`Pane.java:112`, `T0:206`).
  The reader takes no lock: `SlidingWindow.values` reads the pane from the `AtomicReferenceArray` (volatile,
  `SlidingWindow.java:273`), `startInMs` (**volatile** read, `Pane.java:75`, `T1:63`, value 1000) and then
  `Pane.value` with a **plain** read (`Pane.java:93`, `T1:67`, reads-from `T0:206`).
  Its happens-before frontier in the writer stays at `T0:153`: the volatile write of the start time precedes the
  publication, so it orders nothing that follows it.
  The reader then reads the digest's final field `publicCompression` (`DubboMergingDigest.java:480`; correct value,
  the checker models the freeze), `totalWeight` (plain, `:331`, from the constructor's write `T0:171`) and
  `unmergedWeight` (**plain**, `:331`, `T1:118`) — from `T0:161`, the *allocation* of the digest, i.e. the default
  `null` — and calls `.get()` on it.
  Pattern: unsafe publication through a plain field (message passing); 2 threads, no relayed visibility.
  The same object also has the non-final `scale` of t-digest's `TDigest` (`TDigest.java:45`), dereferenced at
  `DubboMergingDigest.java:392`.
  The pane-*creation* path publishes the digest with `referenceArray.compareAndSet` (`SlidingWindow.java:101`) and is
  safe; only the rollover path uses the plain write.
- Contract. No Javadoc promises thread safety (`TimeWindowQuantile`: "Wrapper around TDigest."; `Pane.setValue`:
  "Set new value to the pane, for reset the instance."). The property the test assumes — `add`/`quantile` do not throw
  when called concurrently — is taken from the project itself:
  `AggregateMetricsCollector` calls `quantile.add(responseTime)` on request threads (`AggregateMetricsCollector.java:185`)
  and `value.quantile(0.99)` … `quantile(0.50)` from gauges (`:287-308`);
  upstream test `TimeWindowQuantileTest.testMulti` (tag 3.3.7, lines 41-51) runs
  `Assertions.assertDoesNotThrow(() -> quantile.add(finalI))` against a 200-thread pool calling `quantile.add`;
  PR #12223 (closing #12153, an `ArrayIndexOutOfBoundsException` out of `TimeWindowQuantile.add` under load) says
  "there are common concurrency problems in the judgment and merge methods, which need to be fixed".
  In production the exception would be swallowed by `GaugeMetricSample` (logged once, the gauge reports 0).
- Hardware. Not store buffering; it needs the store to `unmergedWeight` to become visible after the store to
  `Pane.value`. x86 (TSO) cannot do that. JAM21 allows it (`herd/QuantilePanePublish.java.litmus`: Sometimes;
  with a volatile `Pane.value`: Never). The Arm model allows it for two plain stores
  (`herd/QuantilePanePublish.litmus`: Sometimes), **but HotSpot does not emit two bare stores here**:
  `DubboMergingDigest` has final fields, and HotSpot ends every constructor that wrote a final field with a barrier that
  covers *all* of the constructor's stores — C2 `Parse::do_exits` (`opto/parse1.cpp`, jdk17u): "Rather than put a
  barrier on only those writes which are required to complete, we force all writes to complete."
  (`MemBarRelease`, `dmb ish` on AArch64); C1 `GraphBuilder::method_return` (`lir_membar_storestore`); the AArch64
  interpreter (`TemplateTable::_return`: "Issue a StoreStore barrier after all stores but before return from any
  constructor for any class with a final field"). With that barrier between the two stores the Arm model forbids the
  outcome (`herd/QuantilePanePublishCtorBarrier.litmus`: Never). No jcstress (scout mode; not an SB pattern).
- Upstream: not found in the issue tracker (searches: `Pane volatile`, `resetPaneTo`, `SlidingWindow currentPane`,
  `NullPointerException DubboMergingDigest`). `Pane.java`, `SlidingWindow.java`, `TimeWindowQuantile.java` and
  `DubboMergingDigest.java` are unchanged on the head of the default branch `3.3` (7c4a075354, 2026-11-18).
- Verified: `jmm` FAIL with the graph above; `sc` PASS and `classic` PASS for the same class; explanation from source
  lines and access modes; JAM21 and Arm litmus results; HotSpot sources read (copies in `upstream/hotspot/`).
  Not verified: whether the `sc` run was exhaustive (a PASS log has no statistics; it ended after 12 s, far below the
  time 10,000 executions take at the speed seen elsewhere, which suggests exhaustion); the two-writer variant
  (`FindingQuantilePanePublicationTest`, NPE expected at `DubboMergingDigest.java:298`) timed out under `sc` and `jmm`;
  the litmus class was not run; JVMs other than HotSpot were not looked at.
- Confidence: high that the JLS allows the execution (non-final field read through a racy reference) and that the
  checker's report is not a tool artefact; high, from the Arm model and the HotSpot sources (no hardware run), that
  HotSpot on x86 and AArch64 cannot produce it.
  Provisional classification JMM-SPEC-ONLY because the only thing that prevents it is an implementation detail of
  HotSpot unrelated to the racing accesses; declaring `Pane.value` volatile removes the race in the model.

### F2. A `quantile()` that runs concurrently with `add()` makes `TimeWindowQuantile` drop the sample — BUG-SC (candidate)
- Test: `tests/FindingQuantileScrapeLosesSampleTest.kt` (public API of `TimeWindowQuantile` only; one pane that never
  rolls over), logs: `out/logs/FindingQuantileScrapeLosesSampleTest.{classic,sc,jmm}.log` — all three FAIL.
- Scenario and observed results (`max()` is `quantile(1.0)`; the log's warm-up line shows the sequential values:
  "quantile(1.0) after add(1) = 1.0, after add(2) = 2.0"):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(1): void | |
  | add(2): void | max(): 1.0 |
  | max(): 1.0 | |

  Both `add`s have returned, yet the largest sample is 1.
- Explanation. `TimeWindowQuantile.quantile` (`TimeWindowQuantile.java:39-48`) merges the *live* digest of every pane:
  `mergeDigest.add(window)` → `DubboAbstractTDigest.add(TDigest)` (`:81`) → `window.centroids()` →
  `compress()` (`DubboMergingDigest.java:723`, `:480`) → `mergeNewValues(true, …)` (`:330-346`) — without the monitor.
  `DubboMergingDigest.add` appends under `synchronized (this)` (`:290-299`):
  `where = tempUsed.getAndIncrement(); tempWeight[where] = w; tempMean[where] = x; unmergedWeight.addAndGet(w)`.
  The merge reads `tempUsed.get()` and `unmergedWeight.get()` as arguments (`:337`) and afterwards executes
  `tempUsed.set(0); unmergedWeight.set(0)` (`:340-341`). All of these are volatile (`AtomicInteger`) accesses, the
  buffer slots are plain array elements; no relaxed memory is needed.
  Classic trace: the reader is preempted inside `merge(…, 1, …)`, `add(2)` runs completely, the reader resets the
  buffer — the sample in slot 1 is gone (the digest keeps `max = 2.0` with no centroid for it).
  `sc` graph: the reader sees `tempUsed = 2` but `unmergedWeight = 1` (the adder is between its lines 295 and 298) and
  merges slot 1 with the weight already written and the mean not yet (`tempMean[1]` read as 0.0 at
  `DubboMergingDigest.java:382`): it merges a sample 0.0 that nobody recorded, and the real one is lost.
  The `jmm` graph is a third execution with the same result table; it also contains two plain reads of
  `tempWeight[1]` that go backwards (1.0 at `:397` from the adder's write, then the array's default 0.0 at `:437`),
  a read-read incoherence the relaxed model allows. The finding rests on the `classic` and `sc` reports.
- Contract. No Javadoc; t-digest quantiles are approximations and nothing promises exactness.
  That concurrent use must not corrupt the digest is the stated purpose of the fork:
  PR #12712 "fix digest thread_safe bug": "The mergeNewValues method and the following codes simultaneously modify
  shared variables, such as tempUsed"; PR #12913 "Fix DubboMergingDigest concurrent issue" moved the buffer append into
  the `synchronized` block. The same two code regions still run concurrently when `mergeNewValues` is entered from
  `quantile()`, which the collector calls four times per scrape and method (`AggregateMetricsCollector.java:287-308`).
- Hardware: plain interleaving, x86 included; no jcstress (scout mode).
- Upstream: this interleaving was not found in the tracker. Possibly related, not verified: #15386 (3.3.3,
  "Cannot add NaN to t-digest" thrown out of `TimeWindowQuantile.quantile`), closed by PR #15586, which replaced the
  `throw` by a silent `return` (`DubboMergingDigest.java:285-287` in 3.3.7). File unchanged on branch `3.3`.
- Verified: fails under all three checkers; explained from source; sequential behaviour printed by the warm-up.
  Not verified: how often and how much a real scrape distorts the quantiles (a merge can also overwrite the slot a
  concurrent `add` is writing, by reading the code); no stress test.
- Confidence: high that the behaviour is real; medium on the label — the documentation promises nothing, the evidence
  for the contract is the upstream fix history.

### F3. `TimeWindowCounter` loses an increment at a pane rollover — BUG-SC (candidate)
- Test: `tests/FindingCounterWindowRolloverTest.kt`, log: `out/logs/FindingCounterWindowRolloverTest.classic.log` (FAIL).
  `sc` and `jmm` were **not run** (two threads contending for `updateLock.tryLock()`, the shape that timed out in
  `FindingQuantilePanePublicationTest`).
- Scenario and observed results (one pane of 1000 ms; `increment(t)` / `get(t)` are the bodies of
  `TimeWindowCounter.increment` / `get` with the clock injected; sequentially `get(1000)` is 2, see the warm-up line):

  | Thread 1 | Thread 2 |
  |---|---|
  | increment(0): void | |
  | increment(1000): void | increment(1000): void |
  | get(1000): 1 | |

- Explanation. `LongAdderSlidingWindow.resetPaneTo` (`TimeWindowCounter.java:84-88`) publishes the new start time first
  (`pane.setStartInMs`, volatile write, `Pane.java:102`) and clears the adder afterwards
  (`pane.getValue().reset()`, `:86`). A thread that reads the new start time (`SlidingWindow.java:109`, volatile read)
  returns the pane without the lock (`:110`) and adds to it (`TimeWindowCounter.java:58`); the reset then wipes that
  increment — the interleaving of the classic trace. All accesses are volatile or `LongAdder` operations.
  By reading, not shown by a run: (a) `currentPane` does not re-check the start time after `updateLock.tryLock()`
  (`SlidingWindow.java:114-117`), so a thread that read the old start time before another thread's reset resets the
  pane a second time; (b) `TimeWindowQuantile` and `TimeWindowAggregator` share the code — in `TimeWindowQuantile` a
  sample added between `setStartInMs` and `setValue` lands in the digest that is being replaced.
- Contract. Not promised by Javadoc: `SlidingWindow.updateLock` — "The lock is used only when current pane is
  deprecated."; `resetPaneTo` — "Reset given pane to the specified start time and reset the value."
  The class is a port of Sentinel's `LeapArray`, whose comment states the intent: "Note that the reset and clean-up
  operations are hard to be atomic, so we need a update lock to guarantee the correctness of bucket update."
  (`LeapArray.java:180-181`, alibaba/Sentinel `master`). A Dubbo member filed a missing count as a bug:
  issue #11595 "task: aggregate data is missing one" (open, label `type/bug`; its cause is not established).
  A counter of a metrics window is nevertheless a statistic; if the maintainers call it tolerable, this is BY-DESIGN.
- Hardware: plain interleaving; no jcstress.
- Upstream: not found for Dubbo. The same race is reported against the original, alibaba/Sentinel#2949
  ("currentWindow concurrency problem", open since 2022; six comments, none from a maintainer).
  Files unchanged on branch `3.3`.
- Verified: `classic` FAIL with the interleaving; explained from source. Not verified: `sc`, `jmm`; variants (a), (b).
- Confidence: high that it happens; low severity (at most the increments that fall into one reset per pane).

### F4. `ReferenceCountedResource.retain()` can succeed on a destroyed resource — BUG-SC (candidate, latent)
- Test: `tests/FindingRefCountResurrectionTest.kt`, logs: `out/logs/FindingRefCountResurrectionTest.{classic,sc,jmm}.log`
  — all three FAIL.
- Scenario and observed results (the resource starts with count 1; `retain()` returns `false` for the
  `AssertionError`; the last line is the number of `destroy()` calls):

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | release(): true | retain(): false | retain(): true |
  | destroyCalls(): 1 | | |

- Explanation. `release()` takes the count to 0 and calls `destroy()` (`ReferenceCountedResource.java:53-56`).
  A late `retain()` does `getAndIncrement` (`:41`), sees the old count 0, and only then undoes it with
  `getAndDecrement` (`:43`) and throws `AssertionError("This instance has been destroyed")` (`:44`).
  Between its two updates the count of the destroyed resource is 1, so another `retain()` reads an old count of 1 and
  returns normally. That caller now holds a destroyed resource, and its `release()` will run `destroy()` a second time.
  The counter is volatile and only accessed through an `AtomicLongFieldUpdater`: a plain interleaving bug.
  It is the three-thread scenario of netty/netty#8563 (2018) on the code this class is "inspired by";
  Netty 4.1's `ReferenceCountUpdater` now marks a released object with an odd raw count instead.
- Contract. `retain()`: "Increments the reference count by 1." and the error text "This instance has been destroyed";
  `release()`: "Decreases the reference count by 1 and calls {@link this#destroy} if the reference count reaches 0."
  Nothing is said about concurrent callers.
- Reach. Latent: the class has no subclass in the 3.3.7 main sources. `AbstractConnectionClient` (dubbo-remoting-api)
  carries a copy of the same algorithm (`AbstractConnectionClient.java:59-70`, returning `false` instead of throwing),
  but its callers call `retain()` only inside `ConcurrentHashMap.compute` for the connection's address
  (`SingleProtocolConnectionManager.java:49-61`, `Http3Exchanger.java:115-127`), which serialises the retains;
  two concurrent retains are what the interleaving needs.
- Hardware: plain interleaving; no jcstress.
- Upstream: this interleaving was not found. Related: #14717 ("race condition causing consumer gets the destroyed
  connection", closed) and #13591 (open) are about a single late `retain` on the connection copy. File unchanged on
  branch `3.3`.
- Verified: fails under all three checkers; explained from source. Not verified: a second `destroy()` was not driven
  (it would need a release after the successful retain).
- Confidence: high that the class behaves this way; low practical impact today.

## Tool gaps and limitations met
- Event-structure checker, time: one custom scenario in which two threads contend for a `tryLock()` / `Thread.yield()`
  retry loop (`SlidingWindow.currentPane`) did not finish under `sc` or `jmm` within 180 s (budget 10,000 executions);
  the whole `classic` run of the same class took 9.6 s. Cause not diagnosed (the logs are empty); my guess is that
  every failed `tryLock` iteration is a new execution. No reproducer written (scout mode).
- A PASS log carries no exploration statistics (known): `LFUCacheTest` `jmm` passed after 134 s for at most 3,000
  executions, and it cannot be told whether F1's `sc` run was exhaustive.
- `sc`/`jmm` reports print exception stack traces without line numbers ("Unknown Source"); the graph has them (known).
- Every run prints `[WARN] Failed to get object field offset for field arg$1` / `arg$2`; results unaffected (known).
- The `sc` graph labels plain accesses `Volatile` (known); access modes were read from the `jmm` logs and the sources.
- No new gap: `ReentrantLock.tryLock`, `synchronized`, `LongAdder`, `AtomicReferenceArray`, field updaters,
  `System.arraycopy`, final-field freezes and a reflective field *read* in the test constructor behaved as expected.

## Notes
- Clock injection. `SlidingWindow.currentPane()` / `values()` call `System.currentTimeMillis()` directly, so F1 and F3
  use the public `currentPane(long)` / `values(long)` of the library's own window object, which the test reads once
  from the private final field `slidingWindow` by reflection (`tests/DubboSupport.kt`); the operations are the
  two-line bodies of the library methods with the timestamp as a parameter. F2 uses the public API unchanged.
  The classic trace shows that Lincheck itself answers `System.currentTimeMillis()` with the constant 1337.
- `FindingQuantilePanePublicationTest` (two writers) is kept with its TIMEOUT logs; `FindingQuantileReadDuringRolloverTest`
  replaced it as the test for F1. No test was wrong in the sense of GUIDE §4; one compile was spent on the replacement.
- After the last compile only comments changed: `FindingRefCountResurrectionTest.kt` lines 2 and 7 (the first
  version called the class the base class of `AbstractConnectionClient`, which is not true in 3.3.7).
- `LFUCacheTest` leaves out two things on purpose, both read from the source, neither run:
  `LFUCache.put` returns `node.value` read after the unlock (`LFUCache.java:96`), so `put(k, a)` can return a
  concurrent `put(k, b)`'s value under plain interleavings (undocumented return value, ignored by `LfuCache`);
  `getSize()` reads the plain `curSize` without the lock (`:162`), so two successive calls may go backwards under the
  relaxed model (`herd/LfuSizeReadTwice.java.litmus`: JAM21 Sometimes; `LFUCacheSizeTest` compiled, not run) — a
  read-read incoherence that needs compiler help, no contract.
- Candidates from reading only, in modules that need the running framework (not fetched, not tested, not verified):
  (a) `org.apache.dubbo.rpc.protocol.tri.rest.mapping.ContentNegotiator.getMediaTypeByExtension`
  (`ContentNegotiator.java:149-190`, dubbo-rpc-triple) fills a `HashMap` of about forty entries and then stores it
  into the plain field `extensionMapping` of a per-framework bean used by the REST request mapping;
  (b) `…rest.mapping.meta.BeanMeta.getPropertiesMap` (`BeanMeta.java:105-113`) does the same with a `LinkedHashMap`.
  Unlike F1 the entries are written *after* the map's constructor, so HotSpot's constructor barrier does not cover the
  last insertions: this is the shape of the Guava `ImmutableNetwork` finding (a reader may miss entries).
  (c) `ServiceAddressURL.getConcatenatedParameter` (`ServiceAddressURL.java:163-187`) mutates a plain `HashMap` from
  any thread without synchronisation.
  (d) `DubboMergingDigest.add` updates `min`/`max` outside its monitor (`:300-305`).
  (e) `ThreadlessExecutor.shutdownNow` unparks the waiter before it stores `SHUTDOWN` (`ThreadlessExecutor.java:116-119`),
  so a waiter that re-checks in between parks again until its deadline; it is called from `AsyncRpcResult.get`
  (the waiting thread) and from `DefaultFuture.received` / `cancel` (`DefaultFuture.java:210, 237`), whose calling
  threads I did not trace.
- Upstream material used for the comparisons is under `upstream/` (tag `3.3.7` main sources, branch `3.3` copies of
  the tested files, t-digest 3.3 release sources, three HotSpot jdk17u files, Sentinel's `LeapArray.java`).
- Queueing: no call waited more than about four minutes; nothing ran in the background.
