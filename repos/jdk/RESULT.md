# openjdk/jdk — java.util.concurrent of the running JDK (OpenJDK 17.0.21.0.3, Ubuntu build; no Maven artifact)

Scout pass: 12 `hunt-*` calls (2 compiles, 9 `hunt-run-class`, 1 `hunt-run`), no jcstress.
Sources read from `/usr/lib/jvm/java-17-openjdk-amd64/lib/src.zip` (unpacked to `sources/java.base/java/util/concurrent/`);
all `file:line` references below are to those files.

## Scope
Four structures (the scout cap), chosen by GUIDE §3a:

1. `java.util.concurrent.ConcurrentSkipListMap` — the only non-blocking JUC collection whose shared fields are *plain*:
   `Node.val`, `Node.next` (`ConcurrentSkipListMap.java:362-363`), `Index.right` (377), `head` (341).
   Every update is a volatile-mode CAS; every traversal reads in plain mode after one `VarHandle.acquireFence()`
   at method entry (467, 539, 602).
2. `java.util.concurrent.ConcurrentHashMap` — table slots are read in acquire mode (`tabAt`, `ConcurrentHashMap.java:760`)
   and written by CAS (765) or, under the bin lock, in release mode (`setTabAt`, 769).
3. `java.util.concurrent.ConcurrentLinkedDeque` — volatile links; unlinked nodes get self-links and terminators with
   release-mode stores (`ConcurrentLinkedDeque.java:482-483, 508-509, 543-544`); plain writes before publication (307, 329, 361).
4. `java.util.concurrent.atomic.LongAdder` (`Striped64`) — `weakCompareAndSetRelease` on `base` and `Cell.value`
   (`Striped64.java:128, 181`); a new `Cell` is attached with a plain array store under the `cellsBusy` spin lock (248)
   and read without the lock (`LongAdder.java:91`, which the graphs report as line 90, and `LongAdder.java:124`).

Threading contracts (all four allow any number of threads; no single-writer roles):
`ConcurrentSkipListMap`: "Insertion, removal, update, and access operations safely execute concurrently by multiple threads."
`ConcurrentHashMap`: "A hash table supporting full concurrency of retrievals and high expected concurrency for updates."
`ConcurrentLinkedDeque`: "Concurrent insertion, removal, and access operations execute safely across multiple threads."
`LongAdder.sum()`: "invocation in the absence of concurrent updates returns an accurate result".

Left out of the tested operations because the documentation promises less than linearizability:
`size()`, `isEmpty()`, bulk operations and iterators of the maps and the deque ("weakly consistent", "transient states");
`LongAdder.sum()` during updates, `reset()`, `sumThenReset()` ("NOT an atomic snapshot") — `sum()` is called only in the post part.

Notable classes left out:
`ConcurrentLinkedQueue`, `LinkedTransferQueue` (every shared read is volatile; the only relaxed stores are the same
self-link idiom as in the deque: `ConcurrentLinkedQueue.java:293, 318`, `LinkedTransferQueue.java:428` — dropped for the 4-structure cap);
`CopyOnWriteArrayList` (mutation under a lock, readers through the volatile `array`: cannot differ under relaxed memory);
`CompletableFuture` (volatile/CAS only, needs lambdas);
`ConcurrentSkipListSet` (a wrapper around the map);
`AtomicReferenceArray` and the other atomics (modelled natively by the checker);
`Exchanger`, `FutureTask`, the blocking queues, locks, `ForkJoinPool`, `SubmissionPublisher` (blocking or executor-bound; the brief excludes them).
Not targeted inside the chosen classes: `ConcurrentHashMap` resizing and tree bins (need large tables),
the `ConcurrentHashMap` counter cells (`size()` is out of scope).

## Results
Random classes: 8 random scenarios, 2 threads × 2 operations, 1 before, 1 after, up to 1000 executions each.
`Finding…` classes: one custom scenario, `iterations(0)`, up to 10 000 executions (30 000 for the `lowerKey` scenario).
`hunt-run-class` ran `jmm` first, `sc` only when `jmm` did not pass, `classic` only when `sc` did not pass.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SkipListMapTest | java.util.concurrent.ConcurrentSkipListMap | put, putIfAbsent, get, remove (random) | not run | PASS | FAIL | JMM-SPEC-ONLY (F3 shape) |
| FindingSkipListStaleGetTest | java.util.concurrent.ConcurrentSkipListMap | custom scenario: put on existing keys, get | not run | PASS | FAIL | BUG-JMM-WEAK candidate (F1) |
| FindingSkipListFreshNodeTest | java.util.concurrent.ConcurrentSkipListMap | custom scenario: put, remove, get | not run | PASS | FAIL | JMM-SPEC-ONLY (F3) |
| FindingSkipListStaleGetOneSidedTest | java.util.concurrent.ConcurrentSkipListMap | custom scenario: put, remove, get | not run | not run | not run | compiled, not run (budget) |
| FindingSkipListLowerKeyTest | java.util.concurrent.ConcurrentSkipListMap | custom scenario, 4 threads: lowerKey, remove, get | not run | not run | PASS (121 s; cap 30 000 executions) | NO-FINDING, inconclusive (Notes, JDK-8392079) |
| SkipListLowerKeyLitmusTest | java.util.concurrent.ConcurrentSkipListMap | litmus form of the same scenario | — | PASS (cap hit: `exhausted=false`, 29 913 executions) | not run | NO-FINDING, inconclusive (Notes, JDK-8392079) |
| HashMapTest | java.util.concurrent.ConcurrentHashMap | put, putIfAbsent, get, remove (random) | not run | not run | PASS | NO-FINDING |
| FindingHashMapStaleBinTest | java.util.concurrent.ConcurrentHashMap | custom scenario: put, remove, get | not run | PASS | FAIL | JMM-SPEC-ONLY (F4) |
| LinkedDequeTest | java.util.concurrent.ConcurrentLinkedDeque | addFirst, addLast, pollFirst, pollLast (random) | not run | not run | PASS | NO-FINDING |
| FindingDequePollFirstTest | java.util.concurrent.ConcurrentLinkedDeque | custom scenario: addLast, addFirst, pollFirst, peekLast | FAIL | FAIL | FAIL | BUG-SC (F2, known: JDK-8256833) |
| FindingLongAdderLostAddTest | java.util.concurrent.atomic.LongAdder | custom scenario: add ×4, sum in the post part | not run | PASS | FAIL | JMM-SPEC-ONLY (F5) |

A `PASS` of a random class means "no failure in 8 × at most 1000 executions"; the logs carry no statistics,
so it is not known whether the scenarios were exhausted.

herd7 verdicts for the distilled shapes (`herd/`, output in `out/logs/herd.txt`):

| Litmus | Model | Verdict |
|---|---|---|
| CslmSbCasPlain.java.litmus (F1) | JAM21 | Sometimes |
| CslmSbOneSided.java.litmus (F1, one replacing thread) | JAM21 | Sometimes |
| CslmSbInsertBothSides.java.litmus (both CASes followed by volatile reads) | JAM21 | Never |
| CslmSbCasPlain-llsc.litmus (F1, CAS = LDAXR/STLXR) | Arm (aarch64.cat) | Sometimes |
| CslmSbCasPlain-casal.litmus (F1, CAS = CASAL) | Arm | Never |
| CslmSbOneSided-llsc.litmus | Arm | Sometimes |
| CslmSbBothLdar-llsc.litmus | Arm | Never |
| CslmSbCasPlainPower.ppc-litmus (F1, lwarx/stwcx. + isync, lwsync, lwz) | POWER (`herd7 -model ppc.cat`, run directly) | Sometimes |
| CslmFreshNodeDefault.java.litmus (F3) | JAM21 | Sometimes |
| CslmFreshNodeDefaultFenceAfter.java.litmus (fence after the pointer read) | JAM21 | Never |
| CslmFreshNodeDefault-llsc.litmus (F3, dependent load) | Arm | Never |
| CslmCtorWriteVsCas.java.litmus (constructor write vs later CAS; shape not observed in a run) | JAM21 | Never |
| ChmBinRemoveVsValWrite.java.litmus (F4) | JAM21 | Never |
| ChmBinRemoveVsValWrite{NoCounter,TableOnly,CounterOnly}.java.litmus (F4 without some of the volatile accesses) | JAM21 | Sometimes |
| ChmBinRemoveVsValWrite-llsc.litmus (F4) | Arm | Never |
| StripedCellLostAdd.java.litmus (F5) | JAM21 | Never |
| StripedCellPublication-arm.litmus (F5) | Arm | Never |

## Findings
All entries are *candidates* of a scouting pass; each states what is verified and what is not.

### F1. `ConcurrentSkipListMap`: two threads each replace a value and then read the other key; both reads miss the other thread's completed replacement — BUG-JMM-WEAK (candidate)
- Test: `tests/FindingSkipListStaleGetTest.kt`;
  logs: `out/logs/FindingSkipListStaleGetTest.jmm.log` (FAIL), `out/logs/FindingSkipListStaleGetTest.sc.log` (PASS); `classic` not run.
- Scenario and observed results:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1, 1): null | |
  | put(2, 2): null | |
  | put(1, 10): 1 | put(2, 20): 2 |
  | get(2): 2 | get(1): 1 |

  Each `get` follows the same thread's `put`, so in every sequential order one of the two reads comes after both
  replacements and has to return 20 or 10. The history is not even sequentially consistent.
  All nodes are created in the initial part, so no thread reads a node whose publication it did not see.
- Explanation (store buffering; the stores are volatile-mode CASes, the loads are plain):
  - `put` on an existing key replaces the value with `VAL.compareAndSet(n, v, value)` (`ConcurrentSkipListMap.java:649`)
    on the plain field `Node.val` (362) and returns at line 650; no shared access follows.
  - `get` is `doGet`: `VarHandle.acquireFence()` (539), then plain reads only:
    `head` (544), `q.right` (546), `b.next` (565), `n.val` (568).
  - Graph: `T0:130 Write Volatile Node#7.val write=10` (line 649), `T0:135 Fence Acquire`,
    `T0:157 Read Plain Node#12.val read=2` (line 568) with `rf: T0:86`, the constructor write of the initial part,
    although `T1:32 Write Volatile Node#12.val write=20` exists;
    symmetrically `T1:53 Read Plain Node#7.val read=1`, `rf: T0:34`, although T0:130 wrote 10.
    The happens-before frontier of every T1 event ends at the fork (`T0:105`), that of every T0 event contains no T1 event.
  - A plain read creates no happens-before edge, and an acquire fence in front of the reads orders only earlier *loads*,
    so nothing orders a thread's own CAS store before its later plain loads.
  - Affected operations are those that end with the value CAS:
    `put` on an existing key (649), `replace` (1820, 1842), `computeIfPresent`/`compute`/`merge` when they replace (1489, 1526, 1563),
    `replaceAll` (3044).
    Inserts and removes end with `addCount` → `LongAdder.add`, whose volatile reads of `cells` and `base` (`LongAdder.java:87`)
    close the window (JAM21 and Arm: Never when both threads have them); one replacing thread is enough
    (`CslmSbOneSided`: JAM21 Sometimes, Arm LL/SC Sometimes).
- Contract: the Javadoc promises "Insertion, removal, update, and access operations safely execute concurrently by multiple
  threads" and, through `ConcurrentMap`, a happens-before edge from placing an object to its later access — neither is broken
  by this outcome, and linearizability is not promised explicitly.
  The class comment claims more (`ConcurrentSkipListMap.java:269-271`):
  "This class provides concurrent-reader-style memory consistency, ensuring that read-only methods report status and/or values
  no staler than those holding at method entry."
  The execution contradicts that: if `get(2)` of thread 1 is not staler than its entry, `put(2, 20)` took effect after
  `put(1, 10)` had returned, and then `get(1)` of thread 2, entered after `put(2, 20)` returned, must not return 1.
- Hardware (no run; herd models only):
  - x86: not possible, the CAS is `lock cmpxchg`, a full barrier; jcstress was not run (scout mode) and would not reproduce it.
  - AArch64, C2 code shapes from `herd/hotspot/aarch64.ad` (CAS without trailing `DMB`; `load_fence` at 8539-8548 is
    `membar(LoadLoad|LoadStore)`, i.e. `DMB ISHLD` by `assembler_aarch64.hpp:1089-1099` of jdk17u-dev):
    allowed with LDAXR/STLXR (cores without LSE or `-XX:-UseLSE`), forbidden with CASAL.
  - POWER, shapes from `herd/hotspot/ppc.ad` (`compareAndSwapP`: `cmpxchgd` + `isync`; `LoadFence` → `acquire()`, an `lwsync`
    by `macroAssembler_ppc.inline.hpp:79-87` of jdk17u-dev): allowed.
  - Caveat read from `g1BarrierSetC2.cpp:460-472` of openjdk/jdk17u-dev: G1's post barrier inserts a `MemBarVolatile`
    after a reference store that crosses regions into a non-young card, i.e. a full barrier after the CAS for old-generation nodes.
- Upstream: `doGet` and `doPut` are identical in openjdk/jdk master; no pull request on this was found on GitHub
  (searches "ConcurrentSkipListMap acquireFence", "ConcurrentSkipListMap stale"); JBS was not searched (not reachable under the network rule).
- Verified: `jmm` FAIL and `sc` PASS on the minimized scenario; the execution explained from source lines and access modes;
  JAM21, Arm and POWER verdicts by herd.
  Not verified: `classic`; any hardware run; the code C2 really emits for these methods on such machines;
  whether the maintainers count this consistency as part of the contract (if not: BY-DESIGN).
- Confidence: high that JLS §17.4, JAM21, and the Arm (LL/SC) and POWER models allow the outcome;
  low to medium that a real machine shows it. An ARMv8.0 or POWER jcstress run would raise it.

### F2. `ConcurrentLinkedDeque.pollFirst()` removes an element that is no longer the first — BUG-SC (known upstream: JDK-8256833)
- Test: `tests/FindingDequePollFirstTest.kt`;
  logs: `out/logs/FindingDequePollFirstTest.{jmm,sc,classic}.log` (all FAIL).
- Scenario and observed results:

  | Thread 1 | Thread 2 |
  |---|---|
  | addLast(1): void | |
  | pollFirst(): 1 | addFirst(2): void |
  | | peekLast(): 1 |

  `pollFirst(): 1` puts `pollFirst` before `addFirst(2)`, after which `peekLast()` has to return 2.
- Explanation (plain interleaving, from the `classic` trace):
  `pollFirst` reads `p.item ➜ 1` (`ConcurrentLinkedDeque.java:917`), rechecks `first.prev ➜ null` (919, commented
  "recheck for linearizability"), is preempted; `addFirst(2)` links a new first node and `peekLast()` returns 1;
  then `p.item.compareAndSet(1, null): true` (920) removes the element that is now second.
  The recheck and the CAS are not atomic. All accesses involved are volatile.
- Contract: `Deque.pollFirst`: "Retrieves and removes the first element of this deque";
  class comment (236-239): "We believe (without full proof) that all single-element Deque operations that operate directly
  at the two ends of the Deque (e.g., addFirst, peekLast, pollLast) are linearizable".
- Hardware: not a memory-model effect; any JVM.
- Upstream: known. JDK-8256833 was filed in November 2020 after a concurrency-interest report by Nikita Koval
  (checked in `kabutz/concurrency-interest-archive`, `archive/2020-11.txt`); it is the example of Lincheck's README.
  `ConcurrentLinkedDeque.java` of openjdk/jdk master is byte-identical to the JDK 17 source (last change 2018-04), so it is unfixed.
- Verified: `classic`, `sc` and `jmm` FAIL with the same results; interleaving read from the `classic` trace; source lines; upstream status.
  Not verified: the text of the JBS issue itself (JBS is not reachable under the network rule).
- Confidence: high.
- The random class `LinkedDequeTest` leaves `peekFirst`/`peekLast` out so that this failure cannot hide a relaxed-only one: `jmm` PASS.

### F3. `ConcurrentSkipListMap`: a traversal reads the default `val` of a node being inserted and unlinks the live node — JMM-SPEC-ONLY
- Tests: `tests/FindingSkipListFreshNodeTest.kt`, logs `out/logs/FindingSkipListFreshNodeTest.jmm.log` (FAIL), `.sc.log` (PASS);
  the random class `tests/SkipListMapTest.kt` fails `jmm` in the same way (`out/logs/SkipListMapTest.jmm.log`), `sc` PASS (8 scenarios, 23 s).
  `classic` not run for either.
- Scenarios and observed results:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 2): null | remove(1): null |
  | get(2): null (post part) | |

  | Thread 1 | Thread 2 |
  |---|---|
  | putIfAbsent(3, -4): null | put(1, -3): null |
  | put(3, -5): null (post part) | |

  A key inserted successfully and never removed is absent afterwards.
- Explanation (publication by a volatile CAS, consumption by plain reads):
  the inserter writes `this.val = value` in the constructor (plain, `ConcurrentSkipListMap.java:366`) and publishes the node with
  `NEXT.compareAndSet(b, n, p)` (653).
  The remover reads `b.next` in plain mode (768; `T1:17 … read=Node#7`, `rf: T0:40`), the final `n.key` (770) correctly,
  and `n.val` in plain mode (772): `T1:21 Read Plain Node#7.val read=null`, `rf: T0:33`, and `T0:33` is `Alloc Node#7` — the default value.
  It then takes the node for a deleted one: `unlinkNode(b, n)` (773) appends a marker (422) and CASes the predecessor past the node (428).
  In the random scenario the same happens in `doPut` (635, 642, 643).
  The plain read of `b.next` gives no happens-before edge to the constructor write, and the acquire fence is at method entry
  (467), before the read of the reference.
- Contract: the result violates the map semantics, but the class comment documents the design decision this rests on (271-290):
  "ensuring that linked objects are transitively acquired via dependent reads (normally once) …
  (Note that the memory semantics of a reference dependently read in plain mode exactly once are equivalent to those for atomic opaque mode.)"
  That is a property of the processors and of HotSpot, not of JLS §17.4.
- Hardware: not possible. The second load takes its address from the first; the Arm model forbids the outcome
  (`CslmFreshNodeDefault-llsc.litmus`: Never), x86 trivially.
  JAM21 has no dependency ordering and agrees with the checker (`CslmFreshNodeDefault.java.litmus`: Sometimes;
  Never when the fence follows the pointer read) — so, unlike the GUIDE's definition of this class, JAM21 allows it and only hardware forbids it.
- Upstream: `doPut`, `doRemove`, `unlinkNode`, `findPredecessor` are identical in master; not a defect report candidate.
  Lincheck's own `SkipListPublicationTests.CasFenceBeforeRead` documents the same outcome for the distilled pattern.
- Verified: `jmm` FAIL / `sc` PASS (minimized and random); graph explained from source; JAM21 and Arm verdicts.
  Not verified: `classic`.
- Confidence: high that it is a model-only outcome.
  It matters for triage: any library built on `ConcurrentSkipListMap`/`ConcurrentSkipListSet` inherits this `jmm` failure.

### F4. `ConcurrentHashMap`: remove of a bin head and a value replacement in another bin do not see each other — JMM-SPEC-ONLY
- Test: `tests/FindingHashMapStaleBinTest.kt`;
  logs: `out/logs/FindingHashMapStaleBinTest.jmm.log` (FAIL), `.sc.log` (PASS); `classic` not run.
  The random class `HashMapTest` passes `jmm` (it cannot generate two initial puts).
- Scenario and observed results:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1, 1): null | |
  | put(2, 2): null | |
  | remove(1): 1 | put(2, 5): 2 |
  | get(2): 2 | get(1): 1 |

- Explanation (store buffering between a release store and an acquire load):
  `remove(1)` clears the bin with `setTabAt(tab, i, e.next)` (`ConcurrentHashMap.java:1140` → `putReferenceRelease`, 769:
  `T0:142 Write Release Node[]#4[1] write=null`), leaves the monitor, CASes `baseCount` (2327), and `get(2)` reads
  `table` (937, volatile), the slot (938 → `getReferenceAcquire`, 760) and `e.val` (941, volatile): `T0:174 … read=2`, `rf: T0:76`, the initial value.
  `put(2, 5)` writes `e.val = value` (1042, volatile, `T1:33`) and does not touch the counter; its `get(1)` reads the slot in acquire mode:
  `T1:48 Read Acquire Node[]#4[1] read=Node#5`, `rf: T0:45`, the initial CAS, not the release store T0:142.
  The checker orders volatile accesses only among themselves, so the release store and the acquire load stay unordered.
- Contract: "Retrievals reflect the results of the most recently completed update operations holding upon their onset"
  (`ConcurrentHashMap.java:87-89`) — violated by the outcome.
- Hardware / model: not possible on x86 (the `baseCount` CAS is a locked instruction, the volatile store has a trailing barrier).
  JAM21 forbids the faithful shape (`ChmBinRemoveVsValWrite.java.litmus`: Never; the CAS of `baseCount` after the release store
  together with the volatile reads of `table` orders it — drop either and JAM21 says Sometimes); the Arm model forbids it too
  (`ChmBinRemoveVsValWrite-llsc.litmus`: Never; the monitor exit is left out of both litmus tests).
- Upstream: not applicable.
- Verified: `jmm` FAIL / `sc` PASS; graph explained from source; JAM21 and Arm verdicts. Not verified: `classic`.
- Confidence: high that it is a checker-versus-JAM21 difference, not a bug.
  It matters for triage: libraries built on `ConcurrentHashMap` can inherit this `jmm` failure.

### F5. `LongAdder`: an add is lost when it meets a `Cell` another thread has just attached — JMM-SPEC-ONLY
- Test: `tests/FindingLongAdderLostAddTest.kt`;
  logs: `out/logs/FindingLongAdderLostAddTest.jmm.log` (FAIL), `.sc.log` (PASS); `classic` not run.
- Scenario and observed results:

  | Thread 1 | Thread 2 |
  |---|---|
  | add(1): void | add(4): void |
  | add(2): void | add(8): void [1,1] |
  | sum(): 7 (post part) | |

  15 is expected; the 8 is lost.
- Explanation (publication through a plain array slot):
  thread 1 creates `new Cell(2)` — `T0:31 Write Volatile Cell#5.value write=2` (`Striped64.java:126`) — takes the `cellsBusy`
  spin lock and stores it with `rs[j] = r` (248, `T0:43 Write Plain Cell[]#4[0]`).
  Thread 2 reads the slot without the lock (`LongAdder.java:91`, line 90 in the graph: `T1:39 Read Plain Cell[]#4[0] read=Cell#5`, `rf: T0:43`),
  reads `c.value` (volatile, `T1:41 … read=0`, `rf: T0:30` = `Alloc Cell#5`, the default) and succeeds with
  `weakCompareAndSetRelease(0, 8)` (`Striped64.java:128`, `T1:45-46`), also reading the default.
  The post-part `sum()` reads `Cell#5.value = 2` (`rf: T0:31`): the checker places the constructor's volatile write after the CAS
  of a thread that could only reach the object through a later store of the constructing thread.
- Contract: `sum()`: "invocation in the absence of concurrent updates returns an accurate result" — violated by the outcome.
- Hardware / model: not possible. JAM21: Never (`StripedCellLostAdd.java.litmus`; a read-from edge of any mode is in its visibility order).
  Arm: the reader cannot even see the default value (`StripedCellPublication-arm.litmus`: Never — the volatile read of `cellsBusy`
  between the constructor and the slot store, and the dependent load on the reader side). x86 trivially.
- Upstream: not applicable.
- Verified: `jmm` FAIL / `sc` PASS; graph explained from source; JAM21 and Arm verdicts. Not verified: `classic`.
- Confidence: high that it is model-only (the same family as the relayed-visibility shape of GUIDE §5, with two threads).
  `ConcurrentHashMap.fullAddCount` attaches its `CounterCell`s in the same way (not run; `size()` is out of scope).
  It matters for triage: libraries using `LongAdder` can inherit this `jmm` failure.

## Tool gaps and limitations met
- `hunt-run-class` treats a `jmm` PASS as final. Under an execution cap that inference does not hold: the capped part of the
  (larger) relaxed execution space need not contain the SC executions.
  `FindingSkipListLowerKeyTest`: `jmm` PASS after 121 s with a cap of 30 000 executions, so `sc` and `classic` never started.
- Coverage under a cap: 29 913 SC executions of the 4-thread, 5-operation litmus (`SkipListLowerKeyLitmusTest`, `exhausted=false`)
  produced only `lowerKey(3)=2` and `lowerKey(3)=null`; `lowerKey(3)=1`, which is also a legal outcome
  (`remove(2)`, `lowerKey(3)`, `remove(1)`), never appeared. A capped PASS therefore says little,
  and a PASS log of a Lincheck-style test has no statistics at all (known).
- Model difference, checker and JAM21 versus hardware: a field read through a reference obtained by a plain read may return
  the default value (F3); neither model has dependency ordering.
- Model difference, checker versus JAM21: a release store before a volatile access and an acquire load after one stay unordered
  across threads (F4); JAM21's push order forbids the outcome.
- Model difference, checker versus JAM21: a CAS may read the default value of a volatile field of an object reached through
  a racy plain array slot, and the constructor's write is then ordered after the CAS (F5).
- No checker API gap was met: `VarHandle` field CAS and `acquireFence`, `Unsafe.getReferenceAcquire`/`putReferenceRelease` on arrays,
  `weakCompareAndSetRelease`, `synchronized`, and the deterministic `ThreadLocalRandom.nextSecondarySeed`/`Striped64.getProbe`
  all worked, with JDK line numbers in the graphs.

## Notes
- The 12 `hunt-*` calls: `hunt-compile` (9 files); `hunt-run-class` for FindingSkipListStaleGetTest, FindingSkipListFreshNodeTest,
  FindingHashMapStaleBinTest, FindingLongAdderLostAddTest, FindingDequePollFirstTest, HashMapTest, SkipListMapTest, LinkedDequeTest;
  `hunt-compile` (11 files); `hunt-run-class FindingSkipListLowerKeyTest`; `hunt-run SkipListLowerKeyLitmusTest sc 240`.
  Queue waits were between seconds and three minutes. No run was repeated.
- Deviation from the rules: `java -version` was run once directly, outside the `hunt-*` scripts, to record the JDK build.
  `herd7 -model ppc.cat` was run directly for the POWER litmus (not a JVM; `hunt-herd` covers only JAM21 and Arm).
- JDK-8392079 "ConcurrentSkipListMap.lowerKey() has non-linearizable outcomes" was fixed in openjdk/jdk master on 2026-09-22
  (commit aa55bf640c, PR 32793: `findNear` and `findLast` now retry when the predecessor they are about to return has a null `val`).
  The fix is in neither the tested JDK nor in jdk17u-dev/jdk21u-dev master (fetched today).
  Not reproduced here. My reading of the unfixed code (`ConcurrentSkipListMap.java:1025-1027`, `1960-1963`), unconfirmed by any run:
  keys 1 and 2; `lowerKey(3)` holds `b = node(1)`; `remove(1)` nulls `node(1).val` (780) and has not yet appended its marker;
  `remove(2)` nulls `node(2).val` and unlinks it from `node(1)` (428); `lowerKey(3)` reads `node(1).next == null` and returns 1.
  With results alone this needs a fourth thread that pins the removal order (`get(1): null` then `get(2): 2`), hence the 4-thread tests.
  Outcome: `FindingSkipListLowerKeyTest` `jmm` PASS after 121 s (cap 30 000 executions; the log does not say whether it was reached),
  `sc`/`classic` not run; `SkipListLowerKeyLitmusTest.sc` stopped at its cap of 30 000 without the violating execution (see Tool gaps).
  `lowerKey`, `floorKey` and `lastKey` are therefore untested, not cleared.
- `FindingSkipListStaleGetOneSidedTest` (F1 with a `remove` in the second thread) is compiled but was not run; its shape is
  covered by herd only.
- The custom skip-list scenarios contain no index nodes (only `Index#4`, the head, appears in the graphs).
- `upstream/` holds the files fetched read-only from GitHub for the comparisons (openjdk/jdk master and jdk17u-dev/jdk21u-dev sources).
- The header comments of `tests/FindingSkipListLowerKeyTest.kt` and `tests/SkipListLowerKeyLitmusTest.kt` were corrected after
  their runs ("not reproduced"); the code is what was compiled and run.
- WRONG-TEST: none. No class failed to load, no run timed out.
