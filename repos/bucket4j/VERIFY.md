# Verification — bucket4j/bucket4j, com.bucket4j:bucket4j_jdk17-core:8.23.0 (JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `SynchronizedBucket.toBinarySnapshot()` torn snapshot (agent: BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of the serializer and of `consume`/`refill`; contract (Javadoc, docs site, issue #359); `classic` re-run (FAIL); two new real-thread JUnit tests without Lincheck: torn snapshot during `tryConsume` (3 of 11,663), and during a refill a restored bucket with 1000 tokens more than the live bucket ever had (3 of 106,035); `LockFreeBucket` control 0 of 725,220; upstream |
| F2 `toListenable` views stop sharing tokens after `replaceConfiguration` (agent: BUG-SC, sequential) | **REAL-BUG** (BUG-SINGLE-THREAD, high) | Source of `toListenable`/`replaceConfigurationImpl`/`BucketState64BitsInteger.replaceConfiguration`; Javadoc and manual; new single-thread JUnit test without Lincheck (8 tokens taken from a bucket of 4; `ThreadUnsafeBucket` the same; `LockFreeBucket` correct); Lincheck `classic` re-run (FAIL); upstream |
| F3 `getConfiguration()` read twice returns new then old (agent: JMM-SPEC-ONLY) | **SPEC-ONLY** | jmm graph (CoRR on one plain field), `sc` re-run PASS, `jmm` re-run FAIL, herd7: JAM21 Sometimes, Arm Never; litmus files checked against `herd/README.md` |

Sources read: `sources/io/github/bucket4j/` (`local/SynchronizedBucket.java`, `local/LocalBucket.java`,
`local/LocalBucketSerializationHelper.java`, `local/SynchronizationStrategy.java`, `local/LockFreeBucket.java`,
`local/ThreadUnsafeBucket.java`, `BucketState64BitsInteger.java`, `BucketState.java`, `Bucket.java`,
`distributed/serialization/DataOutputSerializationAdapter.java`, `distributed/serialization/SerializationHandle.java`).
All of them are identical on `master` (fetched 2026-12-08, copies in `upstream/verify-docs/`); 8.23.0 is the newest
release on Maven Central (`maven-metadata.xml`, lastUpdated 2026-11-22).

## F1. `SynchronizedBucket.toBinarySnapshot()` reads the state without the lock: a snapshot taken during a consumption or a refill restores a state the bucket never had

**Source.** Confirmed as the agent wrote it.
- The state is one plain `long[] stateData` (`BucketState64BitsInteger.java:44`), three slots per limit: refill time,
  tokens, rounding error (lines 597–630).
- `tryConsumeImpl` takes `lock` (`SynchronizedBucket.java:96`) and charges the limits one by one in place:
  `consume(long)` loops at `BucketState64BitsInteger.java:325-326`, each step a plain read-modify-write
  `stateData[bandwidth * 3 + 1] -= tokens` (line 625).
- A refill also writes in place, slot by slot: the time first (`setLastRefillTimeNanos`, line 460), the tokens and
  the rounding error last (lines 522–523).
- The serializer (`SynchronizedBucket.java:462-469`) reads `bucket.state` without `lock` and passes the live object to
  `BucketState.serialize` (`BucketState.java:80-89`) → `BucketState64BitsInteger.java:62` →
  `DataOutputSerializationAdapter.writeLongArray` (lines 99–104), which copies the live array slot by slot
  (line 102). Nothing on this path takes `lock` (`LocalBucket.java:61`, `LocalBucketSerializationHelper.java:34-41`).
  `toJsonCompatibleSnapshot` (`SynchronizedBucket.java:500-508`) and `estimateSize` (lines 472–476) have the same
  unlocked read.
- `LockFreeBucket` reads its `AtomicReference` once (`LockFreeBucket.java:555`) and never writes a published state,
  so its snapshot is a real state.

The Lincheck `classic` trace (agent's log and my re-run) matches step by step: slot 1 written 3 → 1 at line 625,
switch, the snapshot copies slots (…, 1, 0, …, 2, 0), restored `getAvailableTokens()` = min(1, 2) = 1, then slot 4
written 2 → 0.

**Contract.** No sentence promises atomic snapshots in words; the contract comes from the class's purpose:
- `SynchronizationStrategy.java:24`: "Defines the strategy of synchronization which need to be applied to prevent
  data-races in multithreading usage scenario." Line 42 (`SYNCHRONIZED`): "Blocking strategy based on java
  <code>synchronized</code> keyword." Same text for the builder parameter, `LocalBucketBuilder.java:103`.
- `LocalBucket.java:57`: "Takes the binary snapshot of this bucket that later can be used as parameter for
  {@link #fromBinarySnapshot(byte[])} to restore bucket from snapshot."
- Nothing restricts snapshots to idle buckets: the docs site (https://bucket4j.github.io/8.23.0/toc.html) never
  mentions `toBinarySnapshot`, and neither do the `master` adoc pages. The maintainer recommends this very call to
  save a bucket kept in an HTTP session, from `writeExternal` (https://github.com/bucket4j/bucket4j/issues/359,
  "This utility can help: … byte[] snapshot = bucket.toBinarySnapshot()").
The unlocked read is exactly a data race that the `SYNCHRONIZED` strategy exists to prevent, and the result is not
"a snapshot of this bucket" at any moment. Addendum §B4 treats query-like "snapshots" as by design unless exactness
is promised; this is different: it is the persistence API, the other strategy (`LOCK_FREE`) gets it right, and the
restored bucket breaks the rate limit (below). Residual risk: the maintainers could call it a documentation gap.

**Checker artefacts.** None. The bucket is created in the test constructor and the clock returns a fixed 1337 ms inside
an execution, but both real-thread tests below run without Lincheck and show the same thing.

**Evidence without Lincheck's memory model** (BUG-SC).
- `classic` re-run: FAIL, `tryConsume(2): true | snapshotAvailable(): 1` (`out/verify-logs/FindingSynchronizedSnapshotTornTest.classic.log`).
- New test `tests/VerifySnapshotTornRealThreadsTest.kt`, plain JUnit, real threads, no Lincheck:
  - `realThreads`: ten limits, the first one holds one token more than the last; a consumer calls `tryConsume(2)`
    in a loop, so between operations the available amount stays even; a snapshot between the writes of the first
    and the last limit restores an odd amount. Result: FAIL, 3 torn snapshots of 11,663 (first restored
    999,997,880,273, odd); `LockFreeBucket` control: 0 of 725,220
    (`out/verify-logs/VerifySnapshotTornRealThreadsTest.realThreads.log`).
  - `refillRealThreads`: one greedy limit gaining 1000 tokens/ms, nobody consumes, one thread only calls
    `getAvailableTokens()` (which refills), the other snapshots, restores, and then asks the live bucket. Greedy refill
    is exact integer arithmetic, so a restored real state can never exceed the live bucket asked afterwards. Result:
    FAIL, 3 of 106,035 restored buckets had more tokens than the live bucket, by 1000 (first: restored 280,000, live
    279,000) (`out/verify-logs/VerifySnapshotTornRealThreadsTest.refillRealThreads.log`). This is the shape
    "old refill time (line 460 not yet visible to the copy), new token count (line 522)": the restored bucket refills
    the same millisecond twice.

**Severity: high.** The restored bucket holds more tokens than the bucket ever had (1000 over, one refill step), so
the rate limit is broken after a restore. A wrong result of a public operation, not lasting corruption of the live
bucket. Bounded by one in-flight consumption or refill.

**Upstream.** Not found: GitHub issue search for "toBinarySnapshot" (#493, #359, #99: unrelated serialization
questions), "SynchronizedBucket" (#587, the experimental change, the experimental change, #295: unrelated), "snapshot thread", "toJsonCompatibleSnapshot".
Not fixed on `master`.

Explanation `explanations/F1.md` corrected (brief, contract wording, the unjustified "one request the stricter limit
had already counted" removed, real-thread results and the refill variant added); story `stories/F1.json` checked,
unchanged (0 problems).

## F2. `SynchronizedBucket.toListenable()` views stop sharing tokens once `replaceConfiguration()` is called on one of them

**Source.** Confirmed.
- `toListenable` (`SynchronizedBucket.java:70-73`) creates a new `SynchronizedBucket` with the same `lock` and the
  same `BucketState` object (private constructor, lines 58–64, which also copies its `configuration` from the state).
- `replaceConfigurationImpl` (lines 411–421) stores a new object in `this.state` (line 416) and
  `this.configuration` (line 417) of the instance it is called on only. The verbose variant does the same (lines 337–338).
- `BucketState64BitsInteger.replaceConfiguration` always returns a new object: line 148 (`RESET`), line 157 (new
  state) and line 191 (return); `AS_IS` keeps 4 of 4 tokens under capacity 5 (line 205).
- `ThreadUnsafeBucket` has the same code (`ThreadUnsafeBucket.java:64, 301`). `LockFreeBucket` shares the
  `AtomicReference` (`LockFreeBucket.java:59`) and is correct.

**Contract.** `Bucket.java:262-263`: "Returns new copy of this bucket instance decorated by {@code listener}. The
created bucket will share same tokens with source bucket and vice versa." The manual
(`asciidoc/src/main/docs/asciidoc/basic/listener.adoc` on `master`, lines 80–84, and the 8.23.0 site, §2.4.7):
"when the same bucket is shared across multiple users, but you still need a dedicated listener per user. In this
case, you can build the bucket without a listener and attach one later via the `toListenable` method. This method
wraps the original bucket in a decorator that reports events to the given listener".

**Checker artefacts.** None: the new test has no Lincheck at all.

**Evidence** (BUG-SINGLE-THREAD). New test `tests/VerifyListenableSequentialTest.kt`, method `sequential`, one thread,
plain JUnit: capacity 4, clock fixed; `view.replaceConfiguration(capacity 5, AS_IS)`, `original.tryConsume(1)`, read
both, then drain the original and then the view. Printed `view, original, drainedOriginal, drainedView, total`:
expected `3,3,3,0,4`; SynchronizedBucket `4,3,3,4,8`; ThreadUnsafeBucket `4,3,3,4,8`; LockFreeBucket `3,3,3,0,4`
(`out/verify-logs/VerifyListenableSequentialTest.sequential.log`). The agent's Lincheck test, `classic` re-run:
FAIL, `availableViaView(): 4 | availableViaOriginal(): 3` (`out/verify-logs/FindingSynchronizedListenableTest.classic.log`).
The agent's hand-written `SharedTokensSpec` is right (AS_IS keeps 4 tokens, line 205), and the new test does not need it.

**Severity: high.** `tryConsume` admits 8 requests on a bucket of 4 after the replacement: every token can be spent
once through each view. The configuration change is also invisible to the other view.

**Upstream.** Not found (issue search "toListenable": #576, #393, #319, #83, #12, all about metrics/listeners;
"replaceConfiguration listener": #12). Not fixed on `master`.

Explanation `explanations/F2.md` updated (single-thread evidence, the two drain steps, 8 tokens of 4); story
`stories/F2.json` rewritten as one thread with the drain steps (check: 7 steps, 0 problems).

## F3. `SynchronizedBucket.getConfiguration()` read twice by one thread returns the new and then the old configuration

`getConfiguration()` returns the plain field without the lock (`SynchronizedBucket.java:425`);
`replaceConfigurationImpl` writes it plainly under the lock (line 417). My `jmm` re-run (FAIL,
`out/verify-logs/FindingSynchronizedConfigurationCorrTest.jmm.log`) shows the same graph as the agent's: `T1:6` reads
`SynchronizedBucket#2.configuration` from `T0:119` (the new configuration, capacity 4) and `T1:18`, later in the same
thread, from `T-1:0` (the old one, capacity 3). Read-read incoherence on one plain location (addendum §B1.2, second
case). `sc` re-run PASS. `BucketConfiguration` and `Bandwidth` have only final fields, so this is not unsafe
publication. herd7: `herd/ConfigurationCorr.java.litmus` JAM21 **Sometimes** (1 of 3 states);
`herd/ConfigurationCorr.litmus` (STR, STLR for the unlock's volatile write; two LDR) Arm **Never** (0 of 3). The
AArch64 file matches `herd/README.md`; allocation barriers do not matter for a same-location coherence test. x86-TSO
is coherent too. → **SPEC-ONLY**.

## Runs (9 `hunt-*` calls; `hunt-herd` free)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/bucket4j` (with the two new test files) | 11 files compiled |
| 2 | `hunt-run … VerifyListenableSequentialTest sequential 120` | FAIL, 240 ms: `4,3,3,4,8` |
| 3 | `hunt-run … VerifySnapshotTornRealThreadsTest realThreads 120` | FAIL, 5.5 s: 3 torn of 11,663; control 0 of 725,220 |
| 4 | `hunt-run … FindingSynchronizedSnapshotTornTest classic 120` | FAIL, 5.4 s: `snapshotAvailable(): 1` |
| 5 | `hunt-run … FindingSynchronizedListenableTest classic 120` | FAIL, 3.9 s: view 4, original 3 |
| 6 | `hunt-run … FindingSynchronizedConfigurationCorrTest jmm 120` | FAIL, 5.2 s: capacity 4, then 3 |
| 7 | `hunt-run … FindingSynchronizedConfigurationCorrTest sc 120` | PASS, 5.4 s |
| 8 | `hunt-compile repos/bucket4j` (added `refillRealThreads`) | 11 files compiled |
| 9 | `hunt-run … VerifySnapshotTornRealThreadsTest refillRealThreads 120` | FAIL, 0.7 s: 3 of 106,035 restored above live, by 1000 |
| – | `hunt-herd herd/ConfigurationCorr.java.litmus herd/ConfigurationCorr.litmus` | JAM21 Sometimes; Arm Never |

All runs with `HUNT_LOG_DIR=repos/bucket4j/out/verify-logs`; the agent's logs in `out/logs/` are untouched.
The two real-thread tests are probabilistic. They stop after 3 hits or 30 s, and a PASS would only mean "not seen".

## Notes for the lead
- Not tested, read only (the agent's note, confirmed): `toJsonCompatibleSnapshot` puts the live `stateData` array into
  the map (`BucketState64BitsInteger.java:97`), and `fromJsonCompatibleSnapshot` keeps a `long[]` found in the map as
  it is (`SerializationHandle.java:80-81`, `BucketState64BitsInteger.java:85-88`). A map restored in the same JVM
  without a JSON round trip therefore shares the array with the original `SynchronizedBucket`, which keeps writing
  it under a lock the restored bucket does not take.
- `SynchronizedBucket.toString()` locks `this` (line 440), not `lock`, so it reads the state racily too (diagnostics only).
- The `[WARN] Failed to get object field offset for field arg$1/arg$2` lines in `sc`/`jmm` logs did not affect any result.
