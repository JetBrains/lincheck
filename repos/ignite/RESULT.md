# apache/ignite — org.apache.ignite:ignite-core:2.18.0 (with ignite-commons:2.18.0, ignite-grid-unsafe:2.18.0)

JDK 17, no extra JVM flags. The classes under test live in `ignite-commons` (`org.jsr166.*`,
`GridBoundedConcurrentLinkedHashMap`, `GridFutureAdapter`), a dependency of `ignite-core`; its sources were fetched with a
second `hunt-fetch`.

## Scope
Four structures, chosen by GUIDE §3a:

1. `org.jsr166.ConcurrentLinkedDeque8` — Ignite's copy of JSR-166 `ConcurrentLinkedDeque`, CVS revision 1.33
   (file header, lines 7–13). Relaxed-order code: the node item is written with a plain `Unsafe.putObject` and
   published by the CAS of a link (lines 294–296), links are set with `putOrderedObject` before the CAS and when nodes
   are gc-unlinked (lines 309–319, 370, 447, 671–672). Ignite uses it as a FIFO with node handles
   (`FifoEvictionPolicy`, `LruEvictionPolicy`, `QueryHistoryTracker`, `MemoryEventStorageSpi`,
   `ConcurrentLinkedHashMap`): `offerLastx`, `unlinkx`, `poll`, `peek`. The first run's JDK finding F65 (JDK-8256833)
   is in this class's JDK twin; GUIDE-RUN2 §4 asks whether it is present in the copy — it is (F1), and the copy also
   predates the JDK's 2017 fix for JDK-8188900 (F2).
2. `org.jsr166.ConcurrentLinkedHashMap` (unbounded) — the Java 6 segmented `ConcurrentHashMap` design: `get` takes no
   lock and reads the bin with a plain array read after a volatile read of the segment count (lines 489–509); writers
   store bins with plain array stores under the segment lock (lines 738, 952) before the volatile count store
   (lines 744, 954).
3. `org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap` — the same map with `maxCap` and the
   `SINGLE_Q` order queue; eviction (`checkRemoveEldestEntry`, lines 1736–1753) runs outside the segment lock.
4. `org.apache.ignite.internal.util.future.GridFutureAdapter` — Ignite's internal future: CAS on a volatile state that
   holds a Treiber stack of listeners (volatile/CAS only, category 4).

Contracts used: `ConcurrentLinkedDeque8` class Javadoc "Concurrent insertion, removal, and access operations execute
safely across multiple threads" (lines 35–36) and the implementation comment "We believe (without full proof) that all
single-element deque operations (e.g., addFirst, peekLast, pollLast) are linearizable" (lines 221–222);
`ConcurrentLinkedHashMap` "all operations are thread-safe … Retrievals reflect the results of the most recently
completed update operations holding upon their onset" (lines 44–55); `GridBoundedConcurrentLinkedHashMap` "Concurrent
map with an upper bound. Once map reaches its maximum capacity, the eldest elements will be removed based on
insertion order" (lines 26–27); `IgniteInternalFuture.listen` "Registers listener closure to be asynchronously
notified whenever future completes" (line 109). `ConcurrentLinkedDeque8` has no threading-role restriction; the node
handles of `LinkedDeque8Test` are owned by one thread (`nonParallelGroup = "owner"`), as an evictable entry is in
Ignite. Iterators, `size()`/`sizex()`/`isEmpty()` (approximate or snapshot) were left out.

Left out: `GridCircularBuffer` (every slot access is `synchronized`), `GridSpinReadWriteLock` / `GridSpinBusyLock`
(state and pending-writer counts are volatile + Unsafe CAS; the plain `writeLockOwner` / `writeLockEntryCnt` are only
compared with the reading thread's own id or used by the owner), `GridBusyLock` and `StripedCompositeReadWriteLock`
(wrappers over `ReentrantReadWriteLock`; the latter and `GridStripedSpinBusyLock` index stripes through static
`ThreadLocal` / `AtomicInteger` state, addendum B3), `GridAtomicLong` (CAS loops over `AtomicLong`),
`GridConcurrentHashSet` (a `ConcurrentHashMap` wrapper), `GridCompoundFuture` (volatile/CAS flag protocol, budget),
`OffheapReadWriteLock` and everything in `pagemem`/`offheap` (off-heap memory, not modelled), anything needing a running
node.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| LinkedDeque8Test | org.jsr166.ConcurrentLinkedDeque8 | offerLastx + unlinkx (one owner thread), poll, peek; 8 random scenarios × 1000 | not run | not run | PASS | NO-FINDING |
| FindingDeque8PollFirstTest | org.jsr166.ConcurrentLinkedDeque8 | custom: addLast(1); pollFirst ‖ addFirst(2), peekLast | FAIL | FAIL | FAIL | BUG-SC (F1; first run's F65 present in the copy) |
| FindingDeque8AddFirstAddLastTest | org.jsr166.ConcurrentLinkedDeque8 | custom: addFirst(0), addLast(42) ‖ pollFirst | FAIL | FAIL | FAIL | BUG-SC (F2) |
| LinkedHashMapTest | org.jsr166.ConcurrentLinkedHashMap | put, putIfAbsent, get, remove, replace; 3 custom + 6 random scenarios | PASS | TIMEOUT | TIMEOUT | NO-FINDING (event-structure runs incomplete) |
| LinkedHashMapReaderTest | org.jsr166.ConcurrentLinkedHashMap | custom: one writer (put/remove) ‖ lock-free reader (get), 2 scenarios | not run | not run | PASS | NO-FINDING |
| FindingBoundedMapPinnedEntryTest | org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap | custom (bound 1): put(2,1); put(3,1) ‖ put(2,2); get(2), get(3) | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F3) |
| FindingBoundedMapReplaceTest | org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap | custom, single thread, explicit `LinkedHashMap` specification: control (put) + finding (replace) | FAIL | FAIL | FAIL | BUG-SC (F4, single-threaded) |
| FindingBoundedMapOverEvictTest | org.apache.ignite.internal.util.GridBoundedConcurrentLinkedHashMap | custom (bound 2, full): put(4,1) ‖ put(5,1); get(4), get(5) | FAIL | FAIL | FAIL | BY-DESIGN (F5) |
| FutureAdapterTest | org.apache.ignite.internal.util.future.GridFutureAdapter | listen, onDone, isDone, result; 2 custom scenarios, listener calls checked after the parallel part | not run | not run | PASS | NO-FINDING |

`LinkedHashMapTest`: `jmm` finished custom scenario 1 of 9 (message passing inside one segment, with a rehash) and
timed out in scenario 2 (two writers); `sc` finished the three custom scenarios and timed out in the first random
one; `classic` passed all nine. `LinkedHashMapReaderTest` is the reduced form with one locking writer, which the
relaxed checker completes.

## Findings

### F1. `ConcurrentLinkedDeque8.pollFirst()` removes an element that is no longer the first — BUG-SC
- Test: `tests/FindingDeque8PollFirstTest.kt`, logs: `out/logs/FindingDeque8PollFirstTest.{classic,sc,jmm}.log`
  (all FAIL). Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and results (the first run's custom scenario of `repos/jdk/tests/FindingDequePollFirstTest.kt`):

  | Thread 1 | Thread 2 |
  |---|---|
  | addLast(1): void | |
  | pollFirst(): 1 | addFirst(2): void |
  | | peekLast(): 1 |

- Explanation: `pollFirst` reads the item of the first live node (`ConcurrentLinkedDeque8.java:1158`) and then CASes
  it to `null` (line 1159, `Unsafe.compareAndSwapObject`). `addFirst` links a new first node with a CAS of the old
  first node's `prev` (lines 370–371, "Successful CAS is the linearization point"). The classic trace switches after
  the item read: `addFirst(2)` and `peekLast() = 1` run, then the CAS removes 1, which is now second. No sequential
  order gives `pollFirst = 1` with `peekLast = 1`. The JDK version has a `first.prev` recheck before the CAS (added in
  2017) and still fails (first run, F65); Ignite's revision 1.33 does not have the recheck at all.
- Contract: class comment, lines 221–222 (linearizability of single-element operations, "we believe"); class Javadoc
  lines 35–36; `java.util.Deque.pollFirst` "Retrieves and removes the first element of this deque" (JDK 17
  `Deque.java:302`).
- Hardware: not needed, a plain interleaving of volatile accesses and CASes.
- Upstream: the JDK twin is JDK-8256833 (first run F65, open). Ignite: `ConcurrentLinkedDeque8.java` on `master` is
  byte-identical to 2.18.0; PR #3995 (IGNITE-8486, 2018, "Updated ConcurrentLinkedDeque8 to match the latest version in
  JSR 166 repo") was closed unmerged in 2019 — and the newer JDK code it carried still has this bug.
- Confidence: high. Impact in Ignite is limited: Ignite's own users of the class only add at the tail (no `addFirst`
  call on a `ConcurrentLinkedDeque8` was found in ignite-core/commons sources).

### F2. `ConcurrentLinkedDeque8.pollFirst()` returns the last element while an earlier first element is present — BUG-SC
- Test: `tests/FindingDeque8AddFirstAddLastTest.kt`, logs: `out/logs/FindingDeque8AddFirstAddLastTest.{classic,sc,jmm}.log`
  (all FAIL). Explanation: `explanations/F2.md`, story: `stories/F2.json`.
- Scenario and results (empty deque):

  | Thread 1 | Thread 2 |
  |---|---|
  | addFirst(0): void | pollFirst(): 42 |
  | addLast(42): void | |

- Explanation: `pollFirst` takes `first()` once (line 1157) and then only follows `next` (`succ`, line 874). The
  classic trace pauses it on the empty start node after reading its item (line 1158); `addFirst(0)` CASes
  `start.prev` (line 371) and `addLast(42)` CASes `start.next` (line 448); `succ` then reads node 42 and `pollFirst`
  removes 42 (lines 1159–1161) while 0, added earlier and never removed, is first. Sequentially `pollFirst` returns
  `null` or 0.
- Contract: as F1.
- Hardware: not needed (interleaving).
- Upstream: this is exactly the JDK's `testBug8188900` (`addFirst(0); addLast(42)` against `pollFirst`/`peekFirst`),
  fixed in the JDK by commit openjdk/jdk@10dded5f7f "8188900: ConcurrentLinkedDeque linearizability" (2017-10-13).
  Ignite's copy predates it; PR #3995 would have imported the fix (its `pollFirst` has the recheck) and was closed
  unmerged. `peekFirst` has the same loop (lines 1111–1118) and was not run.
- Confidence: high (known upstream in the JDK). Same impact note as F1.

### F3. `GridBoundedConcurrentLinkedHashMap`: overwriting the eldest key during an eviction leaves the map over its bound — BUG-SC
- Test: `tests/FindingBoundedMapPinnedEntryTest.kt`, log: `out/logs/FindingBoundedMapPinnedEntryTest.classic.log`
  (FAIL; `sc`/`jmm` TIMEOUT). Explanation: `explanations/F3.md`, story: `stories/F3.json`.
- Scenario and results (bound 1, two segments):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 1): null | |
  | put(3, 1): null | put(2, 2): 1 |
  | get(2): 2 | |
  | get(3): 1 | |

  Sequentially the map ends as `{3=1}` (with `put(2, 2) = 1`) or `{2=2}` (with `put(2, 2) = null`).
- Explanation: an insert leaves the segment lock and calls `checkRemoveEldestEntry` (`ConcurrentLinkedHashMap.java:
  777–781`), which polls the eldest entry from the order queue (line 1743), reads its value (line 1746) and removes the
  key only if it still maps to that value (`removeLocked`, lines 935–937). In the classic trace thread 2's
  `put(2, 2)` holds segment 0's lock (line 688); thread 1 polls key 2's entry, reads value 1 and blocks in `remove`;
  thread 2 overwrites the value (line 717) and returns 1; thread 1's removal finds 2 ≠ 1 and removes nothing; the loop
  ends after one round (lines 1742, 1750). Key 2 has left the queue, so — by the code, this follow-up was not run —
  no later insert evicts it, and later inserts evict younger keys instead.
- Contract: "Concurrent map with an upper bound. Once map reaches its maximum capacity, the eldest elements will be
  removed based on insertion order" (`GridBoundedConcurrentLinkedHashMap.java:26–27`); `ConcurrentLinkedHashMap.java:
  95–97` ("bounded map that will remove stale mappings automatically when new mappings are added").
- Hardware: not needed (interleaving; all accesses under locks or volatile).
- Upstream: not found (GitHub PR search for `ConcurrentLinkedHashMap` / `GridBoundedConcurrentLinkedHashMap`; Ignite's
  JIRA was not searched). `checkRemoveEldestEntry` is unchanged on `master` (the only difference to 2.18.0 in
  `ConcurrentLinkedHashMap.java` is one Javadoc line).
- Confidence: high that it happens; medium on severity — each occurrence pins one key, so a long-running map with
  frequent overwrites of old keys can drift above its bound.

### F4. `GridBoundedConcurrentLinkedHashMap.replace()` of a copied entry makes the key unevictable — BUG-SC (single-threaded)
- Test: `tests/FindingBoundedMapReplaceTest.kt` (explicit specification `BoundedMapSpec`, a `java.util.LinkedHashMap`
  that evicts its eldest key when an insert exceeds the bound), logs: `out/logs/FindingBoundedMapReplaceTest.{classic,sc,jmm}.log`
  (all FAIL on the second custom scenario; the control scenario with `put(8, 9)` passes all three). Explanation:
  `explanations/F4.md`, story: `stories/F4.json`.
- Scenario and results (bound 2, one segment of four bins; keys 3 and 8 share bin 3):

  | Thread 1 |
  |---|
  | put(3, 1): null; put(8, 1): null; remove(3): 1; replace(8, 9): 1; put(2, 1): null; put(6, 1): null |
  | get(8): 9 |
  | size(): 3 |

  Expected `get(8) = null`, `size() = 2`.
- Explanation: removing an entry copies the entries in front of it in its bin (`removeLocked`, lines 947–952; `rehash`
  does the same); the copy shares the queue node but the order queue keeps the original entry (`recordInsert`, line
  1730). `put` on an existing key updates both the table's entry and the queued original (lines 717–725);
  `replace(k, v)` (lines 674–677) and `replace(k, old, new)` (lines 612–615) update only the table's copy. Eviction
  polls the original with the old value and its value-conditional removal fails (lines 1743–1746, 935–937); the key is
  out of the queue for good and the map stays at 3 entries with a bound of 2. The classic trace shows each of these
  steps (`HashEntry.<init>` at line 950, `e.val = 9` at line 677, `remove(8, …, 1)` → `val.equals(9): false`).
- Contract: as F3. Real use: `GridLogThrottle` keeps error timestamps in a bounded `ConcurrentLinkedHashMap`
  (`GridLogThrottle.java:54`) and updates them with `errors.replace(t, oldStamp, newStamp)` (line 252), and evictions
  themselves produce the copies, so throttled errors that are logged again can accumulate above the bound.
- Hardware: not needed (single thread).
- Upstream: not found (same search as F3); unchanged on `master`.
- Confidence: high for the behaviour; the `GridLogThrottle` consequence is from reading its code, not run.

### F5. `GridBoundedConcurrentLinkedHashMap`: two concurrent inserts into a full map both evict — BY-DESIGN
- Test: `tests/FindingBoundedMapOverEvictTest.kt`, logs: `out/logs/FindingBoundedMapOverEvictTest.{classic,sc,jmm}.log`
  (all FAIL).
- Scenario and results (bound 2, holding keys 2 and 3): `put(4, 1) ‖ put(5, 1)`, then `get(4) = 1`, `get(5) = null`
  (sequentially both stay). Thread 2 inserts 5, reads size 3 and polls key 2's entry (line 1743), then pauses; thread 1
  inserts 4, reads size 4 and, because key 2 is out of the queue but still counted, polls and removes keys 3 and then
  5 (lines 1740–1751); thread 2 then removes key 2. The map ends with one entry.
- Contract: the documented promises — an upper bound and eldest-first removal — both hold (the removed keys were the
  eldest three in insertion order); only an exact size is lost, which the Javadoc does not promise (addendum B4,
  approximate cache). Recorded for the maintainers' information; not a bug claim.

## Tool gaps and limitations met
- The event-structure checker (`sc`, `jmm`) timed out on scenarios in which two threads each take a segment's
  `ReentrantReadWriteLock` write lock and append to the shared order queue (`LinkedHashMapTest` from scenario 2,
  `FindingBoundedMapPinnedEntryTest`), within 120 s per checker (addendum B3: lock-heavy code). The `classic`
  checker covered those scenarios; for the lock-free reader the reduced `LinkedHashMapReaderTest` completed under `jmm`.
- `[WARN] Failed to get object field offset for field arg$1/arg$2/arg$3` in the event-structure logs of the map and
  future tests: fields of JDK-generated lambda classes (the captured values of a lambda) that the checker does not
  track. They are final and set before the lambda is published; no failure or result depended on them.
- No `jmm`-only failure occurred, so no herd7 litmus test and no jcstress run were needed.

## Notes
- All results above are from single runs; 13 of the 18 `hunt-*` calls were used (2 fetches, 2 compiles, 9 `hunt-run-class` runs).
- Every test class initialises the library classes in a `companion object` block outside the model checker (static
  `PREV_TERMINATOR`/`NEXT_TERMINATOR` nodes of the deque, `GridFutureAdapter.INIT`, field updaters).
- Map keys start at 2 (GUIDE-RUN2 §6). Segment and bin placement of keys 2–8 was computed from
  `ConcurrentLinkedHashMap.hash` (lines 221–231) and matches the traces (`segmentFor` / bin indices in the logs).
- `FindingBoundedMapReplaceTest` needs an explicit specification because the default one (the test class run
  sequentially) has the same single-threaded bug; the control scenario checks the specification against the library
  on the same steps with `put` instead of `replace`.
- F5's `sc`/`jmm` failures and F1/F2's `jmm` failures show the same outcomes as `classic`; none is relaxed-memory-only.
