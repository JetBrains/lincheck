# ehcache/ehcache3 — org.ehcache:ehcache:3.12.0 (JDK 17)

## Scope
Ehcache's heap tier, from the bottom up:
- `org.ehcache.impl.internal.concurrent.ConcurrentHashMap` is Ehcache's fork of the JSR166 map (CVS revision 1.312).
  It holds every on-heap entry and adds `removeAllWithHash` and `getEvictionCandidate`.
  Its class comment lists the access modes the fork changed (ConcurrentHashMap.java:258-274), among them
  "getObjectAcquire is replaced by getObject for Java 8 compatibility" (265).
  So `tabAt`, the bin read of every operation, is a plain `Unsafe.getObject` (789);
  the JDK's map uses an acquire load there.
- `org.ehcache.impl.internal.store.heap.OnHeapStore` is the heap store over that map.
  It is built directly, with no expiry and a fixed clock (`heapStore()` in `tests/EhcacheSupport.kt`).
- `org.ehcache.core.Ehcache` is a heap-only `UserManagedCache` (`UserManagedCacheBuilder`, `heap(100)`, fixed `TimeSource`).
  It cannot be constructed under `sc`/`jmm` (tool gap 1).
- `org.ehcache.core.StatusTransitioner` is the init/close state machine behind every cache and cache manager.
  It is used directly because the cache-level life-cycle test hit tool gaps 1 and 2.

Left out:
- Off-heap and disk tiers: the checker does not model off-heap memory.
- `getEvictionCandidate` and eviction: a sample, documented as best effort.
- Serializers and copiers: Java serialization and reflection.
- Clustered and transactional modules: they need a server.
- Executors and thread pools: the checker cannot start threads inside operations.
- `SharedStorage`: plain `HashMap`s, guarded by its callers.
- `size()`, iterators and bulk operations of the map: estimates and snapshots.

Settings: keys 2..4 (the hash-of-1 pitfall), checker timeout 120 s.
The random tests use 2 threads × 2 operations, 1 before and 1 after.
`hunt-run-class` runs `jmm` first and runs `sc`/`classic` only when the earlier checker does not pass.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ChmMapTest | org.ehcache.impl.internal.concurrent.ConcurrentHashMap | put, get, remove, putIfAbsent, replace, remove(k,v), compute, removeAllWithHash; 8 random × 1000 | TIMEOUT | TIMEOUT | TIMEOUT | BY-DESIGN (F4): classic found and was minimizing the removeAllWithHash interleaving when it timed out |
| ChmMapBasicTest | same, table created in the constructor | put, get, remove, putIfAbsent, replace, remove(k,v); 6 random × 800 | not run | PASS | FAIL | JMM-SPEC-ONLY (F3) |
| ChmResizeTest | same, `ConcurrentHashMap(1)` (2 bins, resizes on the 2nd key) | 2 custom scenarios: put ∥ get, put ∥ remove + get | not run | PASS | FAIL | JMM-SPEC-ONLY (F1) |
| FindingChmResizeGetTest | same | custom: put(2,20); put(3,30) ∥ get(2) | not run | PASS | FAIL | JMM-SPEC-ONLY (F1) |
| ChmResizeRemoveTest | same | custom: put(2,20); put(3,30) ∥ remove(2); get(2) | not run | PASS | FAIL | LINCHECK-FALSE-POSITIVE model (F2) |
| FindingChmRemovePutIfAbsentTest | same | custom: remove(3) ∥ putIfAbsent(3,3); get(3) | not run | PASS | FAIL | JMM-SPEC-ONLY (F3) |
| ChmRemoveAllWithHashTest | same | 2 custom: [putIfAbsent(4,3);] removeAllWithHash(4) ∥ compute(4,2); get(4) | FAIL | FAIL | FAIL | BY-DESIGN (F4) |
| HeapStoreTest | org.ehcache.impl.internal.store.heap.OnHeapStore | put, get, remove, putIfAbsent, replace, remove(k,v); 6 random × 600 | not run | PASS | FAIL | JMM-SPEC-ONLY (F3, store-level effect); the checker crashed after reporting (tool gap 3) |
| HeapCacheTest | org.ehcache.core.Ehcache (UserManagedCache) | put, get, containsKey, remove, putIfAbsent, replace, remove(k,v); 8 random × 1000 | TIMEOUT | FAIL (crash in constructor) | FAIL (crash in constructor) | TOOL-GAP (1) |
| CacheLifecycleTest | org.ehcache.core.Ehcache (UserManagedCache) | 3 custom: init ∥ init; init ∥ put+status; close ∥ close | FAIL (non-determinism) | FAIL (crash in constructor) | FAIL (crash in constructor) | TOOL-GAP (1, 2) |
| org.ehcache.core.StatusTransitionerTest | org.ehcache.core.StatusTransitioner | init, close, status, checkAvailable; 4 custom × 3000 | not run | not run | PASS | NO-FINDING |

All results are the `HUNT_RESULT` lines in `out/logs/`.
"not run" means `hunt-run-class` skipped that checker because an earlier one passed,
or (for classic on the `jmm`-only candidates) because `sc` passed.
`out/logs/FindingHeapStoreRemoveTest.*.log` record a `ClassNotFoundException`:
that test did not compile, and its run was started anyway, so nothing was checked.
The test file was then deleted (see Notes).

## Findings

All three `jmm` findings on the map have the same root.
A thread reaches a node that another thread has just published,
and it reaches it only through plain `tabAt` reads (`Unsafe.getObject`, ConcurrentHashMap.java:789).
It then reads the node's volatile `val` and gets the default `null`,
not the value written by the `Node` constructor (655).
The writer published the node with `casTabAt` (`compareAndSwapObject`, 794)
or with `setTabAt` (`putObjectVolatile`, 798).
JSR166/JDK 9+ read the slot with `getObjectAcquire` (JDK 8 used `getObjectVolatile`).
With the acquire load the F1 and F3 shapes are `Never` in JAM21 too; F2 is `Never` already.
On real hardware every read on the path is address-dependent on the previous one.
The Arm model forbids all three, and x86-TSO, which keeps loads in order, does too.

### F1. `get` of a key that is present all the time returns `null` while another thread's `put` resizes the table — JMM-SPEC-ONLY
- Test: `tests/FindingChmResizeGetTest.kt` (scenario 1 of `tests/ChmResizeTest.kt`, alone);
  logs: `out/logs/FindingChmResizeGetTest.jmm.log` (FAIL), `out/logs/FindingChmResizeGetTest.sc.log` (PASS).
- Scenario and results (`new ConcurrentHashMap(1)`: 2 bins, threshold 2):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 20): null | |
  | put(3, 30): null | get(2): **null** |

- Explanation:
  - The writer, `put(3, 30)`, appends to bin 0, and its `addCount` (2345-2380) starts `transfer` (2447).
    Key 2's node in the new table is a fresh copy (`new Node(ph, pk, pv, …)`, 2530 or 2532; the volatile `val` is written at 655).
    The copy is stored into `nextTab` with `setTabAt` (2534-2535), and `tab[0]` is then set to the `ForwardingNode` (2536).
    Both stores are `putObjectVolatile`.
  - The reader, `get(2)`, reads `table` with a volatile read (966) and `tab[0]` with a plain `tabAt` (967, 789), and finds the `ForwardingNode`.
    `ForwardingNode.find` (2259-2283) then reads the final `nextTable` and the new slot with a plain `tabAt`, and finds the copy.
    Finally it reads `p.val` with a volatile read (973) and gets `null`.
  - This is the "reader sees a default field of an object published through a plain read" shape.
    The volatile write and read of `val` do not help, because the reader's volatile read is not ordered after its plain reads of the slots.
- Contract: ConcurrentHashMap.java:84-90 says "Retrievals reflect the results of the most recently *completed* update operations holding upon their onset."
  `put(2, 20)` completed before `get(2)` started, and nothing removed key 2.
- Hardware/herd (`bin/hunt-herd`):

  | File | Model | Result |
  |---|---|---|
  | `herd/ChmResizeFreshNodeVal.java.litmus` | JAM21 | Sometimes |
  | `herd/ChmResizeFreshNodeValAcquire.java.litmus` (tabAt as the JDK's acquire load) | JAM21 | Never |
  | `herd/ChmResizeFreshNodeVal.litmus` (HotSpot's code: STLR stores; LDAR table; LDR slots and LDAR `val`, address-dependent through EOR/ADD) | Arm | Never |
  | `herd/ChmResizeFreshNodeVal-nodep.litmus` (control: the same without the dependencies) | Arm | Sometimes |

  x86-TSO keeps loads in order and stores in order, so this message-passing shape cannot happen there.
  No jcstress run: this is not store buffering.
- Upstream: no issue found that mentions `tabAt`, `getObjectAcquire` or visibility (GitHub issue/PR search, GET).
  The default branch `master` (pushed 2026-11-25) still has the plain read at
  `ehcache-impl/src/unsafe/java/org/ehcache/impl/internal/concurrent/ConcurrentHashMap.java:789`.
  That file is identical to the 3.12.0 source; the copy is in `upstream/ConcurrentHashMap.master.java`.
  This is so even though master moved to Java 17 (commit 56135b0747, 2025-05-19).
  Open PR #3331 ("Remove sun.misc.Unsafe from ehcache-impl", 2026-10-16) says
  "`tabAt` now does an acquire read, as the JDK's map does (the fork used a plain read)". It is not merged.
- Confidence: high that it is spec-only: the herd results are unambiguous and the test reproduces.
  It would become a real bug only on a compiler or CPU that breaks address dependencies, which HotSpot on Arm/x86 does not do.

### F2. `remove` of a present key during a resize returns `null`, although it removes the key — LINCHECK-FALSE-POSITIVE (model)
- Test: `tests/ChmResizeRemoveTest.kt` (scenario 2 of `ChmResizeTest`, alone);
  logs: `out/logs/ChmResizeRemoveTest.jmm.log` (FAIL), `.sc.log` (PASS).
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(2, 20): null | |
  | put(3, 30): null | remove(2): **null** |
  | get(2): null | |

- Explanation:
  - This is the same publication as F1.
    `remove` meets the `ForwardingNode` and goes through `helpTransfer` (2386).
    `helpTransfer` makes volatile reads of `nextTable`, `table` and `sizeCtl` (2391-2392), and possibly of `transferIndex` (2394).
  - Back in `replaceNode`, `remove` reads `nextTab[0]` with a plain `tabAt`, locks the copied node (1151), and re-reads the slot.
    It then reads `e.val` (1160), gets `null`, and unlinks the node anyway (1169).
  - The volatile reads in `helpTransfer` follow the first plain read and precede the read of `val`.
    JAM21 orders the read through them ([V];po;[V]).
- Contract: `remove` @return, ConcurrentHashMap.java:1126-1127: "the previous value associated with {@code key}, or {@code null} if there was no mapping".
- Hardware/herd:

  | File | Model | Result |
  |---|---|---|
  | `herd/ChmResizeRemoveFreshNodeVal.java.litmus` (lock as a volatile CAS) | JAM21 | Never |
  | `herd/ChmResizeRemoveFreshNodeValLockAcq.java.litmus` (lock as an acquire CAS) | JAM21 | Never |
  | `herd/ChmResizeRemoveFreshNodeValNoLock.java.litmus` (no lock) | JAM21 | Never |
  | `herd/ChmResizeRemoveFreshNodeVal.litmus` (CASAL/STLR writer; LDR, LDAR, dependent LDR, dependent CASAL and LDAR reader) | Arm | Never |

  The checker allows what JAM21 and Arm forbid.
  This is addendum B1.3: plain reads around the volatile accesses of the same thread.
- Upstream: not applicable (checker issue). The same root as F1 is upstream-known through PR #3331.
- Confidence: high.

### F3. `remove` of a key that a concurrent `putIfAbsent` is inserting reads the new node's default `val` — JMM-SPEC-ONLY
- Test: `tests/FindingChmRemovePutIfAbsentTest.kt`;
  logs: `out/logs/FindingChmRemovePutIfAbsentTest.jmm.log` (FAIL), `.sc.log` (PASS).
  The random tests `ChmMapBasicTest` (jmm FAIL) and `HeapStoreTest` (jmm FAIL, store level) found it first.
- Scenario and results (the map's table is created in the constructor; there is no resize):

  | Thread 1 | Thread 2 |
  |---|---|
  | remove(3): **null** | putIfAbsent(3, 3): null |
  | get(3): **null** | |

  `ChmMapBasicTest` found the same failure with `replace(3, 1): null` as the post operation.
  At the store level, `HeapStoreTest` was minimized by Lincheck to
  `remove(3): StoreAccessException | putIfAbsent(3, 3): null`.
- Explanation:
  - Map level:
    - The writer, `putIfAbsent`, makes a volatile read of `table`, a plain read of the empty slot (789),
      the constructor's volatile write of `val` (655), and `casTabAt` (1048, 794).
      These are events T1:18 and T1:28 of the graph in the log.
    - The reader, `remove`, makes a volatile read of `table` (1141), a plain read of the slot (789), which sees the new node,
      then `synchronized (f)` (1151), a plain re-read of the slot, and a volatile read of `e.val` (1160).
      The `val` read returns `null` (events T0:8, T0:16, T0:20, T0:28, T0:34).
    - With `oldVal == null` it still unlinks the node (`setTabAt(tab, i, e.next)`, 1169) and returns `null`.
      It also skips `addCount(-1)` (1200-1202).
      So the mapping is gone, `remove` reports that there was none,
      and (from the source, not run) `size()` stays one too high.
  - Store level: `OnHeapStore.putIfAbsent` goes through `compute` (OnHeapStore.java:413).
    `compute` CASes a `ReservationNode` into the empty bin (ConcurrentHashMap.java:1933)
    and replaces it with the new node through `setTabAt`.
    `OnHeapStore.remove` goes through `computeIfPresent` (OnHeapStore.java:372; ConcurrentHashMap.java:1826).
    That passes the default `null` `val` (1851) to the store's function,
    whose `mappedValue.size()` (OnHeapStore.java:373) throws a `NullPointerException`,
    and `remove` rethrows it wrapped as `StoreAccessException`.
- Contract:
  - Map: `remove` @return, ConcurrentHashMap.java:1126-1127; and 84-90, as in F1.
  - Store: `Store.remove`, `sources/org/ehcache/core/spi/store/Store.java:173` says
    "@return {@code true} if the mapping existed and was successfully removed, {@code false} otherwise",
    and line 177 says "@throws StoreAccessException if the mapping can't be removed".
- Hardware/herd:

  | File | Model | Result |
  |---|---|---|
  | `herd/ChmRemoveFreshNodeVal.java.litmus` (map; monitor enter as an acquire CAS) | JAM21 | Sometimes |
  | `herd/ChmRemoveFreshNodeValVolatileLock.java.litmus` (monitor enter as a volatile CAS) | JAM21 | Never |
  | `herd/ChmRemoveFreshNodeValAcquireSlot.java.litmus` (tabAt as the JDK's acquire load) | JAM21 | Never |
  | `herd/ChmRemoveFreshNodeVal.litmus` (STLR + CASAL writer; LDAR, LDR, dependent CASAL and LDAR reader) | Arm | Never |
  | `herd/ChmComputeIfPresentFreshNodeVal.java.litmus` (store; monitor enter as an acquire CAS) | JAM21 | Sometimes |
  | `herd/ChmComputeIfPresentFreshNodeValVolatileLock.java.litmus` (monitor enter as a volatile CAS) | JAM21 | Never |
  | `herd/ChmComputeIfPresentFreshNodeVal.litmus` | Arm | Never |

  x86-TSO: as in F1, loads stay in order, so the outcome is Never.
  JAM21 has no monitors, so the verdict depends on how `synchronized` is encoded.
  As an acquire CAS (a lock only receives synchronizes-with edges, JLS 17.4.4) the outcome is allowed.
  As a volatile CAS the JAM21 push forbids it.
  If the lead takes the volatile encoding, F3 becomes LINCHECK-FALSE-POSITIVE (model).
  It is not a bug either way.
- Upstream: as for F1 (PR #3331 open, master unchanged). No issue about `StoreAccessException`/NPE in `remove`
  (the search hits #3209, #2854, #2159 and #1298 by title are about other paths).
- Confidence: medium on the class (it depends on the lock encoding); high that it cannot happen on HotSpot/Arm/x86.

### F4. `removeAllWithHash(4)` returns two mappings of one key, `[4=2, 4=3]` — BY-DESIGN
- Test: `tests/ChmRemoveAllWithHashTest.kt`, logs: `out/logs/ChmRemoveAllWithHashTest.{classic,sc,jmm}.log`, all FAIL.
  This is the classic run of `ChmMapTest`, minimized by hand; that run was still minimizing when its timeout ended it.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | putIfAbsent(4, 3): null | |
  | removeAllWithHash(4): [4=2, 4=3] | compute(4, 2): 2 |
  | get(4): null | |

  `compute`'s function is `if (old == null) v else null`.
- Explanation:
  - `removeAllWithHash` (ConcurrentHashMap.java:6454-6480) locks the bin's head and collects every node of the bin.
    It sets the slot to `null` and, instead of returning, loops until it finds the slot empty.
  - A `compute` that runs between two rounds inserts `4=2` into the emptied bin.
    The next round removes and returns that mapping too.
  - This is a plain interleaving bug, not a memory-model one.
- Contract:
  - ConcurrentHashMap.java:6449-6453 says "Remove and return all mappings for which the keys have the specified hashcode."
  - `EvictingConcurrentMap.java:50-56` says "Remove all entries for a given hashcode (as returned by {@code key.hashCode()})."
  - `CachingTier.invalidateAllWithHash` (`CachingTier.java:88-94`) says
    "Remove all mappings whose key have the specified hash code from the {@code CachingTier}, triggering the
    {@link InvalidationListener} if registered."
  - None of them promises atomicity.
  - Its callers in the heap tier are `OnHeapStore.invalidateAllWithHash` (OnHeapStore.java:974) and
    `OnHeapStore.silentInvalidateAllWithHash` (913), through `SimpleBackend.removeAllWithHash` (SimpleBackend.java:103-104).
    They invalidate the caching tier and pass each removed mapping to the invalidation listener or to the caller's function.
    Removing (and notifying) a mapping inserted during the call is an over-invalidation of a caching tier:
    the entry is fetched again from the authority tier, so it costs a miss, not data.
  - The maintainers' issue #2538 (open) even says "We invalidate too broadly. Right now a full bucket is invalidated".
- Hardware: not needed; `classic` reproduces it.
- Upstream: no report of the double return. #2181 (closed) and #2538 (open) discuss the bucket-wide invalidation.
- Confidence: high that the behaviour is real; medium on BY-DESIGN.
  A Javadoc that promises an atomic removal would make it a BUG-SC.

## Tool gaps and limitations met
1. **`IllegalAccessError` when an `Ehcache` is constructed inside the event-structure run.**
   The error is `failed to access class org.ehcache.shadow.org.terracotta.statistics.StatisticBuilder$AbstractStatisticBuilder from class org.ehcache.core.EhcacheBase`.
   It happens in `HeapCacheTest` and `CacheLifecycleTest`, under `sc` and `jmm` (crash).
   The same builder code works on the plain JVM: the warm-up in `EhcacheSupport.kt` builds and uses a cache.
2. **`CacheLifecycleTest` classic: "Non-determinism found. Probably caused by non-deterministic code (WeakHashMap, Object.hashCode, etc)"** (false failure).
   Probably the cache's service and statistics wiring (weak maps, identity hash codes) differs between invocations; not investigated further.
3. **`HeapStoreTest` jmm: internal `IllegalStateException: Check failed.` in `EventStructure.addObjectAllocationEvent`.**
   It happens while the library allocates the `NullPointerException` of F3.
   About 183,000 "Expected to replay event … but got Unlock" errors with stack traces follow it.
   The log is 300 MB; the invalid result had already been reported (crash after the observation).
4. **F2: the relaxed model allows a remove-during-resize outcome that JAM21 and the Arm model forbid** (false failure, B1.3).

Also met:
- `ChmMapTest` (with `compute` and `removeAllWithHash`) timed out after 120 s under all three checkers (B3: lock-heavy code).
  It was split into `ChmMapBasicTest` and `ChmRemoveAllWithHashTest`.
- `HeapCacheTest` classic timed out.
- "[WARN] Failed to get object field offset for field arg$1" appears in the `HeapStoreTest`, `StatusTransitionerTest` and `CacheLifecycleTest` logs.
  `arg$N` are the captured-argument fields of lambda classes; no effect on the results was seen.

## Notes
- **Origin of the weakening.** The fork's plain `tabAt` is a deliberate, documented downgrade
  ("getObjectAcquire is replaced by getObject for Java 8 compatibility", ConcurrentHashMap.java:265).
  In the same list, `putObjectRelease` became `putObjectVolatile`, which is stronger.
  The first run's JDK `ConcurrentHashMap` model false positive (a bin-head `remove` against a value replacement in another bin, store-buffering-like) did not show up here.
  The fork-specific shapes F1-F3 are new.
- **Bin-wide removal (from the source, not run).** `nodesAt` (6436-6447) collects every node of the bin, whatever its hash.
  So `removeAllWithHash(h)` also removes keys of other hashes that share the bin.
  This is the over-invalidation the maintainers note in #2538.
- `classic` was not run for the `jmm`-only candidates (F1-F3): `sc` passed, as the guide requires for them.
- `StatusTransitionerTest` lives in `package org.ehcache.core` (the class is package-private), so it runs as `org.ehcache.core.StatusTransitionerTest`.
- **A test that did not compile.** `FindingHeapStoreRemoveTest.kt`, a minimized store-level version of F3, did not compile.
  Compiled alone, it failed with "return type mismatch: expected 'Int?', actual 'MatchGroup?'" on `store.putIfAbsent(k, v, IgnoreBoolean())?.get()`;
  the same expression compiles in `HeapStoreTest.kt` when all tests are compiled together.
  Its `hunt-run-class` call had been issued before the compile result was read, so it ran a missing class (`ClassNotFoundException`).
  One call was left, not enough to compile and run a fixed version, so the file was deleted and `hunt-compile` of all tests still succeeds.
  The store-level evidence is Lincheck's own minimization in `out/logs/HeapStoreTest.jmm.log`.
- **Budget.** 17 of the 18 `hunt-*` calls were used: 1 fetch, 4 compiles, 12 `hunt-run-class` (one of them on the missing class).
  The structures were 4 and there were no jcstress runs. `hunt-herd` was run on 15 litmus files.
- `upstream/ConcurrentHashMap.master.java` is the default branch's copy of the fork (GET of raw.githubusercontent.com).
  It is used for the upstream comparison and is identical to `sources/`.
