# Verification — ctrie (romix/java-concurrent-hash-trie-map 0.2.23)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `readOnlySnapshot().get` returns `null` for a present key (tomb key compared by identity) | REAL-BUG (BUG-SC, high) | Source walked line by line (TrieMap.java:509-511, 878-881, 523-525, 1303-1306, 426, 447-449, 465-468, 577-578); classic re-run FAIL with the same results; contract `Map.get` (JDK 17) and `readOnlySnapshot` Javadoc; PR #24 read (diff of line 465), still unreleased |
| F2. `clear()` takes effect twice and erases a concurrent `put` (`desc.committed` read before the helper sets it) | REAL-BUG (BUG-SC, critical) | RDCSS protocol re-derived (TrieMap.java:1105-1169, 1314-1323); classic re-run FAIL, trace identical; the same scenario on Scala's `TrieMap` 2.13.18 fails under classic (supporting evidence); README:35 contract; unchanged on romix master and scala/scala 2.13.x; no upstream report found |
| Notes: seven sequential port defects (not reported by the agent) | F3 added: REAL-BUG (BUG-SINGLE-THREAD, critical) for items 1-4 (one root cause); item 5 → F4 (coordinator's request); 6 = F1; 7 no contract | Source read (TrieMap.java:352-392, 534-557, 328; ListMap.java:77-79, 184-190); new plain-JUnit reproducer `FindingLNodeConditionalOpsTest` run once: FAIL with 6 violations; master and PR #25 read |
| Notes item 5: `replace(k, old, new)` compares the value by identity (TrieMap.java:328) | F4 added: REAL-BUG (BUG-SINGLE-THREAD, high) | Source read (TrieMap.java:1433-1438, 257, 327-334, 382, 509); new plain-JUnit reproducer `FindingReplaceIdentityTest` with equal-but-distinct `Long` 1000 and `String` values: FAIL, control with the identical object passes; contract `ConcurrentMap.replace(K, V, V)`; unchanged on master (327) |

Budget used: 10 `hunt-*` calls (1 fetch, 3 compiles, 6 runs), no jcstress, no herd (no `jmm`-only candidate).

## F1. A `get` on a read-only snapshot returns `null` for a present key while a sibling key is removed

**Source.** Confirmed from `sources/com/romix/scala/collection/concurrent/TrieMap.java`. With `Key` (`equals` by id,
`hashCode()` = id), `Default.hash` (1007-1014) maps 2 → 2 and 32 → 34: both have root index 2, and at level 5 they
split into slots 0 and 1 (`CNode.dual`, 953-967), so they sit in a second-level CNode. `remove(Key(32))` (482-529)
finds the SNode, builds `cn.removedAt(...).toContracted(5)` (510), which turns the one remaining SNode into a TNode
holding the *stored* `Key(2)` object (878-881, `copyTombed` 668-670), and commits it with GCAS (511). It then reads the
node back (523) and calls `cleanParent` (525). In the classic trace thread 2 runs exactly between 523 and 525:
`readOnlySnapshot` swaps the root for a generation-2 copy and returns a read-only map on the old generation-1 root
(1303-1306). Its `get` descends without renewing (426: `ct.isReadOnly()`), reaches the TNode (447-449) and
`cleanReadOnly` compares `tn.k == k` (465), the stored object with the lookup's new `Key(2)`: false → `null` (468).
Thread 1's `cleanParent` GCAS on the generation-1 parent then sees root generation 2 and aborts (114, 143, 152-155;
log: `FailedNode.<init>(CNode#4)` at 154), and is not retried because `ct.readRoot().gen != startgen` (577-578). The
tomb stays in the branch the live map still shares, so the `post` snapshot reaches the same TNode and returns `null`
again. Every other key comparison uses `equal` → `Equiv.equiv` → `equals` (172-173, 993-994); Scala's original
(`TrieMap.scala:288`, 2.13.18) writes `tn.k == k`, which in Scala is `equals`.
Correction to the agent's text: the snapshot does not need to come *before* the clean-up starts for the first `null`;
the first `null` only needs the tomb to be visible (between 511 and 525); the abort is what makes the second one.
The explanation was adjusted accordingly.

**Contract.** `java.util.Map.get`: "if this map contains a mapping from a key `k` to a value `v` such that
`Objects.equals(key, k)`, then this method returns `v`" (JDK 17 `Map.java:223-227`, read from openjdk/jdk17u);
`TrieMap.readOnlySnapshot`: "Returns a read-only snapshot of this TrieMap. This operation is lock-free and
linearizable." (TrieMap.java:1285-1286). Key 2 is never removed, so no linearization lets a snapshot miss it.

**Checker artefacts.** None: all racing accesses are volatile fields or field-updater CASes (`root` 1029,
`mainnode`/`prev` via updaters), and the failure is under `classic`. Keys are created inside the operations; the
statics (`Option.none`, `INode.KEY_ABSENT`, `Equiv.universal`) are initialised by `CtrieWarmUp` and only compared,
not mutated. Independent of any checker, the agent's plain JUnit run shows the identity comparison of line 465 on a
real JVM (`out/logs/PortSequentialDefectsTest.sequential.log`, `snapshot-get-after-lnode-remove`:
expected `[1,1]`, observed `[null,1]`).

**Evidence.** `out/verify-logs/FindingSnapshotTombIdentityTest.classic.log`: FAIL, results
`put(2, 20): null; put(32, 320): null | remove(32): 320 ‖ snapshotGet(2): null | snapshotGet(2): null`.

**Upstream.** Fixed on master (PR #24, "Use equal() instead of identity in readonly TNode", created 2016-11-19,
merged 2019-08-21; the diff changes exactly line 465 to `equal(tn.k, k, ct)`, master line 463), not released: the
only tags are 0.2.0-0.2.23 and Maven Central's newest version is 0.2.23.

**Severity.** high — a core read (`get` on a snapshot, also used by snapshot-based lookups) returns a wrong result.

## F2. `clear()` can take effect twice and erase a concurrent `put`

**Source (RDCSS protocol, TrieMap.java).** `clear()` (1314-1323) reads the root `r` (1316) and calls
`RDCSS_ROOT(r, r.gcasRead(this), newRootNode())` (1317), retrying while it returns `false` (1318).
`RDCSS_ROOT` (1162-1169): the owner allocates the descriptor (1163), CASes the root from `ov` to the descriptor (1164),
runs `RDCSS_Complete(false)` (1165) and returns the volatile `desc.committed` (1166; field 980).
`RDCSS_Complete(false)` (1115-1160) reads the root (1117); if it is an `INode` it just returns it (1118-1119); if it is
a descriptor it checks `ov.gcasRead == exp` (1135-1136), CASes the root from the descriptor to `nv` (1137) and only
then sets `desc.committed = true` (1138). Any thread whose `RDCSS_READ_ROOT` (1105-1113) finds a descriptor runs
`RDCSS_Complete` itself (1109-1110) — so the CAS of 1137 can be done by a *helper*, while `committed` is only written
by whoever did that CAS, one line later. The owner learns the outcome only from `committed`. Order in the failing
execution (both logs show it event by event):

1. T1 `clear()`: root R1 → D1 (1164); in `RDCSS_Complete`, R1's content equals `exp` (1135-1136).
2. T2 `put(2, 3)`: `RDCSS_READ_ROOT` finds D1 (1106, 1110), checks `exp`, CAS D1 → N1 succeeds (1137); switch before 1138.
3. T1: its CAS at 1137 fails; loop reads root N1 (1117-1119) and returns; reads `D1.committed` → `false` (1166);
   `clear()` retries (1318).
4. T1 attempt 2: root N1 → D2 (1164); reads N1's (empty) main node; switch.
5. T2: writes `D1.committed = true` (1138); inserts 2 → 3 into N1 (GCAS, 341); its `GCAS_Complete` reads the root
   with `abort = true` (114), finds D2 and rolls it back to N1 (1126-1127); commits; `put` returns `null`.
6. T1: CAS D2 → N3 fails, `D2.committed` is `false` (correctly: D2 was aborted); attempt 3 swaps N1 (holding 2 → 3)
   for a fresh root and sets `committed` itself (1137-1138); `clear()` returns.
7. `get(2)` → `null`.

The agent's explanation matches the source and the trace in every step. The only real defect is step 3: an RDCSS
that *was* committed (by the helper) is reported as failed. `snapshot()`/`readOnlySnapshot()` (1270-1312) also loop on
`RDCSS_ROOT`, but a repeated attempt there just takes a later, still consistent snapshot; only `clear()` loses data.

**Observable effect, `ConcurrentMap` terms.** Initial `{2 → 1}`; `clear()` ‖ `put(2, 3)`; then `get(2)`. The only two
linearizations are `clear; put(2, 3)` → `put` returns `null`, `get` returns 3, and `put(2, 3); clear` → `put`
returns 1, `get` returns `null`. Observed: `put` returns `null` *and* `get` returns `null`. `put(2, 3)`'s `null`
proves it ran on the already cleared map (after the clear's commit in step 2), and its entry is then erased by the
same `clear()` call's later attempt (step 6): the `put` completed (it returned in step 5) between the two effective
clears, so `clear()` has no single linearization point and a completed `put` that must be ordered after it is lost.

**Contract.** README.md:35 (identical at tag `java-concurrent-hash-trie-map-0.2.23`, read): "It supports O(1),
atomic, lock-free snapshots which are used to implement linearizable lock-free size, iterator and clear
operations."; README.md:30: "A concurrent hash-trie or Ctrie is a concurrent thread-safe lock-free implementation of
a hash array mapped trie."

**Checker artefacts.** None: `root` is volatile and CASed through `ROOT_UPDATER`, `committed` is volatile, and the
failure is a plain interleaving under `classic`. The window is between two consecutive statements of the helper
(1137 → 1138), which any preemption produces.

**Evidence.** `out/verify-logs/FindingClearTwiceTest.classic.log`: FAIL, `put(2, 1): null | clear(): void ‖
put(2, 3): null | get(2): null`, with the same 3-attempt trace as the agent's log.

**Supporting evidence — Scala's own `TrieMap`.** Scala 2.13.18 has the same code (`sources/scala/collection/concurrent/
TrieMap.scala`: helper CAS 774, `desc.committed = true` 775, `RDCSS_ROOT` 787-793 with the `committed` read at 791,
`clear` 881-884), and so does the scala/scala `2.13.x` branch (791-797, 778-781, 885-888, fetched read-only).
`tests/VerifyScalaTrieMapDoubleClearTest.kt` runs the identical scenario on `scala.collection.concurrent.TrieMap`
(`scala-library-2.13.18.jar` added to `lib/`; `coordinates.txt` keeps both artifacts).
Result: **FAIL** under `classic` (`out/verify-logs/VerifyScalaTrieMapDoubleClearTest.classic.log`, 25 s): the same
results table, `put(2, 1): null | clear(): void ‖ put(2, 3): null | get(2): null`. Trace: T2's `CAS_ROOT(D1, INode#2)`
succeeds at TrieMap.scala:774, switch before the write at 775; T1's CAS fails, it reads root `INode#2` (763) and
`committed ➜ false` (791, field 674); T2 writes `committed`, inserts 2 → 3 and returns `None`; T1's second attempt
reads `CNode#4` (holding 2 → 3) and `RDCSS_ROOT(INode#2, CNode#4, INode#3)` succeeds. Two attempts suffice here.
The first run's Scala test could not see this: its `clear-vs-put` scenario inserted a key that was absent from the
start, so `put` returns `None` in both orders and a double clear stays linearizable.
*Lead correction:* it could, through the scenario's `size()`: when T2's `size()` runs between the two clears it
returns 1 where the snapshot after `clear` has 0. With the cap raised from 500 to 20,000 executions, `classic` fails
on that scenario (`repos/scala/tests/VerifyFirstRunClearVsPutTest.kt`, `repos/scala/run2/VERIFY.md`); the first run
ran it only under `jmm`, capped at 500.
(Per the brief, no separate candidate for Scala; the lead may want one — same defect, upstream not found.)

**Upstream.** Not found: romix issues/PRs #1-#27 (none about `clear`/RDCSS); GitHub issue search of scala/bug
("TrieMap clear", "RDCSS", "TrieMap linearizable") and scala/scala PRs ("RDCSS", "TrieMap clear") show nothing about
it. Unchanged on romix master (TrieMap.java:1093 `desc.committed = true`, 1121 `return desc.committed`) and on
scala/scala 2.13.x.

**Severity.** critical — an entry stored by a completed `put` is erased by a `clear()` that, by `put`'s own result,
had already taken effect: silent data loss.

## F3. On keys with equal hash codes, `putIfAbsent` stores nothing, `replace(k, v)` inserts, `replace(k, o, n)` and `remove(k, v)` throw

(Added by the verifier from the agent's Notes, items 1-4; one root cause.)

**Source.** Keys whose hash codes are equal are kept in an `LNode` built by `CNode.dual` at level 35
(TrieMap.java:953-970). `LNode.get` (754-756) delegates to `ListMap.get`, which returns `Option.makeOption(null)` —
the shared `None` — when the key is absent (ListMap.java:184-190, 77-79; Option.java:12-18), never `null`. The LNode
branches of `rec_insertif` test that `Option` against `null`: `KEY_ABSENT` (`putIfAbsent`) `if (t == null)` at 363 is
never true, so it returns `None` without inserting (369), which `putIfAbsent` maps to `null` (1418-1423);
`KEY_PRESENT` (`replace(k, v)`) `if (t != null)` at 372 is always true, so it inserts the absent key (373) and
returns `None` → `null` (1449-1454); the expected-value case (`replace(k, o, n)`) casts `None` to `Some` at 382 →
`ClassCastException`. `rec_remove`'s LNode branch with a value (543-555) handles only `Some` with the identical value
and otherwise falls out to `throw new RuntimeException ("Should not happen")` (557). Scala's original matches on
`None`/`Some` here (`TrieMap.scala` 2.13.18, 226-246).
`ConcurrentMap.computeIfAbsent` (JDK default, `ConcurrentMap.java:325-332`) stores through `putIfAbsent`, so it
returns the computed value without storing it.

**Contract.** `ConcurrentMap` (JDK 17, openjdk/jdk17u `ConcurrentMap.java`): `putIfAbsent` "If the specified key is
not already associated with a value, associates it with the given value." (127-128); `replace(k, v)` "Replaces the
entry for a key only if currently mapped to some value." (223); `replace(k, o, n)` "Replaces the entry for a key only
if currently mapped to a given value." with `Objects.equals` … `return false` (191-200); `remove(k, v)` "Removes the
entry for a key only if currently mapped to a given value." with the same `return false` (160-169). README.md:22-23:
"This class implements all the ConcurrentMap & Iterator methods and passes all the tests. Can be used as a drop-in
replacement for usual Java maps, including ConcurrentHashMap."

**Evidence (no concurrency, no checker).** `tests/FindingLNodeConditionalOpsTest.kt` (plain JUnit, keys `"Aa"`,
`"BB"`, `"C#"`, all hash code 2112, fresh map per call), run once:
`out/verify-logs/FindingLNodeConditionalOpsTest.sequential.log`, status FAIL:

| Call (map `{Aa → 1, BB → 2}`) | Expected | Observed |
|---|---|---|
| control: `putIfAbsent("Zz", 3)`, then `get` | `null,3` | `null,3` |
| `putIfAbsent("C#", 3)`, then `get` | `null,3` | `null,null` |
| `computeIfAbsent("C#") { 3 }`, then `get` | `3,3` | `3,null` |
| `replace("C#", 3)`, then `get` | `null,null` | `null,3` |
| `replace("C#", 3, 4)` | `false` | `ClassCastException` (None → Some) |
| `remove("C#", 3)` | `false` | `RuntimeException: Should not happen` |
| `remove("Aa", 9)` | `false` | `RuntimeException: Should not happen` |

**Upstream.** The `putIfAbsent` line is fixed on master by PR #25 ("Fix putIfAbsent / rec_insertif in case of an
LNode and current node value is None", merged 2019-08-21: `if (t == null || t instanceof None)`, master line 362),
not released. The `replace(k, v)`, `replace(k, o, n)` and `remove(k, v)` branches are unchanged on master
(371, 380-381, 541-551). No issue reports them.

**Severity.** critical — `putIfAbsent`/`computeIfAbsent` report that the value was stored and store nothing (data
lost); the other three methods insert a key they must not, or throw.

## F4. `replace(key, oldValue, newValue)` compares the current value by identity, so an equal value never matches

(Added at the coordinator's request from the agent's Notes, item 5.)

**Source.** `replace(K, V, V)` passes `oldvalue` as the condition of `insertifhc` (TrieMap.java:1433-1438, call at
1437). `rec_insertif` documents such a condition as "other value `v` - key must be bound to `v`" (257). In the
SNode case it checks `sn.hc == hc && equal (sn.k, k, ct) && sn.v == cond` (328): the key with `equals` (172-173,
993-994), the value with `==`. On a mismatch it returns `None` (334) and `replace` reports `false`. The LNode case
does the same (`((Some<V>) t).get () == cond`, 382; else `None`, 389). `remove(k, v)` on the same SNode compares
with `v.equals(sn.v)` (509), so the two conditional operations disagree. Scala's public `replace` passes
`fullEquals = true` (`TrieMap.scala:979-982`) and compares `sn.v == otherv` (204), i.e. `equals`; reference
equality is reserved for the internal `replaceRefEq` (984-987).

**Contract.** `ConcurrentMap.replace(K, V, V)` (JDK 17, openjdk/jdk17u `ConcurrentMap.java:191-202`): "Replaces the
entry for a key only if currently mapped to a given value. This is equivalent to, for this `map`:
`if (map.containsKey(key) && Objects.equals(map.get(key), oldValue)) { map.put(key, newValue); return true; } else
{ return false; }` except that the action is performed atomically." README.md:22: "This class implements all the
ConcurrentMap & Iterator methods".

**Checker artefacts.** None: plain JUnit in one thread, no Lincheck. Keys 2, 3, `"Aa"`, `"BB"` and the values
avoid hash code 1.

**Evidence.** `tests/FindingReplaceIdentityTest.kt`, `out/verify-logs/FindingReplaceIdentityTest.sequential.log`,
status FAIL (values typed `Any`, so Kotlin passes the exact objects):

| Call (fresh map each) | Expected | Observed |
|---|---|---|
| precondition: `a == b`, `a === b` (`Long` 1000), same for two `String("abc")` | `true,false,true,false` | `true,false,true,false` |
| control: `put(2, a)`; `replace(2, a, 2000)`, then `get` | `true,2000` | `true,2000` |
| `put(2, a)`; `replace(2, b, 2000)`, then `get` | `true,2000` | `false,1000` |
| `put(3, s1)`; `replace(3, s2, "w")`, then `get` | `true,w` | `false,abc` |
| LNode (`"Aa"`, `"BB"`): `replace("Aa", b, 2000)`, then `get` | `true,2000` | `false,1000` |
| contrast: `put(2, a)`; `remove(2, b)`, then `get` | `true,null` | `true,null` |

A first run of the same test (`out/verify-logs/FindingReplaceIdentityTest.sequential.v1-unboxed.log`) typed the
values as Kotlin `Long`, which unboxes and re-boxes at every call: its "control" then compared two separately boxed
`Long`s and failed as well, which is the bug again but not a control. The test was fixed and re-run; only the second
log is evidence. The agent's own log agrees (`out/logs/PortSequentialDefectsTest.sequential.log`,
`replace3-equal-value`: expected `[true,w]`, observed `[false,v]`).

**Upstream.** Unchanged on master: `sn.v == cond` at master TrieMap.java:327, the LNode `== cond` at 381, and
`replace` at 1389-1393 still passes `oldvalue` unchanged; the last commits touching `TrieMap.java` are the 2019-08-21
merges of PRs #20-#25, none about values. Not in the issue tracker (#1-#27). Not released either way (0.2.23 is the
newest).

**Severity.** high — a core conditional update returns `false` and is not applied although its condition holds.
Callers that pass back the object they got from `get` (also the JDK default `compute`/`merge`, which do so) are not
affected; callers that pass an equal value they built (a boxed number above 127, a parsed or deserialized value)
never get the replacement.

## The other sequential items of the agent's Notes

- **Item 5** is F4.
- **Item 6** is F1's sequential form (same line 465) and is cited as evidence under F1.
- **Item 7, `TrieMap.empty()` returns the shared static `EMPTY` (37, 57-59).** Not a candidate: the method has no
  Javadoc and the README says nothing about it, so there is no stated contract to quote; fixed on master
  (`return new TrieMap<K, V>()`, master line 58).

## Runs made by the verifier

All from `.`, logs in `out/verify-logs/`:

1. `bin/hunt-fetch repos/ctrie org.scala-lang:scala-library:2.13.18` — `lib/` now 2 jars; sources unpacked under
   `sources/scala/`.
2. `bin/hunt-compile repos/ctrie` — 8 files.
3. `HUNT_LOG_DIR=repos/ctrie/out/verify-logs bin/hunt-run repos/ctrie FindingClearTwiceTest classic 240` — FAIL (15.7 s).
4. `HUNT_LOG_DIR=… bin/hunt-run repos/ctrie FindingSnapshotTombIdentityTest classic 240` — FAIL (14.5 s).
5. `HUNT_LOG_DIR=… bin/hunt-run repos/ctrie VerifyScalaTrieMapDoubleClearTest classic 300` — FAIL (25.0 s).
6. `HUNT_LOG_DIR=… bin/hunt-run repos/ctrie FindingLNodeConditionalOpsTest sequential 120` — FAIL (0.6 s, 6 violations).
7. `bin/hunt-compile repos/ctrie` — 9 files (adds `FindingReplaceIdentityTest`).
8. `HUNT_LOG_DIR=… bin/hunt-run repos/ctrie FindingReplaceIdentityTest sequential 120` — FAIL, but the test was
   wrong (Kotlin `Long` re-boxing, see F4); log kept as `FindingReplaceIdentityTest.sequential.v1-unboxed.log`.
9. `bin/hunt-compile repos/ctrie` — 9 files (values typed `Any`).
10. `HUNT_LOG_DIR=… bin/hunt-run repos/ctrie FindingReplaceIdentityTest sequential 120` — FAIL (1.4 s, 3 violations,
    control and contrast pass).

Upstream files fetched read-only for line checks are in `out/verify-upstream/` (romix master `TrieMap.java`, README
at the 0.2.23 tag, scala/scala 2.13.x `TrieMap.scala`, JDK 17 `Map.java` and `ConcurrentMap.java`).
Explanations: `explanations/F1.md` (two sentences corrected), `F2.md` (Scala result added), `F3.md` and `F4.md` (new);
stories `F1.json`, `F2.json` checked unchanged, `F3.json` and `F4.json` new; all four pass `--check-story`.
