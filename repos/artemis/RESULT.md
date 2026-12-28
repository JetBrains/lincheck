# apache/activemq-artemis (now apache/artemis) — org.apache.activemq:artemis-commons:2.57.0

The `org.apache.activemq` coordinate is a relocation POM (`artemis-commons-2.57.0.pom`, `<relocation>` to
`org.apache.artemis`); the jar and the sources come from `org.apache.artemis:artemis-commons:2.57.0`,
fetched with a second `hunt-fetch` (both lines are in `coordinates.txt`). JDK 17 (class files are version 61).
The tested sources of `ConcurrentLongHashMap`, `SizeAwareMetric` and `ConcurrentAppendOnlyChunkedList` are identical
to the default branch of apache/artemis (`f6ec4a8ad0`, 2026-12-08).

## Scope
Four structures of `artemis-commons`, chosen by `GUIDE.md` §3a:

- `utils.collections.ConcurrentAppendOnlyChunkedList` — lock-free append-only list: `add` claims an index with a CAS
  on the volatile `lastIndex`, then stores the element with `lazySet`; the first add of a chunk sets a parity bit,
  links the chunk through the plain fields `firstBuffer` / `lastBuffer` / `next` and publishes them with a `lazySet`
  of `lastIndex`. Category 1/2 (release writes, plain publication). Class Javadoc: "It's safe to be used by many
  threads concurrently" (`ConcurrentAppendOnlyChunkedList.java:27`).
- `utils.collections.ConcurrentLongHashMap` — the old BookKeeper design: one `StampedLock` per section, open
  addressing in plain `long[]` / `Object[]`, `get` reads in optimistic mode and validates, `rehash` swaps the plain
  arrays and publishes the capacity with `lazySet`. Category 1/2, and the "Pulsar-family map" of the brief.
- `utils.SizeAwareMetric` — the size counter behind paging/blocking: volatile `size` / `elements` / `flag`, all CAS.
  Category 4 (interleaving only), tested because the over/under protocol is a two-variable check-then-act.
- `utils.actors.OrderedExecutor` (`ProcessorBase`) over a direct executor — volatile `state` with CAS and a
  `ConcurrentLinkedQueue`; the "re-check the queue after leaving RUNNING" protocol. Category 3/4.

Left out: `ConcurrentLongHashSet` (same design as the map; its `contains` restarts the probe on the lock fallback,
`ConcurrentLongHashSet.java:220`, which is exactly what the map's `get` does not do — four-structure cap);
`ThresholdActor` (built on `ProcessorBase`); `ReusableLatch` (an AQS with CAS loops only); `CriticalMeasure`
(wall-clock time); `MpscPool` (Netty's JCTools copy); `PriorityLinkedListImpl`, `LinkedListImpl`,
`TypedProperties` (not thread-safe, used under the queue's lock); `size()`/`isEmpty()` of the maps (comments say
"a stale value won't hurt"); `ProcessorBase.flush`/`shutdown` (wall clock, `Thread.sleep`), `pauseProcessing`.

Threading contracts: all four classes are used from many threads without external locking; no producer/consumer
roles apply. `OrderedExecutor`: "An executor that always runs all tasks in order, using a delegate executor to run
the tasks. More specifically, any call B to the execute(Runnable) method that happens-after another call A to the
same method, will result in B's task running after A's." (`OrderedExecutor.java:27-30`).

## Results
`hunt-*` calls: 12 of 18 (2 fetch, 2 compile, 8 `hunt-run-class`, checker timeout 120 s). No `hunt-jcstress`, no
herd (no relaxed-memory candidate).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ChunkedListTest | org.apache.activemq.artemis.utils.collections.ConcurrentAppendOnlyChunkedList | add, get, size, toArray; chunk size 2; 2 custom (reader of a chunk being created; two writers racing for a chunk's first slot) + 4 random | not run | not run | PASS | NO-FINDING |
| LongHashMapTest | org.apache.activemq.artemis.utils.collections.ConcurrentLongHashMap | put, get, remove; capacity 4 → 8; 2 custom + 4 random | FAIL | FAIL | FAIL | BUG-SC (F1); stops at its first scenario |
| FindingLongHashMapGetDuringRehashTest | same | custom: `put(3,3)` ‖ `get(2)` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| LongHashMapNoRehashTest | same | put, get, remove; capacity 8, no rehash; 1 custom + 4 random | PASS | TIMEOUT | TIMEOUT | NO-FINDING (custom scenario passed `sc` and `jmm`, first random scenario timed out) |
| SizeAwareMetricTest | org.apache.activemq.artemis.utils.SizeAwareMetric | addSize(±1), isOver, getSize; limit = lower mark = 2; 8 random | not run | not run | PASS | BUG-SC (F2) via the finding test below; these random scenarios missed it (see Notes) |
| FindingSizeAwareMetricStuckOverTest | same | custom: `addSize(1)` ‖ `addSize(-1)`, then `isOver`, `getSize` | FAIL | FAIL | FAIL | BUG-SC (F2) |
| OrderedExecutorTest | org.apache.activemq.artemis.utils.actors.OrderedExecutor | execute, executeYielding (task calls `yield()`), log after; 2 custom, 2 tasks per thread | PASS | TIMEOUT | TIMEOUT | NO-FINDING (classic) |
| OrderedExecutorSmallTest | same | the same, 1 task per thread; 2 custom | not run | not run | PASS | NO-FINDING |

## Findings

### F1. `ConcurrentLongHashMap.get` returns `null` for a present key while another thread's `put` rehashes — BUG-SC
- Test: `tests/FindingLongHashMapGetDuringRehashTest.kt`, logs: `out/logs/FindingLongHashMapGetDuringRehashTest.{classic,sc,jmm}.log`
  (also the first scenario of `LongHashMapTest`, same result).
- Scenario and results (one section, capacity 4, resize threshold 2; keys 1, 2, 3 all hash to bucket 0):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1, 1): null | |
  | put(2, 2): null | |
  | put(3, 3): null | get(2): **null** |

  Key 2 is present before both operations and `put(3, 3)` does not remove it: every order gives `get(2) = 2`.
- Explanation (`ConcurrentLongHashMap.java`, classic trace): `get` (lines 218–271) re-reads the volatile `capacity`
  at the top of every probe turn (line 226) and computes `bucket = signSafeMod(bucket, capacity)` (227). Turn 1:
  capacity 4, bucket 0 holds key 1, `validate(stamp)` passes (233), `++bucket` (264). Thread 1's `put(3,3)` then
  takes the write lock (277), stores key 3 in bucket 2, exceeds the threshold (330) and runs `rehash` (446–466):
  key 2 moves to bucket 0 of the 8-slot table, bucket 1 becomes empty, `CAPACITY_UPDATER.lazySet(8)` (464). Turn 2:
  capacity → 8, bucket 1 & 7 = 1, empty slot, `validate` fails, `readLock()` (244) and re-read (246–247), but the
  rehash check `capacity != this.capacity` (250) compares the *re-read* 8 with 8 and does not restart the search;
  the empty slot means "not found" (258–260). The check can only catch a rehash that happens inside one turn.
  A plain interleaving (one thread switch between turns); no relaxed-memory reasoning involved, and all three
  checkers report the same result.
- Contract: class Javadoc, `ConcurrentLongHashMap.java:30-36`: "Map from long to an Object. Provides similar methods
  as a ConcurrentMap<long,Object> with 2 differences: No boxing/unboxing from long -> Long; Open hash map with
  linear probing, no node allocations to store the values"; `java.util.Map.get`: "Returns the value to which the
  specified key is mapped, or null if this map contains no mapping for the key."
- Hardware: interleaving bug, no stress test run. Needs a key whose probe passes at least one occupied slot and a
  rehash completing between two probe steps.
- Upstream: not found for Artemis (JIRA search "ConcurrentLongHashMap": ARTEMIS-1664 made `capacity` volatile and
  publishes it last, ARTEMIS-1702 changed that to `lazySet`; neither touches the restart logic); identical on
  main. The same `get` existed in BookKeeper and Pulsar; BookKeeper PR #4066 (2024, following Pulsar PR #18390,
  both motivated by `ArrayIndexOutOfBoundsException` during shrink) replaced it with code that restarts the probe
  from the hash on the lock fallback (BookKeeper 4.18.2, `ConcurrentLongHashMap.java:387`), which also removes this
  failure. Artemis' own `ConcurrentLongHashSet.contains` restarts the probe (`ConcurrentLongHashSet.java:220`).
  Production users of the map on main: `JournalImpl` (`records`, `transactions`), `JournalCompactor`,
  `ResponseCache`, `PageCursorProviderImpl`, `AbstractJournalStorageManager` (GitHub code search); whether any of
  them calls `get` concurrently with a growing `put` was not analysed.
- Confidence: high (reproduced by the classic checker on real memory; the trace matches the source line by line).

### F2. `SizeAwareMetric` stays "over" with size 0 after a concurrent increase and decrease — BUG-SC
- Test: `tests/FindingSizeAwareMetricStuckOverTest.kt`, logs: `out/logs/FindingSizeAwareMetricStuckOverTest.{classic,sc,jmm}.log`.
- Scenario and results (limit 1, lower mark 1, message-count limit off — the configuration of the upstream
  `SizeAwareMetricTest.testMTOverAndUnder`):

  | Thread 1 | Thread 2 |
  |---|---|
  | addSize(1): 1 | addSize(-1): 0 |
  | isOver(): **true** | |
  | getSize(): 0 | |

  Sequentially both orders end with `isOver() == false` (add first: over, then the remove sees 0 < 1 and goes back
  to free; remove first: size −1 then 0, the limit is never reached).
- Explanation (`SizeAwareMetric.java`): `addSize` takes `currentSize = sizeUpdater.addAndGet(this, delta)` (line 172)
  and decides from that value: `checkOver` (184) moves `flag` FREE → PENDING_OVER_SIZE → OVER_SIZE (252–257),
  `checkUnder` (186) moves it only from OVER_SIZE (204–215). Thread 1 gets 1 (≥ limit, line 240) and is switched out
  before its CAS at 252; thread 2 gets 0 (< lower mark, 236), but its CAS from OVER_SIZE fails because the flag is
  still FREE, so `under()` is never called; thread 1 then sets OVER_SIZE from its stale value. Size and flag are two
  variables updated by separate CASes, and the decision uses a snapshot. The mirror case (flag FREE with the size at
  the limit) follows from the same race. All accesses are volatile/atomic: an interleaving bug.
- Contract: the class has no Javadoc. Evident contract from its users and tests (apache/artemis main): the broker
  builds its metrics with lower mark = limit and maps the callbacks to "address full" (`PagingStoreImpl.java:220-221`
  with `overSized()` → `full = true`, `underSized()` → `full = false; checkReleasedMemory()`, lines 263–270;
  `PagingManagerImpl.java:141-143` for `globalFull`); with `full` set, BLOCK blocks producers
  (`PagingStoreImpl.java:1340-1341`) and FAIL throws `addressIsFull` (1448, 1472, 1494). The upstream
  concurrent test `testMultipleSizeAdd` asserts, after concurrent decrements, `assertEquals(0, globalMetric.getSize());
  … assertFalse(globalMetric.isOver());` (`SizeAwareMetricTest.java:223-228`); `testMTOverAndUnder` runs exactly this
  configuration with concurrent ±1 and asserts only the final size (lines 581–641), not the final flag.
  No sentence of documentation says that the flag must agree with the size, hence confidence medium.
- Hardware: interleaving bug, no stress test run. The window is between `addAndGet` (172) and the CAS at 252 of an
  increase that crosses the limit, overlapped by a decrease that ends below it.
- Upstream: not found (JIRA searched for `SizeAwareMetric`, `checkUnder`, `PENDING_FREE`, `overSized`; ARTEMIS-4187
  "SizeAwareMetric attribute inconsistency" is about `maxSize` vs `sizeEnabled`, not this race); identical on main.
- Confidence: high that the state is reachable (classic checker, real memory); medium that the maintainers treat it
  as a contract violation (no documentation; consequence for the broker read from the code, not reproduced).

## Tool gaps and limitations met
- The experimental checker timed out (120 s) under both `sc` and `jmm` on `OrderedExecutorTest` (first scenario:
  two tasks per thread, `ConcurrentLinkedQueue` and state CAS loops) and on the first random scenario of
  `LongHashMapNoRehashTest` (four `StampedLock`-protected operations); `classic` passed both in 45 s and 18 s.
  This is the known slowness of lock-heavy code and CAS loops (L26). The one-task version of the executor test
  passed `jmm`.
- `[WARN] Failed to get object field offset for field arg$1 / arg$2` in the map and executor logs: hidden lambda
  classes (`ProcessorBase.task = this::executePendingTasks`, StampedLock internals); no effect on the results.
- No false failure from `StampedLock` optimistic reads under `jmm` (first-run L05, fixed in Lincheck 64b0c39d):
  the `jmm` failure of `LongHashMapTest` has the same results and the same cause as `classic`, and the custom
  scenario of `LongHashMapNoRehashTest` (reader probing past a slot being deleted and overwritten) passed `jmm`.

## Notes
- First-run comparison (`GUIDE-RUN2.md` §4): Pulsar's F17/F60/F61 are in `ConcurrentBitSet`, which Artemis does not
  have — absent. Pulsar's `ConcurrentLongHashMap` 5.0.1 (first run: TOOL-GAP, `record` table) is the rewritten
  design; Artemis carries the older one, which has F1. The first-run rejected candidate for Pulsar's
  `ConcurrentLongLongPairHashMap` (torn optimistic read under `jmm`, L05) did not reappear here.
- `SizeAwareMetricTest` (random) passed `jmm` without finding F2: none of its 8 generated scenarios combined an
  increase that crosses the limit, a concurrent decrease below it, and a later `isOver()` (scenarios listed in
  `out/logs/SizeAwareMetricTest.jmm.log`). Not re-run; F2 comes from the targeted custom scenario.
- `LongHashMapTest` stops at the failure of its first custom scenario, so its second custom scenario and its random
  scenarios were never explored; `LongHashMapNoRehashTest` covers the non-rehash part instead.
- `OrderedExecutorTest`'s helper classes were changed from `private` to `internal` (shared with
  `OrderedExecutorSmallTest`) after its run; the test code is otherwise unchanged.
- Every test class initialises the library classes (static field updaters, SLF4J's NOP logger, `StampedLock`) in a
  companion `init` block, outside the model checker.
