# eclipse-collections/eclipse-collections — org.eclipse.collections:eclipse-collections:13.0.0

Scout pass (12 of 12 `hunt-*` calls: 1 fetch, 2 compiles, 8 `hunt-run-class`, 1 `hunt-run`), JDK 17.
Every entry under "Findings" is a *candidate* with a provisional classification; no jcstress, no re-runs.

## Scope
Four structures.

- `impl.map.mutable.ConcurrentHashMap` — the library's own lock-free map with incremental resize
  (buckets in an `AtomicReferenceArray`, immutable entries, CAS on the bucket head). Everything is
  volatile/CAS except one plain, lazily allocated field (`partitionedSize`).
- `impl.map.mutable.ConcurrentHashMapUnsafe` — the same algorithm over `Object[]` and `sun.misc.Unsafe`;
  its `size()` sums the per-thread counters with plain array reads: a place where a relaxed-memory execution
  can differ from every interleaving and that is small enough to model-check
  (the diagnostic `countEntries()`, lines 466-484, reads the table plainly as well — not tested).
- `impl.bag.mutable.MultiReaderHashBag` — `ReentrantReadWriteLock` wrapper; chosen because a source scan of
  the lock-based wrappers ("which methods touch the delegate without taking the lock") flagged `trimToSize()`.
- `impl.stack.mutable.SynchronizedStack` — flagged by the same scan (`getLast()`) and by a second one
  ("which API default methods that call `this` several times does a wrapper not override": `minOptional()`
  and its siblings). It is the only synchronized wrapper of an object `RichIterable` that implements its
  interface directly instead of extending `AbstractSynchronizedRichIterable`.

Left out: `size()`/`isEmpty()`/`clear()`/`containsValue()`/iterators of the two maps in the linearizability
tests (aggregate operations, nothing promised); `MultiReaderFastList` and `MultiReaderUnifiedSet` (same base
class; the scan found no mutator outside the write lock and, apart from `writeExternal`/`readExternal`,
no method that touches the delegate without a lock); `ConcurrentMutableHashMap` (deprecated wrapper of the
JDK map); `SynchronizedPut*Multimap` ("optimized for parallel writes, but is not protected for concurrent
reads"); the other `Synchronized*` wrappers (the two scans, both name-based heuristics, found nothing else;
not tested); primitive wrappers (generated, not scanned for the default-method pattern);
parallel iterables (thread pools).

## Results
`EcConcurrentHashMapTest` and `EcConcurrentHashMapUnsafeTest`: custom resize scenarios plus 8 random
scenarios, 2 threads × 2 operations, 1 before, 1 after, up to 1000 executions each.
All other classes: one or two custom scenarios, `iterations(0)`.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| EcConcurrentHashMapTest | org.eclipse.collections.impl.map.mutable.ConcurrentHashMap | put, get, remove, putIfAbsent, replace, getIfAbsentPut (1 bucket initially, keys 1..3: resizes) | not run | not run | PASS | NO-FINDING |
| EcConcurrentHashMapUnsafeTest | org.eclipse.collections.impl.map.mutable.ConcurrentHashMapUnsafe | same | not run | not run | PASS | NO-FINDING |
| EcConcurrentHashMapUnsafeSizeTest | org.eclipse.collections.impl.map.mutable.ConcurrentHashMapUnsafe | put ‖ put ‖ size, size (4096 buckets) | not run | PASS | FAIL | BY-DESIGN, provisional (F5) |
| FindingMultiReaderHashBagTrimToSizeTest | org.eclipse.collections.impl.bag.mutable.MultiReaderHashBag | trimToSize ‖ occurrencesOf | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingMultiReaderHashBagTrimVsAddTest | org.eclipse.collections.impl.bag.mutable.MultiReaderHashBag | trimToSize ‖ add, then occurrencesOf, sizeDistinct | FAIL (hang report: checker artifact, see Tool gaps) | FAIL | FAIL | BUG-SC (F1) |
| FindingSynchronizedStackMinOptionalTest | org.eclipse.collections.impl.stack.mutable.SynchronizedStack | minOptional ‖ pop | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingConcurrentHashMapToStringTest | org.eclipse.collections.impl.map.mutable.ConcurrentHashMap | toString ‖ remove | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingSynchronizedStackGetLastTest | org.eclipse.collections.impl.stack.mutable.SynchronizedStack | getLast ‖ pop | FAIL | FAIL | FAIL | BUG-SC (F4), fixed upstream after 13.0.0 |
| EcConcurrentHashMapPartitionedSizeTest | org.eclipse.collections.impl.map.mutable.ConcurrentHashMap | put (resize 2048 → 4096 buckets) ‖ size | PASS | not run | not run | not exercised under sc/jmm (Notes, N1) |

## Findings

### F1. `MultiReaderHashBag.trimToSize()` rehashes the bag without the write lock — BUG-SC (candidate)
- Tests: `tests/FindingMultiReaderHashBagTrimToSizeTest.kt` (reader side),
  `tests/FindingMultiReaderHashBagTrimVsAddTest.kt` (writer side);
  logs: `out/logs/FindingMultiReaderHashBagTrimToSizeTest.{classic,sc,jmm}.log`,
  `out/logs/FindingMultiReaderHashBagTrimVsAddTest.{classic,sc,jmm}.log`.
- Scenarios and results.
  Reader side (classic, sc and jmm report the same table):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(1): true | |
  | trimToSize(): void | occurrencesOf(1): 0 |

  Writer side (sc and jmm), the last three operations run after both threads have finished:

  | Thread 1 | Thread 2 |
  |---|---|
  | add(1): true | |
  | trimToSize(): void | add(2): true |
  | occurrencesOf(1): 1 | |
  | occurrencesOf(2): 1 | |
  | sizeDistinct(): 1 | |

- Explanation: `trimToSize()` (`MultiReaderHashBag.java:130-133`) is just `this.delegate.trimToSize();` —
  no `lockWrapper.acquireWriteLock()`, unlike every other mutator of the class (e.g. `addOccurrences`,
  lines 201-203).
  It reaches `ObjectIntHashMap.trimToSize()` (`ObjectIntHashMap.java:1212`) and `rehash` (1245-1261):
  `allocateTable` replaces `keys` and `values` by empty arrays (1338-1339), `occupiedWithData` is reset (1251),
  and the old entries are re-inserted through `addKeyValueAtIndex` (key store 581, value store 582,
  `++this.occupiedWithData` 583). All of these are plain accesses.
  A reader holding the read lock (`occurrencesOf`, `MultiReaderHashBag.java:228-234` →
  `ObjectIntHashMap.getIfAbsent`, 687-695) reads the table in the middle: in the classic trace it sees the
  freshly allocated empty table; in the sc and jmm graphs it sees the key already re-inserted and
  `values[1]` still 0 (`rf:` the allocation of the new `int[]`).
  A writer holding the write lock (`add` → `updateValue` → `addKeyValueAtIndex`) increments
  `occupiedWithData` while the rehash resets and increments it. sc graph: `add(2)` reads 0 from the rehash's
  reset (`rf: T0:175`) and its write of 1 lands after the rehash's own increment
  (`… → T0:175 (0) → T0:217 (1) → T1:61 (1)`): a lost update that stays, because `sizeDistinct()` returns
  `occupiedWithData` (line 268).
  The jmm run prints the same table through a different execution that does not count as evidence: there
  `add(2)` reads the rehash's final 1 and writes 2, and the later `sizeDistinct()` still reads the 1 —
  a read of a plain write that another thread had read and overwritten (see Tool gaps).
  The same counter decides when the table grows (line 584) and `probe()` (1264-1306) ends only at an empty
  slot, so an under-counted table can fill up and make a later lookup of an absent element spin — by reading,
  not run.
- Contract: class Javadoc, "MultiReaderHashBag provides a thread-safe wrapper around a HashBag, using a
  ReentrantReadWriteLock." The method's Javadoc ("Rehashes every element in the set into a new backing table
  of the smallest possible size and eliminating removed sentinels. @since 12.0") has no caveat.
- Hardware: plain interleaving, no memory-model ingredient; not run (scout mode).
- Upstream: the method came with 12.0 (issue #1393, PR #1404, commit `cee3aadcd3`, 2023-01-12); it is
  unchanged on `master` (read 2026-11-18); no issue or PR about the missing lock found
  (searched "trimToSize", "MultiReaderHashBag").
- Confidence: high.
- Verified: all three checkers fail the reader scenario with the same result; sc fails the writer scenario
  with an execution that is a plain interleaving; both explained from the source lines and the traces;
  contract quoted; upstream checked.
  Not verified: the classic verdict of the writer scenario (its "hung" report is a checker artifact);
  the jmm verdict of the writer scenario as independent evidence (see above); the infinite-loop consequence.

### F2. `SynchronizedStack.minOptional()` throws `NoSuchElementException`: inherited default, two critical sections — BUG-SC (candidate)
- Test: `tests/FindingSynchronizedStackMinOptionalTest.kt`,
  logs: `out/logs/FindingSynchronizedStackMinOptionalTest.{classic,sc,jmm}.log`.
- Scenario and results (same table in all three):

  | Thread 1 | Thread 2 |
  |---|---|
  | push(1): void | |
  | minOptional(): NoSuchElementException | pop(): 1 |

- Explanation: `SynchronizedStack` implements `MutableStack` directly and does not override `minOptional()`,
  `maxOptional()` (with and without comparator), `minByOptional()`, `maxByOptional()`.
  It inherits the default of `RichIterable` (eclipse-collections-api, `RichIterable.java:753-760`):
  `if (this.isEmpty()) return Optional.empty(); return Optional.of(this.min());`.
  `isEmpty()` (`SynchronizedStack.java:647-653`) and `min()` (1148-1154) take and release the lock one after
  the other. Classic trace: MONITORENTER, `delegate.isEmpty(): false`, MONITOREXIT, switch, `pop()`,
  MONITORENTER, `delegate.min()` throws (`MinProcedure.getResult`, `MinProcedure.java:34`, via
  `AbstractRichIterable.min` 333 and `ArrayStack.min` 836). There is no data race, only a check-then-act
  across two critical sections.
  The other synchronized wrappers and the MultiReader classes override these methods with one critical section
  (`AbstractSynchronizedRichIterable.java:1131-1137`, `AbstractMultiReaderMutableCollection.java:621-627`).
  Same shape by reading, not run: `toImmutableSortedList()` (default → `ImmutableListFactoryImpl.withAllSorted`,
  `ImmutableListFactoryImpl.java:265-278`: `isEmpty()`, `size() == 1`, `getOnly()`, `toArray()` in turn).
- Contract: `RichIterable.minOptional()`: "Returns the minimum element out of this container based on the
  natural order as an Optional. If the container is empty {@link Optional#empty()} is returned." (documented
  exceptions: `ClassCastException`, `NullPointerException`). Class Javadoc: "A synchronized view of a
  MutableStack." Reference guide (`docs/2-Collection_Containers.adoc`, "Synchronized collections"):
  "a modifiable but thread-safe view that holds a lock when a method is called and releases the lock upon
  completion."
- Hardware: plain interleaving; not run.
- Upstream: `SynchronizedStack` on `master` still has no override (read 2026-11-18); nothing found for
  "minOptional SynchronizedStack". PR #1980 (F4) touched the same class for `getLast()` only.
- Confidence: high.
- Verified: classic, sc and jmm fail with the same result; explained from source and trace; contract quoted;
  upstream checked. Not verified: the sibling methods.

### F3. `ConcurrentHashMap.toString()` throws `NoSuchElementException` when the map is emptied (or first filled) concurrently — BUG-SC (candidate)
- Test: `tests/FindingConcurrentHashMapToStringTest.kt`,
  logs: `out/logs/FindingConcurrentHashMapToStringTest.{classic,sc,jmm}.log`.
- Scenario and results (same table in all three):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1, 1): null | |
  | mapToString(): NoSuchElementException | remove(1): 1 |

- Explanation: `toString()` (`ConcurrentHashMap.java:1380-1404`) returns `"{}"` if `isEmpty()` (1382;
  `size() == 0`, a volatile read of the `size` counter, 635-652), otherwise creates the entry iterator and
  calls `iterator.next()` (1392) before any `hasNext()`.
  `remove()` unlinks the entry with a CAS on the bucket (1130) and decrements the counter afterwards
  (`addToSize(-1)`, 1132). Classic trace: thread 2 has done the bucket CAS and read `size == 1`; thread 1 sees
  a non-empty map, its iterator finds nothing, `HashIterator.nextEntry()` throws (1545); then thread 2 CASes
  `size` to 0. All accesses involved are volatile or CAS: an atomicity bug, nothing memory-model specific.
  The mirror image is the test's second scenario, which was not reached: `put()` counts the entry
  (`addToSize(1)`, 799) before it links it (CAS, 800).
  `ConcurrentHashMapUnsafe.toString()` (`ConcurrentHashMapUnsafe.java:1493-1517`) is the same code — not run.
- Contract: `ConcurrentMutableMap`: "A ConcurrentMutableMap provides an api which combines and supports both
  MutableMap and ConcurrentMap."; `java.util.concurrent.ConcurrentMap`: "A Map providing thread safety and
  atomicity guarantees." The class has no Javadoc of its own; nothing allows `toString()` to throw.
  With a single key its only sequential answers are `{1=1}` and `{}`.
- Hardware: plain interleaving; not run.
- Upstream: on `master` neither map class overrides `toString()` any more (both overrides were deleted by
  commit `14b44ac5ac` / PR #1960, "Fix Map.toString() for self-referential entries.", merged 2026-07-14);
  the inherited `AbstractMapIterable.toString()` iterates with `forEachKeyValue`, so the race is gone there.
  Not released: 13.0.0 (2025-07-29) is the latest release. No issue describing the exception found
  (searched "ConcurrentHashMap toString", "ConcurrentHashMap NoSuchElementException"); #1801
  (`values().stream().toArray()` not thread-safe) is a relative.
- Confidence: high.
- Verified: classic, sc and jmm fail with the same result and stack trace; explained from source; upstream
  checked. Not verified: the put-side scenario and the Unsafe twin.

### F4. `SynchronizedStack.getLast()` reads the delegate without the lock — BUG-SC (candidate), fixed upstream after 13.0.0
- Test: `tests/FindingSynchronizedStackGetLastTest.kt`,
  logs: `out/logs/FindingSynchronizedStackGetLastTest.{classic,sc,jmm}.log`.
- Scenario and results (same table in all three; the test maps `EmptyStackException` to -1):

  | Thread 1 | Thread 2 |
  |---|---|
  | push(1): void | |
  | getLast(): null | pop(): 1 |

- Explanation: `getLast()` (`SynchronizedStack.java:683-686`) is `return this.delegate.getLast();` without
  `synchronized (this.lock)`; its neighbours, e.g. `getFirst()` (665-671), hold the lock.
  `ArrayStack.getLast()` (`ArrayStack.java:320-324`) checks `FastList.size` for emptiness and then calls
  `FastList.getFirst()` (`FastList.java:520-523`: `this.isEmpty() ? null : this.items[0]`): plain reads of
  `size` (twice), `items` and `items[0]`. `pop()` runs `this.items[--this.size] = null` (`FastList.java:1154`)
  under the lock: plain writes. jmm graph: both `size` reads take 1 from the push, the slot read takes `null`
  from the pop. Classic trace: `checkEmptyStack()` passes, switch, `pop()`, `delegate.getFirst(): null`.
  The second scenario of the test (`getLast()` ‖ first `push`, not reached) relies on `FastList.add` writing
  `size` before the slot (line 1098; visible in the trace of the initial `push`).
- Contract: class Javadoc: "A synchronized view of a MutableStack. It is imperative that the user manually
  synchronize on the collection when iterating over it using the standard JDK iterator or JDK 5 for loop";
  reference guide as in F2. About the symptom: `ArrayStack.getLast()` never returns `null` for non-null
  elements (it throws `EmptyStackException` when empty), so `null` matches no sequential run of the class;
  the interface Javadoc of `OrderedIterable.getLast()` however says "If the iterable is empty, null is
  returned", so a caller could take this `null` for the documented empty answer. The defect is the unlocked read.
- Hardware: plain interleaving; not run.
- Upstream: known and fixed on `master` by PR #1980, "Fix SynchronizedStack.getLast() to hold the lock."
  (merged 2026-10-11); not in a release.
- Confidence: high (the upstream fix confirms it).
- Verified: classic, sc and jmm fail with the same result; explained from source and graph.

### F5. `ConcurrentHashMapUnsafe.size()` goes backwards while only insertions are in flight — relaxed memory only; BY-DESIGN, provisional (candidate)
- Test: `tests/EcConcurrentHashMapUnsafeSizeTest.kt`,
  logs: `out/logs/EcConcurrentHashMapUnsafeSizeTest.jmm.log` (FAIL), `….sc.log` (PASS); classic not run.
- Scenario and results (jmm):

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | put(1, 1): null | put(2, 2): null | size(): 2 |
  | | | size(): 1 |

- Explanation: from 4096 buckets on, the map counts its entries in `int[] partitionedSize`
  (`ConcurrentHashMapUnsafe.java:125`), one slot per thread-id hash. Writers update their slot with
  `UNSAFE.getIntVolatile` / `UNSAFE.compareAndSwapInt` (725-726) — volatile-mode accesses.
  `size()` (748-759) reads `this.size` (volatile, 750) and then sums the slots with **plain** array reads,
  `localSize += this.partitionedSize[i << 4];` (755).
  In the failing execution thread 3's first `size()` reads slot 96 = 1 from thread 2's CAS (`rf: T1:38`) and
  its second `size()` reads the same slot = 0 from the initial state (`rf: T-1:0`), while slot 80 is 1 both
  times: two plain reads of one location that disagree in the wrong order (read-read incoherence).
  Thread 3 performs no volatile read of anything the writers wrote, so nothing orders the CAS before either read.
  `sc` passes: in an interleaving the counters only grow.
- Model cross-check (herd7, no JVM slot): `herd/UnsafeSizeSlotReadTwice.java.litmus` (volatile write; two plain
  reads; `r1=1 ∧ r2=0`) is **Sometimes** under JAM21, so the access-mode model allows it too;
  `herd/UnsafeSizeSlotReadTwiceArm.litmus` (STLR ‖ LDR; LDR) is **Never** on AArch64: with the two loads
  emitted in program order no hardware shows it — it needs the JIT to reorder or merge the loads.
- Contract: none found that it violates. `ConcurrentHashMapUnsafe` has no Javadoc; `Map.size()` says
  "Returns the number of key-value mappings in this map"; nothing promises exact or monotonic sizes during
  concurrent updates. Hence BY-DESIGN, provisionally. For the lead's judgement: the twin `ConcurrentHashMap`
  reads the same counters with `AtomicIntegerArray.get` (`ConcurrentHashMap.java:642`) and cannot show this,
  and `getIntVolatile` is used 30 lines above — the plain read looks like an omission, not a decision.
- Hardware: not reproducible on x86; not run.
- Upstream: the line is unchanged on `master` (`ConcurrentHashMapUnsafe.java:757` there); no issue found
  ("partitionedSize", "ConcurrentHashMapUnsafe").
- Confidence: high that JLS §17.4 and JAM21 allow it and that SC forbids it; low that a current JVM shows it.
- Verified: jmm FAIL and sc PASS (one run each); explained from source and graph; herd cross-check.
  Not verified: classic (not run); hardware. The scenario depends on thread ids: a writer picks its slot from
  a hash of its thread id (`id & 7` for small ids), and 0 selects the volatile `size` field instead; two
  writer threads with consecutive ids make sure at least one uses a slot (in this run: slots 80 and 96).

## Tool gaps and limitations met
- **Classes left uninstrumented.** Every run prints
  `[WARN] Unable to transform org/eclipse/collections/api/RichIterable, proceeding without instrumentation`
  (`MethodTooLargeException: … RichIterable.$deserializeLambda$`); the bag tests print the same for
  `org/eclipse/collections/impl/bag/AbstractBag`. The synthetic lambda-deserialization method exceeds 64 KB
  once instrumented, so the whole class — including the default methods of `RichIterable` — runs untracked,
  under all three checkers. The findings above do not depend on tracked code in those classes (F2's default
  method only calls `isEmpty()` and `min()` of the instrumented `SynchronizedStack`), but a race located in
  such a class would be invisible.
- **Classic checker: false "The execution has hung".** `FindingMultiReaderHashBagTrimVsAddTest.classic.log`:
  `Injections.onMethodCall` (`Injections.java:817`) calls `kotlin.jvm.internal.Intrinsics.areEqual` on the
  receiver, i.e. the user's `equals()`; `MultiReaderHashBag.equals` (`MultiReaderHashBag.java:637`) takes the
  read lock and blocks for real, because the scheduler has parked the other thread inside its write-locked
  `add`. The event-structure checker (sc, jmm) completed the same scenario.
- **jmm report through an overwrite-after-read execution.** `FindingMultiReaderHashBagTrimVsAddTest.jmm.log`:
  the final `sizeDistinct()` reads `occupiedWithData = 1` from the trimming thread's write (`rf: T0:217`)
  although `add(2)` had read that very write and stored 2 (`T1:60 rf: T0:217`, `T1:61 write=2`) and both
  threads had been joined. JAM21 forbids this shape (`herd/TrimVsAddOverwriteAfterRead.java.litmus`: **Never**;
  it is the lead's M2, `repos/_model/herd/CorwPlain.java.litmus`). Harmless here because sc fails the same
  scenario with an ordinary interleaving, but the jmm log of that test must not be read as the explanation.
- **Size.** The scenario for N1 was not attempted under sc/jmm: an estimated 30 000 events per execution
  (a 2048-bucket transfer of 1536 entries), and it needs `loopBound` raised (from reading
  `BoundedLoopDetector`: a loop is reported as a livelock after 50 iterations by default — not observed in
  a run). Whether the event-structure checker can handle it is unmeasured.

## Notes
- **N1 — source-level observation, not confirmed by the tool.** `partitionedSize` is a plain, non-final field
  that `resize()` allocates lazily when the table reaches 4096 buckets (`ConcurrentHashMap.java:85`, 252-255;
  under `synchronized (oldTable)`, which readers do not take) and that is re-read after its null check:
  `addToSize` / `incrementPartitionedSize` (592, 612-613) and `size()` (638, 642). If the first read sees the
  new array and a later one sees `null` — the read-read incoherence of F5, on a field — `put`/`remove`/`size`
  throw `NullPointerException`; in the Unsafe twin the re-read feeds `UNSAFE.getIntVolatile(…, address)`
  (`ConcurrentHashMapUnsafe.java:725`). herd7: `herd/PartitionedSizeReadTwice.java.litmus` **Sometimes**
  (JAM21), `herd/PartitionedSizeReadTwiceArm.litmus` **Never** (AArch64), i.e. compiler reordering required.
  The smallest scenario through the public API is a 2048-bucket table with 1535 entries plus one colliding
  insert: `tests/EcConcurrentHashMapPartitionedSizeTest.kt`. Its `classic` run PASSes, which only validates the
  scenario (the test first checks, on a scratch map, that the insert allocates the field); `sc`/`jmm` not run.
- The linearizability tests use tables of 1–8 buckets, so the helper path of the resize (`reverseTransfer`,
  used only for tables larger than `QUEUE_INCREMENT` = 16 × highestOneBit(CPUs) buckets,
  `ConcurrentHashMap.java:1880`) was not exercised.
- By reading only: `writeExternal` of the three MultiReader classes serializes the delegate without the read
  lock (`MultiReaderFastList.java:760-763`, `MultiReaderUnifiedSet.java:427-430`, `MultiReaderHashBag.java:653-656`).
- No test had to be corrected after a run. Upstream facts were read with `gh api` / raw.githubusercontent.com
  on 2026-11-18 (GET only). The files quoted from outside the fetched sources jar are kept in `upstream/`:
  `api-13.0.0/` (`RichIterable`, `OrderedIterable`, `ConcurrentMutableMap` of eclipse-collections-api at tag
  13.0.0), `docs-13.0.0/` (reference guide chapter) and `master-2026-11-18/` (the five files read on `master`).
- Re-run a row with `bin/hunt-run-class repos/eclipse-collections <TestClass> 180`.
