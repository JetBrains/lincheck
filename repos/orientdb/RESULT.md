# orientechnologies/orientdb — com.orientechnologies:orientdb-core:3.2.58

## Scope
JDK 17 (the default) for every run.
`orientdb-core` has few relaxed accesses; the `lazySet` calls sit in the disk cache
(`AsyncReadCache`, its read buffer `BoundedBuffer` and write buffer `MPSCLinkedQueue`), in the open-file container
`OClosableLinkedContainer` and in the WAL. The hand-written synchronizers are built from volatile/CAS accesses
plus JDK classes (`LongAdder`, `ConcurrentHashMap`, `StampedLock`). Four structures were chosen:

- `orient.core.storage.cache.chm.writequeue.MPSCLinkedQueue` — the only lazySet-based structure that can be
  tested on its own (category 1 of GUIDE §3a): `offer` links the old tail with `lazySet` (`Node.java:22`),
  `poll` advances the head with `lazySet` (`MPSCLinkedQueue.java:27, 41`).
  Contract: the class name (many producers, single consumer) and its use: `poll` is called only by the
  drain methods that run under the eviction lock (`AsyncReadCache.java:457, 469`),
  `offer` by every thread that adds a page (`AsyncReadCache.java:385`).
  There is no Javadoc.
- `common.concur.lock.OReadersWriterSpinLock` — a "set my flag, check yours" readers-writer lock (category 3):
  the reader increments a `LongAdder` and reads `tail` (`OReadersWriterSpinLock.java:130-133`); the writer swaps
  `tail` and waits for `LongAdder.sum() == 0` (lines 179-193). It is the write cache's file-table lock
  (`OWOWCache.java:327`, 25 acquire sites) and the lock of `OPartitionedLockManager(useSpinLock = true)`.
  No Javadoc beyond the author tag; the contract is the evident one of a readers-writer lock: no reader inside
  while a writer is inside.
- `common.concur.lock.ScalableRWLock` (Ramalhete/Correia C-RW-WP) — the same flag protocol with per-reader
  `AtomicInteger` states and a `StampedLock`; used as the compaction lock of `AtomicOperationsTable` and the WAL's
  segment lock. Class Javadoc: "A Read-Write Lock that is scalable with the number of threads doing Read"
  (`ScalableRWLock.java:39`).
- `orient.core.storage.impl.local.paginated.wal.common.deque.MPSCFAAArrayDequeue` — the WAL's record queue,
  a fetch-and-add array queue built from volatile/CAS accesses (category 4; its one `lazySet`, `Node.java:19`,
  fills the first slot of a new node, reached only after 1024 offers). Thread roles from
  `CASDiskWriteAheadLog`: loggers `offer` and `peekLast` (lines 1202, 1385), readers `peekFirst` (419, 671),
  only the writer thread `poll`s and `peek`s (1686, 1836).

Left out:
- `AsyncReadCache` itself: needs an `OByteBufferPool` (direct memory) and an `OWriteCache` (files).
  Its drain-status protocol (`drainStatus.lazySet(REQUIRED)` then `tryLock`, lines 387-434) is the
  ConcurrentLinkedHashMap pattern; under relaxed memory a write event can stay queued with status `IDLE`, which only
  delays LRU bookkeeping until the next write — no documented guarantee to test against.
- `BoundedBuffer`/`StripedBuffer` (a copy of an older Caffeine read buffer): lossy by design ("The producer does not
  retry or block when unsuccessful due to a failed CAS or the buffer being full", `BoundedBuffer.java:37-38`), and
  `StripedBuffer` hashes threads with a static `probeGenerator` (`StripedBuffer.java:89`), static state that
  survives between invocations (addendum B3).
- `OClosableLinkedContainer`: `evict()` calls the `Orient.instance()` singleton on every drain
  (`OClosableLinkedContainer.java:760, 798`), and its read buffers are lossy by design (lines 58-62).
- `LRUList`, `WTinyLFUPolicy`: not thread-safe, used under the eviction lock.
- `OOneEntryPerKeyLockManager`, `OPartitionedLockManager`, `ONotThreadRWLockManager`: maps of JDK locks;
  `OPartitionedLockManager` reads the static `OGlobalConfiguration` in a field initializer
  (`OPartitionedLockManager.java:46-48`).
- `CASObjectArray` (CAS only, no Javadoc), `CASDiskWriteAheadLog` (files), `common.directmemory` (off-heap).

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| MPSCLinkedQueueTest | com.orientechnologies.orient.core.storage.cache.chm.writequeue.MPSCLinkedQueue | offer / poll (consumer group); 1 custom + 3 random scenarios, 2×2 | PASS (1st config) | TIMEOUT (1st config); not run | TIMEOUT (1st config); PASS | NO-FINDING |
| MPSCFAAArrayDequeueTest | com.orientechnologies.orient.core.storage.impl.local.paginated.wal.common.deque.MPSCFAAArrayDequeue | offer, peekFirst, peekLast / poll, peek (consumer group); 1 custom + 3 random, 2×2 | not run | not run | PASS | NO-FINDING |
| OReadersWriterSpinLockTest | com.orientechnologies.common.concur.lock.OReadersWriterSpinLock | write / read critical sections; 2 custom + 2 random | PASS | FAIL (tool) | FAIL (tool) | TOOL-GAP |
| OReadersWriterSpinLockLitmusTest | com.orientechnologies.common.concur.lock.OReadersWriterSpinLock | litmus: writer ×2 vs reader; writer vs writer | not run | PASS | TIMEOUT (2000 inv.); FAIL (400 inv.) | candidate F1 |
| FindingSpinLockReaderEntersTest | com.orientechnologies.common.concur.lock.OReadersWriterSpinLock | litmus: one write vs one read | PASS | PASS (exhaustive) | FAIL (exhaustive) | JMM-SPEC-ONLY (F1) |
| ScalableRWLockTest | com.orientechnologies.common.concur.lock.ScalableRWLock | write / read critical sections; 2 custom + 2 random | PASS | FAIL (tool) | FAIL (tool) | TOOL-GAP |
| ScalableRWLockLitmusTest | com.orientechnologies.common.concur.lock.ScalableRWLock | litmus: writer ×2 vs reader; writer vs writer | not run | not run | PASS (partial) | NO-FINDING |

Details:
- `MPSCLinkedQueueTest`, first configuration (custom scenario + 8 random scenarios of 2×3 operations, 1000
  invocations): `jmm` and `sc` hit the 120 s timeout in scenario 3 and 6 of 9, without a failure before;
  `classic` passed all 9 (`out/logs/MPSCLinkedQueueTest.*.config1.log`).
  Shrunk to 3 random scenarios of 2×2 and 500 invocations: `jmm` passed in 31 s.
  The `sc.log`/`classic.log` files are the first configuration's.
- Lock tests with the Lincheck operation API fail under `sc` and `jmm` in their first scenario, at the first
  ThreadLocal access, with an internal checker error (see Tool gaps).
  The litmus tests start fresh threads in every execution and avoid it.
  In the litmus tests `explore` reports whether the execution space was exhausted:
  `OReadersWriterSpinLockLitmusTest` `sc` (2000 invocations): writer×2-vs-reader not exhausted (1582 executions,
  outcomes 22 and 11), writer-vs-writer exhausted (12, all 22). `jmm` with 2000 invocations timed out at 180 s
  (`jmm.config1.log`); with 400: outcomes 21, 12, 20, 10, 02, 01 besides 22, 11, 00 — candidate F1.
  `ScalableRWLockLitmusTest` `jmm` (400 invocations): writer×2-vs-reader not exhausted (387 executions, all 22,
  so the reader-first executions were not reached), writer-vs-writer exhausted (78, all 22).
- `FindingSpinLockReaderEntersTest`: `sc` exhausted 257 executions, outcomes {11: 206, 00: 51};
  `jmm` exhausted 669 executions, outcomes {11: 615, 00: 52, 10: 1, 01: 1}; `classic` 5000 invocations PASS.

## Findings
### F1. `OReadersWriterSpinLock` lets a reader in beside a writer: `LongAdder.increment()` is a release CAS — JMM-SPEC-ONLY
- Test: `tests/FindingSpinLockReaderEntersTest.kt` (programs in `tests/LockLitmus.kt`),
  logs: `out/logs/FindingSpinLockReaderEntersTest.{jmm,sc,classic}.log`;
  first seen in `out/logs/OReadersWriterSpinLockLitmusTest.jmm.log`.
- Scenario and observed results: a fresh lock and two plain fields `x = y = 0`.

  | Writer thread | Reader thread |
  |---|---|
  | `acquireWriteLock(); x = 1; y = 1; releaseWriteLock()` | `acquireReadLock(); a = x; b = y; releaseReadLock()` |

  A lock that excludes the writer allows `ab` = `00` or `11` only. `jmm` also produces `10` and `01`
  (exhaustive: 2 of 669 executions); `sc` (exhaustive, 257 executions) and `classic` never do.
- Explanation (execution graph in `FindingSpinLockReaderEntersTest.jmm.log`, first bad execution):
  - Reader, `acquireReadLock`: `distributedCounter.increment()` (`OReadersWriterSpinLock.java:130`) runs
    `LongAdder.add` (`LongAdder.java:87`), which updates `base` with `Striped64.casBase`
    = `BASE.weakCompareAndSetRelease` (`Striped64.java:181`, JDK 17): event T2:18-20, **Release** CAS 0 → 1.
    Then `tail.get()` (line 132), a **Volatile** read, returns the constructor's unlocked node `WNode#5`
    (rf T0:19), and its `locked` flag is `false` (line 133): the reader enters.
  - Writer, `acquireWriteLock`: `node.locked = true` (line 179), `tail.getAndSet(node)` (line 181, Volatile RMW,
    T1:22-24, writes `WNode#21`), predecessor unlocked, then `distributedCounter.sum()` (line 191) reads
    `cells` = null and `base` = **0** (Volatile, `LongAdder.java:121-122`, rf the initial value T0:20): the writer
    enters too, writes `x = 1` (T1:42), and the reader reads `x = 1`, `y = 0`.
  - Coherence: `tail` T0:19 → T1:24 and `base` T0:20 → T2:20; each thread read the other's location before the
    other's write: store buffering. A release write orders only the accesses *before* it; nothing orders the
    reader's later volatile read of `tail` after its release CAS. With a volatile CAS (JDK 8's
    `UNSAFE.compareAndSwapLong`, jdk8u `Striped64.java:171`) the two volatile RMWs and reads would be totally ordered
    and the outcome impossible.
  - herd7: `herd/SpinLockReaderEnters.java.litmus` (release CAS; volatile read || volatile RMW; volatile read)
    — JAM21 **Sometimes**; the same with a volatile CAS, `herd/SpinLockReaderEntersVolatile.java.litmus` — **Never**.
    So JAM21 agrees with the checker, and the outcome hinges on the release mode of `casBase`.
- Contract: no Javadoc on the class; the evident readers-writer contract (the write cache takes the write lock
  for every change of its file table, e.g. `OWOWCache.java:431, 472, 585`). On the JDK side, `LongAdder` promises no
  ordering: it "is usually preferable to AtomicLong when multiple threads update a common sum that is used for
  purposes such as collecting statistics, not for fine-grained synchronization control" (`LongAdder.java:48-51`).
- Hardware: not observable with HotSpot. On AArch64 C2 compiles the weak release CAS to `CASL`, or to
  `LDXR`/`STLXR` without LSE (jdk17u `aarch64.ad` `weakCompareAndSwapL`: `cmpxchg(..., acquire false,
  release true, weak true)`; `MacroAssembler::cmpxchg`), and volatile loads to `LDAR`; a release store followed by
  `LDAR` is ordered: `herd/SpinLockReaderEnters-casl.litmus` and `-llsc.litmus` — Arm **Never**. On x86-64 every CAS
  is `LOCK CMPXCHG`, a full fence: `herd/SpinLockReaderEnters.x86-litmus` — x86-TSO **Never**; no jcstress run
  (it cannot show what x86-TSO forbids). POWER and non-HotSpot JVMs were not checked.
- Upstream: not found (issue search for `OReadersWriterSpinLock`: #6099 and #5826 are about CPU use and a
  hang); the reader and writer paths are unchanged on the `develop` and `3.2.x` branches.
- Confidence: high that the Java access-mode semantics allow it (checker and JAM21 agree, exhaustive search);
  high that HotSpot on x86-64 and AArch64 cannot produce it. Latent: the lock is correct by the specification on
  JDK 8 and only by HotSpot's code generation on JDK 9+. The cheap fix would be a volatile read-modify-write
  (e.g. an `AtomicLong`) or `VarHandle.fullFence()` after the increment.

## Tool gaps and limitations met
- **ThreadLocal state is not replayable by the event-structure checker.** Both locks keep per-thread state in a
  `ThreadLocal` (`OReadersWriterSpinLock.java:41-43`, `ScalableRWLock.java:110`). With the operation API the
  checker re-executes on the same worker threads, finds the value the previous execution stored in the thread's
  `ThreadLocalMap`, and aborts: "Expected to replay event … Alloc(OModifiableInteger@7) but got
  Read^req(OModifiableInteger@21::value)" (`OReadersWriterSpinLockTest.sc.log`), "… Alloc(AtomicInteger@15) but got
  Read^req(ReadersEntry@27::state)" (`ScalableRWLockTest.sc.log`), in the first scenario (the initial `write()` of the
  spin lock, the parallel `read()` of `ScalableRWLock`), under `sc` and `jmm` alike
  ("Wow! You've caught a bug in Lincheck"). `classic` is not affected.
  Workaround used: litmus programs that start fresh threads in every execution (`tests/LockLitmus.kt`).
- Exploration cost: 2×3-operation random scenarios of `MPSCLinkedQueue` and a 2000-execution `jmm` litmus of
  `OReadersWriterSpinLock` (≈700 events per execution: `LongAdder`, `ConcurrentHashMap`, `LockSupport`) did not
  finish in 120/180 s; both were shrunk once. The litmus explorations of the writer×2-vs-reader programs were not
  exhaustive.

## Notes
- First-run copies: `MPSCLinkedQueue` is the classic Vyukov/JCTools-style MPSC linked queue (the first run's JCTools
  `MpscLinkedQueue` had no finding; none here). `BoundedBuffer` is an older Caffeine read buffer and
  `AsyncReadCache`/`OClosableLinkedContainer` copy ConcurrentLinkedHashMap's drain-status protocol; neither was
  tested here (see Scope), and the first run's Caffeine finding F05 concerns `BoundedLocalCache`, not the buffer.
- Not tested, for the record: `LongAdder.sum()` is documented as not an atomic snapshot (`LongAdder.java:112-116`).
  By reading the code, a writer could also compute 0 under sequential consistency while a reader holds the lock,
  if a backing-off reader's increment lands in `base` (read by `sum()` before it) and its decrement in a cell
  created in between by contention of two more readers (read after it): five threads, beyond the checker's
  reach here. A hypothesis, not a candidate.
- Budget: 16 of 18 `hunt-*` calls (1 fetch, 5 compiles, 10 class/method runs, the last one `classic` of the
  finding test); `hunt-herd` runs are free; no jcstress run.
