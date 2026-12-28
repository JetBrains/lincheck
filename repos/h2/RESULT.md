# h2database/h2database — com.h2database:h2:2.5.252

JDK 17 (class files are Java 11). The sources of `CacheLongKeyLIRS.java` on `master` are identical to 2.5.252.

## Scope
- `org.h2.mvstore.cache.CacheLongKeyLIRS` — the MVStore page cache and chunk-ToC cache (`FileStore.java:160-167`)
  and the cache of `FilePathCache`. Class Javadoc, `CacheLongKeyLIRS.java:21`: "This implementation is
  multi-threading safe and supports concurrent access"; lines 40-41: "Write access and moving entries to the top of
  the stack is synchronized per segment." Writes are `synchronized` per segment, but `find`, `peek`, `getMemory`,
  `containsKey` and the segment array are read with plain loads and no lock, and entry fields (`value`, `reference`,
  `mapNext`) are plain — the §3a category 2 code this hunt is about. Five test classes (one random, four custom).
- `org.h2.mvstore.MVMap` on an in-memory `MVStore` (`MVStore.Builder().open()` without a file name: no file store,
  no background thread): copy-on-write pages published by a CAS on `AtomicReference<RootReference>`
  (`MVMap.java:864-866`), lock-free reads. Javadoc, `MVMap.java:29-30`: "All read and write operations can happen
  concurrently with all other operations, without risk of corruption"; implements `ConcurrentMap`.
  `RootReference`'s lock counters are exercised only through `MVMap`'s retry path (not reached with two threads).

Left out: `org.h2.util.SoftValuesHashMap`, `SmallLRUCache`, `CacheLRU` (not thread-safe, used under the database
lock); `MVMap.append`/`trimLast` (Javadoc: "NOT thread safe"); `TransactionStore`/`TransactionMap`, `MVStore`
commit and version tracking (all atomics/locks, and far too heavy for the checker); `FileStore` and the file systems
(need files; `FileMemData` has a static cache); `JdbcResultSet.columnLabelMap` and other engine classes (need a
running database); statistics (`getHits`, `getUsedMemory`, `size`, `MemoryEstimator`). No structure of this library
is a copy of one tested in the first run.

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after; keys and values 2..4. Custom scenarios as listed.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| CacheLongKeyLIRSTest | org.h2.mvstore.cache.CacheLongKeyLIRS | put/get/peek/remove, 8 random × 1000, no eviction, no resize | FAIL | FAIL | FAIL | BY-DESIGN (F5) |
| FindingLirsResizeLostUpdateTest | org.h2.mvstore.cache.CacheLongKeyLIRS | custom: 7 entries; put(10,10) ‖ remove(2); peek(10), peek(2) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingLirsPeekPromoteNpeTest | org.h2.mvstore.cache.CacheLongKeyLIRS | custom: key 2 non-resident; peek(2) ‖ get(2) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingLirsPeekEvictNpeTest | org.h2.mvstore.cache.CacheLongKeyLIRS | custom: cache full; peek(2) (throws?) ‖ put(4,4) evicting key 2 | not run | PASS | FAIL | BUG-JMM-WEAK (F3) |
| FindingLirsPeekEvictNpeTest, first version | org.h2.mvstore.cache.CacheLongKeyLIRS | same, peek returned its value | FAIL | FAIL | FAIL | WRONG-TEST (fixed) |
| FindingLirsPeekNewEntryNpeTest | org.h2.mvstore.cache.CacheLongKeyLIRS | custom: empty; put(2,2) ‖ peek(2) (throws?) | not run | PASS | FAIL | JMM-SPEC-ONLY (F4) |
| MVMapTest | org.h2.mvstore.MVMap | put/get/remove/putIfAbsent/replace, 8 random × 1000 | PASS | TIMEOUT (6 of 8 scenarios passed) | TIMEOUT (3 of 8 passed) | NO-FINDING |
| MVMapShortTest | org.h2.mvstore.MVMap | same, 4 random × 300 | not run | not run | PASS | NO-FINDING |

## Findings

### F1. A `put` or `remove` racing with a segment resize is applied to the discarded segment and lost — BUG-SC
- Test: `tests/FindingLirsResizeLostUpdateTest.kt`; logs: `out/logs/FindingLirsResizeLostUpdateTest.{classic,sc,jmm}.log`.
- Scenario (one segment, maxMemory 2^20, keys 2..8 cached; classic):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(10, 10): null | remove(2): 2 |
  | peek(10): **null** | |
  | peek(2): null | |

  sc and jmm found the mirror image: `put(10, 10): null ‖ remove(2): 2`, then `peek(10): 10`, `peek(2): **2**` — a
  remove that returned the value but left the key in the cache.
- Explanation: `put`/`remove` read `segments[segmentIndex]` without a lock (`CacheLongKeyLIRS.java:160`, `207`),
  then lock that segment (`164`, `211`) and call `resizeIfNeeded` (`170-184`). With 7 entries in 8 buckets
  `getNewMapLen()` asks for 16 (`696`). If another writer has meanwhile replaced the segment (`180-181`), the stale
  segment still reports a needed resize, `s != s2` (`178`), and the method returns `s` — the stale segment — so the
  write goes into a segment no reader or writer will see again (`166`, `213`). The classic trace switches exactly
  between line 160 and the monitor enter at line 164 while Thread 2 copies the segment. Plain interleaving; no
  relaxed memory needed.
- Contract: class Javadoc "This implementation is multi-threading safe and supports concurrent access"
  (`CacheLongKeyLIRS.java:21`); `put`: "Add an entry to the cache" (`144`); `remove`: "Remove an entry" (`198`).
- Hardware: an interleaving, possible on any JVM; no jcstress run (budget reserved for store buffering).
  In the MVStore, `put` runs from page reads and page serialization (`FileStore.java:2038`, `2199` via `cachePage`,
  `1717`) and `remove` from `dropUnusedChunks` (`703`), so a lost remove could leave a dead chunk's page cached
  (consequence not demonstrated).
- Upstream: not found (issue/PR search for CacheLongKeyLIRS, resizeIfNeeded, LIRS; `master` is unchanged; open PR
  #3069 of 2021 rewrites the locking for performance and is not merged).
- Confidence: high.

### F2. `peek` throws `NullPointerException` while a concurrent `get` makes a non-resident entry resident — BUG-SC
- Test: `tests/FindingLirsPeekPromoteNpeTest.kt`; logs: `out/logs/FindingLirsPeekPromoteNpeTest.{classic,sc,jmm}.log`.
- Scenario (one segment with room for two entries; `put(2,2); put(3,3); put(4,4)` made key 2 non-resident,
  its value kept in a `WeakReference`; the value is a cached `Integer`, so it is never collected):

  | Thread 1 | Thread 2 |
  |---|---|
  | peek(2): **NullPointerException** | get(2): 2 |

  `Cannot invoke "java.lang.ref.WeakReference.get()" because "<local10>" is null at CacheLongKeyLIRS$Entry.getValue(CacheLongKeyLIRS.java:1182)`.
- Explanation: `peek` (`127-130`) finds the entry without a lock (`976-978`) and calls `getValue`:
  `return value == null ? reference.get() : value;` (`1182`), two plain loads. `get` → `Segment.get` (`722-733`,
  synchronized) → `access` makes the cold, non-resident entry resident: `e.value = v; e.reference = null;`
  (`761-763`). The classic trace: Thread 1 reads `value` = null, Thread 2 runs the whole `get`, Thread 1 reads
  `reference` = null. Plain interleaving.
- Contract: line 21 as above; `peek`: "Get the value for the given key if the entry is cached. This method does
  not modify the internal state. … @return the value, or null if there is no resident entry" (`121-125`). No
  exception is allowed. `values()`, `getMap()`, `containsValue()`, `entrySet()` call `peek` (`324-326`, `440-484`).
  H2's own users (`FileStore`, `FilePathCache`) only call `get`/`put`/`remove`, and `get` reads under the lock.
- Hardware: an interleaving; no jcstress run.
- Upstream: not found. Confidence: high.

### F3. `peek` throws `NullPointerException` while a concurrent `put` evicts the entry (relaxed memory only) — BUG-JMM-WEAK
- Test: `tests/FindingLirsPeekEvictNpeTest.kt` (the operation returns `true` unless `peek` throws);
  log: `out/logs/FindingLirsPeekEvictNpeTest.jmm.log` (sc: `…sc.log`, PASS).
- Scenario (one segment with room for two entries, keys 2 and 3 cached):

  | Thread 1 | Thread 2 |
  |---|---|
  | peek(2): **NullPointerException** | put(4, 4): null |

- Explanation: eviction in `evictBlock` stores `e.reference = new WeakReference<>(e.value); e.value = null;`
  (`909-910`), plain stores under the segment lock; `peek` reads `value` and then `reference` with plain loads and
  no lock (`1182`). The execution graph: `T0:24 Read Plain Entry#6.value read=null rf: T1:145` (the store of line
  910) and `T0:26 Read Plain Entry#6.reference read=null rf: T-1:0` (the state before the test), although
  `T1:144 Write Plain Entry#6.reference` (line 909) precedes T1:145 in program order. Message passing over plain
  fields: no happens-before edge, so the reader may see the second store and miss the first. Under SC the store
  order makes it impossible, and the `sc` run passes.
- Contract: as F2 (line 21; `peek` Javadoc lines 121-125). Returning `null` here would be fine (the entry is no
  longer resident); throwing is not.
- herd: `herd/LirsEvictPeek.java.litmus` JAM21 **Sometimes**; `herd/LirsEvictPeek.litmus` (STR; STR ‖ LDR; CBNZ;
  LDR) Arm **Sometimes**; `herd/LirsEvictPeek-g1.litmus` (a `DMB ISH` between the stores, as G1's post-write barrier
  may add, `g1BarrierSetAssembler_aarch64.cpp` `g1_write_barrier_post` in jdk17u) still **Sometimes**, because the
  reader's two loads are ordered only by a control dependency. No allocation lies between the two stores (the
  `WeakReference` is allocated before the first), so HotSpot's allocation barrier does not order them.
- Hardware: x86-TSO keeps store-store and load-load order, so not observable on x86 hardware (only through JIT
  reordering); possible in principle on Arm/POWER. Not run on hardware.
- Upstream: not found. Confidence: high that the JMM and the Arm architecture allow it; medium that it shows up in
  practice (needs a weakly ordered CPU and `peek` racing with an eviction of the same key).

### F4. `peek` of a key being added can throw `NullPointerException` under the JMM (unsafe publication of `Entry.value`) — JMM-SPEC-ONLY
- Test: `tests/FindingLirsPeekNewEntryNpeTest.kt`; log: `out/logs/FindingLirsPeekNewEntryNpeTest.jmm.log`
  (sc PASS). Scenario: empty cache; `put(2, 2) ‖ peek(2): NullPointerException`.
- Explanation: `Segment.put` creates `new Entry<>(key, value, memory)` (`811`; the constructor stores the non-final
  `value`, `1161`) and publishes it with plain stores (`813-814`). The reader finds it (`976`), reads the final
  `key` = 2 (rf the constructor; the graph shows the `Freeze` of `key`/`memory`), and then `value` and `reference`
  from the allocation (`rf: T0:31 Alloc Entry#6`). JLS §17.5 covers only final fields, so the JMM allows it.
- herd: `herd/LirsNewEntryPeek.java.litmus` JAM21 **Sometimes**; `herd/LirsNewEntryPeek.litmus` Arm **Never**
  (constructor of a class with final fields ends with a StoreStore barrier in every HotSpot tier, GUIDE-ADDENDUM B1;
  the reader has an address dependency); `herd/LirsNewEntryPeek-nobarrier.litmus` Sometimes without that barrier.
- Not a bug in practice; listed for the record. Upstream: not checked.

### F5. `get`/`peek` miss a resident key while `put` overwrites it — BY-DESIGN
- Test: `tests/CacheLongKeyLIRSTest.kt`; logs `out/logs/CacheLongKeyLIRSTest.{classic,sc,jmm}.log` (all three
  report the same scenario):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(3, 4): null | |
  | get(3): **null** | put(3, 2): 4 |

- Explanation: `Segment.put` of an existing key first unlinks the old entry (`remove(key, hash)`, `803-806`) and
  only then links a new one (`811-814`); a lock-free `find` (`974-981`) in between sees no entry.
- Why BY-DESIGN: reads are documented as unsynchronized ("Write access … is synchronized per segment", lines
  40-41), the class is a cache, and a miss only makes the caller load the value again (in H2, `FileStore.readPage`
  re-reads the page). The `@return` sentence of `get` (`243`) read literally is violated, so the lead may judge
  otherwise. The same holds for the JMM-only shape where a new entry is linked with `e.mapNext = entries[index];
  entries[index] = e;` (`813-814`, plain, no barrier between them) and a reader of a colliding key could see
  `mapNext == null` and miss the rest of the chain: not tested.

## Tool gaps and limitations met
- `MVMapTest` timed out under `sc` (after 6 of 8 scenarios had passed) and `jmm` (after 3 of 8) at 120 s: every
  execution opens a new `MVStore` (meta map, `ReentrantLock`, `ConcurrentHashMap`), which dominates the run time.
  `MVMapShortTest` (4 × 300) passes `jmm` in 86 s.
- `Page.copy()` uses `Object.clone()` of a non-array object (`Page.java:382-399`), which GUIDE-ADDENDUM B3 lists as an
  NPE trigger; here every MVMap write calls it and neither `sc` nor `jmm` crashed or failed. Recorded as an
  observation, not as a gap.
- No new tool gap.

## Notes
- WRONG-TEST, fixed: the first `FindingLirsPeekEvictNpeTest` returned `peek`'s value and failed under all three
  checkers with `peek(2): null ‖ put(4, 4): null` (logs kept in `out/logs/wrong-test-v1/`; its classic log was the only
  one, so the top-level duplicate was removed). `getValue` reads `value` twice (`1182`): `2` at the null check,
  `null` (evicted) at the return. The Javadoc allows `null` for a non-resident entry ("@return the value, or null if
  there is no resident entry"), so the operation now only reports whether `peek` threw; `sc` then passes and `jmm`
  finds the NPE (F3).
- With eviction, the default sequential specification returns values that non-resident entries keep in
  `WeakReference`s, which the Javadoc does not promise; the random test therefore uses enough memory to avoid
  eviction and resizes, and eviction/resize are covered by the custom tests.
- All tests use keys ≥ 2 (GUIDE-RUN2 §6) and Integer values from the Integer cache, so no weak reference is ever
  cleared by GC during a run. A warm-up object (`tests/H2Support.kt`) initialises the library classes on the plain
  JVM before the checker starts.
- `hunt-*` calls used: 12 of 18 (1 fetch, 3 compiles, 8 `hunt-run-class`), no jcstress.
