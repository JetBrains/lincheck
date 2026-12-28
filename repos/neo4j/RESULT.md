# neo4j/neo4j — org.neo4j:neo4j-concurrent:2026.10.2, neo4j-common:2026.10.2, neo4j-id-generator:2026.10.2, neo4j-collections:2026.10.2

Scouting pass (brief: at most 12 `hunt-*` calls, at most 4 structures, no jcstress).
All 12 calls were used; every call ran with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`
(the neo4j class files are version 65, Java 21).
Everything under "Findings" is a **candidate** for the lead agent to re-verify; classifications are provisional.

## Scope

Chosen (GUIDE §3a order: relaxed access modes first, then "benign" races):

1. `org.neo4j.internal.id.indexed.SeqMpmcLongQueue` (neo4j-id-generator) —
   Vyukov's bounded MPMC queue over one `AtomicLongArray`:
   positions read with `getOpaque` and claimed with `weakCompareAndSetPlain`, data cells `setPlain`/`getPlain`,
   per-slot sequence numbers `setRelease`/`getAcquire`.
   The class Javadoc claims: "This makes the queue correct on relaxed memory architectures
   without requiring stronger ordering on the position counters or the data fields themselves."
2. `org.neo4j.memory.MemoryPoolImpl` (neo4j-common) — "A pool of memory that can be limited.
   The implementation is thread-safe."; the limit check is a volatile `addAndGet` of one counter followed by a
   `getAcquire` of the other (flag-then-check with a non-volatile read).
3. `org.neo4j.util.concurrent.ArrayQueueOutOfOrderSequence` (neo4j-concurrent) — synchronized writers that
   publish with `setRelease`, lock-free readers with `getAcquire`, and a cached reverse snapshot.
4. `org.neo4j.dbms.database.readonly.DatabaseReadOnlyChecker.Default` (neo4j-common) — a hand-rolled,
   deliberately unsynchronized cache of two volatile fields whose race the source comment calls benign.

Left out, with the reason:

- `WorkSync`, `BinaryLatch`, `AsyncEvents` (neo4j-concurrent), `DynamicConcurrentLongQueue` (id-generator),
  `HeapTrackingConcurrentHashMap/Set/LongHashSet/LongObjectHashMap` (neo4j-collections, a fork of the Eclipse
  Collections map; only the map and the shared base class were read): only volatile / atomic / `getAndSet`
  accesses, so `jmm` cannot differ from `sc` (GUIDE §3a.4); dropped for the 4-structure cap.
  `WorkSync` additionally depends on `parkNanos(10 ms)` timeouts (GUIDE §3 rule 4).
- `ConcurrentLongBloomFilter`: `VarHandle.getAndBitwiseOr` (known gap, GUIDE §5); `IndexedIdGenerator`
  (`highId.weakCompareAndSetRelease`), `FreeIdScanner`: need a page cache.
- Names from the brief that do not exist in 2026.10.2: `ConcurrentSparseLongBitSet`, `MpmcLongQueue`,
  `SpmcLongQueue` (`MpmcLongQueue` was removed upstream by commit 37b73ae270 "Switch to new primitive long queue").
- `size()` / `availableSpace()` / `takeInRange` of the queue (approximate by construction), statistics classes
  (`ThreadSafePeakMemoryTracker` says so itself), `LinkedQueuePool` ("Those are estimates").

## Results

Custom scenarios only (`iterations(0)`, at most 10,000 executions each) and litmus programs (`explore`);
no random scenarios. "checker error" = the event-structure checker aborted with an internal error (tool gap T1/T2).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingSeqMpmcOfferTakeSbTest | org.neo4j.internal.id.indexed.SeqMpmcLongQueue (capacity 2) | custom scenario; offer in one thread, takeOrDefault in the other | not run | PASS | FAIL | candidate F1: BY-DESIGN (store buffering; BUG-JMM-SB if `offer` is read strictly) |
| FindingSeqMpmcStaleEmptyTest | org.neo4j.internal.id.indexed.SeqMpmcLongQueue (capacity 2) | custom scenario; offers never overlap, two takers | not run | PASS | FAIL | candidate F2: BUG-JMM-WEAK |
| SeqMpmcSafetyLitmusTest | org.neo4j.internal.id.indexed.SeqMpmcLongQueue (capacity 2) | 3 litmus programs asserting "no value lost or duplicated": two takers; two offerers; offer-then-take in two threads | n/a (litmus) | not run | PASS (third program not exhausted) | NO-FINDING; its outcome histogram led to F2 |
| SeqMpmcSpuriousEmptyTest | org.neo4j.internal.id.indexed.SeqMpmcLongQueue (capacity 2) | custom scenario; two offerers and a take | FAIL | FAIL | FAIL | BY-DESIGN (Vyukov: "empty" while an earlier offer is in flight) |
| MemoryPoolCounterSbLitmusTest | org.neo4j.memory.MemoryPoolImpl | litmus: reserveHeapNoThrow; usedNative() ‖ reserveNativeNoThrow; usedHeap() | n/a (litmus) | PASS | FAIL | candidate F3: BUG-JMM-WEAK (latent: no HotSpot back end exhibits it) |
| MemoryPoolLimitLitmusTest | org.neo4j.memory.MemoryPoolImpl | litmus: reserveHeap(6) ‖ reserveNative(6) on a strict 10-byte pool | n/a (litmus) | not run | not run | not run (budget; expected to hit T1) |
| ReadOnlyCheckerStubTest | org.neo4j.dbms.database.readonly.DatabaseReadOnlyChecker.Default with a minimal ReadOnlyDatabases | custom scenario; isReadOnly ‖ makeReadOnly, isReadOnly; then isReadOnly | FAIL | FAIL | FAIL | candidate F4: BUG-SC |
| FindingReadOnlyCheckerLostUpdateTest | DatabaseReadOnlyChecker.Default with the real org.neo4j.dbms.database.readonly.DefaultReadOnlyDatabases | same scenario | FAIL | FAIL (checker error) | FAIL (checker error) | F4 confirmed by classic; sc/jmm TOOL-GAP (T1, T2) |
| FindingStaleReverseSnapshotTest | org.neo4j.util.concurrent.ArrayQueueOutOfOrderSequence | single-threaded program: set(number, meta) / constructor with missing numbers, then reverseSnapshot() | FAIL (plain JUnit run, no model checker) | FAIL (checker error) | FAIL (checker error) | candidate F5: BUG-SC (sequential); sc/jmm TOOL-GAP (T1) |
| OutOfOrderSequenceTest | org.neo4j.util.concurrent.ArrayQueueOutOfOrderSequence | 4 custom scenarios: offer against get / getHighestGapFreeNumber / highestEverSeen / reverseSnapshot | PASS | FAIL (checker error) | FAIL (checker error) | NO-FINDING (classic only); sc/jmm TOOL-GAP (T1) |

## Findings

### F1 (candidate). `SeqMpmcLongQueue`: one producer, one consumer — "full" and "empty" in the same execution — BY-DESIGN (provisional; BUG-JMM-SB under a strict reading)

- Test: `tests/SeqMpmcLongQueueTests.kt` (`FindingSeqMpmcOfferTakeSbTest`),
  logs: `out/logs/FindingSeqMpmcOfferTakeSbTest.jmm.log` (FAIL), `.sc.log` (PASS).
- Scenario and results (capacity 2; first row is the initial part):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(0): true | |
  | take(): 0 | offer(1): true |
  | take(): -1 | offer(2): false |

  `offer(2): false` needs two queued values, so it precedes the first take; then the second take must return 1.
  No sequential order explains the results.
- Explanation (line numbers of `SeqMpmcLongQueue.java`; `buffer[16]`/`buffer[18]` are the sequence numbers of slots 0/1):
  the consumer ends its first take with `buffer.setRelease(idx, pos + mask + 1)` (:104, event `T0:56`, writes 2 to
  `buffer[16]`) and starts the second with `buffer.getAcquire(idx)` (:91, `T0:70`), which reads 1 from `Init`
  (the constructor's value of `buffer[18]`) and returns `defaultValue` (:97);
  the producer ends `offer(1)` with `buffer.setRelease(idx, pos + 1)` (:80, `T1:25`, writes 2 to `buffer[18]`) and
  starts `offer(2)` with `buffer.getAcquire(idx)` (:67, `T1:39`), which reads 1 from `T0:26` (the initial offer)
  instead of the consumer's 2 and returns `false` (:73).
  Store buffering: each thread writes one sequence number in release mode and then reads the other in acquire mode;
  release/acquire gives no store→load ordering.
- Contract: `ConcurrentLongQueue.offer`: "The value may or may not be accepted, which will be signaled by the
  return value. @return true if the value was accepted, i.e. typically if there was space available in the queue,
  otherwise false." — this wording allows the `false`, which is why the provisional verdict is BY-DESIGN.
  `takeOrDefault`: "@return next value from this queue, or the defaultValue if there was no value available to take."
  Class Javadoc: "This makes the queue correct on relaxed memory architectures …";
  upstream commit b8dbe72a97: "Correct on relaxed memory architectures: ordering is established entirely by
  setRelease/getAcquire on the sequence numbers; position CAS only requires atomicity".
  Under sequential consistency this scenario has only linearizable results (`sc` PASS: with one thread per role
  "full"/"empty" can always be blamed on an operation that is still in flight); under the relaxed model it has not.
- Hardware: jcstress not run (scout mode). The shape needs only a store buffer: on x86 `setRelease` is a plain
  store and nothing locked sits between it and the next call's loads, so it should be reproducible there.
  herd7: `herd/SeqMpmcSbReleaseAcquire.java.litmus` (JAM21) Sometimes; `herd/SeqMpmcSb-arm.litmus` (AArch64,
  `DMB ISH; STR` then `LDAR`) Sometimes.
- Upstream: `SeqMpmcLongQueue.java` on the default branch `2026.10` is identical to the release; no public issue
  or pull request mentions the class. `IdCache` uses it for a single-slot cache of at most 128 ids
  (`IdCache.java:61-63`) and treats `false` / `defaultValue` as "not cached" / "cache miss".
- Verified: `jmm` FAIL and `sc` PASS on the minimized scenario; execution explained from the source lines and
  the graph; contract quoted; JAM21 and Arm model agree.
  Not verified: hardware reproduction; `classic` not run (not needed after `sc` PASS).
- Confidence: high that the behaviour exists under the JMM; whether it counts as a bug depends on how strictly
  `offer`'s "typically" is read.

### F2 (candidate). `SeqMpmcLongQueue.takeOrDefault` reports "empty" although the head is completely published and no offer is in flight — BUG-JMM-WEAK (provisional)

- Test: `tests/SeqMpmcLongQueueTests.kt` (`FindingSeqMpmcStaleEmptyTest`),
  logs: `out/logs/FindingSeqMpmcStaleEmptyTest.jmm.log` (FAIL), `.sc.log` (PASS).
  First seen as outcome `v1=-1 v2=1 d1=2` (47 of 5014 executions) of the third program of
  `SeqMpmcSafetyLitmusTest` (`out/logs/SeqMpmcSafetyLitmusTest.jmm.log`).
- Scenario and results (capacity 2; first row is the initial part):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | take(): -1 | offer(2): true |
  | | take(): 1 |

  Value 1 was removed by thread 2's take, which runs after thread 2's own `offer(2)` has returned;
  so whenever value 1 is gone, value 2 is queued, and thread 1 can never find the queue empty.
- Explanation: thread 1's take reads the take position with `buffer.getOpaque(TAKE_POSITION_OFFSET)` (:88,
  `T0:36`) and gets 1 from `T1:44`, the `weakCompareAndSetPlain` of thread 2's take (:93) — an opaque read of a
  plain-mode write creates no happens-before edge (the read's `hb` is still only `T-1:0`).
  It then reads slot 1's sequence number with `buffer.getAcquire(idx)` (:91, `T0:42`) and gets 1 from `Init`,
  missing `T1:25`, the `setRelease(idx, pos + 1)` (:80) of thread 2's **earlier** `offer(2)`;
  `diff < 0`, so it returns `defaultValue` (:97).
  The position counter carries the news that the consumer index moved, but not the publication that preceded it:
  message passing through a location that is deliberately left unordered.
- Contract: `ConcurrentLongQueue.takeOrDefault`: "Takes a value from this queue, or if no value was available
  returns the defaultValue which was passed in." A value was available in every interleaving.
  Class Javadoc: "… correct on relaxed memory architectures without requiring stronger ordering on the position
  counters …" — this outcome is exactly a consequence of the unordered position counter.
  Caveat: even under SC the algorithm answers "empty" while an *earlier offer is still in flight*
  (`SeqMpmcSpuriousEmptyTest`, FAIL/FAIL/FAIL, by design). F2 is different: both offers have returned
  (one of them before the threads start), and `sc` passes. If upstream regards any spurious "empty" as acceptable,
  this is BY-DESIGN; the callers in `IdCache` only lose a cache hit.
- Hardware: not reproducible on x86 (TSO keeps thread 2's two stores and thread 1's two loads in order).
  herd7 on the instruction sequences of HotSpot C2 for AArch64 (`getOpaque` = `LDR`, `getAcquire` = `LDAR`,
  `setRelease` = `DMB ISH; STR`, plain weak CAS = `CASL` or `LDXR … STLXR`, see `weakCompareAndSwapL` in the
  shared copy `$H/herd/hotspot/aarch64.ad:9575`):
  `herd/SeqMpmcStaleSeqAfterPosition-arm.litmus` Sometimes, `…-arm-llsc.litmus` Sometimes;
  control `…-arm-ldar-first.litmus` (position loaded with `LDAR`) Never.
  JAM21: `herd/SeqMpmcStaleSeqAfterPosition.java.litmus` Sometimes
  (herd's Java front end has no `weakCompareAndSetPlain`; the CAS write is written as `setOpaque`,
  which is also how the checker labels it).
- Upstream: as F1; commit b8dbe72a97 reports a 24-hour stress test on a Graviton CPU, which checks that values
  are neither lost nor duplicated (that property also holds here: `SeqMpmcSafetyLitmusTest` PASS under `jmm`,
  two of its three programs exhausted).
- Verified: `jmm` FAIL and `sc` PASS on the minimized scenario; explained from source lines and graph;
  JAM21 and the Arm model allow the distilled pattern.
  Not verified: observation on real ARM hardware; `classic` not run.
- Confidence: high that the JMM (and the Arm architecture) allow it; medium-low that upstream calls it a bug.

### F3 (candidate). `MemoryPoolImpl`: a heap and a native reservation can miss each other, so a strict limit can be exceeded — BUG-JMM-WEAK (provisional, latent)

- Test: `tests/MemoryPoolLitmusTests.kt` (`MemoryPoolCounterSbLitmusTest`),
  logs: `out/logs/MemoryPoolCounterSbLitmusTest.jmm.log` (FAIL), `.sc.log` (PASS).
- Program: thread 1 `pool.reserveHeapNoThrow(6); r1 = pool.usedNative()`,
  thread 2 `pool.reserveNativeNoThrow(6); r2 = pool.usedHeap()`.
  Outcomes (all executions, exhausted):
  SC `{(r1,r2) = (0,6), (6,6), (6,0)}`, one execution each;
  JMM the same three plus `(0,0)` — each thread misses the other's reservation.
- Explanation (`MemoryPoolImpl.java`): thread 1 `usedHeapBytes.addAndGet(bytes)` (:78, `T1:8`, volatile RMW) then
  `usedNativeBytes.getAcquire()` (:53, `T1:12`, reads 0 from the allocation `T0:7`);
  thread 2 `usedNativeBytes.addAndGet(bytes)` (:88, `T2:8`) then `usedHeapBytes.getAcquire()` (:48, `T2:12`,
  reads 0 from `T0:5`). Store buffering in which the writes are volatile but the reads are only acquire reads:
  volatile accesses are totally ordered among themselves, an acquire read is not part of that order.
  `reserveMemory` (:91-103) performs exactly these two accesses on the same fields:
  `long newCounterValue = poolCounter.addAndGet(bytes)` (:94), then
  `long localTotal = newCounterValue + complementPoolValue.getAcquire()` (:96) and `if (localTotal > max)` → throw.
  With a strict pool of 10 bytes, `reserveHeap(6)` ‖ `reserveNative(6)` would both compute `localTotal = 6`
  and both succeed: 12 bytes granted, no exception. In every interleaving at least one of them throws.
- Contract: class Javadoc "A pool of memory that can be limited. The implementation is thread-safe.";
  constructor "@param strict if true enforce limit by throwing exception";
  `MemoryPool.reserveHeap`: "@throws MemoryLimitExceededException if there is not enough free memory to fulfill
  the reservation".
  Against it: the upstream commit that introduced the pattern is titled "Make MemoryPoolImpl::reserveMemory less
  expensive and less strict (v2)" (0f8ce44ee4, 2024-02-19); before it the check was a volatile CAS loop.
- Hardware: no HotSpot back end I looked at can produce it.
  x86: `addAndGet` is `lock xadd`, a full barrier.
  AArch64 (C2): `addAndGet` = `LDADDAL` or `LDAXR … STLXR`, `getAcquire` = `LDAR`;
  herd7 `herd/MemoryPoolSb-ldaddal-ldar.litmus` Never, `herd/MemoryPoolSb-llsc-ldar.litmus` Never
  (control with a plain `LDR` after the LL/SC form: Sometimes).
  JAM21 allows it: `herd/MemoryPoolSbRmwAcquire.java.litmus` Sometimes, `…VolatileAcquire…` Sometimes,
  control `…VolatileVolatile…` Never.
  So the code is correct only because `getAcquire` happens to be compiled as strongly as a volatile read.
- Upstream: `MemoryPoolImpl.java` identical on `2026.10`; no public issue found.
- Verified: the access pattern is store buffering under the checker (`jmm` FAIL, `sc` PASS, both exhausted);
  source lines; contract quoted; JAM21 and Arm model checked with herd7.
  Not verified: the over-commit itself — `MemoryPoolLimitLitmusTest` (reserveHeap ‖ reserveNative on a 10-byte
  pool) compiles but was **not run** (no calls left); it is expected to die on tool gap T1, because building a
  `MemoryLimitExceededException` runs `Collectors.toMap` (`ErrorGqlStatusObjectImplementation.replaceNulls`).
- Confidence: high for "allowed by the access-mode semantics"; it is not observable on today's HotSpot.
  If the lead prefers: this sits between BUG-JMM-WEAK and JMM-SPEC-ONLY (JAM21 allows it, hardware does not).

### F4 (candidate). `DatabaseReadOnlyChecker.Default.isReadOnly()` can cache the old read-only flag next to the new update id — BUG-SC

- Tests: `tests/ReadOnlyCheckerStubTest.kt` (`org.neo4j.dbms.database.readonly.ReadOnlyCheckerStubTest`,
  the checker against a 15-line `ReadOnlyDatabases`): `classic`, `sc`, `jmm` all FAIL with the same results;
  `tests/ReadOnlyCheckerTests.kt` (`FindingReadOnlyCheckerLostUpdateTest`, the checker obtained from the real
  `DefaultReadOnlyDatabases.forDatabase`): `classic` FAIL with the same results and interleaving,
  `sc`/`jmm` checker error (T1, T2). Logs: `out/logs/*ReadOnlyChecker*`.
- Scenario and results (last row is the post part):

  | Thread 1 | Thread 2 |
  |---|---|
  | isReadOnly(): false | makeReadOnly(): void |
  | | isReadOnly(): false |
  | isReadOnly(): false | |

  `makeReadOnly()` is a configuration change followed by `DefaultReadOnlyDatabases.refresh()`.
  After it has returned, the same thread and every later caller are told the database is writable.
- Explanation (`DatabaseReadOnlyChecker.java:64-71`, both fields volatile; interleaving printed by `classic`):

  ```
  T1: globalUpdate = dbmsChecker.updateId()        -> 0      (:65)
  T1: lastUpdated != globalUpdate                  -> -1 != 0 (:66)
  T1: dbmsChecker.isReadOnly(..)                   -> false  (:67, right-hand side only)
  T2: makeReadOnly()                                          (refresh: new set, updateId 1)
  T2: globalUpdate = 1; lastUpdated -1 != 1; dbmsChecker.isReadOnly(..) -> true
  T2: readOnly = true                                         (:67)
  T1: readOnly = false                                        (:67)   <- older value overwrites the newer one
  T1: lastUpdated = 0                                         (:68)
  T2: lastUpdated = 1                                         (:68)   <- newer id is written last
  T2: return readOnly                              -> false   (:70)
  later: updateId() == lastUpdated == 1            -> return readOnly == false, no recomputation
  ```

  The cache stays wrong until the next `refresh()` (a later configuration or system-graph change, or the next
  `forDatabase` call, `DefaultReadOnlyDatabases.java:88`).
  By symmetry (not run) the same interleaving keeps a database read-only after it has been made writable.
- Contract: `DatabaseReadOnlyChecker.isReadOnly()`: "@return true if database is readonly, false otherwise."
  The method's own comment claims: "There exists a race whereby a database checker will observe an earlier
  update, but a later readOnly value. However, such a race just means that subsequent checks will fall through
  to dbmsChecker.isReadOnly() when they did not need to. In other words, the race is benign."
  The interleaving above is the opposite pairing (later update id, earlier value), and nothing falls through.
- Hardware: an ordinary interleaving of volatile accesses; no memory-model effect, no jcstress needed.
- Upstream: `synchronized` was removed from `isReadOnly` by commit d7407ed0cd (2021-10-20, "Unsynchronize
  DatabaseReadOnlyChecker isReadOnly"); the file on `2026.10` is identical to the release; no public issue found.
- Verified: reproduced by the mature checker on the real classes and by all three checkers on the stub;
  explained line by line; contract and the "benign" claim quoted.
  Not verified: how often two first-time checks straddle a refresh in a running server (needs two preemptions
  inside a few instructions), and the effect on a live database.
- Confidence: high.

### F5 (candidate). `ArrayQueueOutOfOrderSequence.reverseSnapshot()` is stale after `set(number, meta)` and after the constructor with missing numbers — BUG-SC (sequential; found by reading)

- Test: `tests/OutOfOrderSequenceTests.kt` (`FindingStaleReverseSnapshotTest`),
  log: `out/logs/FindingStaleReverseSnapshotTest.classic.log`. `classic` here is a plain JUnit assertion on the
  real JVM (the program has one thread; no model checker is involved). `sc`/`jmm` wrap the same function in
  `explore` and die on tool gap T1 before reaching the assertion.
- Output of the plain run ("stale" = `reverseSnapshot().highestGapFree() != getHighestGapFreeNumber()`):

  ```
  (a) set(5,meta):           gapFree=5 everSeen=5  reverse=0/0/[]      stale=true
  (b) new(10,8,meta,[7,9]):  gapFree=6 everSeen=10 reverse=10/10/[]    stale=true
  (c) set(5,meta,[]):        gapFree=5 everSeen=5  reverse=5/5/[]      stale=false   (control)
  (d) set(10,meta,[7,9]):    gapFree=6 everSeen=10 reverse=6/10/[7,9]  stale=false   (control)
  ```

- Explanation (`ArrayQueueOutOfOrderSequence.java`): the reverse snapshot is cached in the field
  `reverseSnapshot` (:36), filled by the three-argument constructor (:42-43) and by `reverseSnapshot()` (:137),
  returned as long as it is non-null (:127-130). `offer` (:66, :76) and `set(highestSeen, meta, missingNumbers)`
  (:104) reset it; `set(long number, Meta meta)` (:96-100) and the constructor that takes `missingNumbers`
  (:46-58, after `this(…)` has cached the snapshot of `startingNumber`) do not.
  In (b) the cached snapshot says "everything up to 10 is closed" while 7 and 9 are missing.
- Contract: `reverseSnapshot()` has no Javadoc. Its consumer upstream is
  `LogMetadataProviderImpl.getClosedTransactionSnapshot()` = `new TransactionIdSnapshot(lastClosedTx.reverseSnapshot())`,
  documented in `TransactionIdStore` as "@return current snapshot of closed and visible transaction ids";
  the commit that added the cache (2e2b2591b3, 2024-02-09) describes it as
  "every time new number is offered the field is reset to null".
  `set(number, meta)` is reached from `resetLastClosedTransaction` and `setLastCommittedAndClosedTransactionId`
  (`DefaultRecoveryService`), the four-argument constructor from `LogMetadataProviderImpl` after a recovery with
  not-closed transactions (added by 764b084b37, 2026-05-11, together with the three-argument `set`, which does
  reset the cache).
- Hardware: not applicable (single thread).
- Upstream: `ArrayQueueOutOfOrderSequence.java` on `2026.10` is identical; upstream's unit test covers neither
  path (`upstream/ArrayQueueOutOfOrderSequenceTest.java`); no public issue found.
- Verified: the stale values, on a plain JVM; the code path; the two controls.
  Not verified: whether a reader upstream actually asks for the snapshot between such a `set`/construction and
  the next `offer` (the first transaction that closes repairs the cache).
- Confidence: high for the behaviour, medium for its impact. Out of the hunt's core scope (not a concurrency bug),
  listed because it is cheap to confirm.

## Tool gaps and limitations met

- **T1 (new): Java records.** The event-structure checker aborts when checked code constructs a record:
  `[WARN] Failed to get object field offset for field number` followed by
  `[ERROR] Cannot get object offset of field number` (`UnsafeHolder.kt:274`, reached from
  `EventStructureStrategy.memoryInitializer` → `ObjectFieldMemoryLocation.read` → `readFieldViaUnsafe` on the first
  write to the field) and "Wow! You've caught a bug in Lincheck".
  Cause: `sun.misc.Unsafe.objectFieldOffset` throws `UnsupportedOperationException` for record (and hidden)
  classes. Hit by every `sc`/`jmm` run that touches `ArrayQueueOutOfOrderSequence`
  (`OutOfOrderSequence.NumberWithMeta`, `.Meta`, `.ReverseSnapshot` are records) and by the JDK's own
  `Collectors.CollectorImpl` (fields `supplier`, `accumulator`, … in the log) inside `DefaultReadOnlyDatabases`.
  `classic` is not affected. Logs: `FindingStaleReverseSnapshotTest.{sc,jmm}.log`,
  `OutOfOrderSequenceTest.{sc,jmm}.log`, `FindingReadOnlyCheckerLostUpdateTest.{sc,jmm}.log`.
  No reproducer written (scout mode); any test that does `new SomeRecord(1)` inside an operation should do.
- **T2 (new, JDK 21): JDK-internal capturing lambdas.** `InaccessibleObjectException: Unable to make field
  private final java.util.stream.MatchOps$MatchKind java.util.stream.MatchOps$$Lambda/….arg$1 accessible:
  module java.base does not "opens java.util.stream" to unnamed module`, thrown from
  `LincheckInstrumentation.ensureObjectIsTransformed` → `traverseObjectGraph` → `readFieldSafely` when checked
  code runs `Stream.anyMatch` (`DefaultReadOnlyDatabases.isReadOnly`, :55).
  `--add-opens java.base/java.util.stream=ALL-UNNAMED` might avoid it; not tried (no calls left), and T1 would
  still stop that test.
- **Spin loops on stale reads**: the third program of `SeqMpmcSafetyLitmusTest` (two threads, offer then take)
  was not exhausted in 10,000 invocations (5,014 completed executions, 4,892 discarded as inconsistent, 66 s);
  the two smaller programs were exhausted in 208 and 206 invocations.
- herd7's Java front end does not parse `weakCompareAndSetPlain` (commented out in `JavaLexer.mll`);
  the litmus file for F2 uses `setOpaque` for the write half.
- Observation, not a gap: the checker labels `weakCompareAndSetPlain` as an *Opaque* read/write pair
  (`FindingSeqMpmcStaleEmptyTest.jmm.log`, `T1:42`-`T1:44`), i.e. slightly stronger than the API promises.
- `[WARN] Failed to get object field offset for field arg$1` for the Kotlin lambdas of the litmus blocks,
  as in other repositories; no effect seen.
- The machine was not contended during this run: no call waited noticeably, the longest took 66 s.

## Notes

- Calls (12): `hunt-fetch` (4 coordinates); `hunt-compile` twice (the second after adding
  `FindingSeqMpmcStaleEmptyTest`); `hunt-run-class` for FindingSeqMpmcOfferTakeSbTest,
  MemoryPoolCounterSbLitmusTest, ReadOnlyCheckerStubTest, FindingStaleReverseSnapshotTest,
  SeqMpmcSafetyLitmusTest, FindingSeqMpmcStaleEmptyTest, FindingReadOnlyCheckerLostUpdateTest,
  SeqMpmcSpuriousEmptyTest, OutOfOrderSequenceTest — 22 test-method runs, one log each in `out/logs/`.
  Nothing was re-run; no jcstress; `hunt-herd` (no JVM) for the 13 files in `herd/`.
- The finding tests do not assert their failure: FAIL is the expected result of `jmm` (F1, F2, F3) or of all
  runs (F4, F5).
- `SeqMpmcSpuriousEmptyTest` (FAIL/FAIL/FAIL): thread 1 claims position 0 (`weakCompareAndSetPlain`, :69) and is
  preempted before `setPlain`/`setRelease` (:79-80); thread 2's `offer(2)` completes at position 1 and its
  `take()` returns -1 because slot 0 is not published. Inherent in the algorithm (no producer-index check on the
  empty path, unlike JCTools' `MpmcArrayQueue`); the reason why F1 uses one thread per role and F2 never overlaps
  two offers.
- `OutOfOrderSequenceTest` deliberately avoids reading through two accessors in one thread: `offer` publishes
  `highestEverSeen` (:62), `highestGapFreeNumber` (:65) and the cache reset (:66) one after the other, so a
  lock-free reader can see `getHighestGapFreeNumber() == 1` and then `reverseSnapshot().highestGapFree() == 0`
  under plain interleavings. From reading, not run; looks intended ("crude, synchronized implementation").
- From reading, not run: `new SeqMpmcLongQueue(1)` passes `requirePowerOfTwo`, but with one slot "filled at
  position p" and "free for position p + 1" are the same sequence number: sequentially `offer, offer` both return
  true (the second overwrites the first) and the next `takeOrDefault` loops forever (:98-99).
  `IdCache` passes the slot capacity (256 or 8192 with the constants in `IndexedIdGenerator`), never 1.
- Under JMM, release/acquire on `ArrayQueueOutOfOrderSequence` looks sound on paper (every writer holds the
  monitor, readers never write without it, the published objects are records with final fields), but the checker
  could not confirm it (T1).
- `upstream/` holds unmodified copies of the upstream files read for the upstream checks (branch `2026.10`);
  `herd/` holds the litmus files. herd7 results: MemoryPoolSb-ldaddal-ldar Never, MemoryPoolSb-ldaddal-ldr Never,
  MemoryPoolSb-llsc-ldar Never, MemoryPoolSb-llsc-ldr Sometimes, MemoryPoolSbRmwAcquire Sometimes,
  MemoryPoolSbVolatileAcquire Sometimes, MemoryPoolSbVolatileVolatile Never, SeqMpmcSb-arm Sometimes,
  SeqMpmcSbReleaseAcquire Sometimes, SeqMpmcStaleSeqAfterPosition Sometimes,
  SeqMpmcStaleSeqAfterPosition-arm Sometimes, SeqMpmcStaleSeqAfterPosition-arm-llsc Sometimes,
  SeqMpmcStaleSeqAfterPosition-arm-ldar-first Never.
- The AArch64 litmus files assume `getOpaque` is a plain `LDR`; that mapping is not in the shared
  `$H/herd/README.md` and was not checked against `aarch64.ad`. The other mappings are taken from that README
  and from `get_and_addLAcq` / `weakCompareAndSwapL` in `$H/herd/hotspot/aarch64.ad` (a jdk17u copy; the runs
  used JDK 21).
- No wrong tests were found or fixed; `MemoryPoolLimitLitmusTest` is the only class that was compiled but never run.
