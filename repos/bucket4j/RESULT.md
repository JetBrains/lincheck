# bucket4j/bucket4j — com.bucket4j:bucket4j_jdk17-core:8.23.0

JDK 17 (the default). The three classes tested below are unchanged on the default branch `master`
(`bucket4j-core/src/main/java/...`, fetched 2026-12-08; copies in `upstream/`).

## Scope
The in-memory (local) buckets of `io.github.bucket4j.local` and the combining lock under the distributed optimizations:

- `LockFreeBucket` (the default strategy): read, copy, update, CAS of a `BucketState` on an `AtomicReference`.
  The state is a mutable object with a plain `long[] stateData` and a plain `configuration` field
  (`BucketState64BitsInteger.java:44-46`), immutable only by discipline. Checked: a published state is never changed
  afterwards (by reading every `*Impl` method: only unpublished copies are written, and after a successful CAS only
  `copy()` and read-only methods are called), and tokens are never over-consumed (linearizability of
  `tryConsume`/`tryConsumeAsMuchAsPossible`/`addTokens`/`forceAddTokens`/`reset`/`replaceConfiguration`/
  `getAvailableTokens`/`estimateAbilityToConsume`). Also its snapshot (`toBinarySnapshot`) against a consumption.
- `SynchronizedBucket` (strategy `SYNCHRONIZED`): the state is mutated in place under a `ReentrantLock`, but
  `getConfiguration()` (line 425), the serializers (lines 462-469, 500-508) and `toListenable` (line 72) read fields
  without the lock.
- `io.github.bucket4j.util.concurrent.batch.BatchHelper`: a combining lock (an `AtomicReference` stack of waiting
  tasks, hand-over through `CompletableFuture`). `BatchingExecutor` uses it to run the plain-field
  `DelayedCommandExecutor` / `PredictiveCommandExecutor` one batch at a time, so the test executor keeps a plain sum.

Threading contract: `SynchronizationStrategy.java:24`, "Defines the strategy of synchronization which need to be
applied to prevent data-races in multithreading usage scenario"; `LOCK_FREE` (line 31) "Lock-free algorithm based on
CAS(compare and swap) of immutable objects", `SYNCHRONIZED` (line 42) "Blocking strategy based on java
<code>synchronized</code> keyword". `BatchHelper` has no documentation beyond "Helper class for batching"; its contract
is the one `BatchingExecutor` needs (mutual exclusion, with happens-before, of the executed batches).

Left out: `ThreadUnsafeBucket` (strategy `NONE`: "does not perform synchronization at all"); the blocking and
scheduling views (`asBlocking`, `asScheduler`: sleep/park on time, executors); `AsyncBatchHelper` (same stack protocol
as `BatchHelper`, budget); the distributed proxies and their optimizations (need a backend; their state is plain and
relies on `BatchHelper`); `SimpleBucketListener` (statistics on `AtomicLong`s).
Clock: the local tests inject a `ManualClock` that is set only in the test constructor, never by an operation (every
bucket reads the clock before its CAS loop or lock, so a clock moved in parallel would itself become shared state).
The snapshot tests must use `TimeMeter.SYSTEM_MILLISECONDS` (the serializers reject any other clock); limits with a
yearly interval refill make that deterministic (`tests/Common.kt`).

## Results
LockFreeBucketTest: 6 random scenarios × 1000 invocations (2 threads × 2 operations, 1 before, 1 after) and
3 custom scenarios. SynchronizedBucketTest: 4 random × 500 and 2 custom. All others: custom scenarios only.
`hunt-run-class` with a 120 s timeout per checker; `classic` of LockFreeBucketTest was run explicitly (addendum B2).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| LockFreeBucketTest | io.github.bucket4j.local.LockFreeBucket | tryConsume(1..2), tryConsumeAsMuchAsPossible, addTokens, forceAddTokens, reset, replaceConfiguration(AS_IS), getAvailableTokens, estimateAbilityToConsume | PASS | not run | PASS | NO-FINDING |
| LockFreeBucketSnapshotTest | io.github.bucket4j.local.LockFreeBucket | tryConsume(2) ∥ toBinarySnapshot+restore | not run | not run | PASS | NO-FINDING |
| SynchronizedBucketTest | io.github.bucket4j.local.SynchronizedBucket | as LockFreeBucketTest without forceAddTokens/estimate, plus getConfiguration capacity | PASS | TIMEOUT | FAIL | JMM-SPEC-ONLY (F3) |
| FindingSynchronizedConfigurationCorrTest | io.github.bucket4j.local.SynchronizedBucket | replaceConfiguration ∥ capacity; capacity | not run | PASS | FAIL | JMM-SPEC-ONLY (F3) |
| FindingSynchronizedSnapshotTornTest | io.github.bucket4j.local.SynchronizedBucket | tryConsume(2) ∥ toBinarySnapshot+restore | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingSynchronizedListenableTest | io.github.bucket4j.local.SynchronizedBucket (+ toListenable view) | init: view.replaceConfiguration; original.tryConsume(1) / view.getAvailableTokens ∥ original.getAvailableTokens | FAIL | FAIL | FAIL | BUG-SC (F2, sequential) |
| BatchHelperTest | io.github.bucket4j.util.concurrent.batch.BatchHelper | execute(1) ∥ execute(2) ∥ execute(4); execute(1),execute(2) ∥ execute(4),execute(8) | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| BatchHelperHandOverTest | io.github.bucket4j.util.concurrent.batch.BatchHelper | execute(1) ∥ execute(2); after: execute(4) | not run | not run | PASS | NO-FINDING |

## Findings

### F1. `SynchronizedBucket.toBinarySnapshot()` captures a half-applied consumption — BUG-SC
- Test: `tests/FindingSynchronizedSnapshotTornTest.kt`; logs: `out/logs/FindingSynchronizedSnapshotTornTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and results (two limits: 3 of 10 and 2 of 2 tokens left, so 2 available; the operation `snapshotAvailable`
  is `LocalBucket.fromBinarySnapshot(bucket.toBinarySnapshot()).getAvailableTokens()`), identical in all three logs:

  | Thread 1 | Thread 2 |
  |---|---|
  | tryConsume(2): true | snapshotAvailable(): 1 |

  A snapshot taken before the consumption restores 2 tokens, one taken after it restores 0. 1 is neither.
- Explanation: `tryConsume` holds the lock (`SynchronizedBucket.java:96`) and charges the limits one by one
  (`BucketState64BitsInteger.java:325-326`, element write at line 625: slot 1 for limit 0, slot 4 for limit 1).
  The serializer (`SynchronizedBucket.java:462-469`) reads `bucket.state` without the lock and copies the live
  `long[]` slot by slot (`BucketState64BitsInteger.java:62`, `DataOutputSerializationAdapter.java:99-104`). The classic
  trace switches to the snapshot thread right after the write of slot 1: the snapshot holds (1, 2), restored as
  min(1, 2) = 1 (`BucketState64BitsInteger.java:315-321`). An ordinary interleaving (plain accesses on one side,
  no lock on the reader); no reordering is needed. `LockFreeBucket` reads its state reference once
  (`LockFreeBucket.java:555`) and never mutates a published state: the same scenario passes (`LockFreeBucketSnapshotTest`).
  The same unlocked read is in `toJsonCompatibleSnapshot` (`SynchronizedBucket.java:506`, not tested).
- Contract: `SynchronizationStrategy.java:24` ("to prevent data-races in multithreading usage scenario") and line 42
  (`SYNCHRONIZED`, "Blocking strategy"); `LocalBucket.java:57`: "Takes the binary snapshot of this bucket that later
  can be used as parameter for fromBinarySnapshot(byte[]) to restore bucket from snapshot." No text asks for an idle
  bucket while it is saved. The contract is implicit (thread-safe class, snapshot = a state of the bucket), not an
  explicit atomicity promise for snapshots; the maintainers may call it a documentation gap.
- Hardware: not a relaxed-memory pattern (all three checkers fail); no jcstress run needed.
- Upstream: `SynchronizedBucket.java` on `master` is identical to 8.23.0; no issue found (searches for
  "SynchronizedBucket", "toBinarySnapshot", "snapshot synchronized").
- Confidence: high that the behaviour is real (three checkers, explained line by line); medium that it counts as a
  bug (implicit contract). Effect: one request more than the stricter limit allowed, after a restore.

### F2. `SynchronizedBucket.toListenable()` views stop sharing tokens after `replaceConfiguration` — BUG-SC (sequential)
- Test: `tests/FindingSynchronizedListenableTest.kt` (explicit specification `SharedTokensSpec`: one shared token
  count; the class itself has the bug, so it cannot be its own specification); logs:
  `out/logs/FindingSynchronizedListenableTest.{classic,sc,jmm}.log`. Explanation: `explanations/F2.md`, story: `stories/F2.json`.
- Scenario and results (capacity 4, 4 tokens, clock fixed; replacement to capacity 5 with `AS_IS`):

  | Thread 1 | Thread 2 |
  |---|---|
  | replaceViaView(): void | |
  | consumeViaOriginal(): true | |
  | availableViaView(): 4 | availableViaOriginal(): 3 |

  Expected 3 and 3.
- Explanation: the view gets the original's lock and the same state object (`SynchronizedBucket.java:72`).
  `replaceConfigurationImpl` stores a new state object (`BucketState64BitsInteger.replaceConfiguration` always returns
  a new one, lines 148, 157, 191) into the `state` field of the instance it is called on only
  (`SynchronizedBucket.java:416`; verbose variant line 337). The other instance keeps the old state and configuration.
  Same code in `ThreadUnsafeBucket.java:64, 301` (not tested). `LockFreeBucket` shares the `AtomicReference`
  (`LockFreeBucket.java:59`) and is not affected. No concurrency involved: the failure is in the sequential prefix.
- Contract: `Bucket.java:263`: "The created bucket will share same tokens with source bucket and vice versa."
  The manual recommends attaching per-user listeners "later via the `toListenable` method" (`basic/listener.adoc`,
  section "Attaching a listener to a bucket at usage time", lines 80-110 on `master`).
- Hardware: not applicable (sequential).
- Upstream: unchanged on `master`; no issue found (searches for "toListenable", "listenable replace").
- Confidence: high.

### F3. `SynchronizedBucket.getConfiguration()` read twice returns the new and then the old configuration — JMM-SPEC-ONLY
- Test: `tests/FindingSynchronizedConfigurationCorrTest.kt` (minimized from `SynchronizedBucketTest`, same failure in
  its jmm log); logs: `out/logs/FindingSynchronizedConfigurationCorrTest.{jmm,sc}.log`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | replaceConfiguration(): void | capacity(): 4 |
  | | capacity(): 3 |

- Explanation: `getConfiguration()` returns the plain field `configuration` without the lock
  (`SynchronizedBucket.java:425`); `replaceConfigurationImpl` writes it plainly under the lock (line 417). In the jmm
  graph, thread 2's first read (`T1:6`) reads from the write `T0:119` and its second read (`T1:18`) from the initial
  value: read-read incoherence on one plain location (addendum B1.2). `BucketConfiguration` and `Bandwidth` have only
  final fields, so the configuration object itself is safely published.
- Herd: `herd/ConfigurationCorr.java.litmus`: JAM21 Sometimes; `herd/ConfigurationCorr.litmus` (STR then the unlock's
  STLR; two LDRs): Arm Never. x86-TSO is coherent as well. Allowed by the letter of the JMM, by no hardware.
- Contract: none violated in practice; `getConfiguration()` has no thread-safety note (`LocalBucket.java:35-40`).
- Confidence: high that it is spec-only.

## Tool gaps and limitations met
- `sc` and `jmm` TIMEOUT (120 s) on `BatchHelperTest`'s three-thread scenario (CAS loops plus `CompletableFuture.get`
  parking; L26). The two-thread hand-over (`BatchHelperHandOverTest`) passes `jmm` in 48 s.
- `sc` TIMEOUT on `SynchronizedBucketTest` (random scenarios through `ReentrantLock`, L26); its jmm candidate was
  minimized and the minimized class passes `sc`.
- Every `sc`/`jmm` run prints `[WARN] Failed to get object field offset for field arg$1` (and `arg$2`) once: a
  hidden-class lambda field (L16 family). It did not affect any verdict: the passes and failures match the analysis.
- Observed, not a gap: inside a checked execution `System.currentTimeMillis()` returns a fixed 1337 ms (classic trace
  of F1), earlier than the real creation time of the bucket built in the test constructor. The yearly interval refill
  turns both into "no refill".

## Notes
- No `jmm`-only candidate other than F3, and no store-buffering shape: no jcstress run.
- `LockFreeBucket` passed every checker it ran under, including the explicit `classic` run; its CAS publication of
  the copied state is sound, and no published state is written afterwards (checked by reading all `*Impl` methods).
- Not tested, by reading only: `SynchronizedBucket.toJsonCompatibleSnapshot` puts the live `stateData` array into the
  map (`SynchronizedBucket.java:506` → `BucketState64BitsInteger.java:97`), and `fromJsonCompatibleSnapshot` reuses a
  `long[]` it finds in the map as is (`SerializationHandle.java:80-81`, `BucketState64BitsInteger.java:85-88`). A map
  restored in the same JVM, without a JSON round trip, therefore shares the array with the original bucket, which
  keeps writing it under a lock the restored bucket does not take.
- `upstream/` holds the `master` copies of the three tested classes and the manual pages used for the contract.
- Calls: 13 `hunt-*` calls (1 fetch, 3 compiles, 9 runs).
