# google/guava — com.google.guava:guava:33.8.0-jre

## Scope
JDK 17. Chosen for code that reads shared plain (non-volatile, non-final) memory without a common lock:

- `com.google.common.graph.ImmutableNetwork` — "contractually guaranteed to be unmodifiable and thread-safe",
  yet networks with parallel edges keep a lazily built `HashMultiset` behind a plain `@LazyInit` field (F1).
  A network without parallel edges is the control case.
- `com.google.common.cache.LocalCache` (`CacheBuilder…build().asMap()`) and
  `com.google.common.collect.MapMakerInternalMap` (`MapMaker.weakValues()`): lock-free reads piggy-backing on
  the volatile `count`, with a plain `modCount` that `isEmpty()` relies on (F2).
- `SequentialExecutor` (unsynchronized read of `workerRunningState`) and `ExecutionSequencer`
  ("unsafely published" `latestTaskQueue`, plain `submitting`): tasks append to a plain `ArrayList`.
- `AbstractFuture` through `SettableFuture` (waiter nodes published with `VarHandle.setRelease`, listener nodes
  with a plain `next`), `Futures.allAsList` (plain result slots read after an atomic countdown),
  `Futures.inCompletionOrder` (plain `wasCancelled`/`shouldInterrupt` behind an `AtomicInteger`).
- `Suppliers.memoize` (double-checked locking with a plain `value`).
- `ConcurrentHashMultiset` (CAS only) and `MapMakerInternalMap` map operations — written, not run (see below).

Left out: `Striped` lazy variants (weak references and a `ReferenceQueue`: GC-dependent); `AtomicLongMap`
(a thin wrapper over `ConcurrentHashMap.compute`); `AtomicDouble`/`AtomicDoubleArray` (thin wrappers over
JDK atomics; `lazySet` is documented as "eventually sets"); `Monitor` and `RateLimiter` (all state under a
`ReentrantLock` / `synchronized` mutex, blocking API, `RateLimiter` needs a package-private stopwatch);
`Futures.withTimeout` (needs a scheduled executor); cache eviction, expiry, statistics and `size()`
(approximate by contract); iterators and `containsValue` (weakly consistent by contract).

The run was cut short at the coordinator's request (the machine was heavily contended):
four test classes were written and compiled but never run, one timed out and was not retried,
and two `jmm` failures caused by checker errors were not re-run under `sc`.

## Results
Random scenarios: 2 threads × 2 operations unless the test file says otherwise, up to 1500–2000 executions
per scenario; custom scenarios up to 10 000–20 000 executions. `hunt-run-class` was changed during the session
to run `jmm` first and to skip `sc`/`classic` when `jmm` passes, hence "not run" in those columns.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ImmutableMultiNetworkTest | com.google.common.graph.ImmutableNetwork (undirected, parallel edges) | adjacentNodes, hasEdgeConnecting, edgesConnecting().size | not run | PASS | FAIL | BUG-JMM-WEAK (F1) |
| ImmutableDirectedMultiNetworkTest | com.google.common.graph.ImmutableNetwork (directed, parallel edges) | successors, predecessors, hasEdgeConnecting, edgesConnecting().size | not run | PASS | FAIL | BUG-JMM-WEAK (F1) |
| ImmutableSimpleNetworkTest | com.google.common.graph.ImmutableNetwork (no parallel edges, control) | adjacentNodes, hasEdgeConnecting, edgesConnecting().size | not run | not run | PASS | NO-FINDING |
| FindingImmutableNetworkUnsafeCacheTest | com.google.common.graph.ImmutableNetwork (undirected, parallel edges) | custom scenario | PASS | PASS | FAIL | BUG-JMM-WEAK (F1) |
| ImmutableNetworkOutcomesLitmusTest | com.google.common.graph.ImmutableNetwork (undirected, parallel edges), outcome set of the finding's program | 2 × hasEdgeConnecting | — | PASS (exhaustive, 3 executions) | FAIL (exhaustive, 15 executions) | BUG-JMM-WEAK (F1) |
| LocalCacheIsEmptyTest | com.google.common.cache.LocalCache (2 segments) | put, remove, isEmpty (2 custom scenarios) | not run | PASS | FAIL | BUG-JMM-WEAK (F2) |
| FindingLocalCacheIsEmptyTest | com.google.common.cache.LocalCache (2 segments) | custom scenario | PASS | PASS | FAIL | BUG-JMM-WEAK (F2) |
| FindingMapMakerIsEmptyTest | com.google.common.collect.MapMakerInternalMap (2 segments) | custom scenario | PASS | PASS | FAIL | BUG-JMM-WEAK (F2) |
| SuppliersMemoizeTest | com.google.common.base.Suppliers.memoize (MemoizingSupplier, NonSerializableMemoizingSupplier) | get (3 threads × 2) | not run | not run | PASS | NO-FINDING |
| FuturesLitmusTest | com.google.common.util.concurrent.AbstractFuture (SettableFuture): waiters, listeners; Futures.inCompletionOrder | 3 litmus programs | — | not run | FAIL: waiters and listeners pass exhaustively, inCompletionOrder hits a checker error | NO-FINDING (AbstractFuture); TOOL-GAP (inCompletionOrder) |
| SequentialExecutorTest | com.google.common.util.concurrent.SequentialExecutor | execute, runDelegate, snapshot | PASS | FAIL (checker error) | FAIL (checker error) | TOOL-GAP |
| AllAsListTest | com.google.common.util.concurrent.Futures.allAsList (CollectionFuture) | setA, setB, setC, failC, result | not run | not run | FAIL (checker error) | TOOL-GAP (not confirmed with sc/classic) |
| LocalCacheAsMapTest | com.google.common.cache.LocalCache (1 segment) | put, get, remove, putIfAbsent, replace, containsKey | not run | not run | TIMEOUT (300 s) | no result |
| ExecutionSequencerTest | com.google.common.util.concurrent.ExecutionSequencer | submitDirect, submitQueued, snapshot | not run | not run | not run | not run |
| SettableFutureInterruptLitmusTest | com.google.common.util.concurrent.AbstractFuture (removeWaiter) | litmus | — | not run | not run | not run |
| ConcurrentHashMultisetTest | com.google.common.collect.ConcurrentHashMultiset | add, remove, removeExactly, setCount (2 forms), count | not run | not run | not run | not run |
| MapMakerWeakValuesMapTest | com.google.common.collect.MapMakerInternalMap (1 segment) | put, get, remove, putIfAbsent, replace, containsKey | not run | not run | not run | not run |

`FuturesLitmusTest` under `jmm`: waiters (two threads in `get()`, a third calls `set(1)`): 10 820 executions,
exhausted, only `r1=1 r2=1`; listeners (two `addListener` racing with `set`): 46 executions, exhausted, only
`listeners=2`; inCompletionOrder: internal error of the checker after one execution (see tool gaps).

## Findings

### F1. `ImmutableNetwork` with parallel edges publishes a lazily built `HashMultiset` through a data race — BUG-JMM-WEAK
- Test: `tests/FindingImmutableNetworkUnsafeCacheTest.kt`,
  logs: `out/logs/FindingImmutableNetworkUnsafeCacheTest.{classic,sc,jmm}.log`,
  `out/logs/ImmutableNetworkOutcomesLitmusTest.{sc,jmm}.log`; first seen in
  `out/logs/ImmutableMultiNetworkTest.jmm.log` and `out/logs/ImmutableDirectedMultiNetworkTest.jmm.log`;
  ARM model check: `herd/NetworkCachePublish*.litmus`, `out/logs/herd.log`.
- Scenario and results (undirected network, nodes 1 and 2 joined by the parallel edges "a" and "b"):

  | Thread 1 | Thread 2 |
  |---|---|
  | hasEdgeConnecting(): true | hasEdgeConnecting(): false |

  (the operation is `network.hasEdgeConnecting(1, 2)`).

  Outcome sets of the same program (`ImmutableNetworkOutcomesLitmusTest`, both explorations exhausted):
  SC: `true true` only (3 executions);
  JMM: `true true` ×5, `true false` ×4, `false true` ×4, `true NullPointerException` ×1,
  `NullPointerException true` ×1 (15 executions).
  The random runs found `adjacentNodes(1): [2]` in one thread and `ConcurrentModificationException` in the
  other (and the same for `successors(1)` on a directed network).
- Explanation. `UndirectedMultiNetworkConnections.adjacentNodesMultiset()`:
  ```java
  59  @LazyInit private @Nullable Reference<Multiset<N>> adjacentNodesReference;
  67    Multiset<N> adjacentNodes = getReference(adjacentNodesReference);
  68    if (adjacentNodes == null) {
  69      adjacentNodes = HashMultiset.create(incidentEdgeMap.values());
  70      adjacentNodesReference = new SoftReference<>(adjacentNodes);
  ```
  Thread 1 builds the multiset with plain writes — `Count.value = 1` (`Count.java:31`), `value += delta`
  (`Count.java:39`), the `HashMap` fields — and publishes it with the plain write of line 70.
  Thread 2 reads the field at line 67 (plain) from that write, and then reads through the reference:
  `AbstractMapBasedMultiset.backingMap` (`AbstractMapBasedMultiset.java:252`, field declared non-final at
  line 54), `HashMap.table`, the bucket, `Node.value`, and finally `Count.value` (`Count.java:35`, declared
  `private int value` at line 28) — which takes the default value 0 of the freshly allocated `Count`
  (`T1:96 … Count#19.value read=0`, `rf: T0:98` = `Alloc Count#19`). So `count(2) == 0`, the element set does
  not contain 2, and `hasEdgeConnecting` returns `false`.
  Pattern: unsafe publication (message passing). No access on the path is volatile, final or locked, so there
  is no happens-before edge from the writes that fill the multiset to the reader (its frontier in the graph is
  only the thread fork), and the JMM lets every read behind the reference see a default or earlier value.
  The `ConcurrentModificationException` of the random runs is the same race seen by `HashMap`'s iterator:
  `modCount` reads 1 at `HashMap.java:1580` and then 0 (the default) at `HashMap.java:1596`.
  `DirectedMultiNetworkConnections` has the same code twice (`predecessorsReference`, lines 62 and 70–73;
  `successorsReference`, lines 78 and 86–89); the directed run failed at lines 86/89.
  The control network without parallel edges (`UndirectedNetworkConnections`, immutable views with final
  fields) passes under `jmm`.
- Contract: `Network` Javadoc (`Network.java:77`): "Instances of `ImmutableNetwork` do not implement
  `MutableNetwork` (obviously!) and are contractually guaranteed to be unmodifiable and thread-safe."
  The `ImmutableNetwork.Builder` Javadoc ("A builder for creating `ImmutableNetwork` instances, especially
  `static final` networks") shows a `static final` network built with `allowsParallelEdges(true)`.
  The neighbouring caches in the same package are volatile for exactly this use
  (`MapIteratorCache`: "All it does is help with _reading_ from multiple threads concurrently").
- Hardware: not a store-buffering pattern, so jcstress was not run: on x86 (TSO) a thread's stores become
  visible in program order, and the reader's loads depend on each other, so the outcome needs the JIT to
  reorder the writer's stores. On ARMv8 the architecture allows it for the instruction sequences C2 emits
  (plain stores, the volatile store of `Reference.queue` as `STLR`, then the plain publishing store; reader:
  dependent plain loads): `hunt-herd` reports `Sometimes` for `herd/NetworkCachePublishAddr.litmus` and
  `herd/NetworkCachePublish.litmus`. The instruction mapping is taken from `herd/README.md`, not from
  generated code.
- Upstream: not found in the issue tracker (searches for the field and class names, "ImmutableNetwork
  thread safe/concurrent"); `master` has the identical file. PR #6577 (2023) mentions the
  `DirectedMultiNetworkConnections` fields as "doing something more sophisticated" and left them alone.
- Confidence: high that the JMM allows the wrong answers and that the cause is the unsafely published mutable
  multiset; medium that it can be observed on ARM64 hardware; it has not been observed on any hardware here.
  A run on an ARM64 machine (jcstress with two readers of a fresh network) would raise it.

### F2. `LocalCache.isEmpty()` / `MapMakerInternalMap.isEmpty()` return `true` for a map that is never empty — BUG-JMM-WEAK
- Tests: `tests/FindingIsEmptyTest.kt` (`FindingLocalCacheIsEmptyTest`, `FindingMapMakerIsEmptyTest`),
  logs: `out/logs/FindingLocalCacheIsEmptyTest.{classic,sc,jmm}.log`,
  `out/logs/FindingMapMakerIsEmptyTest.{classic,sc,jmm}.log`; first seen in
  `out/logs/LocalCacheIsEmptyTest.jmm.log`; ARM model check: `herd/IsEmptyModCount.litmus`.
- Scenario and results (two segments; key 1 lives in segment 0, key 0 in segment 1); the same table for both
  classes:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(0): null | |
  | put(1): null | isEmpty(): true |
  | remove(0): 0 | |
  | put(0): null | |
  | remove(1): 1 | |
  | put(1): null | |
  | remove(0): 0 | |

  The map holds {0}, {0,1}, {1}, {0,1}, {0}, {0,1}, {1}: at least one entry at every moment.
- Explanation. `LocalCache.isEmpty()` (`LocalCache.java:3930–3945`) reads, per segment and in two passes, the
  volatile `count` (lines 3932, 3940; declared `volatile int count` at line 1905) and the plain `modCount`
  (lines 3935, 3943; declared `int modCount` at line 1917), and returns `true` when all counts are 0 and the
  two `modCount` sums are equal. Writers do `++modCount` (plain, `LocalCache.java:2861` in `put`, `:3083` in
  `remove`) and then write `count` (volatile, `:2865`, `:3087`) under the segment lock.
  In the failing execution the reader takes:
  pass 1: `segment0.count` = 0 (initial), `segment0.modCount` = 3 (written by the *last* `put(1)`),
  `segment1.count` = 0 (written by the first `remove(0)`), `segment1.modCount` = 4 (written by the *last*
  `remove(0)`);
  pass 2: `segment0.count` = 0 (from `remove(1)`), `modCount` = 3, `segment1.count` = 0 (from the last
  `remove(0)`), `modCount` = 4. Sums 3 + 4 and 3 + 4 are equal, so the result is `true`.
  The four volatile reads are consistent with one order of the writer's volatile writes, but each first-pass
  `modCount` read returns a value that the writer stores only *after* the `count` value the reader observes
  next. A plain read is ordered with another thread's writes only through happens-before, and the reader
  performs no action that happens-before anything in the writer, so JLS 17.4 allows it.
  Pattern: a plain load that takes effect after a later volatile load of the same thread (load–load
  reordering); under SC the first-pass sum is at most 1 + 3 and the second at least 2 + 4, so `isEmpty()`
  returns `false`. `MapMakerInternalMap.isEmpty()` (`MapMakerInternalMap.java:2312–2339`, `count` volatile at
  line 1207, `modCount` plain at line 1215) is the same code and fails the same way.
- Contract: the implementation comment in both classes: "Sum per-segment modCounts to avoid mis-reporting
  when elements are concurrently added and removed in one segment while checking another, in which case the
  table was never actually empty at any point." `MapMaker.makeMap()` lists what is not atomic ("putAll, equals,
  and clear") and what "may fail to observe concurrent writes" ("size and containsValue"); `isEmpty` is in
  neither list. `Cache.asMap()` promises "a thread-safe map" and says nothing specific about `isEmpty`.
  If the maintainers consider `isEmpty` as weakly consistent as `size`, this is BY-DESIGN; it is reported as
  a bug against the guarantee the code itself states.
- Hardware: not store buffering, jcstress not run. x86 does not reorder loads observably, and the JIT would
  have to move the plain load past the volatile one. The ARMv8 model allows the outcome for the distilled
  instruction sequence (reader: plain `LDR`, then `LDAR`; writer: `STLR`, `CASAL`, `STR`):
  `hunt-herd` reports `Sometimes` for `herd/IsEmptyModCount.litmus`.
  In addition the writer must complete several map operations between two adjacent loads of the reader,
  so the window is tiny.
- Upstream: not found in the issue tracker; the algorithm is inherited from the segment-based
  `java.util.concurrent.ConcurrentHashMap` of JSR-166.
- Confidence: high that the execution is allowed by the JMM (model-checked for both classes, `sc` and
  `classic` pass, explained from the source); low that it can ever be observed in practice.
  The `sc` and `classic` runs are bounded (20 000 executions) and do not report whether they were exhaustive;
  the SC argument above is by hand.

## Tool gaps and limitations met
- Objects reached through the captured variables of a lambda that was created before the explored execution
  (in the test-class constructor) are unknown to the checker: `NullPointerException` in
  `getFieldAccessMemoryLocation` (`MemoryLocation.kt:61`), then "Expected to replay event …" internal errors.
  Hit by `SequentialExecutorTest` (`sc` and `jmm` fail, `classic` passes) and by `AllAsListTest` (Guava's own
  listener lambda registered by `Futures.allAsList` in the test constructor; `jmm` only was run).
- `explore` block that calls `listOf(a, b)` (`Arrays.asList`) before `Futures.inCompletionOrder`:
  "Check failed" in `EventStructure.addObjectAllocationEvent`, then a replay mismatch (`FuturesLitmusTest`).
- `java.lang.ref.Reference.referent` is not modelled (its writes and reads are invisible); it does not change
  the verdict of F1, but the "referent not yet visible" outcomes are not explored.
- `LocalCacheAsMapTest` (12 random scenarios × 1500 executions on `LocalCache`) timed out after 300 s under
  `jmm`; not retried with a smaller budget.
- Every run prints `[WARN] Failed to get object field offset for field arg$N` for lambda capture fields.

## Notes
- Not run at all (compiled only): `ExecutionSequencerTest` (same test shape as `SequentialExecutorTest`, so
  the first tool gap would hit it too), `SettableFutureInterruptLitmusTest`, `ConcurrentHashMultisetTest`,
  `MapMakerWeakValuesMapTest`. `AllAsListTest` and `FuturesLitmusTest` were run under `jmm` only.
- `SequentialExecutor`, `ExecutionSequencer`, `Futures.allAsList` and `Futures.inCompletionOrder` therefore
  have no model-checking result; reading the code I found no relaxed-memory problem in them (their racy
  reads are re-checked under a lock, compared only with the reader's own thread, or ordered by an atomic
  counter), but that is not a test result.
- `SuppliersMemoizeTest` passed under `jmm` in 5 s (10 scenarios, 3 threads × 2 operations).
- `ImmutableSimpleNetworkTest` is the control for F1: same operations, no lazily built multiset, `jmm` passes.
- No jcstress test was written: neither finding is a store-buffering pattern.
- F1 and F2 completed the verification steps of GUIDE §6 except hardware reproduction, which does not apply
  to x86; the ARM statements rest on `herd7` with the instruction mapping of `herd/README.md`.
