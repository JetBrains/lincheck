# apache/hbase — org.apache.hbase:hbase-common:2.6.7

## Scope
`hbase-common` 2.6.7 on JDK 17. The module contains no relaxed-order accesses: no `lazySet`, `putOrdered*`,
`set/getRelease/Acquire/Opaque` or `VarHandle`; the only field updater is `Counter`'s CAS.
So the tests aim at plain fields shared through locks or through volatile publication (`GUIDE.md` §3a items 2–4),
four structures:

- `org.apache.hadoop.hbase.util.IdLock`: a sparse lock per `long` id. In 2.6.7 it lives in `hbase-common`;
  the brief listed it under `hbase-server`. Its `Entry` objects have plain `locked`/`numWaiters`/`holder`
  fields, guarded by the entry's monitor. A fresh entry is published through a `ConcurrentHashMap`.
  Waiters use `wait`/`notify`.
  Javadoc: "Allows multiple concurrent clients to lock on a numeric id with a minimal memory overhead."
- `org.apache.hadoop.hbase.types.CopyOnWriteArrayMap`: synchronized writers publish a new `ArrayHolder` through a
  volatile field. Lock-free readers read array slots and the non-final `COWEntry.key/value` with plain loads.
  Javadoc: "In order to make concurrent reads and writes safe this does a copy on write. There can only be one
  concurrent write at a time."
- `org.apache.hadoop.hbase.util.Counter` (deprecated striped counter): CAS on volatile cells. A contended add doubles
  the cell array, which is filled with plain stores and published through a final field and a CAS.
  Javadoc: "High scalable counter. Thread safe."
- `org.apache.hadoop.hbase.util.KeyLocker` over `WeakObjectPool`/`ObjectPool`: one `ReentrantLock` per key.
  ObjectPool's Javadoc says "A thread-safe shared object pool". The GC-dependent parts (weak references,
  `ReferenceQueue`) are kept out by holding every created lock strongly (`WeakObjectPoolLockTest`).

Left out:
- `ByteBuffAllocator`: pooled direct (off-heap) buffers.
- `nio.RefCnt`: delegates to the shaded Netty `AbstractReferenceCounted`, which the first run tested
  (`repos/netty`, F3/F4); not repeated.
- `SoftObjectPool` and `FastStringPool`: GC-dependent by design (soft/weak keys and values).
- `ChoreService`/`ScheduledChore`: thread pools.
- `EnvironmentEdgeManager`, `DictionaryCache`, `CodecPool`: static state.
- `AtomicUtils.updateMin/updateMax`: a single CAS loop.
- `KeyLocker.acquireLocks`: uses `Arrays.sort`, a known gap of the checker.
- `IdLock.tryLockEntry`: wall-clock timeouts.
- `hbase-server` (LruBlockCache, ChunkCreator, MVCC): not fetched. Its closure is large, and its lock-based
  structures would hit the same slowness as IdLock.

Threading contracts: all four classes are documented (quoted above) or evidently used as thread-safe; no role
restrictions apply, so every operation may run in any thread.

## Results
Settings: 2 threads; checker timeout 120 s. Random scenarios use 2 operations per thread, 1 before and 1 after.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| CopyOnWriteArrayMapTest | org.apache.hadoop.hbase.types.CopyOnWriteArrayMap | put, putIfAbsent, remove, get, firstKey, ceilingKey; 8 random + 1 custom, 1000 executions each | not run | not run | PASS | NO-FINDING |
| CounterTest | org.apache.hadoop.hbase.util.Counter | add, increment, get, set; 8 random + 1 custom, 1000 each | not run | not run | PASS | NO-FINDING |
| IdLockTest (v1) | org.apache.hadoop.hbase.util.IdLock | inc (lock, isHeld, plain counter, release); 4 random + custom 2×2 + 1 after, 500 each | PASS | TIMEOUT | TIMEOUT | — (superseded) |
| IdLockTest (v2) | org.apache.hadoop.hbase.util.IdLock | inc; 2 custom (inc ‖ inc, then inc; inc, inc ‖ inc), 2000 each | PASS | TIMEOUT | TIMEOUT | — (superseded) |
| IdLockTest (v3, final) | org.apache.hadoop.hbase.util.IdLock | inc; the same 2 custom scenarios, at most 300 executions each | not run | not run | PASS | NO-FINDING (bounded) |
| FindingIdLockStaleHolderTest | org.apache.hadoop.hbase.util.IdLock | custom: lockUnlock(); held() ‖ lockUnlock() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| KeyLockerTest | org.apache.hadoop.hbase.util.KeyLocker (WeakObjectPool) | inc (acquireLock, plain counter, unlock); 4 random + 1 custom, 500 each | PASS | FAIL (internal error) | FAIL (internal error) | TOOL-GAP |
| WeakObjectPoolLockTest | org.apache.hadoop.hbase.util.WeakObjectPool (KeyLocker.acquireLock rebuilt) | inc (purge, get, lock, plain counter, unlock); 2 custom, at most 300 each | not run | not run | PASS | NO-FINDING |

`not run` for `sc`/`classic` means `jmm` passed (`hunt-run-class` stops there). The three IdLockTest versions are
one test class whose scenarios were shrunk after the timeouts. Logs: `out/logs/IdLockTest-v1.*.log` and
`IdLockTest-v2.*.log`. `IdLockTest.jmm.log` is v3. `IdLockTest.sc.log` and `IdLockTest.classic.log` are left
over from v2 and match the `-v2` copies.

## Findings

### F1. `IdLock.isHeldByCurrentThread` returns `true` after the caller released the id, while another thread waits for it — BUG-SC
- Test: `tests/FindingIdLockStaleHolderTest.kt`. Logs: `out/logs/FindingIdLockStaleHolderTest.{classic,sc,jmm}.log`
  (all FAIL with the same results). Explanation: `explanations/F1.md`; state table: `stories/F1.json`.
- Scenario and results (id 2 throughout):

  | Thread 1 | Thread 2 |
  |---|---|
  | lockUnlock(): void | lockUnlock(): void |
  | held(): true | |

  `lockUnlock()` is `getLockEntry(2)` followed by `releaseLockEntry(entry)`; `held()` is `isHeldByCurrentThread(2)`.
  Between operations no thread holds id 2, so every sequential order gives `held(): false`.
- Explanation (interleaving from the classic report, the same under `sc` and `jmm`):
  1. Thread 1's `putIfAbsent` inserts a fresh entry (`locked = true`, `holder` = Thread 1), `IdLock.java:77,79,113`.
  2. Thread 2's `putIfAbsent` returns that entry. Under its monitor Thread 2 sees `locked`, sets `numWaiters = 1`
     and calls `wait()` (`IdLock.java:79-85`).
  3. Thread 1's `releaseLockEntry` sets `locked = false` (`:186`). There is a waiter, so it calls `notify()` (`:187-188`).
     The entry stays in the map, and `holder` is not reset.
  4. Thread 1's `isHeldByCurrentThread(2)` gets the entry from the map (`:200`) and takes the monitor before
     Thread 2 does. It returns `currentThread.equals(entry.holder)` (`:205`), which is `true`; `locked` is never read.
  5. Thread 2 wakes up and sets `locked = true` and `holder` = Thread 2 (`:103-105`).

  All accesses happen under the entry's monitor, so this is an interleaving bug with no memory-model component.
  A fix: `return entry.locked && currentThread.equals(entry.holder);`, or reset `holder` in `releaseLockEntry`.
- Contract: `IdLock.java:196`, "Test whether the given id is already locked by the current thread."
  The method's caller is `ProcedureExecutor.getLockEntryForRollback` (`hbase-procedure`, `rel/2.6.7`,
  `ProcedureExecutor.java:1511-1528`). It takes the procedure's lock only if this method returns `false`:
  "Returning null means we have already held the execution lock".
  Its comment says that "the lock here is necessary to prevent race between us and the force update thread",
  which waits for the same lock in `forceUpdateProcedure` (line 281).
  A wrong `true` lets a rollback step run without the lock while the woken thread takes it.
  That consequence is read from the code; it was not run.
- Hardware: not applicable (no reordering involved); no jcstress or herd7 run.
- Upstream: not found. A JIRA search of the HBASE project for `isHeldByCurrentThread` and "IdLock" finds HBASE-7160
  (2012, Won't Fix: the busy loop and an entry leaked on interrupt), HBASE-21292/HBASE-22706 (hang on interrupt) and
  HBASE-13903, none about the holder. `holder` and `isHeldByCurrentThread` were added by HBASE-21351
  (commit 62fe365934, 2018). `master` has the same `releaseLockEntry`/`isHeldByCurrentThread`.
- Confidence: high that the method answers `true` after the caller's release: three checkers, an exact interleaving,
  and the code shows it directly. Medium on the practical impact; a ProcedureExecutor test with a force-update thread
  waiting on a sub-procedure's lock would raise it.

## Tool gaps and limitations met
- **GC and weak references (KeyLockerTest)**: `sc` and `jmm` stopped with Lincheck's internal error
  "Expected to replay event with label [0, 156] Read^req(WeakObjectPool@6::purgeLock) but got
  Read^req(WeakObjectPool@6::referenceCache)" at `ObjectPool.purge(ObjectPool.java:124)`.
  When two threads race in `ObjectPool.get`, the loser's lock is discarded, as documented: "the excessive objects
  are just discarded" (`ObjectPool.java:41`). Its `WeakReference`, registered with `staleRefQueue`, is cleared and
  enqueued by a GC. In a later replay `ReferenceQueue.poll()` returns it and `purge` takes another path.
  The checker does not model GC (`LINCHECK-OPEN-DEFECTS.md` L21: "Clearing by the GC is not modelled at all").
  The test cannot keep the discarded lock reachable, because KeyLocker's factory is private.
  `WeakObjectPoolLockTest` rebuilds `acquireLock` on the same `WeakObjectPool` with a factory that keeps every lock
  reachable. It passes `jmm`. `classic` passed KeyLockerTest.
- **Lock-heavy code is slow under `sc`/`jmm` (L26)**: IdLock does a `ConcurrentHashMap.putIfAbsent`/`get`/`remove`,
  monitors and `wait/notify` per critical section. Three or four critical sections on one id did not finish within
  120 s at 500–2000 executions per scenario. The final IdLockTest explores at most 300 executions per scenario
  (`jmm` PASS in 114 s), so it is a bounded check, not an exhaustive one. WeakObjectPoolLockTest uses the same bound.
- `[WARN] Failed to get object field offset for field arg$1 / arg$2` appears in the `sc`/`jmm` logs of every test
  that goes through a `ConcurrentHashMap`: IdLock, KeyLocker and WeakObjectPool, but not CopyOnWriteArrayMap or
  Counter. The `arg$n` names are those of the captured fields of a lambda class, which the checker could not
  resolve. No failure was attributed to the warning, and the tests that print it also pass.

## Notes
- Under the checker `System.identityHashCode` is constant, so every `Counter.add` starts at the same cell. Only a
  failed CAS moves an add to another cell and triggers the array doubling. The custom scenario exercises that path
  with two threads. `Counter.get()` sums the cells without a snapshot, like `LongAdder.sum()`; three threads would be
  needed to make it disagree with a linearizable counter, and that was not tried.
- Keys and values start at 2 (`GUIDE-RUN2.md` §6, a hash code of 1 becomes 0).
- `CopyOnWriteArrayMap.ArrayKeySet.contains(o)` compares `o` with the entries' *values*, not keys
  (`CopyOnWriteArrayMap.java:448`: `current.entries[i].getValue().equals(o)`), so `keySet().contains(key)` answers
  the wrong question. This is a sequential bug, out of scope for this hunt, seen by reading and not run.
- No first-run structure (JCTools, Agrona, ConcurrentLinkedHashMap copies) is present in `hbase-common`.
  `RefCnt` reuses Netty's reference counting, which the first run tested in `repos/netty`.
- `hunt-*` calls used: 12 of 18 (1 fetch, 3 compiles, 8 `hunt-run-class`).
