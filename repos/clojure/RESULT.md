# clojure/clojure — org.clojure:clojure:1.12.6

Scout pass: 8 of the 10 allowed `hunt-*` calls, 3 structures, JDK 17, no jcstress.
Every entry under "Findings" is a *candidate* for the lead to re-verify.

## Scope

Clojure's Java runtime (`clojure.lang`) uses no `lazySet`, `putOrdered*`, `VarHandle`, `Unsafe` or field updaters
(the GUIDE §3a grep over `sources/` has no hits), so relaxed memory can only matter in its hand-rolled lazy
initialisation and racy caches over plain fields.
The three structures were picked after reading the sources:

1. `clojure.lang.Range` — the chunked seq behind `(range ...)` when an argument is not a fixed-precision integer
   (`core.clj:3056-3067`; integer arguments give the immutable `LongRange`).
   Three lazily filled **volatile** fields (`Range.java:31-33`), so only plain interleavings matter (§3a.4);
   reading showed that two of them are published in the wrong order.
2. `clojure.lang.ASeq` (through `clojure.lang.PersistentList`) — the hash caches `_hash` / `_hasheq`
   are **plain** fields read twice (`ASeq.java:72-97`): a racy cache (§3a.2).
3. `clojure.lang.LazySeq` — hand-rolled double-checked locking: plain `s` / `sv` / `fn` behind the `lock` field,
   which is volatile since 1.12.4 (`LazySeq.java:25-28, 55-106`) (§3a.2).
   The checkers could not test it: tool gap G1.

Read but not run (structure cap), with the reason:

- `Delay` — same protocol as `LazySeq`: plain `val` / `exception` / `fn` behind `volatile Lock lock`
  (`Delay.java:19-22, 37-67`). By reading, every reader of the plain fields has either seen `lock == null` through
  the volatile read or has taken the `ReentrantLock` after the realizing thread released it.
  It has no `equals` override, so G1 does not block it: the natural next target.
- `Symbol.hasheq()` (`Symbol.java:90-95`), `Symbol.toString()` (`:29-37`), `Keyword.toString()`
  (`Keyword.java:92-96`) — the same double read of a plain cache field as `ASeq` (F2); `Keyword`'s constructor
  copies `sym.hasheq()` into a final field (`Keyword.java:65`).
- `Atom`, `Volatile`, `Var`, `ARef`, `Namespace`, `MultiFn`, `Agent` — all shared state is volatile, atomic,
  `synchronized` or under a `ReentrantReadWriteLock` (§3a.4); `Var` / `Namespace` / `MultiFn` hang off the global
  runtime (vars, keyword table), `Agent` needs thread pools.
- `Ref` / `LockingTransaction` (STM) — every access to `Ref.tvals` / `Ref.tinfo` is under the ref's read-write lock;
  the transaction loop uses `System.nanoTime()`, `tryLock(100 ms)` and `latch.await(100 ms)`
  (`LockingTransaction.java:26-27, 117, 166, 189`): not deterministic under a model checker.
- `Keyword.intern` — `ConcurrentHashMap` of `WeakReference`s plus a `ReferenceQueue` in a global static table.
- `Iterate`, `Cycle`, `Repeat` — one volatile field each, set to an idempotent value
  (`iterate`: "f must be free of side-effects"); `IteratorSeq` / `EnumerationSeq` — volatile fields under
  `synchronized(state)`; `LongRange` — immutable since 1.12; persistent collections — final fields;
  transients — one thread at a time by contract.

## Results

All tests use hand-written scenarios only (`iterations(0)`, up to 10 000 executions).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| RangeTest | clojure.lang.Range | chunkedCount ‖ countAfterNext, then countAfterNext | PASS (false negative, G2) | FAIL | FAIL | BUG-SC candidate (F1) |
| FindingRangeTruncatedTest | clojure.lang.Range | same scenario, `loopIterationsBeforeThreadSwitch(40)` | FAIL | FAIL | FAIL | BUG-SC candidate (F1) |
| ASeqHashCacheTest | clojure.lang.ASeq (via clojure.lang.PersistentList) | listHashCode ‖ listHashCode | PASS | PASS | FAIL | JMM-SPEC-ONLY candidate (F2) |
| LazySeqTest | clojure.lang.LazySeq | innerSeqFirst, outerSeqFirst, innerFirst, innerRealized, outerRealized (4 scenarios) | FAIL | FAIL | FAIL | TOOL-GAP (G1), says nothing about Clojure |
| FindingLazySeqPlainLockTest | clojure.lang.LazySeq of 1.12.3 (pre-fix control) | seqFirst ‖ seqFirst | not run | not run | not run | not run (G1) |
| FindingLazySeqUnlockedSvalTest | clojure.lang.LazySeq of 1.12.3 (pre-fix control) | innerSeqFirst ‖ outerSeqFirst, then outerSeqFirst | not run | not run | not run | not run (G1) |

herd7 (free, `out/logs/herd.log`): `herd/ASeqHashCache.java.litmus` Sometimes,
`herd/ASeqHashCacheSingleRead.java.litmus` Never, `herd/ASeqHashCacheArm.litmus` Never.

## Findings

### F1. `clojure.lang.Range`: a second thread sees a non-integer `range` end after its first 32 elements — BUG-SC (candidate)

- Test: `tests/FindingRangeTruncatedTest.kt`,
  logs: `out/logs/FindingRangeTruncatedTest.{classic,sc,jmm}.log`;
  first seen in `tests/RangeTest.kt`, logs `out/logs/RangeTest.{sc,jmm}.log`.
- Scenario and observed results: one fresh `(range 0.0 33.0)` (33 elements: a chunk of 32 and a chunk of 1);
  `chunkedCount` counts by `chunk-first` / `chunk-next`, `countAfterNext` takes `next` once and then counts.
  `FindingRangeTruncatedTest`, identical under classic, sc and jmm:

  | Thread 1 | Thread 2 |
  |---|---|
  | chunkedCount(): 33 | countAfterNext(): 32 |
  | countAfterNext(): 32 (post part) | |

  `RangeTest` under sc and jmm reports the mirrored execution:
  `chunkedCount(): 32 ‖ countAfterNext(): 33`, post `countAfterNext(): 33`.
  Sequentially every call returns 33.
- Explanation: all three fields are volatile (`Range.java:31-33`), so this is a plain interleaving.
  `forceChunk()` publishes the chunk before the link to the rest of the range,
  and every reader takes "chunk is set" for "both are set":

  ```java
  111 public void forceChunk() {
  112     if(_chunk != null) return;
  ...                                              // 117-125: loop filling 32 elements
  134     _chunk = new ArrayChunk(arr, 0, CHUNK_SIZE);
  135     _chunkNext = new Range(val, end, step, boundsCheck);
  ...
  145         _next = new Range(smallerChunk.nth(0), end, step, boundsCheck, smallerChunk, _chunkNext);
  ...
  161     forceChunk();
  162     if(_chunkNext == null)
  163         return PersistentList.EMPTY;
  ```

  A thread that runs line 112 after the other thread's line 134 and reads `_chunkNext` (line 145 or 162)
  before the other thread's line 135 gets `null`, which means "no more elements".
  In the classic log the switch sits exactly there: thread 1 `_chunk = ArrayChunk#1` (`Range.java:134`), switch,
  thread 2 `_chunk ➜ ArrayChunk#1` (`:112`), `_chunkNext ➜ null` (`:145`), `_next = Range#3` (`:145`),
  thread 1 `_chunkNext = Range#2` (`:135`).
  In the jmm log: `T0:569 Write Volatile Range#2._chunk` (`:134`), `T1:8 Read Volatile Range#2._chunk`
  (`:112`, rf T0:569), `T1:45 Read Volatile Range#2._chunkNext read=null` (`:145`, rf Init),
  `T0:584 Write Volatile Range#2._chunkNext` (`:135`).
  Through `next()` the truncated successor is also stored in the volatile cache `_next` (line 145),
  so later walks of the same range stay truncated: the post-part call reads `_next ➜ Range#3` (`:139`) and
  returns 32 again.
  Chunk-wise consumers reach line 162 through `chunk-rest` / `chunk-next` (`core.clj:703-710`; used by `map`,
  `filter`, `keep`, `doseq`, `for`, `concat`); `count`, `nth`, `last`, `rest` go through `next()`
  (`RT.countFrom`, `ASeq.more`). `reduce` on the range itself is not affected (`Range.reduce`, `Range.java:167-187`,
  does not use the chunks).
  The window exists at the first realisation of every full chunk of a `Range` longer than 32 elements.
- Contract: `range` — "Returns a lazy seq of nums from start (inclusive) to end (exclusive), by step"
  (`core.clj:3048-3049`);
  clojure.org/reference/sequences — "Seqs differ from iterators in that they are persistent and immutable, not
  stateful cursors into a collection. As such, they are useful for much more than foreach - functions can consume
  and produce seqs, they are thread safe, they can share structure etc.";
  `ISeq.java:14-16` — "ISeqs are immutable values, i.e. neither first(), nor rest() changes or invalidates the ISeq".
  The documentation promises the property the test assumes.
- Hardware: not run (no jcstress in scout mode). It needs no weak memory, only a thread between two adjacent
  volatile stores. Upstream's regression test for the same race in `LongRange` (10 futures stepping
  `(swap! r next)` over `(range 1001)`, `test/clojure/test_clojure/sequences.clj:1185-1201`) suggests it is
  observable; the same test over `(range 0.0 1001.0)` would target `Range`. Unverified.
- Upstream: the *same* race was fixed in the sibling class only.
  CLJ-1914 "Avoid race in concurrent range realization" (commit `134c29990e`, Clojure 1.9 changelog:
  "Fixed race condition in concurrent `range` realization") swapped exactly these two assignments in
  `LongRange.forceChunk()` (`upstream/CLJ-1914.commit-134c29990e.patch`); `Range.forceChunk()` was not touched.
  The order in `Range` dates from Clojure 1.7.0 (CLJ-1515, `upstream/Range.clojure-1.7.0.java:132-133`),
  and `Range.java` on master (`33fb064dee`, 2026-10-27) is identical to 1.12.6.
  The regression test still covers only an integer range. Clojure's JIRA was not searched (GitHub only).
- Verified: explained from the source lines; fails under classic, sc and jmm in `FindingRangeTruncatedTest`;
  contract quoted; upstream precedent and current master checked.
  Not verified: real-hardware reproduction and frequency; whether a ticket for `Range` already exists.
- Confidence: high that the interleaving exists and breaks the documented contract; a jcstress or stress run
  would settle how often it happens.

### F2. `ASeq.hashCode()` can return 0 for a list whose hash it has just seen cached — JMM-SPEC-ONLY (candidate)

- Test: `tests/ASeqHashCacheTest.kt`, log: `out/logs/ASeqHashCacheTest.jmm.log`
  (sc and classic pass: `ASeqHashCacheTest.{sc,classic}.log`); litmus: `herd/ASeqHashCache*.litmus`.
- Scenario and observed results: two threads call `hashCode()` on the same fresh `PersistentList` `("a")`
  (hash 128):

  | Thread 1 | Thread 2 |
  |---|---|
  | listHashCode(): 128 | listHashCode(): 0 |

- Explanation: `_hash` is a plain field (`ASeq.java:20`) and `hashCode()` reads it twice:

  ```java
  72 public int hashCode(){
  73 	if(_hash == 0)
  ...
  80 		this._hash = hash;
  ...
  82 	return _hash;
  ```

  Thread 2's plain read at line 73 takes thread 1's plain write of line 80 (`T1:6 ... read=128`, rf `T0:15`),
  so it skips the computation; its second plain read at line 82 takes the initial value
  (`T1:8 ... read=0`, rf Init). Nothing orders the two reads of one plain field against the racing write:
  read-read incoherence. `hasheq()` (`ASeq.java:85-97`, behind `clojure.core/hash`) has the same three accesses;
  so do `Symbol.hasheq()`, `Symbol.toString()` and `Keyword.toString()` (not run).
  A zero from `hasheq()` can make a hash-map lookup with that list or symbol as key miss.
- Contract: `java.lang.Object.hashCode` — "Whenever it is invoked on the same object more than once during an
  execution of a Java application, the hashCode method must consistently return the same integer";
  `hash` — "Returns the hash code of its argument. Note this is the hash code consistent with ="
  (`core.clj:5223-5224`); clojure.org/reference/data_structures — "The collections are efficient and inherently
  thread-safe." The documentation promises the property; there is no "estimate" clause.
- Hardware: cannot happen on x86 or ARM without a compiler that reorders two loads of the same field:
  herd7 says Sometimes for the Java pattern under JAM21 (`ASeqHashCache.java.litmus`),
  Never for two plain loads racing with a store on AArch64 (`ASeqHashCacheArm.litmus`),
  and Never under JAM21 once the field is read once into a local (`ASeqHashCacheSingleRead.java.litmus`).
  No jcstress run.
- Upstream: the idiom is a known defect class there.
  CLJ-2091 (commit `ebfdbca535`, Clojure 1.9 changelog: "`clojure.lang.APersistentVector#hashCode` is not
  thread-safe"; commit message: "Refactored persistent classes so that #hashCode() and #hashequals() do only a
  single read") rewrote `APersistentMap`, `APersistentSet`, `APersistentVector` and `PersistentQueue`
  (`upstream/CLJ-2091.commit-ebfdbca535.patch`). `ASeq`, `Symbol` and `Keyword` kept the second read;
  master is identical to 1.12.6 for all three.
- Verified: jmm FAIL with sc PASS and classic PASS; explained from the source lines and the graph; contract
  quoted; herd7 cross-check; upstream precedent.
  Not verified: any real JVM producing it (none is expected to); the `hasheq` / `Symbol` / `Keyword` variants.
- Confidence: high that JLS §17.4 and JAM21 allow it, high that no current hardware/JIT shows it;
  provisional class JMM-SPEC-ONLY by the lead's "model yes, hardware no" rule
  (by the wording of GUIDE §6 it "needs compiler reordering").

## Tool gaps and limitations met

- **G1. The checkers call `equals()` on the receiver of every analyzed method call; `LazySeq.equals()` realizes
  the seq.** `ManagedStrategy.onMethodCall` (`ManagedStrategy.kt:1729-1736`, inside an ignored section) calls
  `methodAnalysisSectionType`, whose `when (owner) { System.in, System.out, System.err -> ... }`
  (`ManagedStrategy.kt:2280-2282`) is a structural comparison, i.e. `receiver.equals(System.in)`.
  `LazySeq.equals` starts with `ISeq s = seq();` (`LazySeq.java:163-164`), so the first call the test makes on
  a lazy seq realizes it inside the checker, unobserved and without switch points; the realisation race is
  never explored. Both strategies are affected (same code in the repository's `lincheck/`).
  Evidence: in `LazySeqTest.classic.log` thread 2's very first operation is `innerRealized(): true` with
  `lock ➜ null at LazySeq.isRealized(LazySeq.java:288)`; in `LazySeqTest.{sc,jmm}.log` both lazy seqs are already
  realized in the initial state (`LazySeq#2.lock read=null`, `LazySeq#2.s read=Cons#3`, both `rf: T-1:0`) and the
  graph has no write at all, while the sequential specification (evidently run without that hook) expects
  `innerRealized(): false`. Found by reading the checker's source; it explains all three logs, but no reproducer
  was written to isolate it (scout mode).
  `ASeq.equals` and `Object.equals` return at once for a stream argument, so F1 and F2 are not affected.
- **G2. The classic checker cannot reach F1 with default options.** It forces a thread switch after every
  10 iterations of a loop (`DEFAULT_LOOP_ITERATIONS_BEFORE_THREAD_SWITCH = 10`,
  `ManagedStrategyConfiguration.kt:185`; `BoundedLoopDetector.computeLoopDecision`, `LoopDetector.kt:259-268`).
  `Range.forceChunk()` fills its chunk in a 32-iteration loop right before the racing writes, so the other thread
  always gets to run, and to read `_chunk == null`, before the first one has left the loop; it then fills a chunk
  of its own (explanation by reading the checker's source).
  `RangeTest`: classic PASS (13.9 s), sc FAIL; with `loopIterationsBeforeThreadSwitch(40)` and nothing else
  changed (`FindingRangeTruncatedTest`): classic FAIL (2.5 s). The classic PASS is a false negative, not a
  gap of the event-structure checker. (By the same source, a loop of 50 iterations is reported as stuck:
  `DEFAULT_LOOP_BOUND = 50`; not exercised here.)
- **G3. `clojure.lang.AFn` cannot be instrumented**: `[WARN] Unable to transform clojure/lang/AFn, proceeding
  without instrumentation` — `MethodTooLargeException: Method too large: clojure/lang/AFn.applyToHelper`
  (all three `LazySeqTest` logs). Harmless here (the test's function bodies are subclasses), but `applyTo`-based
  code would run unobserved.
- Loading the Clojure runtime (any use of `clojure.lang.RT` or `Numbers` loads `clojure.core`) in a
  companion-object initializer before the checker starts works and costs 0.3–0.9 s (`CLOJURE_WARMUP` in the logs).

## Notes

- Calls used (8 of 10): fetch, compile, `hunt-run-class RangeTest`, `hunt-run-class ASeqHashCacheTest`,
  `hunt-run-class LazySeqTest`, compile (added `FindingRangeTruncatedTest`), `hunt-run-class
  FindingRangeTruncatedTest`, `hunt-run ASeqHashCacheTest classic`. All per-run timeouts were 150 s; no run came
  near it (2–14 s each). The second compile also rebuilt `LazySeqTest` with only a trailing comment added.
- `LazySeqTest` is a correct test made useless by G1: none of its three failures is Clojure's.
  `tests/FindingLazySeqPlainLockTest.kt` and `tests/FindingLazySeqUnlockedSvalTest.kt` were written as a
  pre-fix control against Clojure 1.12.3 and were **not run** (1.12.3 was not fetched). Once G1 is closed:
  `bin/hunt-fetch repos/clojure/pre-fix-1.12.3 org.clojure:clojure:1.12.3`, copy `repos/clojure/out/classes`
  to `repos/clojure/pre-fix-1.12.3/out/classes` (the tests use only API common to both versions), then
  `bin/hunt-run-class repos/clojure/pre-fix-1.12.3 <Class>`; and re-run `LazySeqTest` against 1.12.6.
- Upstream context for `LazySeq`, from reading only, **not reproduced**: 1.12.0 replaced `synchronized` by a
  `ReentrantLock` (CLJ-2804); in 1.12.0–1.12.3 `lock` was a plain field and `sval()` read `fn` / `sv` / `s`
  without the lock (`upstream/LazySeq.clojure-1.12.3.java:28, 67-73, 82-108`). By reading, that allows (a) `seq()`
  to return `nil` for a realized seq under relaxed memory (plain `lock` read at line 105 sees `null`, plain `s`
  read at line 107 does not see the store of line 94), and (b) under plain interleavings an enclosing lazy seq to
  become permanently empty when it enters a nested one between `sv = null` (line 91) and `s = ...` (line 94).
  Upstream fixed both in 1.12.4: CLJ-2924 "LazySeq - fix visibility issues with non-volatile reads"
  (commit `74db134e65`, `upstream/CLJ-2924.commit-74db134e65.patch`). By reading, 1.12.6 is sound:
  every reader of `s` has read the volatile `lock` as `null` or has held the lock (`LazySeq.java:55-106`).
- `upstream/` holds what was fetched from GitHub with GET requests (release-tag and master sources, three commit
  patches, `changes.md`, the clojure-site pages quoted above, the upstream regression test).
- Observations from reading that are not findings: `Iterate.first()` / `Cycle.current()` may run the user function
  more than once under a race (documented: "f must be free of side-effects");
  `LazySeq(IPersistentMap, ISeq)` (used by `withMeta`) stores `s` in a non-final field and leaves `lock` null,
  so such an object is only safe under safe publication.
