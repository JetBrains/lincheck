# cache2k/cache2k — org.cache2k:cache2k-core:2.6.1.Final

(with its dependency org.cache2k:cache2k-api:2.6.1.Final; JDK 17; Lincheck of the kit, commit 64b0c39.)

## Scope
cache2k 2.x has its own hash table, `org.cache2k.core.StampedHash` (the `Hash2` of the brief no longer exists).
It is the only place in cache2k-core where shared memory is read without a lock or a volatile access on both sides:
`lookup` reads the `entries` field, a table slot and the `another` links of a collision chain with plain loads after
`StampedLock.tryOptimisticRead`; it returns a *found* entry without validation and a miss only after
`StampedLock.validate`. Inserts and removals hold the segment's write lock; the insert that overfills a segment
rehashes the table under all segment locks and relinks `another` of the existing entries in place.
Everything else is volatile or locked: `Entry.nextRefreshTime` and `valueOrException` are volatile, `key` and
`hashCode` are final, entry mutations are `synchronized (entry)`, the eviction (`ClockProPlusEviction`) works under
its own monitor. The grep of GUIDE §3a finds only `AtomicLongFieldUpdater`s (statistics, entry state CAS).

Chosen, in this order:
1. `StampedHash` directly (as `HeapCache.insertNewEntry`/`lookupEntry`/eviction use it), three keys in one segment
   and one slot, including the rehash — `StampedHashTest`, and two litmus programs explored exhaustively —
   `StampedHashLitmusTest`.
2. `HeapCache` (an `IntHeapCache`, since the keys are `Integer`) built with `Cache2kBuilder`: eternal, capacity 100
   (never reached), statistics off, a fixed `TimeReference`, an executor that runs tasks in the calling thread —
   `HeapCacheTest`. Contract: `Cache` Javadoc, "the cache allows concurrent access and modification to its content";
   `putIfAbsent` and `computeIfAbsent` are "performed atomically" (cache2k-api 2.6.1.Final `Cache.java`, lines 60–62, 279, 318).
3. The eviction behind `HeapCache` with `entryCapacity(1)` — `EvictionCapacityTest`, `FindingEvictionCapacityExceededTest`.
   Contract: `Cache2kBuilder.entryCapacity`, "The maximum number of entries hold by the cache. When the maximum size is
   reached, by inserting new entries, the cache eviction algorithm will remove one or more entries to keep the size
   within the configured limit." (cache2k-api 2.6.1.Final, `Cache2kBuilder.java`, lines 359–361).

Left out: iterators and `asMap()` views (weakly consistent by contract, `Cache.java` line 799), statistics and the
dirty hit counter (`HeapCache.recordHit` Javadoc: "a dirty counter"), loaders/refresh-ahead/`WiredCache` (thread
pools, listeners, writers), expiry and the timer (`DefaultTimer`, all under a `ReentrantLock`), idle scan,
`clear`/`close`. Eviction is tested only for the capacity bound; which entry is evicted depends on the racy hit
counter and is not promised.

## Results
`hunt-run-class` semantics (sc only if jmm does not pass, classic only if sc does not pass), 120 s per checker.
The keys 130, 194, 258 share lock segment 2 and slot 2 (16 segments on 8 CPUs, at most 2 entries per segment before
a rehash — the warm-up prints `segmentMaxFill=2`).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| StampedHashTest | org.cache2k.core.StampedHash | insert, contains, remove on 3 colliding keys; custom: rehash ‖ 2 lookups, head insert ‖ lookup; then 6 random × 1000 | PASS (8/8 scenarios, 26 s) | TIMEOUT (both custom scenarios passed; stopped in random scenario 1 of 6) | TIMEOUT (as sc) | NO-FINDING |
| StampedHashLitmusTest | org.cache2k.core.StampedHash (lookup ‖ insert) | litmus: head insert ‖ lookup of the entry behind it; first insert ‖ lookup of it | — | not run | PASS (exhausted: 45 and 44 executions) | NO-FINDING |
| HeapCacheTest | org.cache2k.core.HeapCache (IntHeapCache via Cache2kBuilder, capacity 100) | put, peek, putIfAbsent, computeIfAbsent, containsAndRemove; 4 custom scenarios × 250 | PASS (4/4, 46 s) | TIMEOUT (scenario 1 passed; stopped in 2 of 4) | TIMEOUT (as sc) | NO-FINDING (jmm and sc partial) |
| EvictionCapacityTest | org.cache2k.core.eviction.ClockProPlusEviction behind HeapCache (capacity 1) | put(2); put(3) ‖ put(4); present() | FAIL (`present(): [3, 4]`) | TIMEOUT (5000 invocations) | TIMEOUT | BUG-SC (F1) |
| FindingEvictionCapacityExceededTest | same, empty cache of capacity 1 | put(3) ‖ put(4); present() (number of keys present) | FAIL (`present(): 2`, 14 s) | TIMEOUT (1000 invocations) | TIMEOUT | BUG-SC (F1) |

## Findings

### F1. Two concurrent puts of new keys leave more entries in the cache than `entryCapacity` — BUG-SC
- Test: `tests/FindingEvictionCapacityExceededTest.kt`, log: `out/logs/org.cache2k.core.FindingEvictionCapacityExceededTest.classic.log`
  (first seen by `EvictionCapacityTest`, log `out/logs/org.cache2k.core.EvictionCapacityTest.classic.log`).
- Scenario and results (`entryCapacity(1)`, empty cache; `present()` counts the keys 3 and 4 with `containsKey`):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(3): void | put(4): void |
  | present(): 2 | |

  In every sequential order the second put evicts the first entry, so `present()` must return 1.
  `EvictionCapacityTest` (one entry 2 present before) ends the same way: `present(): [3, 4]`.
- Explanation: `HeapCache.insertNewEntry` (`HeapCache.java:1181-1197`) first calls
  `eviction.evictEventuallyBeforeInsertOnSegment(hc)` (line 1184). That checks `isEvictionNeeded(1)`
  (`AbstractEviction.java:250-256`: `getSize() + spaceNeeded - evictionRunningCount > maxSize`, with
  `getSize() = hotSize + coldSize`, `ClockProPlusEviction.java:220-222`) under the eviction monitor (lines 284–286),
  and releases the monitor. Only later, under the hash segment's write lock, the entry is inserted and handed to the
  eviction with `submitWithoutTriggeringEviction` (line 1190), which adds it to the replacement list and returns
  `isEvictionNeeded(1)` (`AbstractEviction.java:137-148`) — a result `insertNewEntry` ignores. Nothing reserves the
  room between the check and the insert. In the trace, thread 1 checks (0 entries, no eviction), stores its entry in
  the table (`StampedHash.java:192`) and is preempted; thread 2 checks (still 0 entries in the eviction list), inserts
  and submits (size 1); thread 1 submits (size 2). Monitors only, no relaxed-memory reasoning involved.
  The extra entries stay until a later insert of a new key runs an eviction; by reading, every concurrent insert
  whose check precedes the others' submits can add one entry beyond the limit, and the segmented eviction of
  capacities ≥ 1000 (`SegmentedEviction.java:63-77`) has the same check-then-insert per segment (not tested).
- Contract: `Cache2kBuilder.entryCapacity` (quoted in Scope); `Cache` class Javadoc (`Cache.java`, lines 60–62):
  the cache "automatically controls the amount of entries in the cache to stay within configured resource limits".
  Neither states an exception for concurrent inserts. `AbstractEviction`'s Javadoc ("Eviction may happen in different
  threads in parallel") concerns the eviction work, not the bound. A maintainer may still regard a temporary
  overshoot by a few entries as acceptable.
- Hardware: not needed — an ordinary interleaving (classic). No jcstress/herd run.
- Upstream: not found (issues searched for capacity/eviction/size; #104 "strictEviction does not disable chunking"
  is a different, single-threaded matter). The code is unchanged on the default branch (`master`, last commit
  2025-02-02; `AbstractEviction.java` differs only in a renamed getter).
- Confidence: high that the behaviour is real (line-exact classic trace, explained from the source); medium that
  the maintainers consider it a bug rather than an accepted soft limit. A stress test on a real JVM (many threads
  inserting distinct keys into a small cache, then `cache.asMap().size()`) would show its size in practice.

## Tool gaps and limitations met
- T1 (loop bound, false livelock). With the default loop detection (`loopBound` 50) all three checkers reported
  "The execution has hung — All unfinished threads are in livelock due to non-terminating loops" for the first
  scenario of `StampedHashTest`, in a *sequential* stretch: the rehash loop over the 64 old slots
  (`StampedHash.java:345`) is cut at iteration 51. `sc`/`jmm` then added "Non-determinism found" on replay.
  Logs: `out/logs/loopbound50/`. Fixed in the tests with `modelChecking { loopDetection { loopBound = 1000 } }`;
  `explore()` of the harness cannot set it, so the rehash cannot be explored as a litmus program.
- T2 (hang inside the instrumentation). The first version of `FindingEvictionCapacityExceededTest` built its result
  with `listOf(3, 4).filter { … }`. Under `jmm` the run ended with "The execution has hung, see the thread dump":
  the post-part thread was inside `LincheckClassFileTransformer`/`retransformClasses` for
  `kotlin.collections.CollectionsKt` (lazy instrumentation of a class first seen during the run), after a
  `[WARN] Unable to transform kotlin/collections/ArraysKt__ArraysKt … ThreadDeath`. Logs:
  `out/logs/first-version/org.cache2k.core.FindingEvictionCapacityExceededTest.jmm.log`. Avoided by plain code.
- T3 (speed, known L26). `StampedLock` (CAS loops, not modelled as a lock) plus monitors on every cache operation:
  `sc` and `jmm` finished no more than the first scenario(s) of any `HeapCache` test in 120 s, and neither checker
  finished one two-operation eviction scenario (1000 invocations). The first `HeapCacheTest` (a rehash scenario
  plus 6 × 600 random) timed out under all three checkers (`out/logs/first-version/`).
- `[WARN] Unable to transform org/cache2k/core/log/Log` (slf4j absent): cache2k's logger is not instrumented; it is
  not on any tested path.

## Notes
- StampedLock optimistic reads did **not** fail falsely under `jmm` here, contrary to addendum B1.5: this kit's
  Lincheck models `jdk.internal.misc.Unsafe.storeStoreFence`/`loadFence` as release/acquire fences
  (`lincheck-src/common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:955-962`). `StampedHashLitmusTest`
  explored the head-insert shape (reader sees the new chain head with a stale `another`) exhaustively: 45
  executions, all `true`. So the `jmm` results above are meaningful, as far as they got.
- The `jmm` evidence for the hash table is: both `StampedHashTest` custom scenarios (rehash ‖ lookups, head insert ‖
  lookup) passed with 1000 invocations each (exhaustiveness not reported), and the two litmus programs passed
  exhaustively. Reading the code, a found entry needs no validation: its `hashCode`/`key` are final and the cache
  reads only the volatile `nextRefreshTime`/`valueOrException` afterwards; a miss is validated by the StampedLock
  seqlock (write lock: CAS + `storeStoreFence`; `validate`: `loadFence` + volatile read).
- Test versions: `StampedHashTest` v1 (default loop bound) → T1, logs kept in `out/logs/loopbound50/`;
  `HeapCacheTest` v1 (rehash + random) and `FindingEvictionCapacityExceededTest` v1 (`listOf`) → logs kept in
  `out/logs/first-version/`. The logs directly under `out/logs/` are those of the files as they are now, except
  `EvictionCapacityTest` (unchanged since its run; its `present()` still uses `listOf`, which did not hang there).
- All tests live in package `org.cache2k.core` (so `StampedHashTest` can construct `Entry` as `HeapCache` does);
  a warm-up (`Cache2kWarmUp` in `tests/Cache2kSupport.kt`) builds and uses two caches on the plain JVM first.
  Caches get unique names in the default manager and are not closed (no teardown hook).
- `upstream/` holds files fetched read-only from GitHub for the contract quotes and the upstream check: cache2k-api 2.6.1.Final `Cache.java`, `Cache2kBuilder.java`, `TimeReference.java`, user-guide sections, `master` copies of `AbstractEviction.java`/`StampedHash.java`, and JDK 17's `StampedLock.java` (`openjdk/jdk17u`; `writeLock` line 477 `U.storeStoreFence()`, `validate` line 639 `U.loadFence()`).
- `hunt-*` calls: 13 of 18 (1 fetch, 3 compiles, 9 runs).
