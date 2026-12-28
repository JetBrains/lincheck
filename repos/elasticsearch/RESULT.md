# elastic/elasticsearch — org.elasticsearch:elasticsearch:9.5.6 (+ elasticsearch-core:9.5.6)

Scouting pass: 10 `hunt-*` calls (the cap), 3 structures, custom scenarios only, no jcstress.
JDK 21 for every call (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`): the class files are Java 21.
Tag `v9.5.6` is commit `fd1e801134`.

## Scope
Elasticsearch synchronizes almost everything with `volatile`, atomics, CAS or locks; I read the concurrency utilities
of `common.util.concurrent`, `common.util`, `common.cache`, `core`, `action.support`, `tasks`, `transport`, and the
places that use relaxed access modes, and picked the three structures where a plain field is shared between threads.

- **`org.elasticsearch.common.cache.Cache`** — "A simple concurrent cache": 256 `HashMap` segments behind read/write
  locks, one LRU list behind `lruLock`, and `count()` / `weight()` that read plain fields written under `lruLock`.
- **`org.elasticsearch.index.engine.LiveVersionMap`** (with `KeyedLock`) — two flags that several threads write and
  read are left non-volatile on purpose: `VersionLookup.unsafe` and `Maps.needsSafeAccess`
  ("these values can both be non-volatile since it's ok to read a stale value per doc ID", `LiveVersionMap.java:57`).
  It has no thread-safe API of its own; its contract is the protocol `InternalEngine` follows around it, so the test
  drives the real `LiveVersionMap` with the engine's call sequences and a three-field stand-in for Lucene
  (see Notes: this is a model of the caller, not `InternalEngine` itself).
- **`org.elasticsearch.common.util.CachedSupplier`** — hand-rolled lazy initialisation: plain `result` published by
  nulling the volatile `supplier`; the source comment argues with total store order (`CachedSupplier.java:22-23`).

Left out:
- `SubscribableListener` (lock-free, plain `Cell.next` links): a test is written (`tests/SubscribableListenerTest.kt`)
  but was **not run** — its stored results are Java records, which the experimental checker cannot handle (T1 below),
  and it would have been a fourth structure.
- `KeyedLock`, `AbstractRefCounted`, `RunOnce`, `CountDown`, `SizeBlockingQueue`, `AbstractThrottledTaskRunner`,
  `CancellableTask`, `LeakTracker`: volatile / CAS / atomics only, so `sc` and `jmm` cannot differ (GUIDE §3a.4);
  `KeyedLock` is exercised inside the `LiveVersionMap` test.
- `MethodHandlers.statsTracker` and `RequestHandlerRegistry.statsTracker` (`getAcquire` + `compareAndExchange`):
  the lazily published trackers have only final fields, and they are statistics.
- `Engine.IndexThrottle` (`suspendThrottling.setRelease` / `getAcquire`): every such access is made while holding
  `pauseIndexingLock`; the class is a protected nested class that logs on its hot path. Not tested.
- `SingleObjectCache` (plain `lastRefreshTimestamp`): wall-clock based, and its refresh is non-blocking by design
  ("allows non-blocking refresh calls"): a caller that loses `tryLock` gets the old value.
- `AtomicArray`: no documented thread-safety contract for `asList()` racing with `set()`, so out of scope.
  For the record, from reading only: `asList()` and `nonNullLength()` read the volatile `nonNullList` twice
  (`AtomicArray.java:43-44`, `:91`/`:105`), so a concurrent `set()` can make them return `null` / throw.
- `AsyncIOProcessor` (blocking `ArrayBlockingQueue.put`, known gap), the metrics classes (approximate by design),
  and the relaxed accesses inside `IndexShard`, `SearchQueryThenFetchAsyncAction` and the hit-count collectors
  (need a running shard or search).

## Results
Custom scenarios only (`iterations(0)`).
A test class holds several scenarios ("cases"); each of its three methods runs all cases under one checker and
fails if any case fails, so the per-scenario verdicts are in the second table (`HUNT_CASE` lines of the logs).
"n (cap)" = the invocation cap was reached, the exploration was not exhausted; "n, exhausted" = it was.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| CacheTest | org.elasticsearch.common.cache.Cache | put, get, invalidate, computeIfAbsent, count, removal notifications | FAIL | FAIL | FAIL | BUG-SC candidate (F1); TOOL-GAP T1 hides the `put` scenarios from sc/jmm |
| FindingCacheGhostEntryTest | org.elasticsearch.common.cache.Cache | custom scenario | FAIL | FAIL | FAIL | BUG-SC candidate (F1) |
| CacheLoadTest | org.elasticsearch.common.cache.Cache | computeIfAbsent, get, invalidate, count | not run | not run | PASS | NO-FINDING (bounded) |
| org.elasticsearch.index.engine.LiveVersionMapProtocolTest | org.elasticsearch.index.engine.LiveVersionMap + org.elasticsearch.common.util.concurrent.KeyedLock, driven as by InternalEngine | index, upsert, lookup, refresh | FAIL | not run | PASS | NO-FINDING (bounded); the classic failure is WRONG-TEST |
| CachedSupplierTest | org.elasticsearch.common.util.CachedSupplier | get | not run | not run | PASS | NO-FINDING (exhausted) |
| SubscribableListenerTest | org.elasticsearch.action.support.SubscribableListener | add, complete, fail, isDone | not run | not run | not run | not run (T1) |

| Test class | Scenario (parallel part ‖; post part) | classic | sc | jmm |
|---|---|---|---|---|
| CacheTest | put(1,1) ‖ invalidate(1); get, count, notifications | FAIL after 18 | checker crash (T1) | checker crash (T1) |
| CacheTest | put(1,1) ‖ put(1,2); count, notifications | FAIL after 9 | checker crash (T1) | checker crash (T1) |
| CacheTest | put(1,1) ‖ get(1), count(); count | PASS, 2000 (cap) | checker crash (T1) | checker crash (T1) |
| CacheTest | computeIfAbsent(1) ‖ invalidate(1); get, count, notifications | FAIL after 27 | FAIL after 63 | FAIL after 75 |
| FindingCacheGhostEntryTest | computeIfAbsent(1) ‖ invalidate(1); get, count, notifications | FAIL after 27 | FAIL after 63 | FAIL after 75 |
| CacheLoadTest | computeIfAbsent(1) ‖ get(1), count(); count | not run | not run | PASS, 600 (cap) |
| CacheLoadTest | [computeIfAbsent(1)] get(1) ‖ invalidate(1); get, count, notifications | not run | not run | PASS, 600 (cap) |
| CacheLoadTest | computeIfAbsent(1) ‖ computeIfAbsent(1); count, loads | not run | not run | PASS, 600 (cap) |
| LiveVersionMapProtocolTest | index(1) ‖ lookup(1); lookup(1) | PASS, 4000 (cap) | not run | PASS, 500 (cap) |
| LiveVersionMapProtocolTest | index(1) ‖ upsert(1); lookup(1) | PASS, 4000 (cap) | not run | PASS, 500 (cap) |
| LiveVersionMapProtocolTest | upsert(1), upsert(1) ‖ refresh(); lookup(1) | PASS, 4000 (cap) | not run | PASS, 297, exhausted |
| LiveVersionMapProtocolTest | index(1), lookup(1) ‖ upsert(2), lookup(1); lookup(1), lookup(2) | PASS, 4000 (cap) | not run | PASS, 500 (cap) |
| LiveVersionMapProtocolTest | index(1) ‖ lookup(1) ‖ refresh(); lookup(1) | FAIL after 121: WRONG-TEST | not run | PASS, 500 (cap) |
| CachedSupplierTest | get, get ‖ get, get; get, calls | not run | not run | PASS, 4, exhausted |
| CachedSupplierTest | get ‖ get ‖ get; calls | not run | not run | PASS, 20, exhausted |

## Findings

### F1. `Cache`: an entry removed before it is linked into the LRU list is linked afterwards — candidate, BUG-SC
- Test: `tests/FindingCacheGhostEntryTest.kt`,
  logs: `out/logs/FindingCacheGhostEntryTest.{classic,sc,jmm}.log`;
  the `put` variants are cases of `tests/CacheTest.kt` (`out/logs/CacheTest.classic.log`, lines 9 and 353).
- Scenario and observed results (same table from all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | computeIfAbsent(1): 10 | invalidate(1): void |
  | get(1): null | |
  | count(): 1 | |
  | notifications(): 0 | |

  After both operations have returned the cache has no mapping for key 1, reports one entry,
  and has issued no removal notification (`notifications()` = 100 × INVALIDATED + 10 × REPLACED + EVICTED).
  Sequentially only (null, 0, 100) and (10, 1, 0) are possible.
  Under the classic checker also: `put(1,1) ‖ invalidate(1)` → get(1): null, count(): 1, notifications(): 0;
  `put(1,1) ‖ put(1,2)` → count(): 2, notifications(): 0.
- Explanation (all line numbers in `sources/org/elasticsearch/common/cache/Cache.java`).
  A new entry becomes visible in its segment before it is linked into the LRU list:
  `computeIfAbsent` completes the future (`future.complete(entry)`, :500) and only then calls `promote` (:501);
  `put` stores the entry under the segment lock (:557, :263) and takes `lruLock` afterwards (:559, :566).
  In between the entry's `state` is still `NEW` (:171).
  `invalidate` removes the future from the segment map (:288), then `notifyWithInvalidated` takes `lruLock` (:580)
  and calls `delete` (:582), whose `unlink` does nothing unless `entry.state == State.EXISTING` (:909, :944),
  so `delete` skips the notification (:888) and leaves the state `NEW`.
  The first thread then runs `promote`: `case NEW -> linkAtHead(entry)` (:857), `count++` (:961),
  `entry.state = State.EXISTING` (:963).
  `put ‖ put` is the same window: the second `put` finds the first entry still `NEW` (:561), does not unlink it,
  and both entries get linked.
  Access modes: `Entry.state`, `count`, `head`, `tail` are plain fields; every access in the failing execution is
  made under `lruLock`, and the final `count()` (:679, plain read) runs after the threads have been joined.
  In the `jmm` graph the reads at `Cache.unlink(Cache.java:909)` (T1:99) and `Cache.promote(Cache.java:854)` (T0:257)
  both take `NEW` from the constructor's write (T0:137); the first is ordered after the completion of the future
  (T0:147), the second after the invalidating thread has released `lruLock` (T1:111):
  an ordinary interleaving, no relaxed-memory effect.
- Contract: class Javadoc "A simple concurrent cache. … with notifications for all evictions" (:36-39);
  `invalidate`: "Invalidate the association for the specified key. A removal notification will be issued for
  invalidated entries with … INVALIDATED." (:593-595); `count()`: "The number of entries in the cache." (:674).
  Only `stats()` is documented as best effort (:817-818).
  The documentation does not promise that `count()` is linearizable while operations run, and the test does not
  assume it: it reads `count()` after both operations have returned.
  `put` documents no notification for a replaced value; for `put ‖ put` the violated statement is `count()`.
- What is verified: the outcome under the classic checker (real memory), under `sc` and under `jmm`,
  for the `computeIfAbsent` variant; under the classic checker only for the two `put` variants
  (sc/jmm stop at T1); the explanation above from the source and from the `jmm` execution graph.
- What is not verified: no run with free-running threads (no jcstress in this pass);
  the consequences are from reading only — the entry stays in the LRU list and in `count()`/`weight()` until it
  reaches the tail of a weight- or time-bounded cache, where `evictEntry` (:875-883) reports it as EVICTED and,
  because `CacheSegment.remove(key, value, notify)` compares values (:320), would also drop a newer mapping of
  the same key with an equal value; a cache without bounds keeps it until `invalidateAll()`.
- Hardware: not attempted. The window is a plain interleaving between two lock regions, independent of the memory model.
- Upstream: not found in the issue tracker or pull requests (searches for `lruLock`, `linkAtHead`,
  `notifyWithInvalidated`, `State.NEW`, cache/invalidate/race). `Cache.java` on `main` (last change 2026-11-17,
  #166022) differs from 9.5.6 only by the added `removeIf(Predicate)`, which removes entries through the same
  `notifyWithInvalidated` path.
- Confidence: high that the behaviour is real; medium that the maintainers treat it as a bug rather than as
  tolerable drift of `count()` — the missing INVALIDATED notification is the part the Javadoc states outright.
  A stress test with real threads and a maintainer's reading would raise it.

## Tool gaps and limitations met
- **T1 (new). Java records crash the experimental checker.** The first access to a field of a record instance —
  here the allocation of `org.elasticsearch.core.Tuple` in `Cache.CacheSegment.put` (`Cache.java:273`) — ends `sc`
  and `jmm` with "Wow! You've caught a bug in Lincheck … IllegalStateException: Cannot get object offset of field v1"
  at `UnsafeHolderKt.getObjectFieldOffset(UnsafeHolder.kt:274)` via `ObjectFieldMemoryLocation.read(MemoryLocation.kt:231)`
  (`out/logs/CacheTest.sc.log:85`, `CacheTest.jmm.log:85`); the same code passes or fails normally under `classic`.
  `sun.misc.Unsafe.objectFieldOffset` refuses record classes, like the hidden classes behind the known `arg$1` warning
  (the comment at `UnsafeHolder.kt:296-299` says so); here the missing offset is fatal because the field is accessed.
  It blocks every `Cache.put` scenario and all of `SubscribableListener` (`SuccessResult`, `FailureResult`).
  No reproducer written (scout mode).
- **T2. A bounded `jmm` PASS on lock-based code is weak evidence.** The three `CacheLoadTest` scenarios have
  identical statistics (600 invocations = 438 consistent + 162 inconsistent, the same violation counts), and so do the
  first two `LiveVersionMap` scenarios (500 + 0, 165 discarded): the explored executions seem to differ mostly inside
  the JDK locks the scenarios share (my inference from the numbers, not checked in the graphs).
  Concretely, for `index(1) ‖ lookup(1) ‖ refresh()` the classic checker reached after 121 interleavings an outcome
  (the test artefact below) that `jmm` did not reach in 500 executions.
- `-Dlincheck.logLevel=INFO` makes a PASS log useful: "Iteration finished: N invocations run" and the exploration
  statistics show whether the cap was hit (used for every run here).
- Known and harmless: `[WARN] Failed to get object field offset for field arg$1 / arg$2` for the capturing lambdas of
  `Cache.blockOnFuture`; the JDK 21 warning about the dynamically loaded agent.
- Speed: 35–90 ms per explored execution of 500–2500 events under `jmm` (locks, `ConcurrentHashMap`),
  1–3 ms per interleaving under `classic`.

## Notes
- **WRONG-TEST (fixed in the source, fix not run).** `LiveVersionMapProtocolTest.lookup()` returned
  `2 * added + found`, where `added` is read under the uid lock and the reader after releasing it, as
  `InternalEngine.realtimeGetUnderLock` does. "Found although not added" (1) is then a legal outcome when another
  thread indexes and refreshes in between, but no sequential run produces it; the classic checker reported exactly
  that (`index(1): void | lookup(1): 1 | refresh(): void`, `…LiveVersionMapProtocolTest.classic.log:17`).
  The outcome the test is after — handed to the IndexWriter but not found (2) — was never reported.
  `tests/LiveVersionMapProtocolTest.kt` now returns 1 for found, 2 for the violation, 0 otherwise.
  That edit was made after the last allowed call: it is neither compiled nor run, `out/classes` and all logs belong
  to the previous version (`out/as-run/LiveVersionMapProtocolTest.kt.as-run.txt`). Recompile before running.
- The `LiveVersionMap` test is a model of its caller: `index` = append-only `InternalEngine.index`
  (`InternalEngine.java:1238-1347`), `upsert` = `planIndexingAsPrimary` + `resolveDocVersion` (:1776-1788, :1096-1125),
  `lookup` = `realtimeGetUnderLock` (:946-1022), `getVersionFromMap` copied from :1127-1149, refresh in the order of
  Lucene's `ReferenceManager.doMaybeRefresh`. Lucene itself is three atomic fields (`LuceneModel`).
  A PASS says nothing about `InternalEngine` beyond these sequences; a failure would first have to be checked
  against the real engine.
- The experimental checker orders operations of different threads by causality, not real time (known), so the
  scenarios check only results that no order can explain: post-part observations, a thread's own earlier result,
  or an observation made inside the same lock region.
- One call was lost to my own mistake: the first `LiveVersionMap` run passed `-Dtests.seed=hunt` to pin Lucene's
  `BytesRef` hash seed; `StringHelper` parses that property as hexadecimal and the test's static initializer threw
  (`…LiveVersionMapProtocolTest.sc.crash-invalid-seed.log`). The two later `LiveVersionMap` runs use
  `-Dtests.seed=5EED5EED`.
- `CachedSupplier`: the distilled pattern is `herd/CachedSupplier.java.litmus`; JAM21 says Never.
- `Cache.count()` and `weight()` are unsynchronized plain reads. From reading, the only relaxed outcome I see is one
  thread watching `count()` go backwards across two calls (read-read incoherence on a plain field), which the
  documentation neither promises nor excludes; not tested. The probe that was run asks for less:
  after a thread's own cache hit `count()` is not 0 (`CacheLoadTest`, first scenario).
- Elasticsearch classes need a logger factory before `Cache` can be loaded and must not run class initializers
  inside a checked execution: every test class warms up in its static initializer (`tests/HuntSupport.kt`).
- Run-time switches of the test classes: `-Dhunt.cap=<n>` (invocation cap per scenario; defaults: `CacheTest` 2000,
  `CacheLoadTest` 600, `LiveVersionMapProtocolTest` 1000, `CachedSupplierTest` 5000), `-Dhunt.cases=a,b`,
  `-Dhunt.budgetSec=<s>` (no further scenario is started after that many seconds).
- The ten calls (every run with `HUNT_JVM_ARGS="-Dlincheck.logLevel=INFO …"`): fetch; compile;
  `hunt-run-class CacheTest 240`; `hunt-run-class …LiveVersionMapProtocolTest 290` (crash, see above); compile;
  `hunt-run-class …LiveVersionMapProtocolTest 290` (`-Dhunt.cap=500 -Dhunt.budgetSec=200`);
  `hunt-run-class CachedSupplierTest 240`; `hunt-run-class FindingCacheGhostEntryTest 240`;
  `hunt-run-class CacheLoadTest 290` (`-Dhunt.budgetSec=200`);
  `hunt-run …LiveVersionMapProtocolTest classic 290` (`-Dhunt.cap=4000 -Dhunt.budgetSec=200`).
