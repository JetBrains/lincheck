# zxing/zxing — verification of the third run's candidates

Verifier's re-check of `RESULT.md` / `findings.json` (ZXing `core` 3.5.4 and `zxingorg` 3.5.4, JDK 17, kit Lincheck
`experimental build`). Every line number below was read in `sources/` (3.5.4 sources jars), in `lincheck-src/` (the kit's
Lincheck), in master's files fetched with `curl` at the pinned commit `1ef99b74`, or in jdk17u
(`Charset-X-Coder.java.template`, `SingleByte.java`, `DoubleByte.java`, fetched from `openjdk/jdk17u` master).
Upstream was checked with GET requests only (GitHub API through `gh api -X GET`, Maven Central metadata), 2026-12-12.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `DoSTracker`: an access that races with the end of a period is banned, but its count is lost | **BY-DESIGN** | Source (lines 60-73, 94-111); classic re-run FAIL, same results; the documented limit ("maximum number of accesses allowed from one source per `accessTimeMS`", line 43) still holds in the racing execution: only the penalty of a *refused* access is not carried into the next period, which nothing documents |
| F2 `ECIEncoderSet` (3.5.0–3.5.4) shares JDK `CharsetEncoder`s; concurrent compact QR / Data Matrix / PDF417 encodes throw `IllegalStateException` | **REAL-BUG** (BUG-SC, high) | Source and JDK lines; real-thread re-run FAIL (one-thread control clean); no thread-safety statement in `Writer`/`QRCodeWriter`/`MultiFormatWriter`, so the contract is the evident one (independent objects); master fix #2193 confirmed (API, diff, and the agent's `stressFixed`); no release has it; master still fails under `-ea` |
| G1 (tool gap) `ConcurrentModificationException` in `SnapshotTracker.restoreValues` after the 30 s invocation timeout | **genuine Lincheck defect, new** (same family as jeecgboot G2; same crash as okhttp's unreduced CME) | Reduced to `tests/ToolGapTimeoutSnapshotRestoreTest.kt` (no ZXing code): same stack under `classic` and `sc`; the slow first invocation profiled: ≥ 87 % of samples in the snapshot tracker's quadratic eager tracking |
| G2 (tool gap) `java.nio.charset` / `sun.nio.cs` not instrumented: the race of F2 is invisible | design limit, not a defect | `TransformationProfile.kt:364-374, 383-387`; confirms the agent's reading |

## F1. DoSTracker: an access that races with the end of a period is banned, but its count is lost

- **Source.** `isBanned` takes the client's `AtomicInteger` under `synchronized (numRecentAccesses)` (lines 65-71) and
  increments it after the monitor exit (line 72, `count.incrementAndGet() > maxAccessesPerTime`). `TrackerTask.run`
  takes the same lock (line 94), reads each count (line 100), removes the entries at or below the limit (lines
  102-103) and subtracts the limit from the others (line 108). The agent's explanation is correct.
- **Evidence.** Re-run of `FindingDoSTrackerLostAccessTest.classic` (`out/verify-logs/`): FAIL with the agent's
  results — `isBanned(a): false`; `isBanned(a): true ‖ tick()`; `isBanned(a): false`. The trace switches to `tick()`
  right after `MONITOREXIT` and before `AtomicInteger#1.incrementAndGet(): 2`. Plain interleaving; every shared
  access is under the lock, atomic or volatile.
- **Contract.** "Simple class which tracks a number of actions that happen per time and can flag when an action has
  happened too frequently recently" (`DoSTracker.java:28-32`) and "`maxAccessesPerTime` maximum number of accesses
  allowed from one source per `accessTimeMS`" (line 43). The racing access is concurrent with the task, so it may be
  placed in either period. With a limit L, a racing access that is *allowed* (detached count + 1 ≤ L) is
  linearizable before the task (the task would still see a count ≤ L and remove the entry: the state observed). Only
  a racing access that is *refused* is not linearizable: in the sequential order its excess would survive the task
  (`getAndAdd(-L)`, line 108) and count against the next period. So the one thing lost is the carry-over of a refused
  access's penalty; no period ever lets more than L accesses of a source through. The carry-over is an
  implementation comment ("Reduce count of accesses held against the host", line 107), not a documented promise, and
  the class is a heuristic DoS guard of the zxing.org web application, not a library API.
- **Verdict.** BY-DESIGN: the behaviour is real and the test is honest, but the outcome breaks no documented
  guarantee (the agent's own "Against a bug" note). `explanations/F1.md` and `stories/F1.json` describe the behaviour
  correctly but present it as a bug; the lead may drop them.
- **Upstream.** Not found: no issue mentions `DoSTracker`, and the only pull requests that do are the unrelated #1311
  and #1296. Master's `DoSTracker.java` is byte-identical to 3.5.4's (fetched 2026-12-12).

## F2. ECIEncoderSet (3.5.0–3.5.4) shares JDK CharsetEncoders across threads; concurrent compact encodes throw IllegalStateException

- **Source (3.5.4).** `private static final List<CharsetEncoder> ENCODERS` is filled once in the static initialiser
  (`ECIEncoderSet.java:43-74`). The constructor appends the shared instance for a character outside ISO-8859-1
  (lines 107-111) and copies it into the instance's `encoders` array (lines 131-135). `canEncode(char c, int
  encoderIndex)` is `encoder.canEncode("" + c)` (lines 181-185), the `CharSequence` overload. In JDK 17 that runs
  the private `canEncode(CharBuffer)` (`Charset-X-Coder.java.template:904-923`): a state check, then a full
  `encode(CharBuffer)` (lines 795-808: `reset()`, `encode(in, out, true)` with its state check at 575-579, `flush`
  with its check at 670-679), then `reset()` in `finally`. Two threads on one encoder find each other's states and
  throw. The constructor itself uses `canEncode(char)` (lines 99, 108), which the JDK's single- and double-byte
  encoders override with a stateless table lookup (`SingleByte.java:200`, `DoubleByte.java:584`). Callers:
  `MinimalEncoder.java:224, 230` (QR, built at line 96 from `Encoder.java:106` when `QR_COMPACT` is set, lines
  88-89), `MinimalECIInput.java:250, 257` (Data Matrix `DATA_MATRIX_COMPACT`, `DataMatrixWriter.java:88-89, 100`;
  PDF417 `PDF417_AUTO_ECI`, `PDF417HighLevelEncoder.java:189-191`). No `catch` on the way: the exception reaches the
  caller of `QRCodeWriter.encode`. The agent's explanation is correct; one line reference in the story was corrected.
- **Checker artefacts.** None apply: the evidence is from real threads, not from a Lincheck model. The shared state is
  a real static field that the library shares on purpose (the bug), not a leftover of the checker.
- **Evidence (real threads).** Re-run of `FindingEciSharedEncoderTest.stress` (`out/verify-logs/`, JDK 17.0.21,
  8 CPUs): one thread × 400,000 `new ECIEncoderSet("Ā", null, -1).canEncode('Ā', 1)` and × 20,000
  `new QRCodeWriter().encode("ĀĀĀ zxing 123", QR_CODE, 0, 0, {QR_COMPACT: true})`: no failure. Four threads, each
  building its own objects: 11,669 of 400,000 probes and 18,602 of 20,000 QR encodings threw
  `IllegalStateException` (`Current state = CODING_END, new state = CODING` 11,274, `RESET → FLUSHED` 7,301,
  `FLUSHED → CODING_END` 27 for QR). The agent's run: 21,686 and 19,268. `classic` (Lincheck) re-run: CRASH with the
  tool gap G1 (CME after the 30 s invocation timeout), as for the agent; with a 120 s timeout it passes falsely (G2),
  so `checkers.classic` is not evidence either way.
- **Contract.** ZXing promises nothing about writers: `Writer`, `QRCodeWriter` (class Javadoc: "This object renders a
  QR Code as a BitMatrix 2D array of greyscale values", `QRCodeWriter.java:31-35`), `MultiFormatWriter` and
  `EncodeHintType.QR_COMPACT` (lines 138-148) carry no thread-safety statement, and neither do the README or the wiki
  FAQ. So the separate-instances-per-thread usage is not documented for writers; it is the library's evident contract:
  - the classes it does document follow it: "This class is thread-safe but not reentrant. Each thread must allocate
    its own object." (`FinderPatternFinder.java:38`, `MultiFinderPatternFinder.java:39`, `AlignmentPatternFinder.java:36`);
  - the project's own servlet encodes with a new `QRCodeWriter` in every request thread (`ChartServlet.java:91`);
  - the maintainer treated the earlier shared-static race of concurrent QR encodes as a bug: PR #129 ("Thread-safe
    lazy initialization in GenericGF", 2014, `Divide by 0` in `ReedSolomonEncoder` under concurrent encodes) was
    closed because Sean Owen had already removed the lazy init in 391e85ea ("Remove unnecessary lazy init of QR code
    GF classes…", 2014-04-22);
  - the shared object is hidden and violates the JDK's own contract: "Instances of this class are not safe for use by
    multiple concurrent threads." (`Charset-X-Coder.java.template:123-124`).
  The test shares no object it created, so it breaks no usage protocol.
- **Upstream.** No issue (searches `ECIEncoderSet`, `thread-safe`, `concurrent threads`, `multithreading`,
  `IllegalStateException CharsetEncoder`). Fixed on master by #2193 "Don't encode the yen sign and overline in
  Shift_JIS when choosing ECIs" (merged 2026-12-05, merge commit `c89b958f4c6e`), as a side effect: `canEncode(char,
  int)` now calls a private `canEncode(CharsetEncoder, char)` that uses `encoder.canEncode(c)` (master lines 181-202).
  The 3.5.4 file is byte-identical to the file before `c89b958f`, and `java-src/.../ECIEncoderSetFixed.java` is
  master's file with only the class renamed (diffed). No release contains the fix: the newest tag and GitHub release
  is `zxing-3.5.4` (2025-11-11), and Maven Central's `latest`/`release` for `com.google.zxing:core` is 3.5.4.
  **Master is fixed only with assertions off:** `encode(char, int)` still does `assert encoder.canEncode("" + c)`
  (master line 207; 3.5.4 line 190), and `MinimalECIInput` (identical on master) calls it at lines 301 and 330. With
  `-ea` (`VerifyEciMasterAssertTest`, real threads): master's `canEncode(char, int)` 0 failures in 400,000 calls on
  four threads, master's `encode(char, int)` 2,439 `IllegalStateException`s in 400,000 (0 on one thread). Test suites
  usually run with `-ea` (Maven Surefire enables assertions by default).
- **Severity.** High: a core operation (`QRCodeWriter.encode` / `DataMatrixWriter` / `PDF417Writer` with the compact
  hints) throws for valid input. No corrupted output was seen; every failure is an exception, and the encoder returns
  to `RESET` when the threads finish.
- **Explanation and story.** `explanations/F2.md`: added the JDK line numbers of the encoding steps, replaced the
  unclear step 5, added the re-run counts, the master `-ea` gap and the release status. `stories/F2.json`: the step
  that sets `CODING_END` now cites `Charset-X-Coder.java.template:803-806, 575-579` (the assignment is line 579).
  `--check-story`: 6 steps, 0 problems.

## Tool gaps

### G1. ConcurrentModificationException in SnapshotTracker.restoreValues after an invocation timeout — genuine, new

- **Reduction.** `tests/ToolGapTimeoutSnapshotRestoreTest.kt`, no ZXing code: one operation reads a static field
  holding `java.util.ArrayList(100_000)` (100,000 empty slots), `invocationTimeoutMs = 1000`. `classic` and `sc`
  both FAIL after about 10 s with exactly G1's stack: `ArrayList$Itr.next` ← `SnapshotTracker.restoreValues
  (SnapshotTracker.kt:335)` ← `restoreValues(SnapshotTracker.kt:132)` ← `ManagedStrategy.restoreMemorySnapshot
  (ManagedStrategy.kt:239)` ← `ManagedStrategy.runInvocation(ManagedStrategy.kt:250)`. `jmm` not run (same
  `EventStructureStrategy` path as `sc`; the agent's original crashed under all three). The agent's original
  (`FindingEciSharedEncoderTest.classic`) crashed again in the re-run (43.7 s).
- **What Lincheck does wrong** (kit source). Two things:
  1. *The crash* (the defect). On a timeout the runner returns `TimeoutInvocationResult` without stopping the test
     threads (`ExecutionScenarioRunner.kt:346-347`), and `ManagedStrategy.runInvocation` restores the memory snapshot
     in its `finally` block (`ManagedStrategy.kt:247-251`) at once — the comment right below says that after a
     timeout "some threads can still manipulate the current strategy" (lines 252-254). The restore iterates each
     tracked object's node list (`SnapshotTracker.kt:237-238`, the inlined `forEach` reported as line 335) while the
     still-running test thread appends to the same `ArrayList` (`trackSingleArrayCell`, line 189). Nothing in the
     restore itself adds nodes (it writes through `Unsafe` and compares `TrackedObject`s by identity), so the
     modification can only come from another thread. Instead of the timeout report ("The execution has hung") the
     user gets an internal `ConcurrentModificationException`.
  2. *The trigger* (a performance defect). The first read of a static field whose value is a `java.util.*` object
     tracks the whole reachable graph at once (`trackFieldImpl` → `shouldTrackEagerly` → `trackReachableObjectSubgraph`,
     `SnapshotTracker.kt:76-89, 199-226`), and for every array cell `trackSingleArrayCell` first scans the array's
     node list for the same index (`nodesList.any { it is ArrayCellNode && it.index == index }`, line 184): n²/2
     comparisons for an array of n cells. The scan iterates a `java.util.ArrayList`, which is instrumented, so every
     step also enters Lincheck's injection hooks. `ToolGapEciFirstInvocationProfileTest.profile` (the ECI scenario,
     one invocation, 120 s timeout, a plain sampler thread outside Lincheck) took 116 s; of 455 samples, at least 395
     (87 %) are in the eager traversal (`trackSingleArrayCell`, `traverseObjectGraph`), and every full stack the
     test printed runs from `beforeReadField` at `ECIEncoderSet.<init>(ECIEncoderSet.java:107)` — the read of
     `ENCODERS`; 129 of the samples are in `Injections.*` hooks called from `ArrayList$Itr.next` inside the scan. So ZXing's first invocation is slow because of the snapshot of the JDK
     encoders' tables, not because of ZXing. (Why the agent's JDK-only list in a test-class companion did not show it
     was not investigated.)
- **Catalogue.** Not in `data/lincheck-issues.json`. Same root cause as jeecgboot's G2 (`repos/jeecgboot/VERIFY.md`:
  after an invocation timeout the event-structure strategy runs its consistency check while a test thread still adds
  events → CME in `WritesBeforeOrder.compute`): checker code works on shared checker state while a test thread that
  outlived the timeout keeps changing it. Here the site is the snapshot restore of `ManagedStrategy`, shared by all
  three checkers, and the reduction is deterministic in practice (2 of 2 runs, plus 4 of 4 runs of the ZXing test).
  The okhttp verifier's unreduced "ConcurrentModificationException in SnapshotTracker.restoreValues under sc/jmm" is
  very likely the same defect. Related, but different causes: L33 (instrumentation work inside the invocation counted
  against its timeout), L26 (slowness), L37 (another `SnapshotTracker.restoreValues` crash, `IdentityHashMap.NULL_KEY`).
- **Impact on this repository.** None on the verdicts: F2 does not rest on Lincheck.

### G2. java.nio.charset and sun.nio.cs are not instrumented — design limit

`TransformationProfile.kt:364-374` instruments only `java.util.*`, `java.lang.Thread` and `java.lang.Throwable` of
`java.*`, and lines 383-387 instrument no `sun.*` class. A call of a JDK `CharsetEncoder` is therefore one step, the
checkers cannot switch threads inside it, and F2's race is invisible: the agent's
`ToolGapSharedEncoderSnapshotOneTest` passes `classic` (exhausted, 142 invocations) on a call that throws on real
threads. This is the documented scope of the instrumentation ("It is fine to inject the Lincheck analysis only into
the `java.util.*` ones", line 362-363), not a defect; it is worth recording as a blind spot (a false PASS for races
inside uninstrumented JDK classes). Not re-run.

## Runs (8 of 10 `hunt-*` calls; logs in `out/verify-logs/`)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` (all tests, with the three new files) | OK |
| 2 | `FindingDoSTrackerLostAccessTest classic` | FAIL (14.7 s), the agent's results |
| 3 | `FindingEciSharedEncoderTest stress` (real threads) | FAIL (31.5 s): 1 thread clean; 4 threads 11,669 / 400,000 probes, 18,602 / 20,000 QR encodes |
| 4 | `FindingEciSharedEncoderTest classic` | FAIL (43.7 s): `ConcurrentModificationException` in `SnapshotTracker.restoreValues` (G1) |
| 5 | `ToolGapTimeoutSnapshotRestoreTest classic` (new) | FAIL (10.2 s): G1's stack |
| 6 | `ToolGapTimeoutSnapshotRestoreTest sc` (new) | FAIL (10.3 s): G1's stack |
| 7 | `ToolGapEciFirstInvocationProfileTest profile` (new) | PASS (117 s): one invocation; profile above |
| 8 | `VerifyEciMasterAssertTest masterUnderEa` (new, `HUNT_JVM_ARGS="-ea"`) | FAIL (4.6 s): master `encode(char, int)` 2,439 / 400,000 on 4 threads; `canEncode(char, int)` clean |

No herd or jcstress runs: F2 is an interleaving bug shown on real threads, F1 a plain interleaving.
New test files: `tests/ToolGapTimeoutSnapshotRestoreTest.kt`, `tests/common/ToolGapEciFirstInvocationProfileTest.kt`,
`tests/common/VerifyEciMasterAssertTest.kt`.
