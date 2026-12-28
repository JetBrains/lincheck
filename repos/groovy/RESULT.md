# apache/groovy — org.apache.groovy:groovy:5.1.4

JDK 17. 11 `hunt-*` calls (1 fetch, 2 compiles, 8 runs); no jcstress (no store-buffering candidate).
The brief suggests 6.0.x; 5.1.4 was tested as the brief's first command says. The three tested classes are
code-identical in `GROOVY_6_0_1` and on `master` (the diffs are Javadoc, `@Serial` and pattern-variable refactors),
so both findings hold for 6.0.1.

## Scope
Chosen, in the order of `GUIDE.md` §3a:

- `org.codehaus.groovy.runtime.metaclass.ConcurrentReaderHashMap` — Doug Lea's pre-JSR-133 "concurrent reader" map:
  writes under `synchronized (this)`, reads of the plain field `table` and plain array slots without a lock, a
  `barrierLock` used "only for its memory effects". Javadoc: "A hash table that supports mostly-concurrent reading,
  but exclusive writing" and "the retrieval operations do always return consistent results ... but never a nonsense
  result" (lines 35–36, 56–59). Public API; no class of Groovy itself uses it (GitHub code search).
- `org.codehaus.groovy.util.LazyReference` (with `LockableObject`, `ManagedReference`, `ReferenceType.HARD`) —
  "Soft reference with lazy initialization under lock": `get()` reads the plain field `reference` without the lock.
  It backs `CachedClass`'s lazy fields, methods and constructors and `ClassInfo`'s cached class.
  Tested with a HARD bundle and an idling `ReferenceManager` created in the test, so the GC plays no part.
- `org.apache.groovy.util.concurrent.ConcurrentReferenceHashMap` — the JSR-166-derived segmented map behind
  `ManagedIdentityConcurrentMap` (ClassHelper's class cache, `GroovyClassValueMapBased`, per-instance metaclasses):
  lock-free reads of volatile `count`/`table`, plain slots, final `next`, volatile `valueRef`. "even though all
  operations are thread-safe, retrieval operations do not entail locking" (lines 95–96). Tested with STRONG keys
  and values and equality comparison (the checker makes `System.identityHashCode` constant).

Left out:
- The `ConcurrentLinkedHashMap` copy (`org.apache.groovy.util.concurrent.concurrentlinkedhashmap`, behind `LRUCache`
  and the LRU `CommonCache`): every instance allocates `NUMBER_OF_READ_BUFFERS × 128` `AtomicReference`s
  (1024 on this 8-CPU machine), too heavy for the event-structure checker; its only relaxed accesses (`lazySet` of the
  read buffers and drain status) feed the eviction order, which the class calls "best-effort bounding" (line 109).
  The data operations are `ConcurrentHashMap` plus CAS on the node. The first run tested no CLHM copy and has no CLHM
  finding to compare with.
- `ConcurrentCommonCache` (every operation under a `ReentrantReadWriteLock`; `getAndPut` re-checks under the write
  lock) and `StampedCommonCache` (its optimistic read is a known `jmm` false positive on JDK 17, addendum B1.5).
- `UnlimitedConcurrentCache`, `LRUCache`, `ManagedConcurrentValueMap`, `ManagedConcurrentLinkedQueue`: thin wrappers
  over `ConcurrentHashMap` / CLHM / `ConcurrentLinkedQueue` holding GC-managed references.
- `CacheableCallSite` (a `MutableCallSite` with soft references; the hit counters are statistics), `ClassInfo` and
  `MetaClassRegistryImpl` (global static registries), `LockableObject` alone (exercised through `LazyReference`).
- `AbstractConcurrentMap` / `AbstractConcurrentMapBase` / `ManagedConcurrentMap` from the brief no longer exist in 5.x.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ConcurrentReaderHashMapTest | org.codehaus.groovy.runtime.metaclass.ConcurrentReaderHashMap | put/get/remove/containsKey, capacity 4; 8 random scenarios (2 before), none with a rehash in the parallel part | not run | not run | PASS | NO-FINDING |
| FindingReaderMapRehashTest | org.codehaus.groovy.runtime.metaclass.ConcurrentReaderHashMap | custom: put(2,2), put(3,3); put(4,4) ‖ get(2) | PASS | PASS | FAIL | BUG-JMM-WEAK (F1) |
| FindingReaderMapPutAllTest | org.codehaus.groovy.runtime.metaclass.ConcurrentReaderHashMap | custom: putAll({2=2,3=3}); get(2) ‖ get(3); `HashMap` specification | FAIL | FAIL | FAIL | BUG-SC, sequential (F2) |
| LazyReferenceTest | org.codehaus.groovy.util.LazyReference | get/clear; 1 custom (get ‖ get, get) + 6 random | not run | PASS | TIMEOUT | NO-FINDING |
| LazyReferenceFirstUseTest | org.codehaus.groovy.util.LazyReference | custom: get ‖ get on a fresh reference | not run | not run | PASS | NO-FINDING |
| ConcurrentReferenceHashMapTest | org.apache.groovy.util.concurrent.ConcurrentReferenceHashMap | put/putIfAbsent/get/remove/applyIfAbsent, 1 segment of capacity 2; 8 random | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| ConcurrentReferenceHashMapRehashTest | org.apache.groovy.util.concurrent.ConcurrentReferenceHashMap | custom: put(2,2), put(3,3); put(4,4) ‖ get(2) | not run | not run | PASS | NO-FINDING |

Timeouts were 120 s per checker. `classic` of `FindingReaderMapRehashTest` was run explicitly (`hunt-run … classic`).

## Findings

### F1. `ConcurrentReaderHashMap.get()` returns `null` for a present key while another thread's `put()` rehashes — BUG-JMM-WEAK
- Test: `tests/FindingReaderMapRehashTest.kt`, log: `out/logs/FindingReaderMapRehashTest.jmm.log`
  (`sc` and `classic` logs next to it pass). Litmus: `herd/ReaderMapRehash.java.litmus`, `herd/ReaderMapRehash.litmus`.
  Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and results (capacity 4, threshold 3; the third insertion rehashes into 8 slots):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 2): null | |
  | put(3, 3): null | |
  | put(4, 4): null | get(2): null |

  Key 2 is in the map before the parallel part and `put(4, 4)` does not remove it: `get(2)` must return 2.
- Explanation: `put` (under `synchronized (this)`, line 491) stores key 4 and calls `rehash()` (line 499). `rehash`
  allocates `newTable` (line 566), copies the single-entry bins with plain stores `newTable[idx] = e` (line 590), and
  publishes with the plain store `table = newTable` (line 615; `protected transient Entry[] table;`, line 238). Only
  then does it lock `barrierLock` in `recordModification` (lines 616, 188–192). `get` reads `table` and the slot
  without a lock (plain, lines 401–403); on an empty slot it re-reads `table` under `barrierLock`
  (`getTableForReading`, lines 199–203) and the slot again, and returns `null` if both are unchanged (lines 412–414).
  When the reader's `barrierLock` section comes before the writer's, no happens-before edge orders the slot stores
  before the `table` store: unsafe publication of the array contents through a plain field. The `jmm` graph shows the
  reader's lock acquisitions reading from the writer's *previous* unlock (from `put(3, 3)`) and the writer's
  `recordModification` lock reading from the reader's last unlock, so mutual exclusion holds.
  Caveat on the witness: the execution the checker prints alternates the reader's reads of slot 6 between the entry
  (rf the write at line 590) and the default (rf the `Alloc`) 49 times before returning — read-read incoherence
  (allowed by JAM21 for plain reads, done by no hardware, addendum B1.2). The direct execution (the reader's reads at
  lines 403 and 413 both see the default) needs only the writer's two stores to become visible out of order; that is
  the execution the litmus tests encode.
- Contract: class Javadoc, lines 56–59: "However, the retrieval operations do always return consistent results --
  either those holding before any single modification or after it, but never a nonsense result."
- Models: `herd/ReaderMapRehash.java.litmus` (JAM21: plain `S.set; T.set; CAS/release on L` against
  `T.get; S.get; CAS on L; T.get; release; S.get`) — **Sometimes**. `herd/ReaderMapRehash.litmus` (AArch64 as C2 emits
  it: `DMB ISHST` for the `newTable` allocation, then `STR` slot, `STR` table, `CASAL`/`STLR` for `barrierLock`;
  reader `LDR` table, address-dependent `LDR` slot, `CASAL`, `LDR` table, `STLR`, address-dependent `LDR` slot) —
  **Sometimes**. HotSpot's allocation barrier does not help: the only allocation in `rehash` for single-entry bins is
  `newTable` itself, before the slot stores (multi-entry bins allocate clones at line 608, but the stores after the
  last allocation stay unordered).
- Hardware: needs store-store reordering (or compiler reordering of the two plain stores); x86-TSO keeps them in
  order, so no jcstress run. Not run on Arm hardware.
- Contrast: `ConcurrentReferenceHashMap` declares its table `transient volatile HashEntry<K, V>[] table` and passes
  the same scenario under `jmm` (`ConcurrentReferenceHashMapRehashTest`).
- Upstream: not found — GitHub issues/PRs of apache/groovy and an Apache JIRA text search for
  `ConcurrentReaderHashMap` (6 issues from 2007–2009, none about this). The design predates JSR-133; the Javadoc says
  so itself: "A slightly faster implementation of this class will be possible once planned Java Memory Model revisions
  are in place" (lines 130–132). Unchanged in 6.0.1 and on master.
- Confidence: medium. The JMM, JAM21 and the Arm model allow it, and the source lines explain it; it is not observable
  on x86, was not run on Arm hardware, and the class is public API that Groovy itself no longer uses.

### F2. `ConcurrentReaderHashMap.putAll` copies nothing when the argument is smaller than the threshold — BUG-SC (sequential)
- Test: `tests/FindingReaderMapPutAllTest.kt` (explicit specification `HashMapSpec` over `java.util.HashMap`, because
  the default specification — the class itself run sequentially — agrees with itself), logs:
  `out/logs/FindingReaderMapPutAllTest.{classic,sc,jmm}.log`. Explanation: `explanations/F2.md`, story: `stories/F2.json`.
- Scenario and results (classic report):

  | Thread 1 | Thread 2 |
  |---|---|
  | putAll(2, 3): void | |
  | get(2): null | get(3): null |

  (`putAll(a, b)` puts the map `{a=a, b=b}`.) Both `get` calls must find their key.
- Explanation: no concurrency is involved. `putAll` (lines 766–784) wraps the copy loop (lines 777–782) in
  `while (n >= threshold) { rehash(); ... }` (line 774), whose comment says it is only there to grow the table. For
  `n` below the threshold (24 for a new map: 32 slots × 0.75, lines 210, 319; the trace shows `threshold ➜ 24` at
  line 774) the body never runs and nothing is copied. The copy constructor (lines 348–352) sizes the table so that
  the threshold always exceeds `t.size()` and then calls `putAll`, so `new ConcurrentReaderHashMap(m)` is always empty.
  The braces were added by commit `d0fdb43810` (2019-12-26, "ConcurrentReaderHashMap#putAll: Make content of while
  statement match indentation"); before it only `rehash()` was in the loop, as in Lea's original and in `GROOVY_2_5_23`.
- Contract: `putAll` Javadoc, line 758: "Copies all the mappings from the specified map to this one."; constructor
  Javadoc, line 344: "Constructs a new map with the same mappings as the given map."; `java.util.Map.putAll`.
- Hardware: not applicable (sequential).
- Upstream: not found (GitHub issues/PRs, Apache JIRA). Present in `GROOVY_3_0_0`, `GROOVY_4_0_0`, 5.1.4,
  `GROOVY_6_0_1` and master; absent in `GROOVY_2_5_23`.
- Confidence: high. It is out of the hunt's relaxed-memory focus, but a plain contract violation of the structure
  under test; reported for completeness.

## Tool gaps and limitations met
- TIMEOUT (120 s) of `jmm` for `LazyReferenceTest` (random get/clear scenarios over `AbstractQueuedSynchronizer`) and of
  `sc` and `jmm` for `ConcurrentReferenceHashMapTest` (stuck in its 3rd random scenario; `ReentrantLock` segments and
  reference-queue polls). Narrow custom-scenario tests (`LazyReferenceFirstUseTest`, 113 s;
  `ConcurrentReferenceHashMapRehashTest`, 16 s) cover the racy first initialisation and the rehash publication.
- `[WARN] Failed to get object field offset for field arg$1 / arg$2` (lambda capture fields) in several logs; no
  effect on the results.
- F1's printed `jmm` witness uses read-read incoherence on a plain array slot (see F1); not a false positive, since
  the coherent execution is allowed by JAM21 and the Arm model, but the reviewer should not take the printed
  execution as the hardware story.
- `LazyReferenceFirstUseTest` passing `jmm` (5000 explored executions, not known to be exhaustive) is consistent with
  the checker honouring JLS §17.5 final-field semantics along the chain `reference` (plain) → `ManagedReference.ref`
  (final) → `HardRef.ref` (plain, written before the freeze) → array element: the unlocked reader never saw a `null`
  referent (which would re-run `initValue`) or a 0 element. Under the JLS that chain is guaranteed, so a failure there
  would have been a checker false positive, not a bug.

## Notes
- Keys start at 2 (GUIDE-RUN2.md §6). The random `ConcurrentReaderHashMapTest` scenarios never had three distinct
  insertions before a parallel read, so they never reached a rehash; F1's custom scenario covers it.
- Not tested, found while reading: `AbstractExtensionMethodCache` (static type checking) wraps a `WeakHashMap` in a
  `StampedCommonCache` (`AbstractExtensionMethodCache.java:51`). `WeakHashMap.get` is not read-only: it expunges
  stale entries, i.e. writes the table, and `StampedCommonCache` calls it in optimistic reads without any lock
  (`getAndPut`, `StampedCommonCache.java:123-125`; every read operation via `doWithReadLock`, lines 284-285) and
  otherwise under the shared read lock. Two threads can thus modify the `WeakHashMap` at once after a class loader
  key has been garbage-collected. It needs the GC, so it is outside what Lincheck can test deterministically; listed
  as an unverified lead, not as a candidate.
- One `hunt-herd` call outlived the shell tool's default 2-minute timeout and was moved to the background by the tool
  (herd only, no JVM slot); it completed normally and its output is the one quoted above.
