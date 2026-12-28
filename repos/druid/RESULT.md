# apache/druid — org.apache.druid:druid-processing:37.0.0 (the requested 39.0.0 cannot be loaded)

## Scope
**Version.** The brief names `druid-processing:39.0.0`. Its class files are compiled for Java 25
(class-file major version 69, `Build-Jdk-Spec: 25`); only JDK 17 and 21 are installed, so none of its classes
can be loaded. The root `pom.xml` of the release tags says: 39.0.0 → Java 25, 38.0.0 → Java 21, 37.0.0 → Java 17.
I tested **37.0.0 on JDK 17** (the harness default; no `HUNT_JAVA_HOME`).
The sources of the three classes under test and of everything they are built from are byte-identical in the
37.0.0 and the 39.0.0 sources jars and on upstream `master` (compared 2026-11-18): `ExprEval.java`, `Evals.java`,
`NullableNumericAggregator.java`, `LongMaxAggregator.java`, `Aggregator.java`, `ConcurrentAwaitableCounter.java`.
`lib/` and `sources/` hold 37.0.0; `lib-39.0.0/` and `sources-39.0.0/` hold the unloadable release, kept for diffing.

**Choice.** Scout pass: 3 structures, 10 `hunt-*` calls. Druid has next to no relaxed-order accesses
(the §3a grep hits only `UnsafeUtils`, `DefineClassUtils`, `ObjectStrategy`), so I looked for plain fields
shared without a lock and for wake-up protocols:

1. `org.apache.druid.math.expr.ExprEval` — `asString()` caches its result in two plain fields, and
   `ExprEval.ofLongBoolean` hands two static instances (`LongExprEval.TRUE`/`FALSE`) to every thread (§3a.2).
2. `org.apache.druid.query.aggregation.NullableNumericAggregator` around `LongMaxAggregator` — plain fields,
   one writer and concurrent readers by contract: "Instances of this class must be thread-safe" (§3a.2).
3. `org.apache.druid.concurrent.ConcurrentAwaitableCounter` — a wait/notify protocol on
   `AbstractQueuedLongSynchronizer` in which every waiter has its own release condition (§3a.3).

**Left out** (read, not tested):
- `StupidPool`, `ReferenceCountingResourceHolder`, `ReferenceCountingCloseableObject`, `LifecycleLock`,
  `ConcurrentTimeCounter`, `Batch`/`HttpPostEmitter`: built from volatile/CAS accesses only (§3a.4, cannot differ
  between `sc` and `jmm`); the first three also register with a `java.lang.ref.Cleaner` or a `Phaser`;
  `Batch` needs a whole `HttpPostEmitter`. Dropped for the cap of 3.
- `DefaultBlockingPool`: lock-based; only its metrics getters read the `ArrayDeque` without the lock.
- `DimensionDictionary`: `StampedLock` optimistic reads — the known false failure of the checker.
- `StreamingMergeSortedGrouper` (single-writer/single-reader ring over volatile indices): works on an off-heap
  `ByteBuffer` and needs the group-by machinery.
- The first/last aggregators (`NumericLastAggregator`, `LongLastAggregator`, `StringLastAggregator`, …) fall under
  the same contract as structure 2 and update `lastTime` and `lastValue` as two separate plain writes; by reading,
  the same kind of torn read as F2. Not tested.
- `SettableSupplier` ("Not thread safe"), `CircularBuffer` (no thread-safety documentation): out of scope.
  `CloseableDefaultBlockingPool` and `EmittedBatchCounter` from the brief do not exist in this release.

## Results
Custom scenarios only (`iterations(0)`, up to 10,000 executions each), JDK 17.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ExprEvalAsStringTest | org.apache.druid.math.expr.ExprEval (private subclass `LongExprEval`) | `asString()` ∥ `asString()` | PASS | PASS | FAIL | BUG-JMM-WEAK candidate (F1) |
| NullableNumericAggregatorTest | org.apache.druid.query.aggregation.NullableNumericAggregator over LongMaxAggregator | `aggregate(5)` ∥ `get()` | FAIL | FAIL | FAIL | BUG-SC candidate (F2) |
| ConcurrentAwaitableCounterTest | org.apache.druid.concurrent.ConcurrentAwaitableCounter | `awaitCount(1); increment()` ∥ `increment(); awaitCount(2)` | FAIL (hung) | PASS (92.6 s, see F3) | PASS (153.5 s, see F3) | BUG-SC candidate (F3) |
| ExprEvalAsStringLitmusTest | as row 1, litmus runner (outcome histogram) | — | not run | not run | not run | compiled only |
| ConcurrentAwaitableCounterLitmusTest | as row 3, litmus runner (thread roles swapped) | same program | not run | FAIL (hung) — **not my run**, see Notes | not run | supports F3 |

herd7 (no JVM): `herd/ExprEvalAsString.java.litmus` — JAM21 **Sometimes**;
`herd/ExprEvalAsStringVolatileFlag.java.litmus` (flag volatile) — **Never**;
`herd/ExprEvalAsStringArm.litmus` (AArch64, plain `STR`/`LDR`, reader branches on the flag) — **Sometimes**.

## Findings
All three are *candidates*. Each was first found by reading the source; its scenario was then run once under
each checker (results in the table). No jcstress, no re-runs (scout mode).

### F1. `ExprEval.asString()` can return `null` for the shared boolean results `LongExprEval.TRUE`/`FALSE` — BUG-JMM-WEAK candidate
- Test: `tests/ExprEvalAsStringTest.kt`; logs: `out/logs/ExprEvalAsStringTest.{jmm,sc,classic}.log`;
  litmus: `herd/ExprEvalAsString*.litmus`.
- Scenario and observed results (two threads, one `ExprEval` holding the long 1; sequentially both return "1"):

  | Thread 1 | Thread 2 |
  |---|---|
  | asString(): 1 | asString(): null |

- Explanation. `ExprEval.java:734-742`:
  ```java
  if (!stringValueCached) {                  // 736  plain read
    stringValue = Evals.asString(value);     // 737  plain write
    stringValueCached = true;                // 738  plain write
  }
  return stringValue;                        // 741  plain read
  ```
  Both fields are plain (`ExprEval.java:686`, `688`). In the reported execution thread 1 writes `stringValue = "1"`
  (`T0:11`, line 737) and `stringValueCached = true` (`T0:12`, line 738); thread 2 reads `stringValueCached = true`
  from `T0:12` (line 736) and then `stringValue = null` from the initial state (`T1:8`, `rf: T-1:0`, line 741).
  Pattern: message passing through two plain fields (a racy two-field cache); nothing orders thread 1's first
  write before thread 2's second read. Under interleavings it cannot happen (`sc` and `classic` pass).
- Why it is shared. `ExprEval.ofLongBoolean` (`ExprEval.java:375-378`) returns the static
  `LongExprEval.TRUE`/`FALSE` (`ExprEval.java:903-904`); it is used in 11 source files, e.g. by the logical
  operators (`BinaryLogicalOperatorExpr.java:416`), `like` (`LikeExprMacro.java:86`) and `regexp_like`
  (`RegexpLikeExprMacro.java:101`). The string value of
  such a result is taken e.g. by `concat` (`Function.java:2696`, `2704`) and by expression dimension selectors
  (`ExpressionSingleValueDimensionSelector.java:53`). So two query threads evaluating boolean-valued
  expressions call `asString()` on the *same* object.
- Contract. `ExprEval` itself has **no** thread-safety documentation, and the maintainers call it not thread-safe;
  linearizability of `asString()` on a shared `ExprEval` is not promised anywhere. What is promised is that
  expressions may be shared: `Expr.java:57` "All {@link Expr} implementations are immutable.", `Expr.java:221`
  "Possibly convert the {@link Expr} into an optimized, possibly not thread-safe {@link Expr}" (the regular one
  is the thread-safe one), `VirtualColumn.java:60` "A virtual column object will be shared amongst threads and
  must be thread safe." The candidate is therefore: a thread-safe `Expr` hands one mutable, unsynchronised
  `ExprEval` to all threads.
- Verified: `jmm` FAIL, `sc` PASS, `classic` PASS for the scenario; explained from the source lines;
  JAM21 and the Arm model allow the outcome, a volatile flag forbids it (herd7);
  `ofLongBoolean(true)` returns one shared instance of class `ExprEval$LongExprEval`, the same class as the
  test object `ExprEval.ofLong(1L)` (`HUNT_FACT` lines in the logs); code unchanged in 39.0.0 and on `master`.
- Not verified: the checker ran on a fresh `LongExprEval`, not on the static `TRUE` (static state survives from one
  explored execution to the next); no end-to-end run through `Expr.eval` in two threads; the reachability
  examples are from reading.
- Hardware: needs the writer's two stores to become visible out of order or the reader's two loads to be
  satisfied out of order. x86 hardware (TSO) does neither, so jcstress on this machine could not show it
  (not run); the Arm model allows it; a JIT may also reorder the two independent loads or stores.
- Upstream: the race is acknowledged in principle and fixed only for constants.
  PR #15552 (merged 2023-12-15) introduced "a static `TRUE`/`FALSE` instead of creating a new object every time"
  and cached `ExprEval`s in `ConstantExpr`. On that PR, gianm (2024-01-06): "`ExprEval` is not thread-safe … There
  is no locking or `volatile` on the relevant fields … Perhaps some thread will erroneously see `null` when there
  really should be a value."; (2024-01-08): "thread 2 sees `true` for `stringValueCached` but `null` for
  `stringValue`". PR #15694 (merged 2024-03-05) stopped `ConstantExpr` from sharing an `ExprEval` unless
  `Expr.singleThreaded` was asked for. The static `TRUE`/`FALSE` of the same PR #15552 were not touched and are not
  mentioned in the comments of either PR (searched for `ofLongBoolean`, `LongExprEval.TRUE`, `TRUE/FALSE`,
  `singleton`); no issue found for them.
- Confidence: high that the JMM allows it for this code; medium that it is a bug rather than an accepted risk
  (the documentation promises nothing for `ExprEval`; the maintainers' own fix shows the intent);
  low that it is observable in practice (window: until the cached value has reached every thread).
  Would raise it: a test through a parsed, shared `Expr`; jcstress on Arm hardware.

### F2. `NullableNumericAggregator.get()` returns the delegate's start value while the first non-null row is being aggregated — BUG-SC candidate
- Test: `tests/NullableNumericAggregatorTest.kt`; logs: `out/logs/NullableNumericAggregatorTest.{classic,sc,jmm}.log`.
- Scenario and observed results (`NullableNumericAggregator(LongMaxAggregator)`, what
  `NullableNumericAggregatorFactory.factorize`, lines 62-70, builds for a `longMax` metric; one ingestion thread,
  one query thread; sequentially `get()` is `null` before and `5` after):

  | Thread 1 | Thread 2 |
  |---|---|
  | aggregate(5): void | get(): -9223372036854775808 |

- Explanation. `NullableNumericAggregator.java:58-67` clears the null flag *before* it aggregates:
  ```java
  if (isNullResult) { isNullResult = false; }   // 62-63  plain read, plain write
  delegate.aggregate();                          // 65     LongMaxAggregator.java:46: max = Math.max(max, ...)  plain
  ```
  and `get()` (lines 71-77) reads `isNullResult` (73, plain) and then `delegate.get()` → `max`
  (`LongMaxAggregator.java:52`, plain). Interleaving from the `classic` trace: `isNullResult = false` (63);
  switch; `get()` reads `isNullResult ➜ false` (73) and `max ➜ -9223372036854775808` (52), the start value set at
  `LongMaxAggregator.java:40`; then `max = 5` (46). The same holds for `getLong()`/`isNull()` (lines 89-110) and for
  any delegate: its identity value leaks (`Long.MAX_VALUE` for `longMin`, 0 for the sums — by reading, not run).
  All accesses are plain; no relaxed behaviour is needed. (Swapping the two statements would remove the
  interleaving failure and leave the F1 pattern, since both fields are plain — not tested.)
- Contract. `Aggregator.java:36-38`: "During ingestion, {@link …OnheapIncrementalIndex} uses instances of this class
  from multiple threads. In particular, ingestion threads call {@link #aggregate()} simultaneously with query
  threads calling the various "get" methods. Instances of this class must be thread-safe."
  `NullableNumericAggregator.java:31-33`: "The result of this aggregator will be null if all the values to be
  aggregated are null values or no values are aggregated at all. If any of the values are non-null, the result
  will be the aggregated value of the delegate aggregator." −9223372036854775808 is neither.
- Verified: `classic`, `sc` and `jmm` all fail with the same result; trace explained line by line.
- Not verified: no run through `OnheapIncrementalIndex`. By reading (`OnheapIncrementalIndex.java:353`, `454-478`
  in 37.0.0) it calls `aggregateWithSize()` and the getters without a lock; a new row's aggregators are filled
  before they are published, so the window opens only for a key whose earlier rows were all null in that metric.
- Hardware: an ordinary interleaving; no jcstress in scout mode.
- Upstream: not found. Related: PR #11124 (2021) "Clarifies that Aggregators are required to be thread safe";
  PR #15697 (2024-01) added `synchronized` to `HyperUniquesAggregator` and `CardinalityAggregator` "to help them
  adhere to the contract of Aggregator: concurrent calls to "aggregate" and "get" must be thread-safe".
- Confidence: high that the behaviour is real; whether a transient wrong value in a real-time query counts as a
  bug is the maintainers' call — the contract sentence is unconditional.

### F3. `ConcurrentAwaitableCounter.awaitCount(n)` stays blocked although `increment()` was called `n` times — BUG-SC candidate (liveness)
- Test: `tests/ConcurrentAwaitableCounterTest.kt`; logs: `out/logs/ConcurrentAwaitableCounterTest.{classic,sc,jmm}.log`.
- Scenario and observed results (thread 1: `awaitCount(1); increment()`; thread 2: `increment(); awaitCount(2)`;
  each wait is for an increment the other thread makes unconditionally or after its own wait has ended):

  | Thread 1 | Thread 2 |
  |---|---|
  | awaitFirstThenIncrement(): \<hung\> | incrementThenAwaitSecond(): \<hung\> |

  Reported by `classic` ("The execution has hung"). `sc` and `jmm` of this class passed — see "Not verified / open".
- Explanation. A waiter queues in the synchronizer with the count it has just read and is released when the count
  has moved past it (`ConcurrentAwaitableCounter.java:96-98`, `55-59`):
  ```java
  long currentCount = sync.getCount();                    // 96
  while (compareCounts(totalCount, currentCount) > 0) {
    sync.acquireSharedInterruptibly(currentCount);        // 98
  ```
  `AbstractQueuedLongSynchronizer` is FIFO: in `acquire` only a thread that is not yet queued or whose node is
  first calls `tryAcquireShared` (JDK 17 `AbstractQueuedLongSynchronizer.java:289-303`). Reading the count and
  queueing are not atomic, so a waiter with an *older* count can end up behind a waiter with a *newer* one.
  The `classic` trace:
  1. T1 `awaitCount(1)` reads count 0 (line 96); `tryAcquireShared(0)` fails (AQLS 678, 303, 303); T1 has a node
     (AQLS 326) but has not queued it. Switch.
  2. T2 `increment()`: `compareAndSetState(0, 1)` (line 69); `signalNext(head)` finds no queue (AQLS 727).
  3. T2 `awaitCount(2)` reads count 1, creates the queue (AQLS 334) and links its node as the first waiter
     (`casTail(ExclusiveNode#1, SharedNode#2)`, AQLS 335), sets `WAITING` (343), parks (348).
  4. T1 continues at AQLS 331: `tail ➜ SharedNode#2`, `casTail(SharedNode#2, SharedNode#1): true` (335).
     T1's predecessor is T2's node, not `head` (289-290), so T1 never calls `tryAcquireShared` again and parks.
  5. The count is 1: T1's condition holds but is not re-evaluated; T2 waits for the increment T1 would make next.

  The accesses that matter (`state`, `tail`, `head`) are volatile reads and CASes; no relaxed behaviour is needed.
  In the trace `park` returns without an unpark (the checker models spurious wake-ups), so it shows the two
  threads spinning in `acquire` ("active lock detected"); with a `park` that blocks, the same state is a deadlock
  (reasoned from the source, not run on real threads).
- Contract. `ConcurrentAwaitableCounter.java:89-92`: "Await until the {@link #increment} is called on this counter
  object the specified number of times from the creation of this counter object."; class Javadoc (27-30): "…block
  in other thread(s), awaiting when the count reaches the provided value". Timed variant (114-118): "If by this
  time the target increment count is not reached, {@link TimeoutException} is thrown."
- Consequence in Druid (by reading): `HttpPostEmitter.flush` waits with
  `emittedBatchCounter.awaitCount(batch.batchNumber, config.getFlushTimeOut(), …)` (`HttpPostEmitter.java:425`).
  Two threads flushing consecutive batches: the flush of the older batch can return only when the newer batch has
  been emitted as well, or fail with "Timed out after [%d] millis during flushing" (line 428) when a `flushTimeOut`
  is configured (default `Long.MAX_VALUE`). The emitting thread increments on its own, so there it is a late
  return or a spurious timeout, not the deadlock of the test scenario. The other user is `CacheScheduler` of the
  `lookups-cached-global` extension (upstream code search; not in this artifact).
- Verified: `classic` FAIL in 2.2 s with a trace whose every step matches the JDK 17 source
  (`out/jdk-src/AbstractQueuedLongSynchronizer.java`, same line numbers); the interleaving was predicted from the
  source before the run. After T1 has queued, the trace contains no further `tryAcquireShared(0)` and 16 calls
  `tryAcquireShared(1): -1`, each reading `state ➜ 1`.
- Also in the directory, but **not started by me** (my ten calls were spent; the log appeared at 17:08 UTC while
  I was writing this file; it is the lead's check, see `VERIFY.md`): `out/logs/ConcurrentAwaitableCounterLitmusTest.sc.log`,
  the same program in the litmus runner under the event-structure SC model — FAIL, "Concurrent test has hung"
  at invocation 97 (72 executions completed before it, all "both returned"; 6.3 s). Its execution graph is the
  interleaving above: the waiter for count 1 reads `state` = 0 four times (events `T1:7`–`T1:18` of that graph),
  then `tail` = the other thread's node (`T1:21`), queues behind it and ends in `Park^req` (`T1:63`), as does the
  other thread (`T0:93`).
- Not verified / open: `jmm` PASS (153.5 s) and `sc` PASS (92.6 s) of `ConcurrentAwaitableCounterTest`.
  A PASS means "no failure within the 10,000-execution budget"; the logs carry no statistics, so I cannot say
  whether the search was exhaustive. The litmus program differs from the Lincheck scenario in which thread comes
  first (there the incrementing thread is thread 0, here the waiting one). My assumption, not checked: the
  event-structure search explores in a fixed thread order and with this order did not reach the execution within
  its budget. If that search was in fact exhaustive, it missed an execution the same checker finds elsewhere.
  Only JDK 17.0.21 was examined.
- Hardware: an ordinary interleaving with a window of a few instructions; no jcstress in scout mode.
- Upstream: not found. The only issue naming the class is #12655 (flaky `EmitterTest.testTimeBasedEmission`,
  `TimeoutException` from `awaitCount` inside `flush`); that test has a single waiter, I see no link.
- Confidence: high that the interleaving exists and blocks both threads (mature checker over real memory, the
  source, and the litmus run of the second checker agree); severity in Druid low.

## Tool gaps and limitations met
- **Event-structure checker passes where `classic` hangs** (`ConcurrentAwaitableCounterTest`): `jmm` and `sc` PASS
  after 153.5 s and 92.6 s, `classic` FAIL in 2.2 s. `hunt-run-class` stopped after the `jmm` PASS
  ("a `jmm` pass needs no `sc` run"), which would have hidden F3; a PASS log has no exploration statistics, so
  "not found within 10,000 executions" and "exhausted" look the same. The same program in the litmus runner,
  with the two thread roles swapped, fails under `sc` at invocation 97 (a run I did not start). Cause of the
  difference not established (see F3).
- `[WARN] Failed to get object field offset for field arg$1` / `arg$2` in the `sc` and `jmm` logs of
  `ConcurrentAwaitableCounterTest`; no internal error followed, cause not investigated.
- A static shared object (the real `LongExprEval.TRUE`) cannot be checked directly: its state survives from one
  explored execution to the next. F1 uses a fresh object of the same class instead.
- `StampedLock` optimistic reads (known gap): `DimensionDictionary` not tested for that reason.
- Requested artifact unloadable: `druid-processing:39.0.0` is compiled for Java 25; JDK 17 and 21 only.
- `hunt-fetch` exits 1 without a message when resolution fails (coursier's stderr is discarded):
  `druid-processing:37.0.0` depends on `org.hyperic:sigar:1.6.5.132`, which is not on Maven Central.
  The third fetch passed coursier's `--exclude org.hyperic:sigar` through the script.

## Notes
- Call budget: 10 of 10 `hunt-*` calls —
  3 × `hunt-fetch` (39.0.0: unloadable; 37.0.0: failed on sigar; 37.0.0 with the exclusion: 93 jars),
  1 × `hunt-compile` (5 files), 3 × `hunt-run-class` (the three test classes, 180 s),
  3 × `hunt-run` (`ConcurrentAwaitableCounterTest classic`, `ExprEvalAsStringTest classic`,
  `ConcurrentAwaitableCounterTest sc` with 240 s). herd7: 3 litmus tests.
- Every run of mine happened exactly once. `out/logs/ConcurrentAwaitableCounterLitmusTest.sc.log` (17:08 UTC) is
  not from one of my calls: the lead ran the compiled class in this directory (`VERIFY.md`); I read the log and
  report it as such (F3). `ExprEvalAsStringLitmusTest` has not been run by me.
- Under `sc` the checker prints every access as `Volatile`; the access modes quoted above are from the `jmm` logs.
- `ConcurrentAwaitableCounterTest` uses an explicit sequential specification (`Spec`, two operations that return
  nothing): the default one, the test class run sequentially, would block in `awaitCount`. The test therefore
  checks only whether both operations return.
- By reading the checker's source: F3 is visible because `AbstractQueuedLongSynchronizer` is analysed like user
  code. Lincheck treats `AbstractQueuedSynchronizer*` as a silent section (`AnalysisSections.kt:305` of the scratch
  copy), the `Long` variant is not on that list. In a silent section threads switch only when forced, and `park`
  does not wake spuriously.
- No test had to be corrected (no WRONG-TEST). The three test classes are single custom scenarios already,
  so no separate `Finding…Test` classes were written.
- By mistake one shell command contained `java -version` (JDK 17, outside the `hunt-*` scripts, sub-second,
  no test code). Nothing else started a JVM outside the scripts; nothing ran in the background.
- `coordinates.txt` was cleaned by hand: the script had appended `--exclude` and `org.hyperic:sigar` to it.
- Extra files: `out/upstream/` (files of the tags `druid-37.0.0`, `druid-38.0.0` and `master` fetched from GitHub
  for the comparison), `out/jdk-src/` (JDK 17 `AbstractQueuedLongSynchronizer.java` from openjdk/jdk17u, to read
  the F3 trace), `scripts/lazy_fields.py` (source scan for hand-rolled lazy initialisation).
