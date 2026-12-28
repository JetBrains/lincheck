# JetBrains/xodus — org.jetbrains.xodus:xodus-utils:2.0.1

JDK 17. 2.0.1 is the newest release (GitHub tag `v2.0.1`, 2022-03-29); the master branch has the same code in every
line quoted below (checked with `raw.githubusercontent.com`). 14 of the 18 `hunt-*` calls used.

## Scope
`xodus-utils` holds the concurrent building blocks of the Xodus database. Four structures, in the order of
`GUIDE.md` §3a:

- `persistent.PersistentBitTreeLongSet`: a persistent set whose key count is a **plain field** written after the
  volatile root is published (category 2). Tested with one writer (all writes in one thread, as the library's own
  callers do) and concurrent snapshot readers.
- `persistent.PersistentHashMap`: the optimistic `beginWrite` / `endWrite` protocol, with concurrent writers through
  the library's retry helper `writeFinally` (PersistentEx.kt:88-91) and snapshot readers (`getCurrent()`).
  The persistent structures have no class Javadoc and do not say how they may be used from threads. Three things
  show that concurrent writers are expected. `writeFinally` retries until `endWrite()` returns `true`.
  `endWrite()` is documented as "Try to merge changes into the base tree. @return true if merging succeeded"
  (PersistentHashSet.java:114-118). And the upstream `competingWritesTest` expects the second of two writers that
  began from the same root to get `false`. Readers use `getCurrent()`, an immutable snapshot.
- `ConcurrentObjectCache`, through the library's `NonAdjustableConcurrentObjectCache` (NonAdjustableCaches.kt), which
  only removes the `SharedTimer` hit-rate task. It is a lock-free cache over a plain `CacheEntry[]`, with plain array
  stores and loads (category 2). The Kotlin `ConcurrentLongObjectCache` and `ConcurrentIntObjectCache` are the same
  code with `long`/`int` keys and were not tested separately.
  `cacheObject`/`getObject` only: `tryKey` swaps entries between generations and `remove` clears `entry.value` in
  place. Neither is atomic, and the code says so: "in concurrent environment we can't definitely know if a value is
  pushed out from the cache" (ConcurrentObjectCache.java:74).
- `persistent.PersistentObjectCache`: a two-generation LRU cache built from two `PersistentLinkedHashMap`s. It clones
  the current root and publishes the clone with a compare-and-set on an `AtomicReference` (category 4). This also
  covers `PersistentLinkedHashMap`, which it uses on private clones only. Tested through a subclass whose
  `getCacheAdjuster()` returns `null`, the same as the library's `NonAdjustable*` caches.

Left out:
- `ConcurrentStablePriorityQueue`: the same clone-and-CAS pattern as `PersistentObjectCache`, plus a static
  `AtomicInteger` order counter. The checker cannot keep static state apart between invocations (addendum B3).
- `Persistent23Tree`, `Persistent23TreeMap`, `PersistentLong23TreeMap`, `PersistentLong23TreeSet` and
  `PersistentBitTreeLongMap`: their `endWrite` is the same code as the one tested in F2 (`Persistent23Tree.java`,
  lines 51-57), and `PersistentBitTreeLongMap` has the same size field as F1 (lines 45, 294-295). They are not run
  separately.
- `SpinAllocator`: `employed[i].getAndSet` (an atomic) guards the plain `objects[i]` slot, so there is no relaxed-memory issue.
  Its sequential bound bug is described under Notes.
- `JobProcessorQueueAdapter`, `ThreadJobProcessor` and `SharedTimer` start threads. `Latch`, `Semaphore` and
  `CriticalSection` are `synchronized` or `ReentrantLock` wrappers. `DeferredIO` is a static, volatile,
  double-checked singleton. `SharedRandomAccessFile` and `SafeByteBufferCleaner` do file and off-heap work. The
  `hash.*` collections have no synchronization and are not described as thread-safe.
- Every `CacheHitRateable` (`ConcurrentObjectCache`, `PersistentObjectCache`, …) registers a periodic task with the
  global `SharedTimer` thread in its constructor. The tests avoid it as described above. A cache built with the
  default constructor cannot be tested deterministically.

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after. `PersistentObjectCacheTest` runs 6 scenarios ×
400 invocations; the others 8 × 1000. Finding tests: one custom scenario, up to 5000 invocations. Checker timeout 120 s.
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails as well.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| PersistentBitTreeLongSetTest | jetbrains.exodus.core.dataStructures.persistent.PersistentBitTreeLongSet | add, remove (one writer); snapshot (size + keys) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingBitTreeSnapshotSizeTest | jetbrains.exodus.core.dataStructures.persistent.PersistentBitTreeLongSet | add(1) ‖ snapshot() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| PersistentHashMapWritersTest | jetbrains.exodus.core.dataStructures.persistent.PersistentHashMap | put, remove (writeFinally); get | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingHashMapWritersTest | jetbrains.exodus.core.dataStructures.persistent.PersistentHashMap | put(2,2) ‖ put(3,3); get(2), get(3) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingHashMapLostUpdateTest | jetbrains.exodus.core.dataStructures.persistent.PersistentHashMap | put(1,1) ‖ put(2,2); get(1), get(2) | FAIL | FAIL | FAIL | TOOL-GAP (G1) |
| ConcurrentObjectCacheTest | jetbrains.exodus.core.dataStructures.ConcurrentObjectCache | put (cacheObject), get (getObject) | not run | PASS | FAIL | JMM-SPEC-ONLY (F3) |
| FindingObjectCacheDefaultValueTest | jetbrains.exodus.core.dataStructures.ConcurrentObjectCache | put(2,3); get(2) ‖ put(2,1) | not run | PASS | FAIL | JMM-SPEC-ONLY (F3) |
| FindingObjectCacheMessagePassingTest | jetbrains.exodus.core.dataStructures.ConcurrentObjectCache | put(1,1), put(2,2) ‖ get(2), get(1) | not run | PASS | FAIL | JMM-SPEC-ONLY (F3) |
| PersistentObjectCacheTest | jetbrains.exodus.core.dataStructures.persistent.PersistentObjectCache | put, get (tryKey), remove | not run | not run | PASS | NO-FINDING |

## Findings

### F1. A `PersistentBitTreeLongSet` snapshot contains a key but reports size 0 — BUG-SC
- Test: `tests/FindingBitTreeSnapshotSizeTest.kt`; logs: `out/logs/FindingBitTreeSnapshotSizeTest.{classic,sc,jmm}.log`.
  The random test `PersistentBitTreeLongSetTest` found the same thing first (`add(3): true ‖ snapshot(): size=0 keys=[3]`).
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers):

  | Thread 1 (writer) | Thread 2 (reader) |
  |---|---|
  | add(1): true | snapshot(): size=0 keys=[1] |

  `add` is `set.write { add(1) }` (beginWrite, add, endWrite). `snapshot` is `set.read { … }` (beginRead, then
  `size()` and `contains(1..3)`). Before the add the set is empty, and after it the set has one key and size 1.
  No order explains a snapshot that has key 1 and size 0.
- Explanation: `endWrite()` first publishes the new tree root with a volatile store (`Persistent23Tree.java:55`, root
  declared volatile at line 29). Only then does it store the key count into the plain field `Root.size`
  (`PersistentBitTreeLongSet.kt:194`, `internal var size` at line 224). The comment at line 193 reads
  `// TODO: consistent size update`. `beginRead()` loads the root (volatile) and then the count (plain), one after the
  other (line 45). The classic trace switches threads exactly between the two stores. This is a plain interleaving.
  Under the JMM the window is longer still: the count is stored after the volatile root store, so a reader that
  starts after `endWrite()` returned has no happens-before edge to it and may read the old count at any later time.
  `isEmpty()` (`size == 0`, lines 91-93) is wrong in the same way. `PersistentBitTreeLongMap` has the same code
  (lines 45, 294-295).
- Contract: the interfaces `PersistentLongSet.ImmutableSet`/`MutableSet` have no Javadoc. The evident contract of an
  immutable snapshot is that its `size()` is its number of keys. Xodus's test of the sibling `PersistentHashSet`
  asserts exactly that with one writer thread and one reader thread: `testSizeAtomicity`, master
  `utils/src/test/java/jetbrains/exodus/core/dataStructures/persistent/PersistentHashSetTest.java:197-232`,
  `Assert.assertEquals("at reader iteration " + i, size, tree.size())`. `PersistentHashSet` keeps its count in the
  immutable root node and passes that test. The TODO shows the authors know the bit-tree update is not consistent.
- Hardware: not needed. It is an ordinary interleaving and needs no reordering.
- Upstream: known to the authors (the TODO). GitHub issues are disabled for JetBrains/xodus, and the YouTrack
  project XD was not searched. A PR search finds nothing. The code is unchanged on master. The in-repo caller
  `BlockSet` (environment module) uses `PersistentBitTreeLongMap` only on private clones (`set.clone`), so it never
  reads a map that another thread is writing.
- Confidence: high that the behaviour is real. Medium-high that it breaks a contract: the property comes from an
  upstream test of a sibling class, not from documentation.

### F2. Two concurrent `writeFinally` writers of a `PersistentHashMap` both succeed and one update is lost — BUG-SC
- Test: `tests/FindingHashMapWritersTest.kt`; logs: `out/logs/FindingHashMapWritersTest.{classic,sc,jmm}.log`.
  The random test `PersistentHashMapWritersTest` found the same race first, as a double remove (below).
  Plain-language write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 2): void | put(3, 3): void |
  | *after:* get(2): null | |
  | *after:* get(3): 3 | |

  The random test reported this one (all three checkers, `out/logs/PersistentHashMapWritersTest.*.log`):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* put(2, 3): void | |
  | remove(2): 3 | remove(2): 3 |

- Explanation: `writeFinally` repeats `beginWrite(); block(); endWrite()` until `endWrite()` returns `true`
  (PersistentEx.kt:82-91). `PersistentHashSet.endWrite` (lines 50-56) is
  `if (root != tree.getStartingRoot()) return false; root = tree.getRoot(); return true;` on the volatile `root`
  (line 27). That is a check and a write in two steps, not a compare-and-set. In the classic trace, thread 2 passes
  the check at line 51 and is preempted before the write at line 54. Thread 1 then runs its whole `put` from the same
  starting root and publishes it. Thread 2 resumes and overwrites thread 1's root with its own, which lacks key 2.
  Both calls return `true`, so neither retries. `Persistent23Tree.endWrite` (lines 51-57) is the same code, and it
  sits under `Persistent23TreeMap`, `PersistentLong23TreeMap`, `PersistentLong23TreeSet` and the bit-tree map and
  set. `PersistentLinkedHashMap.endWrite` (lines 78-86) is a check-then-act too, marked "TODO: this is a relaxed
  condition".
- Contract: "Try to merge changes into the base tree. @return true if merging succeeded"
  (`PersistentHashSet.java:114-118`; the same text in `Persistent23Tree.java:133-137`). Every structure has a
  `writeFinally` helper that retries until the merge succeeds (`PersistentEx.kt:58-61`, `:88-91`, …). That helper
  only makes sense with concurrent writers. The upstream `competingWritesTest` (`PersistentHashSetTest.java:80`)
  expects the second of two writers that began from the same root to get `false`. Against this: no document says
  that concurrent writers are supported. All in-repo callers that were checked serialize their writers (master's `CaffeinePersistentCache` under
  `indexLock`) or write to a private clone: `BlockSet.beginWrite()` is `Mutable(blockSize, set.clone)`, and
  `TransactionSet` and `ConcurrentStablePriorityQueue` publish the clone with their own CAS ("no need to check
  endWrite() results since they commit cloned trees"). `writeFinally` has no caller in the repository.
- Hardware: not needed. It is an ordinary interleaving.
- Upstream: not found. Issues are disabled on GitHub, and the PR search for `endWrite` finds only the unrelated
  #317. The code is unchanged on master.
- Confidence: high that the behaviour is real. Medium that it breaks a contract the maintainers accept, because
  concurrent writers are implied by the API (`writeFinally`, the boolean `endWrite`) but never stated.

### F3. `ConcurrentObjectCache.getObject` returns `null` for a key that is cached all along — JMM-SPEC-ONLY (and BY-DESIGN)
- Tests: `tests/FindingObjectCacheDefaultValueTest.kt` (minimized from `ConcurrentObjectCacheTest.jmm`) and
  `tests/FindingObjectCacheMessagePassingTest.kt`. Logs: `out/logs/FindingObjectCacheDefaultValueTest.{sc,jmm}.log`,
  `out/logs/FindingObjectCacheMessagePassingTest.{sc,jmm}.log`, `out/logs/ConcurrentObjectCacheTest.{sc,jmm}.log`.
  `classic` was not run: `sc` passed.
- Scenario and results (`jmm`; `sc` passes):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* put(2, 3): void | |
  | get(2): null | put(2, 1): void |

  The message-passing test fails the same way: `put(1,1); put(2,2) ‖ get(2): 2; get(1): null`. In its execution
  graph the reader also reads the *entry* of key 1 (`CacheEntry[]#3[3]`, rf `T0:33`) and gets the default `null` from
  its `value` field (rf `T0:29`, the allocation). So it is the same shape as below, not a missed slot.
- Explanation: `cacheObject` publishes `new CacheEntry<>(key, x)` with a plain array store
  (`ConcurrentObjectCache.java:73` for an existing key, line 78 for a new one). `CacheEntry` has a final `key` and a
  non-final `value` (lines 142-150). `getObject` loads the slot with a plain load (line 122), checks `entry.key`
  (final, so it sees 2) and returns `entry.value` (line 124). The graph shows the read of `value` taking the
  allocation's default (`rf: T1:27`, the `Alloc` of `CacheEntry#7`). This is unsafe publication of a non-final field.
- Model check:
  - `herd/ObjectCacheEntryPublish.java.litmus` (JAM21): **Sometimes**.
  - `herd/ObjectCacheEntryPublish.litmus`: **Never**. It is AArch64 as HotSpot compiles the code: the value store,
    then `DMB ISHST`, then the slot store; the reader has an address dependency.
  - `herd/ObjectCacheEntryPublish-nobarrier.litmus` (the same without the barrier): Sometimes.

  The barrier is there in every tier, because `CacheEntry`'s constructor writes a final field. The interpreter does
  `membar(StoreStore)` at `_return` of a constructor of a class with a final field (jdk17u
  `templateTable_aarch64.cpp:2202-2206`). C1 sets `need_mem_bar` for a constructor that `wrote_final()`
  (`c1_GraphBuilder.cpp:1485-1492`). C2 inserts `MemBarRelease` at the exit of such a constructor
  (`parse1.cpp:1000-1004`). x86 (TSO) keeps stores in order. So the outcome is allowed by the letter of the JMM but
  not by the code HotSpot emits: SPEC-ONLY.
- Contract: none. `ConcurrentObjectCache` has no Javadoc. A cache may miss at any time, and the class says it is
  lossy under concurrency (line 74). Even if hardware could show it, a spurious miss would be BY-DESIGN.
- Upstream: not checked (no contract to report against).
- Confidence: high for the classification.

## Tool gaps and limitations met
- **G1 (new): `hashCode()` equal to 1 becomes 0 for objects created in the analyzed code.** All checkers.
  - Cause in Lincheck (the kit's `lincheck-src`): the object tracker overwrites the identity hash code of every newly created object with 1
    (`lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ObjectTracker.kt`,
    `overwriteIdentityHashCode`, `DETERMINISTIC_IDENTITY_HASHCODE = 1`).
  - `ConstantHashCodeTransformer` (`jvm-agent/.../transformers/ConstantHashCodeTransformer.kt:42-47`) sends every
    `hashCode()` call in analyzed code to `Injections.hashCodeDeterministic`
    (`bootstrap/src/sun/nio/ch/lincheck/Injections.java:1056-1068`). That method returns
    `identityHashCodeDeterministic(obj)`, which is always `0` (lines 1074-1078), whenever
    `obj.hashCode() == System.identityHashCode(obj)`.
  - So an object with a value-based `hashCode()` of 1, created during the run, reports 0. A cached `Integer` created
    before the run keeps 1.
  - Effect: `PersistentHashMap.Entry(1)` is inserted under hash 0 and looked up under `Integer(1).hashCode()` = 1.
    `get(1)` then returns `null` after a *sequential* `put(1, 1)` (`out/logs/FindingHashMapLostUpdateTest.classic.log`:
    `actualRoot.insert(Entry#2, 0, 0, …)`, then `root.getKey(Entry#3, 1, 0): null`; the same in the `sc`/`jmm`
    logs).
  - The sequential specification is not affected, so the test fails with "Invalid execution results". The lost
    update that `FindingHashMapLostUpdateTest` seemed to show is entirely this artefact. It was replaced by
    `FindingHashMapWritersTest` (keys 2 and 3).
  - The failure that `PersistentHashMapWritersTest` reported uses key 2 only, and its classic trace has the real
    switch inside `endWrite`. `PersistentObjectCacheTest` was re-run with keys 2..4. The first run used keys 1..3,
    passed, and never read key 1 after writing it (`out/logs/PersistentObjectCacheTest.jmm.keys1-3.log`).
  - Any hash-based structure under test whose keys hash to 1 can fail falsely or be explored incorrectly.
- `PersistentObjectCacheTest`: `[WARN] Failed to get object field offset for field arg$1`, for the eviction lambdas of
  `PersistentObjectCache.Root` that capture `firstGenSizeBound`/`secondGenSizeBound` (a capturing lambda, as in
  L16). The run still passed.
- Static library state is loaded once before the checker starts (`tests/XodusSupport.kt`, `XodusWarmUp`): the
  hash-trie's `EMPTY_ROOT`, the slf4j logger of `PersistentLinkedHashMap`, and lambda call sites.

## Notes
- WRONG-TEST, fixed: `FindingHashMapLostUpdateTest` used key 1 and fell into G1. It is kept unchanged, except for its
  header comment, as the witness of G1.
- `classic` was not run for the F3 tests and `sc` was not run for `PersistentObjectCacheTest`: `hunt-run-class` skips
  them when the previous checker passes.
- Seen in the source, not tested (sequential, outside the scope of this hunt): `SpinAllocator.alloc()` and `dispose()`
  loop up to the constant `MAXIMUM_ALLOCATIONS` = 50 (`SpinAllocator.java:29, 60, 73`). The arrays have the
  constructor's `maxAllocations` length (lines 49-54). With the public constructor
  `SpinAllocator(creator, disposer, maxAllocations)` and `maxAllocations < 50`, an `alloc()` while every slot is busy,
  or a `dispose()` of an unpooled instance, throws `ArrayIndexOutOfBoundsException`. With more than 50, the slots
  above 50 are never used (`StringBuilderSpinAllocator` passes 100). Unchanged on master.
- No structure here is a copy of a structure tested in the first run.
