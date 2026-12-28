# zxing/zxing — com.google.zxing:core:3.5.4, com.google.zxing:zxingorg:3.5.4 (war)

JDK 17. 3.5.4 (2025-11-11, tag `zxing-3.5.4` = `f651b0a0375676e47144f73397dddff8868b0e4c`) is the newest release of
both artifacts on Maven Central. `core` comes from `hunt-fetch`. `zxingorg` (the zxing.org web application) is
published only as a war: its `WEB-INF/classes` are `lib/zxingorg-3.5.4-classes.jar` (class files version 52), and its
sources jar is unpacked in `sources/` (URLs in `coordinates.txt`). Every line number below is from the 3.5.4 sources
jars. The survey also read the pinned master commit `1ef99b74a35fd8bd9ab509359fd1083f221e1a63` (sparse clone, deleted
afterwards; file list in `upstream-files.txt`). `DoSTracker.java`, `LRUMap.java`, `EANManufacturerOrgSupport.java` and
`MinimalECIInput.java` are identical on master. `ECIEncoderSet.java` differs; see F2.
No stubs. One test-only copy: `java-src/com/google/zxing/common/ECIEncoderSetFixed.java` is master's
`ECIEncoderSet.java` with the class renamed and nothing else changed, compiled with `bin/hunt-javac` into
`lib/local-src.jar`. 16 of the 18 `hunt-*` calls used (1 fetch, 1 `hunt-javac`, 4 compiles, 4 `hunt-run-class`,
6 `hunt-run`). No jcstress run and no herd test: there is no `jmm`-only failure.

## Scope
ZXing is a barcode library (`core`), plus a desktop helper (`javase`), the Barcode Scanner Android app (`android/`),
the zxing.org servlets (`zxingorg`) and a GWT page (`zxing.appspot.com`). The readers and writers of `core` hold no
locks. Readers keep per-instance buffers and are meant to be used one per thread: "This class is thread-safe but not
reentrant. Each thread must allocate its own object" (`FinderPatternFinder.java:38`,
`MultiFinderPatternFinder.java:39`). The question of the brief was therefore whether anything is *shared* between
threads behind the user's back (static tables, caches). Three structures were tested:

- `com.google.zxing.web.DoSTracker` (zxingorg), category (b)/(c). This is the rate limiter of zxing.org.
  `DoSFilter` calls `isBanned` for every request (`DoSFilter.java:97-98`), and `DecodeServlet` for every URL to fetch
  (`DecodeServlet.java:219`), from the servlet container's request threads. A `java.util.Timer` thread ends each
  period. The class has its own coordination: get-or-create under `synchronized`, an `AtomicInteger` incremented
  after the lock, and a timer task that removes or decrements counters under the lock. It is tested at the class
  level. A fake `Timer` built with `Unsafe.allocateInstance` (so no TimerThread starts) captures the `TrackerTask`,
  and the test runs it as a "timer" operation in one thread. `maxLoad` is `null`: the load adjustment reads the real
  system load average.
- `com.google.zxing.common.ECIEncoderSet` (core), category (c)/(d), shared static state. Its static list of JDK
  `CharsetEncoder`s is shared by every compact encoding in the process (QR `QR_COMPACT`, Data Matrix
  `DATA_MATRIX_COMPACT`, PDF417 `PDF417_AUTO_ECI`). The Lincheck checkers could not test it, for two reasons given
  under Tool gaps, so the evidence for F2 comes from real threads.
- `com.google.zxing.oned.EANManufacturerOrgSupport` (core), category (c), lazy initialisation. A `synchronized`
  `initIfNeeded()` fills two plain lists, which are read after the lock.

Left out (details in the inventory): the Android app (camera, `AsyncTask`, `Handler`, `View` code: it needs the
Android runtime). The zxingorg filters and servlets only delegate to `DoSTracker`, Guava or a thread pool. The `core`
static tables are published by class initialisation and never written again. The test-only switches
(`ReaderException.setStackTrace`, `SymbolInfo.overrideSymbolSet`) and the start-up switch
`GridSampler.setGridSampler` were left out too. `zxing.appspot.com` is GWT client code, compiled to JavaScript:
out of scope.

## Inventory
Survey: the grep of `GUIDE-RUN3.md` §2 over the production sources of every module at the pinned commit (`core`,
`javase`, `zxingorg`, `android`, `android-core`, `android-integration`; 359 files). 10 files match:
`CameraManager`, `DoSTracker`, `AutoFocusManager`, `InactivityTimer`, `BeepManager`, `ViewfinderView`,
`DecodeThread`, `CommandLineRunner`, `EANManufacturerOrgSupport` and `ReaderException`. Then a search for static
non-final fields (`ReaderException.isStackTrace`, `GridSampler.gridSampler`, `SymbolInfo.symbols`,
`SearchBookContentsResult.query`), for static collections (which found `ECIEncoderSet.ENCODERS`), and for "thread",
"cache" and "lazy" in the Javadoc. The android, javase and zxing.appspot.com rows were read at the pinned commit.

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.google.zxing.common.ECIEncoderSet` | cache | static final `ArrayList<CharsetEncoder>` filled in the static initialiser; the shared JDK encoders are used by every instance without synchronization; `canEncode(char, int)` calls the stateful `canEncode(CharSequence)` (3.5.0–3.5.4) | `tests/common/FindingEciSharedEncoderTest.kt` (Lincheck + real threads), `tests/common/ToolGapEciSnapshotCrashTest.kt`, `tests/ToolGapSharedEncoderSnapshotTest.kt` |
| `com.google.zxing.oned.EANManufacturerOrgSupport` | lazy init | `synchronized initIfNeeded()` fills two plain `ArrayList`s when empty; lookups read them after the lock | `tests/oned/EanManufacturerOrgSupportTest.kt` |
| `com.google.zxing.ReaderException` (and the `ChecksumException`/`FormatException`/`NotFoundException` singletons) | other | plain static `isStackTrace` + `setStackTrace()`; static final shared exception instances; `synchronized fillInStackTrace()` (returns `null` in 3.5.4) | no: `setStackTrace` is "For testing only" (`ReaderException.java:48`); the library changes no state of the singletons |
| `com.google.zxing.common.GridSampler` | registry | plain static `gridSampler`, `setGridSampler()` / `getInstance()` | no: one global set at start-up, "ought to be appropriate for the entire platform, and all uses of this library in the whole lifetime of the JVM" (`GridSampler.java:39-46`); static state |
| `com.google.zxing.datamatrix.encoder.SymbolInfo` | other | plain static `symbols`, `overrideSymbolSet()` | no: "Used for testing purposes" (`SymbolInfo.java:76`) |
| `CharacterSetECI`, `rss.expanded.decoders.FieldParser`, `PDF417HighLevelEncoder` and the other static tables | map | static final `HashMap`s and arrays filled in static initialisers | no: published by class initialisation, read-only afterwards |
| readers (`MultiFormatReader`, `UPCEANReader`, `QRCodeReader`, `qrcode.decoder.Decoder`, …) | other | per-instance mutable state (hints, `decodeRowStringBuffer`, counter arrays), no synchronization | no: one object per thread by design (quote in Scope) |
| `com.google.zxing.client.j2se.CommandLineRunner` / `DecodeWorker` | queue | `ConcurrentLinkedQueue` of inputs drained by a fixed thread pool; results summed through `Future`s | no: delegation to the JDK queue and `ExecutorService` |
| `com.google.zxing.web.DoSTracker` | rate limiter | `synchronized (LRUMap<String, AtomicInteger>)` get-or-create; `incrementAndGet` after the lock; volatile `maxAccessesPerTime`; `java.util.Timer` task removing or decrementing counters under the lock | `tests/web/DoSTrackerTest.kt`, `tests/web/FindingDoSTrackerLostAccessTest.kt` |
| `com.google.zxing.web.LRUMap` | map | `LinkedHashMap` in access order with `removeEldestEntry` | no: used only under `DoSTracker`'s lock; exercised by the `DoSTracker` tests |
| `com.google.zxing.web.DoSFilter` / `DecodeDoSFilter` / `ChartDoSFilter` | rate limiter | one `DoSTracker` and one `Timer` per filter, set in `init()`; non-short-circuit `\|` of two `isBanned` calls | no: delegation to `DoSTracker`; servlet container |
| `com.google.zxing.web.TimeoutFilter` | other | Guava `SimpleTimeLimiter` over `Executors.newCachedThreadPool()` | no: delegation to Guava and a thread pool |
| `com.google.zxing.web.DecodeServlet`, `ChartServlet` | other | `DoSTracker` of destination hosts; static final hint maps; a new `QRCodeWriter` per request (`ChartServlet.java:91`) | no: servlets; their shared state is `DoSTracker` and the encoders of `ECIEncoderSet`, both tested |
| `com.google.zxing.client.android.camera.CameraManager` | state machine | `synchronized` methods over `android.hardware.Camera` | no: needs the Android runtime |
| `com.google.zxing.client.android.camera.AutoFocusManager` | scheduler | `synchronized` flags + `AsyncTask` that sleeps 2 s and refocuses | no: needs the Android runtime (`AsyncTask`, `Camera`) |
| `com.google.zxing.client.android.InactivityTimer` | scheduler | `synchronized` methods around an `AsyncTask` | no: needs the Android runtime |
| `com.google.zxing.client.android.BeepManager` | other | `synchronized` methods around a `MediaPlayer` | no: needs the Android runtime |
| `com.google.zxing.client.android.ViewfinderView` | buffer | plain field `possibleResultPoints` swapped by the UI thread; the decode thread adds points under the monitor of the list it read | no: an `android.view.View`. Untested suspicion: `isEmpty()` runs outside the lock, and a point added to a list just swapped out is drawn a frame late (display only) |
| `com.google.zxing.client.android.DecodeThread` | lazy init | `CountDownLatch` publishes the `Handler` created in `run()` | no: needs `Looper`/`Handler`; correct by reading |
| `com.google.zxing.client.android.CaptureActivityHandler` / `DecodeHandler` | state machine | `Handler` messages on Looper threads | no: needs the Android runtime |
| `history.HistoryManager`, `result.supplement.SupplementalInfoRetriever`, `share.LoadPackagesAsyncTask` | other | `AsyncTask` with SQLite, network, `PackageManager` | no: needs the Android runtime, a database or the network |
| `com.google.zxing.client.android.book.SearchBookContentsResult` | other | plain static `query` | no: UI thread only |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` does not pass, then `classic` if `sc`
does not pass either.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| DoSTrackerTest | com.google.zxing.web.DoSTracker | isBanned(a\|b), tick(): 10 random scenarios × 1000, 2 threads × 2, 1 before, 1 after | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingDoSTrackerLostAccessTest | com.google.zxing.web.DoSTracker | isBanned(a); isBanned(a) ‖ tick(); isBanned(a) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingEciSharedEncoderTest (`classic`/`sc`/`jmm`) | com.google.zxing.common.ECIEncoderSet | probe() ‖ probe() | CRASH | CRASH | CRASH | TOOL-GAP (G1) |
| FindingEciSharedEncoderTest.stress (real threads, `hunt-run`) | com.google.zxing.common.ECIEncoderSet (3.5.4) | 1 and 4 threads: canEncode('Ā', 1), QRCodeWriter.encode(QR_COMPACT) | n/a | n/a | n/a | FAIL: BUG-SC (F2) |
| FindingEciSharedEncoderTest.stressFixed (real threads, `hunt-run`) | ECIEncoderSetFixed (master's ECIEncoderSet) | 4 threads: canEncode('Ā', 1) | n/a | n/a | n/a | PASS (fixed on master) |
| ToolGapEciSnapshotCrashTest | com.google.zxing.common.ECIEncoderSet | probe() ‖ probe(), invocation timeout 120 s | PASS | not run | not run | TOOL-GAP (G1; a false pass, G2) |
| ToolGapSharedEncoderSnapshotOneTest | a shared JDK ISO-8859-4 `CharsetEncoder` (no ZXing code) | canEncode("Ā") ‖ canEncode("Ā") | PASS | not run | not run | TOOL-GAP (G2) |
| ToolGapSharedEncoderSnapshotAllTest | JDK encoders for the 20 charset names of `ECIEncoderSet` (those the JDK supports) in a static list (no ZXing code) | probe() ‖ probe() | PASS | not run | not run | reduction of G1: no crash |
| EanManufacturerOrgSupportTest | com.google.zxing.oned.EANManufacturerOrgSupport | lookup(001\|300\|380): 4 random scenarios × 500 (none before the parallel part) + 1 custom | not run | not run | PASS | NO-FINDING |

Execution counts: `EanManufacturerOrgSupportTest.jmm` reports "5 scenarios, 27 invocations (fewest in one scenario: 3);
exploration exhausted in 5 of 5 scenarios". Each lookup takes the lock once and every other shared access comes after
a lock acquisition, so the lock orders are all the executions there are. `ToolGapSharedEncoderSnapshotOneTest`:
exhausted after 142 invocations. `ToolGapSharedEncoderSnapshotAllTest` and `ToolGapEciSnapshotCrashTest`: 3000
invocations each, not exhausted. No `VerifyError` and no replay error in any log.

## Findings

### F1. `DoSTracker`: an access that races with the end of a period is banned, but its count is lost, so the client's next access is allowed — BUG-SC
- Test: `tests/web/FindingDoSTrackerLostAccessTest.kt`; logs: `out/logs/com.google.zxing.web.FindingDoSTrackerLostAccessTest.{jmm,sc,classic}.log`
  (all three FAIL with the same results). The random `DoSTrackerTest` found the same scenario on its own under all
  three checkers (`out/logs/com.google.zxing.web.DoSTrackerTest.*.log`). Write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (limit 1 access per period, client `a`; the same under all three checkers):

  | Thread 1 (request) | Thread 2 (timer) |
  |---|---|
  | *before:* isBanned(a): false | |
  | isBanned(a): true | tick(): void |
  | *after:* isBanned(a): false | |

  Sequentially the last call returns `true` in both orders. If `isBanned` runs first, the counter becomes 2 (banned),
  the task subtracts the limit (1), and the last call makes it 2 again. If `tick` runs first, the task forgets `a`,
  `isBanned` starts a new counter (1, allowed), and the last call makes it 2.
- Explanation: `isBanned` gets the counter under `synchronized (numRecentAccesses)` (DoSTracker.java:65-71) and calls
  `count.incrementAndGet()` after the lock is released (line 72). `TrackerTask.run` takes the same lock, reads each
  counter (line 100), and removes those at or below the limit (lines 102-103). The classic trace shows the switch
  right after the `MONITOREXIT` at line 71. The task removes the counter (1 ≤ 1), and `isBanned` then increments the
  detached counter to 2 and returns `true`. The map no longer has the access, so the next `isBanned` starts again at
  1. This is a plain interleaving; every shared access is under the lock, atomic or volatile, so there is no
  relaxed-memory side.
- Contract: "Simple class which tracks a number of actions that happen per time and can flag when an action has
  happened too frequently recently. This can be used for example to track and temporarily block access from certain
  IPs or to certain hosts." (DoSTracker.java:28-32). The task's own comment limits the removal to counters "below
  the threshold" (line 101). **Against a bug:** the class promises no exact count. The loss is one access per request
  that comes between lines 71 and 72 while the task runs, once per period, so the guard stays approximately right.
  It is a lost update in the counting logic, with low impact.
- Hardware: not needed; plain interleaving.
- Upstream: not found. The issue and PR searches for `DoSTracker` and `isBanned` find only the unrelated PRs #1311
  and #1296. The code is unchanged on master `1ef99b74`.
- Confidence: high that the behaviour is real (three checkers, one readable trace, also found by random scenarios);
  low for its impact.

### F2. `ECIEncoderSet` (3.5.0–3.5.4) shares JDK `CharsetEncoder`s across threads; concurrent compact encodings of non-Latin-1 text throw `IllegalStateException` — BUG-SC
- Tests: `tests/common/FindingEciSharedEncoderTest.kt`, methods `stress` (release) and `stressFixed` (master's
  version). Logs: `out/logs/com.google.zxing.common.FindingEciSharedEncoderTest.{stress,stressFixed}.log`. The
  Lincheck methods of the same class crashed (G1). Write-up: `explanations/F2.md`, `stories/F2.json`.
- Observed (real threads, JDK 17.0.21, 8 CPUs, `stress`):

  | run | failures |
  |---|---|
  | 1 thread × 400,000 `new ECIEncoderSet("Ā", null, -1).canEncode('Ā', 1)` | none |
  | 1 thread × 20,000 `new QRCodeWriter().encode("ĀĀĀ zxing 123", QR_CODE, 0, 0, {QR_COMPACT: true})` | none |
  | 4 threads × 100,000 of the same `canEncode` | 21,686 `IllegalStateException`: `Current state = CODING_END, new state = CODING` (12,570), `Current state = RESET, new state = FLUSHED` (8,933), four rarer messages (183) |
  | 4 threads × 5,000 of the same `QRCodeWriter.encode` | 19,268 `IllegalStateException` (10,889 `CODING_END → CODING`, 8,374 `RESET → FLUSHED`, 5 `FLUSHED → CODING_END`) |
  | `stressFixed`: 4 threads × 100,000 `new ECIEncoderSetFixed("Ā", null, -1).canEncode('Ā', 1)` | none |

  Every thread builds its own `ECIEncoderSet` / `QRCodeWriter`. The sets of both versions are
  `[ISO-8859-1, ISO-8859-4, UTF-8, UTF-16BE]`, and index 1 is the shared encoder.
- Explanation: `private static final List<CharsetEncoder> ENCODERS` is filled once in the static initialiser
  (ECIEncoderSet.java:43-74). The constructor takes the shared encoder for a character outside ISO-8859-1
  (lines 107-111) and stores it in the instance's `encoders` array (lines 131-135). `canEncode(char c, int
  encoderIndex)` is `encoder.canEncode("" + c)` (lines 181-185). That is the `CharSequence` overload, which the JDK
  implements on the encoder's `state` field: check `RESET`, then reset, encode (state `CODING_END`), flush
  (`FLUSHED`) and reset. Each step throws `IllegalStateException` when it finds a state another thread left (jdk17u
  `java/nio/charset/Charset-X-Coder.java.template`, lines 904-923, 575-578, 670-679). The constructor itself uses
  the `char` overload (lines 99, 108), which the JDK's single- and double-byte encoders implement as a stateless
  table lookup (`sun/nio/cs/SingleByte.java:200`, `DoubleByte.java:584`), so it is not affected. The QR compaction
  calls `canEncode(char, int)` for every character and encoder (`qrcode/encoder/MinimalEncoder.java:224, 230`,
  reached from `qrcode/encoder/Encoder.java:88-89, 106` when `QR_COMPACT` is set). So do the Data Matrix and PDF417
  compactions (`common/MinimalECIInput.java:250, 257`, from `DataMatrixWriter` with `DATA_MATRIX_COMPACT` and
  `PDF417HighLevelEncoder` with `PDF417_AUTO_ECI`). The Data Matrix and PDF417 paths were not run; they call the same
  method. 3.5.0–3.5.4 also call `canEncode("" + c)` in an `assert` of `encode(char, int)` (line 190), which only
  matters with `-ea`.
- Contract: the JDK says of `CharsetEncoder`: "Instances of this class are not safe for use by multiple concurrent
  threads." (`Charset-X-Coder.java.template:123`). ZXing tells users to give each thread its own object ("This class
  is thread-safe but not reentrant. Each thread must allocate its own object", `FinderPatternFinder.java:38`,
  `MultiFinderPatternFinder.java:39`). zxing.org's own `ChartServlet` encodes with a new `QRCodeWriter` in every
  request thread (`ChartServlet.java:91`, without `QR_COMPACT`). Here the threads share no object they created; the
  shared encoder is hidden in a static field. No ZXing document restricts encoding to one thread.
- Hardware: real threads on x86-64 (above); no reordering involved.
- Upstream: no issue found (searches for `ECIEncoderSet`, `QR_COMPACT`, `CharsetEncoder` and "Current state
  CODING"). Fixed by accident on master by #2193 ("Don't encode the yen sign and overline in Shift_JIS when choosing
  ECIs", `c89b958f4c`, merged 2026-12-05, not released). Its `canEncode(char, int)` goes through a new private
  `canEncode(CharsetEncoder, char)` that calls the `char` overload; `stressFixed` shows no failure. Master still
  shares the encoder objects, so the fix depends on the JDK's encoders being stateless in `canEncode(char)`. The
  code came with `ECIEncoderSet` itself (#1476/#1479, 2022-01), so every release from 3.5.0 (2022-05-01) to 3.5.4 has
  it; 3.4.1 has no `ECIEncoderSet`.
- Confidence: high. Reproduced on real threads with a one-thread control, and master's version passes the same probe.

## Tool gaps and limitations met

- **G1 — slow first invocation, then a crash in `SnapshotTracker` instead of a hang report.**
  `FindingEciSharedEncoderTest` crashes under `classic`, `sc` and `jmm` after 35.8–38.5 s with
  `java.util.ConcurrentModificationException` at `ArrayList$Itr.next` ←
  `SnapshotTracker.restoreValues(SnapshotTracker.kt:335)` ← `SnapshotTracker.restoreValues(SnapshotTracker.kt:132)`
  ← `ManagedStrategy.restoreMemorySnapshot` ← `ManagedStrategy.runInvocation(ManagedStrategy.kt:250)`
  (`out/logs/com.google.zxing.common.FindingEciSharedEncoderTest.{classic,sc,jmm}.log`). Line 335 lies past the end of
  the 301-line file, so it is the inlined `forEach` over a tracked object's node list in the private
  `restoreValues(root, visited)`. 36 s is the JVM start plus Lincheck's default invocation timeout of 30 s
  (`LincheckSettings.DEFAULT_INVOCATION_TIMEOUT_MS`). `ToolGapEciSnapshotCrashTest` runs the same scenario with
  `invocationTimeoutMs = 120_000`. It passes `classic`: 3000 invocations in 165 s, and the first print with a real
  time comes 62 s after the test class was initialised. Reading of the code (kit commit `experimental build`, not traced): the
  first invocation takes more than 30 s. The runner then gives up, and `runInvocation` calls `restoreMemorySnapshot()`
  in its `finally` block. A comment just after it says that after a timeout "some threads can still manipulate the
  current strategy". A test thread that is still tracking objects then adds nodes to the list the restore is
  iterating. The JDK-only reduction, `ToolGapSharedEncoderSnapshotAllTest`, builds encoders for the same 20 charset
  names in a static list. That is the 3.5.4 list without its `CharacterSetECI` filter, so it also has `IBM437`. The
  test iterates the list the same way, and it neither crashes nor has a slow first invocation (3000 invocations,
  217 s). So the slow part needs more of `ECIEncoderSet`; it was not reduced further within the budget. Related: L33 (slow work inside an invocation)
  and L20 (snapshot restore), both listed as fixed or partly fixed in this build.
- **G2 — no instrumentation of `java.nio.charset` and `sun.nio.cs`.** `TransformationProfile.shouldTransform`
  instruments only `java.util.*`, `Thread` and `Throwable` of `java.*`, and no `sun.*` class. So each call of a JDK
  encoder is one atomic step, and the race of F2 is invisible. `ToolGapSharedEncoderSnapshotOneTest` runs
  `canEncode("Ā") ‖ canEncode("Ā")` on one shared ISO-8859-4 encoder. It passes `classic`, exhausted after 142
  invocations. That is a false pass: the same call throws on real threads (F2). `ToolGapEciSnapshotCrashTest`'s
  pass is the same false pass on ZXing's own class. This is a design limit rather than a defect, recorded because it
  hid a real bug. The One variant ran with 200 invocations per scenario, before the shared setting was raised to 3000
  for the All variant; the run was exhausted at 142, so the setting does not matter.

## Notes
- `DoSTracker` is package-private, so the zxingorg tests live in package `com.google.zxing.web`. `tests/web/Support.kt`
  has the fake timer and turns off `DoSTracker`'s `java.util.logging` logger (the task logs at INFO, line 113). It
  keeps the logger in a static field, set before Lincheck starts.
- `EanManufacturerOrgSupportTest` uses product codes whose prefixes are in the first five ranges, so a lookup loop
  is at most five iterations long. The 106 `add` calls of the initialisation have no loop.
- Rebuilding `lib/zxingorg-3.5.4-classes.jar`: download the war (URL in `coordinates.txt`) and pack its
  `WEB-INF/classes` into a jar. `fetch-commands.txt` holds only the `hunt-fetch` of `core`.
- In the 3.5.4 jar, `ReaderException.fillInStackTrace()` returns `null` (master returns `this` or the real trace,
  depending on `isStackTrace`). This is not a concurrency matter; it is noted because `Throwable.fillInStackTrace` is
  documented to return `this`.
- `upstream/` (sparse clone) and `upstream-dl/` (war, sources jar) were deleted after use.
