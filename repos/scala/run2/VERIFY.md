# Verification, second run — scala/scala, scala-library 2.13.18

New candidate found in the second run on a Java port of `TrieMap` (`repos/ctrie/VERIFY.md`, F2)
and re-derived here on Scala's own `scala.collection.concurrent.TrieMap`.
Nothing of the first run was changed; everything below is in new files
(`tests/FindingTrieMapClearTwiceTest.kt`, `tests/VerifyFirstRunClearVsPutTest.kt`, `out/logs/`, `run2/`,
`explanations/R1.md`, `stories/R1.json`).

| Candidate | Verdict | What was re-checked |
|---|---|---|
| R1. `TrieMap.clear()` can take effect twice and erase a concurrent `put` | REAL-BUG (BUG-SC, critical) | RDCSS code read in `sources/` (TrieMap.scala:749-793, 881-884, 40-85, 162-214); new minimized test run under all three checkers: FAIL, FAIL, FAIL with the same results; contract quoted (TrieMap.scala:678-683, concurrent/Map.scala:31-33, docs.scala-lang.org); upstream searched, code unchanged on 2.13.x, v2.13.19-M1 and Scala 3.10.1; first run's own scenario re-run with a higher cap: FAIL under `classic` |

## R1. `TrieMap.clear()` can take effect twice and erase a concurrent `put`

**Source (scala-library 2.13.18, `sources/scala/collection/concurrent/TrieMap.scala`).**
All shared state is volatile or CASed: `root` is `@volatile` (702) and CASed through an
`AtomicReferenceFieldUpdater` (`CAS_ROOT`, 749); `RDCSS_Descriptor.committed` is `@volatile` (673-675).
So this is a plain interleaving, not a memory-model effect.

- `clear()` (881-884) reads the root `r` (882) and calls
  `RDCSS_ROOT(r, r.gcasRead(this), INode.newRootNode(equality))` (883); if that returns `false` it calls itself again.
- `RDCSS_ROOT` (787-793), the owner: makes the descriptor (788), CASes the root from `ov` to the descriptor (789),
  runs `RDCSS_Complete(abort = false)` (790) and returns `desc.committed` (791). The owner learns the outcome only
  from that flag.
- `RDCSS_Complete(false)` (762-784): reads the root (763); an `INode` is returned as is (765); for a descriptor it
  checks that `ov`'s main node is still `exp` (772-773), CASes the root from the descriptor to `nv` (774) and only
  **then** writes `desc.committed = true` (775). A failed CAS loops (777).
- Every other operation reads the root through `RDCSS_READ_ROOT` (753-760); when it finds a descriptor it runs
  `RDCSS_Complete` itself (757). So the swap at 774 can be done by a *helper*, and `committed` is written by whoever
  did that swap, one statement later.

The failing interleaving (`out/logs/FindingTrieMapClearTwiceTest.classic.log`, object names from the trace):

1. init `put(2, 10)`: root `INode#1`, its main node `CNode#2` holds 2 → 10.
2. T1 `clear()`: reads `INode#1` (882) and `CNode#2` (883), makes the empty root `INode#2` (428-432), descriptor
   `D1 = (INode#1, CNode#2, INode#2)` (788), `CAS_ROOT(INode#1, D1)` true (789); in `RDCSS_Complete` reads root `D1`
   (763) and starts reading `INode#1`'s main node (772). Switch.
3. T2 `put(2, 20)`: `insertifhc` (801) → `RDCSS_READ_ROOT` reads `D1` (754) → `RDCSS_Complete(false)` (757):
   `CNode#2` is `exp` (772-773), `CAS_ROOT(D1, INode#2)` **true** (774). Switch before line 775.
4. T1: `CAS_ROOT(D1, INode#2)` false (774), loops (777), reads root `INode#2` and returns it (763-765);
   `desc.committed` → **false** (791). `RDCSS_ROOT` returns `false`, `clear()` starts again (883). Second attempt:
   enters `RDCSS_READ_ROOT` (882, 754). Switch.
5. T2: writes `D1.committed = true` (775), returns `INode#2` (776); `rec_insertif` on `INode#2` (803): empty
   `CNode#3` (163), `insertedAt` + `GCAS(CNode#3, CNode#4)` (212-214); `GCAS_Complete` reads root `INode#2` with
   `abort = true` (50), same generation, commits (67-69). `put` returns `None`: it saw the cleared map.
6. T1 second attempt: reads root `INode#2` (754) and `CNode#4` holding 2 → 20 (883), makes `INode#3`;
   `RDCSS_ROOT(INode#2, CNode#4, INode#3)`: CAS 789 true, CAS 774 true, `committed = true` 775, reads `true` 791.
   `clear()` returns.
7. after: `get(2)` reads root `INode#3` (816), empty → `None`.

Why the owner re-runs the clear: `RDCSS_ROOT` treats `committed == false` as "my descriptor was rolled back"
(the abort path, 768-770 or 779-780). Here the descriptor was committed — by T2 at 774 — but the flag was read
before T2's write at 775. The owner then clears whatever the map holds by now, including T2's completed insert.
The `sc`/`jmm` traces show a three-attempt variant (the second descriptor is rolled back by T2's `GCAS_Complete`
through `RDCSS_Complete(true)`, 768-770), with the same results.
`snapshot()` and `readOnlySnapshot()` (855-878) also loop on `RDCSS_ROOT`; there a repeated attempt only takes a
later snapshot inside the same call, so only `clear()` loses data (reasoned from the source, not tested).

**Observed results and linearizations.** Scenario: init `put(2, 10)`; `clear()` ‖ `put(2, 20)`; then `get(2)`.
The only two sequential orders are `clear; put(2, 20)` → `put` = `None`, `get` = `Some(20)`, and
`put(2, 20); clear` → `put` = `Some(10)`, `get` = `None`. Observed (all three checkers):
`put(2, 20)` = `None` **and** `get(2)` = `None`. `None` from `put` proves it ran after the clear had emptied the map
(2 → 10 was there before, and only `clear` removes it); the empty result of `get`, which runs after both threads,
proves the clear removed 2 → 20 later. One `clear()` call took effect at two points with a completed `put` between
them. The violation does not depend on real-time order (`get` is after both threads in program order), so the
event-structure checkers see it too.

**Contract.**
- TrieMap Scaladoc, TrieMap.scala:678-683: "A concurrent hash-trie or TrieMap is a concurrent thread-safe lock-free
  implementation of a hash array mapped trie. [...] It supports O(1), atomic, lock-free snapshots which are used to
  implement linearizable lock-free size, iterator and clear operations."
- `scala.collection.concurrent.Map` (which `TrieMap` extends), concurrent/Map.scala:31-33: "This is a base trait for
  all Scala concurrent map implementations. It provides all of the methods a `Map` does, with the difference that
  all the changes are atomic."
- `put`, mutable/Map.scala:81-89: "@return an option value containing the value associated with the key before the
  `put` operation was executed, or `None` if `key` was not defined in the map before."
- `clear()` has no Scaladoc of its own in TrieMap.scala (881); it inherits `Clearable.clear` (mutable/Growable.scala:
  97-98): "Clears the $coll's contents. After this operation, the $coll is empty." That sentence alone is not
  violated (the map is empty when `clear()` returns); the class-level "linearizable ... clear" and the
  "all the changes are atomic" of `concurrent.Map` are.
- Scala documentation, "Concurrent Tries" (docs.scala-lang.org/overviews/parallel-collections/ctries.html, source
  `_overviews/parallel-collections/ctries.md:144-145`, copy in `run2/upstream/`): "Concurrent tries also support a
  linearizable, constant-time `clear` operation based on the snapshot mechanism."

**Checker artefacts (addendum §B1/§B3).** None found. The map is created in the test instance; the Scala module
classes are initialised outside the checker (`TrieMapClearTwiceWarmUp`); key 2 (its hash code is 2, not 1);
no static state, records, clones, reflection or `MethodHandle`s on the path; results are `Int?`. The failure is a
`classic` interleaving whose only unusual switch is between two consecutive statements of the helper (774 → 775),
which any preemption produces.

**Evidence (not relying on Lincheck's memory model).** `classic` FAIL with the trace above.

| Run | Result | Log |
|---|---|---|
| `FindingTrieMapClearTwiceTest classic` | FAIL, 31.4 s: `put(2, 10): null` / `clear(): void` ‖ `put(2, 20): null` / `get(2): null`, 2 attempts | `out/logs/FindingTrieMapClearTwiceTest.classic.log` |
| `FindingTrieMapClearTwiceTest sc` | FAIL, 16.6 s, same results, 3 attempts | `out/logs/FindingTrieMapClearTwiceTest.sc.log` |
| `FindingTrieMapClearTwiceTest jmm` | FAIL, 23.1 s, same results, 3 attempts | `out/logs/FindingTrieMapClearTwiceTest.jmm.log` |

This matches the second run's cross-check in `repos/ctrie/out/verify-logs/VerifyScalaTrieMapDoubleClearTest.classic.log`
(values 1/3 instead of 10/20, same two-attempt trace).

**Upstream (GET only, 2026-12-08).**
- Issues and PRs: GitHub search of scala/bug issues ("TrieMap clear", "RDCSS", "TrieMap committed",
  "TrieMap linearizable", "TrieMap clear concurrent", all titles with "TrieMap": 10 issues, none about `clear` or
  RDCSS), scala/scala PRs ("RDCSS": 0, "TrieMap clear": 7, "TrieMap committed": 1, all titles with "TrieMap": 15,
  none about it) and scala/scala3 issues ("RDCSS", "TrieMap clear": unrelated hits). Not found.
- scala/scala default branch `2.13.x` (`run2/upstream/TrieMap-scala-2.13.x.scala`): same code, shifted by four
  lines (`committed` 678, helper CAS 778 / flag write 779, `RDCSS_ROOT` 791-797 with the read at 795, `clear`
  885-888); the only changes since 2.13.18 are doc comments and `String.format` removal (last commits to the file
  2026-01-16 and 2026-05-22). `v2.13.19-M1` is byte-identical to the branch. Newest 2.13 release: v2.13.18
  (GitHub releases, 2025-11-17), the version tested.
- Scala 3: the 3.3 LTS line builds against scala-library 2.13.18 (scala/scala3 tag 3.3.9, `project/Build.scala:186-189`,
  `stdlibVersion` = "2.13.18"), so it ships this exact code. Scala 3.8 and later publish their own `scala-library`
  (Maven Central lists 3.8.0 up to 3.10.x) from scala/scala3 `library/src`; at tag 3.10.1 (newest stable,
  2026-11-11) and on `main`, `library/src/scala/collection/concurrent/TrieMap.scala` has the same code
  (`committed` 709, helper CAS 809 / flag write 810, `RDCSS_ROOT` 822-828 with the read at 826, `clear` 921-924).
  So "Scala 3 uses the 2.13 library" holds for 3.3 LTS; 3.8+ carries its own copy, unchanged.

**Severity.** critical: an entry stored by a `put` that completed (and returned `None`, i.e. ran on the cleared map)
is erased by the same `clear()` call — silent data loss.

**Why the first run missed it.** The first run's `TrieMapTest` ran only `jmm` (`hunt-run-class` stops after a `jmm`
PASS, so `sc` and `classic` never ran), with every scenario capped at 500 executions (`clear-vs-put` took 6.9 s,
`logs/TrieMapTest.jmm.log`), and its `clear-vs-put` scenario inserts a key that is absent at the start
(init `put(1, 1)`; `clear(); get(2)` ‖ `put(2, 2); size()`; then `snapshot()`), so `put` returns `None` in both
orders and a double clear is invisible unless T2's `size()` also completes between the two effective clears.
The scenario can show it: re-run unchanged except for the cap (20,000) as `tests/VerifyFirstRunClearVsPutTest.kt`,
`classic` FAILs in 34.6 s with `put(2, 2): null`, `size(): 1`, `get(2): null`, `snapshot(): 0`
(`out/logs/VerifyFirstRunClearVsPutTest.classic.log`; `size` = 1 needs the clear before the `put`, the final
snapshot 0 needs it after), with the same `committed ➜ false` read at 791 in the trace, while `jmm` with the higher
cap ran into the 120 s timeout without a failure (`out/logs/VerifyFirstRunClearVsPutTest.jmm.log`). So the bug was
reachable from the first run's scenario; the deep interleaving (window plus a second operation inside it), the
500-execution cap and the use of the event-structure checker alone hid it. (This also corrects the remark in
`repos/ctrie/VERIFY.md` that the first run's scenario "could not see this".)

## Runs made

All from `.`, 8 `hunt-*` calls, logs in `repos/scala/out/logs/`:

1. `bin/hunt-fetch repos/scala org.scala-lang:scala-library:2.13.18` — 1 jar, 582 source files
   (`coordinates.txt` unchanged in content; `fetch-commands.txt` created by the script).
2. `bin/hunt-compile repos/scala` — 5 files (the first run's tests still compile).
3. `bin/hunt-run repos/scala FindingTrieMapClearTwiceTest classic 120` — FAIL (31.4 s).
4. `bin/hunt-run repos/scala FindingTrieMapClearTwiceTest sc 120` — FAIL (16.6 s).
5. `bin/hunt-run repos/scala FindingTrieMapClearTwiceTest jmm 120` — FAIL (23.1 s).
6. `bin/hunt-compile repos/scala` — 6 files (adds `VerifyFirstRunClearVsPutTest`).
7. `bin/hunt-run repos/scala VerifyFirstRunClearVsPutTest jmm 120` — TIMEOUT (120 s, no failure found before it).
8. `bin/hunt-run repos/scala VerifyFirstRunClearVsPutTest classic 120` — FAIL (34.6 s).

Upstream files fetched read-only are in `run2/upstream/` (scala/scala `2.13.x` and `v2.13.19-M1` `TrieMap.scala`,
scala/scala3 `3.10.1` and `main` `TrieMap.scala`, docs.scala-lang `ctries.md`).
Story check: `python3 publish/build_findings_report.py --check-story repos/scala/stories/R1.json`.
