# romix/java-concurrent-hash-trie-map — com.github.romix:java-concurrent-hash-trie-map:0.2.23

## Scope
0.2.23 (2014-09-18) is the newest release on Maven Central (`maven-metadata.xml` lists 0.2.0 and 0.2.23); the
sources jar matches the GitHub tag `java-concurrent-hash-trie-map-0.2.23`. JDK 17.
10 of the 18 allowed `hunt-*` calls: 1 fetch, 3 compiles, 5 `hunt-run-class`, 1 `hunt-run`. No jcstress, no herd
(both candidates are plain interleaving bugs).

The library is one structure: `com.romix.scala.collection.concurrent.TrieMap`, "almost a line-by-line conversion
from Scala to Java" of Scala's Ctrie (README.md:4-5). Contract (README.md:30, 35, 22, identical at the 0.2.23 tag):
"A concurrent hash-trie or Ctrie is a concurrent thread-safe lock-free implementation of a hash array mapped trie.",
"It supports O(1), atomic, lock-free snapshots which are used to implement linearizable lock-free size, iterator and
clear operations.", "Can be used as a drop-in replacement for usual Java maps, including ConcurrentHashMap."
`readOnlySnapshot` (TrieMap.java:1285-1286): "Returns a read-only snapshot of this TrieMap. This operation is
lock-free and linearizable." The class implements `java.util.concurrent.ConcurrentMap`, so the `Map` contracts apply.

The first run found nothing in Scala's own `TrieMap`, so the target was the port's differences. Memory-model view
(GUIDE §3a): every field read across threads is volatile, final or a field-updater CAS (`INodeBase.mainnode`,
`MainNode.prev`, `CNodeBase.csize`, `TrieMap.root`, `RDCSS_Descriptor.committed`). Where Scala has final fields, the
port has plain, non-final ones: `RDCSS_Descriptor.old/expectedmain/nv` (TrieMap.java:977-979), `FailedNode.p` (629,
never read by the algorithm) and `ListMap.next` (ListMap.java:18, also written after construction by `remove0`,
lines 149 and 158). All of them are published only through a CAS of a volatile field (`CAS_ROOT`, GCAS on
`mainnode`), so no `jmm`-only behaviour was expected; `TrieMapCollisionTest` checks the `ListMap` path, the
descriptor fields are on every snapshot/size/clear path of `TrieMapTest`.

Tested, in this order:
1. `TrieMap` through `TrieMapTest`: put/get/remove/putIfAbsent/replace/size/clear and two gets from one read-only
   snapshot, with the Integer keys 2 and 32. `Default.hash` maps them to 2 and 34 (TrieMap.java:1007-1014): one root
   slot, split at level 5, so removals go through tomb nodes and snapshots renew generations. Integers from the
   boxing cache are identical objects, which hides F1 here on purpose.
2. `TrieMap` with keys whose hash codes are equal (`TrieMapCollisionTest`): the list node (`LNode`, a `ListMap`
   chain) with the plain `next` field; put/get/remove/size only (the conditional updates are broken sequentially on
   an LNode, see Notes, and the default sequential specification cannot show a deterministic defect).
3. Port difference read in the source: `INode.cleanReadOnly` compares keys with `tn.k == k` (TrieMap.java:465),
   Scala with `==`, i.e. equals → `FindingSnapshotTombIdentityTest` with fresh, equal key objects (F1).
4. F2 came out of `TrieMapTest` (part `clear-vs-putIfAbsent`) → minimized in `FindingClearTwiceTest`.

Left out: iterators and `entrySet` (built on `readOnlySnapshot`; iteration of a snapshot was not exercised),
`snapshot()` (the writable snapshot), serialization, `TrieMap.empty()` (a static shared instance, see Notes; static
state is out of scope for the checker, addendum B3).

## Results
`hunt-run-class` stops after `jmm` when it passes, hence the "not run" cells.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| TrieMapTest, run 1 (`out/logs/TrieMapTest.jmm.run1-parts1-3.log`) | com.romix.scala.collection.concurrent.TrieMap | 3 custom scenarios (snapshot-vs-updates, tomb-vs-insert, size-vs-updates), ≤ 300 executions each; the time box (startBeforeMs) kept the other two parts from starting | not run | not run | PASS (3 parts, 92 s) | NO-FINDING for these parts |
| TrieMapTest, run 2 (`-Dhunt.parts=clear-vs-putIfAbsent,random-3x300`) | com.romix.scala.collection.concurrent.TrieMap | custom clear-vs-putIfAbsent; 3 random scenarios (2 threads × 2, 1 before, 1 after), ≤ 300 executions each | PASS (both parts; 300 executions did not reach the interleaving) | FAIL (clear-vs-putIfAbsent) | FAIL (clear-vs-putIfAbsent; random part not reached) | CANDIDATE → F2 |
| TrieMapCollisionTest | com.romix.scala.collection.concurrent.ListMap via TrieMap's LNode (3 keys with hash code 42) | put, get, remove, size; 2 custom + 3 random scenarios, ≤ 400 executions each | not run | not run | PASS (43 s) | NO-FINDING |
| FindingSnapshotTombIdentityTest | com.romix.scala.collection.concurrent.TrieMap | custom scenario: put(2), put(32) ‖ remove(32) vs readOnlySnapshot().get(2), then get(2) on a new snapshot | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingClearTwiceTest | com.romix.scala.collection.concurrent.TrieMap | custom scenario: put(2, 1) ‖ clear() vs put(2, 3), then get(2) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| PortSequentialDefectsTest (plain JUnit, no Lincheck) | com.romix.scala.collection.concurrent.TrieMap, one thread | 7 sequential observations | — | — | — | 7 defects observed, see Notes (not candidates) |

## Findings

### F1. A `get` on a read-only snapshot returns `null` for a present key while a sibling key is removed — BUG-SC
- Test: `tests/FindingSnapshotTombIdentityTest.kt`; logs `out/logs/FindingSnapshotTombIdentityTest.{classic,sc,jmm}.log`.
  Explanation `explanations/F1.md`, story `stories/F1.json`.
- Scenario and results (all three checkers report this table; `Key` has `equals` by id and `hashCode()` = id, a new
  object per call):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 20): null | |
  | put(32, 320): null | |
  | remove(32): 320 | snapshotGet(2): null |
  | snapshotGet(2): null | |

  Key 2 is never removed, so every snapshot must map it to 20.
- Explanation: `remove(32)` finds key 32 in the second-level node, and since one key is left it contracts the node
  into a tomb node holding key 2 and commits it by GCAS (TrieMap.java:509-511, `toContracted` 878-881). Before its
  `cleanParent` (522-525) moves key 2 up, thread 2's `readOnlySnapshot` swaps the root for a copy of a new
  generation (1303-1306). The clean-up GCAS then sees the changed generation and aborts (114, 143, 152-155) and is
  not retried (577-578), so the tomb stays in the branch the snapshot shares. The read-only lookup descends into the
  old branch (426), reaches the tomb (447-449) and compares `tn.k == k` (465): the stored key and the lookup key are
  equal but different objects, so it returns `null` (468). A later snapshot reaches the same tomb, hence the second
  `null`. All racing accesses are volatile or CAS: the classic checker's interleaving switches once, after the GCAS of
  `remove` (log: `GCAS_READ(TrieMap#1): TNode#1 / switch`). Every other key comparison of the port uses `equal` →
  `Equiv.equiv` → `equals` (172-173, 993-994); Scala's `tn.k == k` is `equals`. The same defect shows without any
  concurrency for keys with fully equal hash codes, whose tomb is never cleaned by `remove` (LNode branch,
  539-540; observed in `PortSequentialDefectsTest`, `snapshot-get-after-lnode-remove`).
- Contract: `Map.get`: "if this map contains a mapping from a key `k` to a value `v` such that
  `Objects.equals(key, k)`, then this method returns `v`" (JDK 17 `Map.java:220-227`); `readOnlySnapshot`: "This
  operation is lock-free and linearizable." (TrieMap.java:1285-1286).
- Hardware: not applicable — a plain interleaving, reproduced by the classic checker; no jcstress needed.
- Upstream: known and fixed on master, never released. PR #24 "Use equal() instead of identity in readonly TNode"
  (commit 9e0d1f75, 2016-11-19, "fixes https://bugs.opendaylight.org/show_bug.cgi?id=6577"), merged 2019-08-21.
  Maven Central's newest version is still 0.2.23 (2014-09-18).
- Confidence: high (three checkers, interleaving matches the source line by line, upstream fixed the same line).

### F2. `clear()` can take effect twice and erase a concurrent `put` — BUG-SC
- Test: `tests/FindingClearTwiceTest.kt`; logs `out/logs/FindingClearTwiceTest.{classic,sc,jmm}.log`; first seen in
  `out/logs/TrieMapTest.{sc,jmm}.log` (part clear-vs-putIfAbsent). Explanation `explanations/F2.md`, story
  `stories/F2.json`.
- Scenario and results (all three checkers report this table):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 1): null | |
  | clear(): void | put(2, 3): null |
  | get(2): null | |

  `put(2, 3)` returning `null` means it found the map already cleared, so the map must end with 2 → 3; if the put
  came first it returns 1 and the map ends empty. Observed: `null` and an empty map.
- Explanation: `clear()` replaces the root by RDCSS (TrieMap.java:1316-1318): CAS of the root from the old node to a
  descriptor (1164), `RDCSS_Complete` (1165), then `return desc.committed` (1166). `RDCSS_Complete` swaps the root
  from the descriptor to the new node (1137) and only then sets `desc.committed = true` (1138; volatile field, 980).
  Any operation that reads the root and finds the descriptor runs `RDCSS_Complete` itself (1109-1110). In the
  classic trace thread 2's `put` performs the swap (`CAS_ROOT(RDCSS_Descriptor#1, INode#2): true`), thread 1's own
  swap fails, it finds the new root (1117-1119) and reads `desc.committed ➜ false` (1166) before thread 2 writes it,
  so `clear()` loops (1318). Its second attempt is aborted by thread 2's insert (GCAS_Complete reads the root with
  abort, 114, 1126-1127); its third attempt commits and erases 2 → 3. The first clear took effect when thread 2
  helped, the second one at the end. Plain interleaving: every access involved is volatile or CAS.
  `snapshot()`/`readOnlySnapshot()` share `RDCSS_ROOT` (1274, 1305), but a repeated attempt there only yields a later
  snapshot inside the same call, so only `clear()` loses data.
- Contract: README.md:35 "It supports O(1), atomic, lock-free snapshots which are used to implement linearizable
  lock-free size, iterator and clear operations."
- Hardware: not applicable — a plain interleaving, reproduced by the classic checker.
- Upstream: not found in the 27 issues/PRs of romix/java-concurrent-hash-trie-map, nor by GitHub issue search of
  scala/bug and scala/scala (TrieMap + clear / RDCSS / committed). Unchanged on romix master. **Scala's
  `scala.collection.concurrent.TrieMap` has the same code** (2.13.18 and the 2.13.x branch: `RDCSS_ROOT`
  TrieMap.scala:787-793, `desc.committed = true` after `CAS_ROOT(desc, nv)` at 774-775, `clear` 881-884). This was
  read from the Scala sources, not run here.
- Confidence: high that the port behaves so (three checkers; the classic trace names every step). High that Scala's
  TrieMap has the same race (same lines), unverified by a run.

## Tool gaps and limitations met
- None in the checker. `TrieMapTest`'s classic run passed `clear-vs-putIfAbsent` at 300 executions while `sc`/`jmm`
  found F2; with 10,000 executions (`FindingClearTwiceTest`) classic finds it too. The interleaving needs three
  thread switches, one of them between two adjacent lines (1137, 1138).
- `TrieMapTest` needed two runs: the time box of the first run (`HuntPart.startBeforeMs`) kept two parts from
  starting; the second run selected them with `-Dhunt.parts` (added to `CtrieSupport.kt` for that).

## Notes
- **Relation to the first run.** The first run tested Scala's `TrieMap` 2.13.18 (no finding). F1 is a port defect
  (Scala's `==` is `equals`). F2 is in Scala's code as well; the first run's `clear-vs-put` scenario
  (`clear; get(2)` ‖ `put(2, 2); size`) cannot expose it, because every outcome of a double clear there is still
  linearizable. The lead may want a Scala-side re-check with this test's scenario.
- **Sequential defects of the port** (one thread, `tests/PortSequentialDefectsTest.kt`, log
  `out/logs/PortSequentialDefectsTest.sequential.log`; not concurrency bugs, so not candidates). Keys `"Aa"`, `"BB"`,
  `"C#"` share the hash code 2112 and so an LNode; `ListMap.get` returns `None`, never `null` (ListMap.java:77-79,
  184-190), which the LNode branches of the port test against `null`:
  1. `putIfAbsent("C#", 3)` on an LNode returns `null` and inserts nothing (TrieMap.java:361-369). Fixed on master
     by PR #25 (merged 2019-08-21), unreleased.
  2. `replace("C#", 3)` on an LNode inserts the absent key (370-378). Still on master.
  3. `replace("C#", 3, 4)` on an LNode throws `ClassCastException` (None → Some, 379-382). Still on master.
  4. `remove("C#", 3)` on an LNode throws `RuntimeException: Should not happen` (543-557). Still on master
     (the same branch also compares the value by identity, `tmp1.get () == v`, 547; read, not run).
  5. `replace(k, oldValue, newValue)` compares the current value by identity (`sn.v == cond`, 328): with an equal
     but distinct String it returns `false` and does not replace. Still on master (line 327 there).
  6. The sequential form of F1 (tomb left after an LNode removal, `readOnlySnapshot().get` → `null`). Fixed on master.
  7. `TrieMap.empty()` returns one shared mutable map (TrieMap.java:37, 57-59): a `put` through one "empty" map is
     seen by the next caller. Fixed on master (returns a new map).
- `CtrieWarmUp` initialises the library classes outside the checker (`TrieMap.<clinit>` uses reflection and builds the
  static `EMPTY`).
