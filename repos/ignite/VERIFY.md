# Verification — apache/ignite (ignite-core / ignite-commons 2.18.0, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ConcurrentLinkedDeque8.pollFirst()` removes an element that is no longer first (BUG-SC) | REAL-BUG (BUG-SC, high) | Source of Ignite's copy (lines 1156–1165, 370–371); classic re-run FAIL; contract quotes; master byte-identical (GET); every Ignite user of the class |
| F2 `pollFirst()` returns 42 after `addFirst(0), addLast(42)` (BUG-SC) | REAL-BUG (BUG-SC, high) | Source (1157, 874, 371, 448); classic re-run FAIL; JDK fix 10dded5f7f and `testBug8188900` read (GET); IGNITE-8486 Won't Fix |
| F3 bounded map: overwrite during eviction leaves the key unevictable (BUG-SC) | REAL-BUG (BUG-SC, high) | Source (777–781, 1736–1753, 897–985, 713–725); classic re-run FAIL; verifier follow-up run (next insert evicts itself) FAIL; contract has no "approximate"; L26 timeouts named |
| F4 bounded map: `replace()` of a copied entry makes the key unevictable (BUG-SC, single thread) | REAL-BUG (**BUG-SINGLE-THREAD**, high) | Source (947–952, 875, 1730, 717–725, 674–677, 612–615); classic re-run FAIL; plain-JUnit simulation of `GridLogThrottle` without Lincheck FAIL; class corrected |
| F5 bounded map: two concurrent inserts over-evict (BY-DESIGN) | BY-DESIGN | Agent's classic trace read; contract quote; not re-run |

## F1. `ConcurrentLinkedDeque8.pollFirst()` removes an element that is no longer the first

**Source.** `org.jsr166.ConcurrentLinkedDeque8` is a copy of JSR-166 `ConcurrentLinkedDeque` CVS revision 1.33
(file header, lines 7–13). `pollFirst` (lines 1156–1165) reads `p.item` (1158) and then CASes it to `null` (1159,
`casItem` → `UNSAFE.compareAndSwapObject`, line 306). There is no recheck of `first.prev` at all (the JDK added one in
2017, `openjdk/jdk@10dded5f7f`). `linkFirst` makes the new node first with `p.casPrev(null, newNode)` (line 371,
commented "Successful CAS is the linearization point"). So an `addFirst` between 1158 and 1159 makes the CAS remove the
element that is now second.

**Evidence.** `classic` re-run FAIL (`out/verify-logs/FindingDeque8PollFirstTest.classic.log`): `addLast(1)`;
`pollFirst() = 1` ‖ `addFirst(2)`, `peekLast() = 1`. The trace switches after `p.item ➜ 1` inside `casItem`, runs
`addFirst(2)` and `peekLast(): 1`, then the CAS succeeds. None of the three orders of the parallel part gives
`pollFirst = 1` with `peekLast = 1`. All accesses are volatile fields or CAS; no B1/B3 shape (the class is Ignite's own
copy, not a `java.util.concurrent` class; no static state is mutated).

**Contract.** Class Javadoc, `ConcurrentLinkedDeque8.java:35–36`: "Concurrent insertion, removal, and access operations
execute safely across multiple threads." Implementation comment, lines 221–222: "We believe (without full proof) that
all single-element deque operations (e.g., addFirst, peekLast, pollLast) are linearizable". The only admitted anomaly
(lines 223–229) concerns an observer *iterating*. `pollFirst` has no Javadoc of its own; it implements
`Deque.pollFirst`: "Retrieves and removes the first element of this deque, or returns null if this deque is empty."
(JDK 17 `Deque.java:302`, fetched from openjdk/jdk17u).

**Upstream.** Known: JDK-8256833 (the JDK twin; first run F65, open). Not fixed in Ignite's copy:
`modules/commons/src/main/java/org/jsr166/ConcurrentLinkedDeque8.java` on master (9fffbb55, 2026-12-08) is
byte-identical to the 2.18.0 sources jar (copy in `out/verify-upstream/`). IGNITE-8486 / PR #3995 (2018) would have
imported a newer JSR-166 version (which still has this bug) and was resolved Won't Fix.

**Reach and severity.** Ignite's production users of the class (2.18.0 sources, and GitHub code search on master:
`FifoEvictionPolicy`, `LruEvictionPolicy`, `QueryHistoryTracker`, `MemoryEventStorageSpi`, `ConcurrentLinkedHashMap`)
call only `offerLastx`, `add`/`addx`, `poll`, `peekx`, `unlinkx`, `sizex`, `clear` and iterators — never `addFirst`,
`offerFirst`, `offerFirstx` or `push`. So the race is reachable only by direct users of the public `org.jsr166` class in
`ignite-commons`. Severity high, as for F65: a core operation removes and returns the wrong element.

## F2. `ConcurrentLinkedDeque8.pollFirst()` returns the last element while an earlier first element is present

**Source.** `pollFirst` calls `first()` once (line 1157) and then follows only `next` (`succ`, line 874). On an empty
deque (one empty node, line 983) the trace pauses `pollFirst` inside `succ(start)` before it reads `start.next`;
`addFirst(0)` CASes `start.prev` (371) and `addLast(42)` CASes `start.next` (448); `succ` returns node 42, whose item is
taken (1158–1161) while node 0 is first.

**Evidence.** `classic` re-run FAIL (`out/verify-logs/FindingDeque8AddFirstAddLastTest.classic.log`):
`addFirst(0), addLast(42)` ‖ `pollFirst() = 42`. Sequentially `pollFirst` returns `null` or 0. Volatile/CAS only.

**Contract.** As F1. The JDK's test for this exact scenario says "Non-traversing Deque operations are linearizable."
(`test/jdk/java/util/concurrent/tck/ConcurrentLinkedDequeTest.java:942–944`, `testBug8188900`, fetched from openjdk/jdk).

**Upstream.** Known: JDK-8188900, fixed in the JDK by `openjdk/jdk@10dded5f7f` "8188900: ConcurrentLinkedDeque
linearizability" (2017-10-13), which adds the `first.prev` recheck to `peekFirst`/`pollFirst`/`peekLast`/`pollLast`.
Not fixed in Ignite's copy: IGNITE-8486 ("`ConcurrentLinkedDeque` has received a couple of correctness fixes recently
(JDK-8188900, JDK-8189387)") was resolved Won't Fix on 2018-11-05 ("we're not solving any particular known issues");
PR #3995 closed unmerged; master unchanged. Severity high; reach as F1.

## F3. Bounded `ConcurrentLinkedHashMap`: an overwrite during eviction leaves the key out of the eviction queue

**Source.** Structure: `org.jsr166.ConcurrentLinkedHashMap` with `maxCap > 0` and `SINGLE_Q` (the default of the
4-argument constructor, line 1072), tested through its constructor-only subclass `GridBoundedConcurrentLinkedHashMap`.
`Segment.put` unlocks (777) and then calls `checkRemoveEldestEntry` (780–781). That method reads `sizex()` once (1740),
loops `for (i = maxCap; i < sizex; i++)` (1742), polls the eldest entry (1743) and calls
`remove(e.key, e.hash, e.val, false)` (1746): `e.val` is read before the segment lock is taken (898), and `removeLocked`
removes only if `val.equals(v)` (935–937). A `put` on the same key under the lock sets `e.val = val` (717). Then the
removal fails, the polled entry is not re-queued, `sizex()` is still over the bound (1750) and the loop has no rounds
left. The key stays mapped but is no longer in the queue, which is the only source of eviction candidates.

**Evidence.**
- `classic` re-run FAIL (`out/verify-logs/FindingBoundedMapPinnedEntryTest.classic.log`), bound 1, two segments:
  `put(2,1)`; `put(3,1) = null` ‖ `put(2,2) = 1`; `get(2) = 2`, `get(3) = 1`. The trace: T2 holds segment 0's lock in
  `rehash`; T1 inserts 3, polls key 2's entry, reads `e.val ➜ 1`, blocks; T2 writes `e.val = 2` (`node.item()` is
  `null`, polled) and returns 1; T1's `removeLocked(2, …, 1)` removes nothing.
- Verifier's follow-up, `tests/VerifyBoundedMapPinnedForeverTest.kt`, `classic` FAIL
  (`out/verify-logs/VerifyBoundedMapPinnedForeverTest.classic.log`): the same race, then `put(4,1) = null`,
  `get(2) = 2`, `get(3) = null`, `get(4) = null`. The insert of 4 evicted 3 and then 4 itself; key 2, the eldest, stays.
  This confirms the agent's unrun claim that the key is permanently unevictable.
- Lock-based accesses and volatile fields only; the classic checker models real memory. No B1/B3 shape (map created per
  invocation, keys ≥ 2, values not hashed).
- `sc`/`jmm` TIMEOUT at 120 s in the agent's runs: **L26** (lock-based code and CAS retry loops are slow under the
  experimental strategy; `ReentrantReadWriteLock` internals are explored event by event).

**Contract.** `GridBoundedConcurrentLinkedHashMap.java:26–27`: "Concurrent map with an upper bound. Once map reaches its
maximum capacity, the eldest elements will be removed based on insertion order." `ConcurrentLinkedHashMap.java:95–97`:
"An optional {@code maxCap} may be passed to the map constructor to create bounded map that will remove stale mappings
automatically when new mappings are added to the map." Constructor Javadoc (1002, 1066): "@param maxCap Max capacity
({@code 0} for unbounded)." Lines 89–93: insertion order "is not affected if a key is re-inserted", so the overwritten
key stays the eldest. Neither file calls the bound approximate or best-effort (grep for approximat/best effort/exceed).
A bound exceeded for a moment during concurrent inserts is inherent in the design (eviction after the insert, outside
the lock) and would not be a finding; a key that can never be evicted, with the newest key evicted in its place, is.

**Upstream.** Not found: Ignite JIRA text search (GET, REST API) for `ConcurrentLinkedHashMap` (22 issues),
`GridBoundedConcurrentLinkedHashMap` (7) and `GridLogThrottle` (11) has no such report; `checkRemoveEldestEntry` and
`Segment.put` are unchanged on master (the file differs from 2.18.0 in one Javadoc line, 143).

**Reach and severity.** Any `SINGLE_Q` bounded map whose keys are overwritten while other threads insert: e.g.
`GridLogThrottle` (`replace` of timestamps, `GridLogThrottle.java:252`) and `SqlPlanHistoryTracker.addPlan`
(`sqlPlanHistory.put(sqlPlan, U.currentTimeMillis())` on a `GridBoundedConcurrentLinkedHashMap`, by reading the code).
Severity high: the eviction policy fails for good for that key, and a later insert is lost while the stale key stays.

## F4. Bounded `ConcurrentLinkedHashMap`: `replace()` on a key whose entry was copied makes the key unevictable

**Source.** `removeLocked` rebuilds the bin in front of the removed entry from copies that keep `p.node`
(947–952); `rehash` does the same (875). The queue node's item is the original entry (`recordInsert`, 1730:
`e.node = q.addx(e)`). `put` on an existing key updates the table entry and the queued original (717–725);
`Segment.replace(key, hash, newVal)` (674–677) and `replace(key, hash, oldVal, newVal)` (612–615) update only the table
entry. `checkRemoveEldestEntry` polls the original and passes its stale value (1743–1746); `removeLocked` finds the
copy with the new value and removes nothing (935–937). Re-derived step by step for the test's keys: hashes 3 →
-2047822809 and 8 → 1228498187 (from the trace) both give bin 3 of the 4-bin table.

**Evidence (no concurrency).**
- `classic` re-run FAIL (`out/verify-logs/FindingBoundedMapReplaceTest.classic.log`): one thread, bound 2:
  `put(3,1), put(8,1), remove(3) = 1, replace(8,9) = 1, put(2,1), put(6,1)`, then `get(8) = 9`, `size() = 3`.
  The explicit `LinkedHashMap` specification is validated by the control scenario (`put(8,9)` instead of `replace`),
  which passes first. Class corrected to **BUG-SINGLE-THREAD**.
- Without Lincheck: `tests/VerifyLogThrottleReplaceTest.kt` copies `GridLogThrottle.log`/`replace` (lines 218–253)
  with a manual clock onto `new ConcurrentLinkedHashMap<>(128, 0.75f, 16, 128)` (the construction at lines 53–54) and
  384 messages picked by a seeded `Random`. `simulate` (FAIL, `out/verify-logs/VerifyLogThrottleReplaceTest.simulate.log`),
  one message every 5 s, 200,000 messages: with `replace(t, old, new)` 95 mapped keys are missing from the eviction
  queue, max size 129; with `put` (control) 0 and 128. (Capacity 16: no pin in that run.) `clog` (PASS,
  informational, `…clog.log`), one message every 0–120 s: 119 pinned after 100,000 messages, 126 after 1,000,000; max
  size 130; control 0.

**GridLogThrottle.** It uses the 3-argument `replace` (`GridLogThrottle.java:252`) on a bounded map whose capacity is the
"Max amount of remembered errors for GridLogThrottle" (`IgniteCommonsSystemProperties.java:110–111`). It cannot grow
without limit through this bug: a pinned key keeps its slot, the next inserts evict extra entries, and once only
pinned keys remain a new key is evicted by its own insert (the simulations never exceeded 130 entries for 128). The
effect is that almost all slots become permanent (126 of 128), so every other message is remembered only in the last
few slots and its throttling degrades. IGNITE-5136 ("GridLogThrottle memory leak", fixed in 2.7) is what replaced the
unbounded `ConcurrentHashMap` with this map.

**Contract.** As F3, plus the capacity property quoted above. `ConcurrentLinkedHashMap` implements "all of the
*optional* methods of the Map" (lines 103–105), so `replace` is supported on bounded maps.

**Upstream.** Not found (same search as F3); unchanged on master. Severity high (eldest key never evicted, map over its
bound; in GridLogThrottle almost every slot pinned).

## F5. Bounded map: two concurrent inserts into a full map can evict one entry too many

Agent's `classic` log (`out/logs/FindingBoundedMapOverEvictTest.classic.log`): bound 2 holding {2, 3};
`put(4,1)` ‖ `put(5,1)`; `get(4) = 1`, `get(5) = null`. Trace read: T2 inserts 5, polls key 2 and pauses; T1 inserts 4,
reads size 4 and removes 3 and 5; T2 removes 2. The removed keys are the three eldest in insertion order (2, 3, 5),
and the map is under its bound. The quote ("Concurrent map with an upper bound. Once map reaches its maximum capacity,
the eldest elements will be removed based on insertion order", `GridBoundedConcurrentLinkedHashMap.java:26–27`)
promises neither an exact occupancy nor that only one entry goes. BY-DESIGN, agreed. Not re-run.

## Runs made (9 `hunt-*` calls)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` of `VerifyBoundedMapPinnedForeverTest.kt`, `VerifyLogThrottleReplaceTest.kt` | compiled |
| 2 | `hunt-run FindingDeque8PollFirstTest classic 120` | FAIL (11.6 s), F1 reproduced |
| 3 | `hunt-run FindingDeque8AddFirstAddLastTest classic 120` | FAIL (10.6 s), F2 reproduced |
| 4 | `hunt-run FindingBoundedMapPinnedEntryTest classic 120` | FAIL (14.2 s), F3 reproduced |
| 5 | `hunt-run FindingBoundedMapReplaceTest classic 120` | FAIL (16.4 s), F4 reproduced |
| 6 | `hunt-run VerifyBoundedMapPinnedForeverTest classic 120` | FAIL (12.2 s), F3 key permanently unevictable |
| 7 | `hunt-run VerifyLogThrottleReplaceTest simulate 120` | FAIL (2.1 s), F4 with GridLogThrottle's map and calls |
| 8 | `hunt-compile` of `VerifyLogThrottleReplaceTest.kt` (added `clog`) | compiled |
| 9 | `hunt-run VerifyLogThrottleReplaceTest clog 120` | PASS (2.0 s), informational: 126/128 pinned, max size 130 |

All logs are in `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.
Upstream files fetched with GET (Ignite master copies of the four classes, the JDK test, JDK 17 `Deque.java`) are in
`out/verify-upstream/`; they were first written to `/tmp` by mistake and moved here at once.
Explanations F2, F3 and F4 and story F3 were corrected or extended in place (F3: loop line range, "ends" over the
bound, the follow-up run; F4: the bound wording, the GridLogThrottle numbers; F2: the JDK test's sentence); all four
stories pass `--check-story`.
