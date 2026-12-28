# topjohnwu/Magisk — github:topjohnwu/Magisk@5ac1a11142c4211d371b08edf2a60d67650d0adc (the Magisk app's JVM code)

JDK 17. Magisk publishes no JVM artifact: the app is built from source, so the tested files are copied unmodified from
the pinned commit, which is also the head of `master` on 2026-12-12. They are
`app/core/src/main/java/com/topjohnwu/magisk/core/repository/DBConfig.kt` and `.../core/utils/RootUtils.kt`, under
`kotlin-src/`, compiled with `hunt-javac` together with the stubs listed under Notes.
No Maven artifact was fetched: kotlinx-coroutines-core 1.7.3 and kotlin-stdlib 2.2.0 come from the Lincheck classpath.
Magisk builds with Kotlin 2.4.20 and gets coroutines transitively, with no pinned version.
10 `hunt-*` calls were used, counting each `hunt-run-class` once: `hunt-javac`, two compiles, seven runs.
They started 15 test JVMs.

## Scope
Magisk is mostly native code (C++/Rust, out of scope). Its JVM code is one Android app with 133 Kotlin/Java files
(`upstream-files.txt`) in `app/apk` (Compose UI), `app/core` (services, installer, database access, utilities),
`app/build-logic` (Gradle plugin, build time only) and `app/test` / `app/core/.../test` (instrumentation tests, out
of scope). The survey grep of `GUIDE-RUN3.md` §2 matched 16 production files. A second grep looked for threads,
executors, `runBlocking`, `withContext`, flows, `by lazy`, `@Synchronized` and `AbstractQueuedSynchronizer`; this is
how `RootUtils.Connection` was found, which the first grep misses. Almost all coordination in the app is
delegation: kotlinx.coroutines (`Mutex`, `MutableStateFlow`, `MutableSharedFlow`, `viewModelScope`), JDK atomics,
`Collections.synchronizedList`, Kotlin `lazy`, or confinement to Android's main thread. Two classes implement their
own coordination and can be built without an Android runtime. Both were tested:

- `IntDBProperty` (DBConfig.kt:25-47): the property delegate behind the settings that Magisk keeps in its own
  database. These are `Config.bootloop`, `zygisk`, `suMntNamespaceMode`, `suMultiuserMode` and `suBiometric`
  (Config.kt:81, 115-119). It loads lazily under its monitor, through `runBlocking`. It stores under the monitor and
  then writes the database in the background with `coroutineScope.launch`, which is `GlobalScope` in the app
  (Config.kt:16): a write-behind cache. `BoolDBProperty` (lines 49-61) only delegates to it. Tested with an
  in-memory fake of `SettingsDao` and a direct dispatcher, as `GUIDE-RUN3.md` §2.4 asks: no database, no thread
  pool.
- `RootUtils.Connection` (RootUtils.kt:92-134): a latch on `AbstractQueuedSynchronizer`, the only hand-written
  synchronizer in the app. Its `tryReleaseShared` is `CountDownLatch.Sync`'s, with a count of 1, and the app resets it
  when the root service dies. It publishes the service proxy and its remote `FileSystemManager` through the plain
  companion fields `obj` and `fs` (lines 100-101, 139-149), and readers await the latch before they read them.
  Tested as a litmus test, the "reconnect after the root service died" shape. Each execution gets a fresh instance,
  because the class is a Kotlin `object` (see Notes).

Left out, with the reasons in the inventory: `DownloadEngine` (Android notifications and services; all shared state
is under one monitor), `ShellInit`'s busybox lazy init (needs a root shell, and its static result cannot be reset),
the view models (AndroidX `ViewModel` on `Dispatchers.Main`, the root-shell database, `PackageManager`),
`APKInstall.InstallReceiver` (Android `BroadcastReceiver`/`PackageInstaller`), and the main-thread-confined classes.
The repository holds no vendored copy of a structure from the earlier runs (JCTools, Agrona, Disruptor, CLHM).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.topjohnwu.magisk.core.repository.IntDBProperty` (+ `BoolDBProperty`, which delegates to it) | cache | `@Synchronized` lazy load via `runBlocking`; `synchronized` store, then a write-behind `GlobalScope.launch { settingsDB.put }` outside the monitor | `tests/IntDBPropertyTest.kt`, `tests/FindingDBPropertyOrderTest.kt` |
| `com.topjohnwu.magisk.core.utils.RootUtils.Connection` | lock (latch) | `AbstractQueuedSynchronizer` shared mode, count 1 (`CountDownLatch.Sync` copy) with reset by `setState(1)`; publishes plain static fields `obj`/`fs` before `releaseShared` | `tests/RootConnectionLitmusTest.kt` |
| `com.topjohnwu.magisk.core.download.DownloadEngine` | registry | `@Synchronized` methods over a `SparseArrayCompat` of notifications and a plain `attachedId` (DownloadEngine.kt:142-143, 168-242) | no: every access to its state is inside a `synchronized` method of one monitor; the removal path (`notifyRemove`, `finalNotify`) is private and runs only inside `download()`, which needs the network, `DownloadProcessor` (MediaStore, PackageInstaller) and Android notifications |
| `com.topjohnwu.magisk.core.utils.ShellInit` (companion `busyboxPath`, `resolveBusybox`) | lazy init | `synchronized(bbLock)` check-then-resolve, result in a `@Volatile` field (ShellInit.kt:27-28, 44) | no: the result comes from libsu root-shell commands; the static field has a private setter and cannot be reset between executions; textbook pattern (check inside the lock, volatile publication) |
| `com.topjohnwu.magisk.core.tasks.MagiskInstallImpl` (`haveActiveSession`) | other (single-session guard) | static `AtomicBoolean.getAndSet(true)` / `set(false)` in `finally` (MagiskInstaller.kt:506-514, 526) | no: one atomic flag; the guarded operations need a root shell on `Dispatchers.IO` |
| `com.topjohnwu.magisk.utils.APKInstall.InstallReceiver` | future | `CountDownLatch(1)`; plain `userAction` written before `countDown()`, read after `await(5, SECONDS)` (APKInstall.java:78-79, 103, 125, 142-144) | no: Android `BroadcastReceiver`, `Intent`, `PackageInstaller`; the latch orders the field, and after a timeout the method returns whatever it finds by design |
| `com.topjohnwu.magisk.ui.superuser.SuperuserViewModel` | other (ordered write queue) | kotlinx `Mutex` + `ConcurrentHashMap` of pending writes + `MutableStateFlow`, edits confined to the main thread (SuperuserViewModel.kt:53-55, 157-188) | no: AndroidX `ViewModel` on `Dispatchers.Main`, `PolicyDao` over a root shell, `PackageManager` |
| `com.topjohnwu.magisk.ui.superuser.SuperuserGrantViewModel` | other | kotlinx `Mutex` around database writes (line 68) | no: same as above |
| `com.topjohnwu.magisk.arch.AsyncLoadViewModel` | other | plain `loadingJob` replaced in `@MainThread` methods (AsyncLoadViewModel.kt:10-24) | no: main-thread confined by contract |
| `com.topjohnwu.magisk.ui.flash.FlashViewModel` (`logItems`) | buffer | `Collections.synchronizedList`, iterated inside `synchronized(logItems)` (FlashViewModel.kt:74, 204) | no: JDK synchronized list used as documented |
| `com.topjohnwu.magisk.core.Info` (`update`) | cache | check-then-act on a plain static field in `fetchUpdate`, reset from network callbacks (Info.kt:18-30) | no: Android object (its initialiser reads `Build` and system properties); the worst case is a redundant fetch |
| `com.topjohnwu.magisk.core.AppContext` (`ref`) | other | plain field holding a `WeakReference` to the resumed activity, written on the main thread, read by `DownloadEngine` on `Dispatchers.IO` (AppContext.kt:36-38, 63, 68) | no: Android `Application` singleton; a reader that sees no activity falls back to a notification |
| `com.topjohnwu.magisk.terminal.TerminalEmulator` (+ `appendOnMain`) | buffer | not thread-safe; every mutation posted to `Dispatchers.Main.immediate` (TerminalProcess.kt:11-39) | no: main-thread confined by design |
| `com.topjohnwu.magisk.core.su.SuEvents` | event bus | `MutableSharedFlow(extraBufferCapacity = 64).tryEmit` | no: delegates to kotlinx.coroutines |
| `com.topjohnwu.magisk.view.Notifications` (`nextId`) | id generator | `AtomicInteger.incrementAndGet` (Notifications.kt:33, 134) | no: one JDK atomic |
| `com.topjohnwu.magisk.core.base.SplashController` (`splashShown`) | other | static plain flag set in `runOnUiThread`, read on the main thread (SplashScreen.kt:25-36) | no: main thread only |
| `com.topjohnwu.magisk.core.utils.DataChannel` | cache | plain `position`, `cache`, `cacheStart`; no synchronization (DataChannel.java:26-30) | no: not thread-safe and not used concurrently (`OtaPayloadExtractor` reads one channel sequentially) |
| `com.topjohnwu.magisk.core.utils.NetworkObserver` | registry | `ArraySet` of networks mutated from `ConnectivityManager` callbacks | no: Android callbacks |
| `com.topjohnwu.magisk.core.di.ServiceLocator` | lazy init | Kotlin `by lazy` (synchronized mode) | no: delegates to `kotlin.Lazy` |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, `sc` only if `jmm` fails, and `classic` only if `sc`
fails as well. Random tests: 2 threads × 2 operations, 1 before, 1 after, 6 scenarios × 1000 invocations.
Custom scenario: 5000 invocations. Litmus tests: up to 5000 executions (`sc`/`jmm`), 3000 invocations (`classic`).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| IntDBPropertyTest | com.topjohnwu.magisk.core.repository.IntDBProperty | set(2\|3), get(); `@Validate`: stored row == cached value | FAIL | FAIL | FAIL | BUG-SC (F1) from `classic`; the `sc`/`jmm` failures are TOOL-GAP (G2) |
| FindingDBPropertyOrderTest | com.topjohnwu.magisk.core.repository.IntDBProperty | set(2) ‖ set(3); post: get(), stored() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| RootConnectionLitmusTest | com.topjohnwu.magisk.core.utils.RootUtils.Connection | reconnect litmus: onServiceConnected ‖ await + getAppProcess + fs | PASS | FAIL | FAIL | TOOL-GAP (G1) |
| RootConnectionLitmusTest, with `-XX:-BytecodeVerificationRemote` (`out/logs/noverify/`) | com.topjohnwu.magisk.core.utils.RootUtils.Connection | same | not run | not run | PASS | NO-FINDING |
| ToolGapVerifyErrorTest | Lincheck instrumentation: verbatim copy of `RootUtils.getAppProcessImpl` | litmus: put(1), thread put(2), take() | not run | not run | PASS (the `VerifyError` is logged) | TOOL-GAP (G1), reproducer of the instrumentation failure |
| ToolGapRunBlockingTest | Lincheck: `runBlocking` under a monitor (the shape of `IntDBProperty.getValue`) | get() (lazy load via runBlocking), set(2\|3) | PASS | FAIL | FAIL | TOOL-GAP (G2), reproducer |

## Findings

### F1. Two overlapping changes of a database-backed setting leave the cache and the database with different values — BUG-SC
- Test: `tests/FindingDBPropertyOrderTest.kt`. Logs: `out/logs/FindingDBPropertyOrderTest.{classic,sc,jmm}.log`.
  `IntDBPropertyTest` found the same thing first (classic: the validation fails after `set(2) ‖ set(3)` with "the
  database holds 2, the property returns 3"). Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | set(2): void | set(3): void |
  | *after:* get(): 3 | |
  | *after:* stored(): 2 | |

  `set(v)` is `config.zygisk = v` on a `DBConfig` declared like Magisk's `Config` (`tests/MagiskSupport.kt`).
  `get()` reads the property. `stored()` reads the row of the fake settings table, which is what the next start of
  the app loads into a fresh property. Any order of the two whole `set` calls leaves both copies at 2 or both at 3.
- Explanation: `setValue` stores the value under the delegate's monitor (DBConfig.kt:40-42) and starts the database
  write after leaving it (lines 43-45: `thisRef.coroutineScope.launch { thisRef.settingsDB.put(name, value) }`).
  The monitor orders the cache stores but not the database writes. In the classic trace, thread 1 stores 2, leaves
  the monitor and starts its write. The trace switches inside `put`, before the row is replaced. Thread 2 then runs
  its whole `set(3)`, so the cache and the row both hold 3, and thread 1's write of 2 lands last. `getValue` reads
  the database only while the cached value is `null` (lines 34-36), so the app keeps using 3 until it restarts and
  then loads 2. No access mode is involved: every cache access is under the monitor. The test's direct dispatcher
  runs the write right after the monitor is released. That is one of the schedules `GlobalScope` (Config.kt:16)
  allows; in the app the write runs later still, on `Dispatchers.Default`, and `SettingsDao.put` runs a root-shell
  `REPLACE INTO settings ...` on `Dispatchers.IO` (SettingsDao.kt:10-14, MagiskDB.kt:26-30, XSU.kt:16).
  The same reordering is possible with one setter thread: two quick changes start two independent coroutines.
  Magisk's setters all run on the main thread (SettingsViewModel.kt:179, 209, 214, 219; HomeScreen.kt:308), so this
  single-thread variant is the realistic trigger. The test does not show it: it would need a real thread pool.
- Contract: there is no documentation. `DBConfig`, `IntDBProperty` and `Config` have no KDoc. The evident contract of
  a persisted setting is that, once its writes are done, the database holds the value the app uses. The delegate
  takes a lock for the in-memory copy (DBConfig.kt:32, 40), so concurrent use is expected. Confidence on the
  contract: medium.
- Hardware: not needed. This is an interleaving under sequential consistency.
- Upstream: not found. Searches of the GitHub issues for `IntDBProperty`, `DBConfig` and `dbSettings` return
  nothing. The same `setValue` was there in July 2024 (commit `3e38b8fed1`, file moved into `app/core`). The file
  last changed on 2026-10-22 (`1240c2e35c`) and is identical at the pinned commit, which is `master`.
- Confidence: high that the interleaving is real for the class: `classic` shows it, and the dispatcher only narrows
  the schedules that `GlobalScope` allows. Low-to-medium for practical impact: two changes of the same setting
  would have to overlap within the latency of one background shell write, and the result is a setting silently
  reverted at the next start. It would rise with a test on a real `Dispatchers.Default` (outside the kit's rules),
  or with a report from users.

## Tool gaps and limitations met
- **G1 (new, the same family as L17, which is fixed): `VerifyError` when Lincheck retransforms `RootUtils`.** The
  failing method is `getAppProcessImpl` (RootUtils.kt:50-70): a loop with `Iterable.find`, and `File.useLines`
  whose lambda returns from the method through `?: return null`. Lincheck's instrumented version fails
  verification: "VerifyError: Bad local variable type ... RootUtils.getAppProcessImpl(I)...; @3394: aload. Reason:
  Type top (current frame, locals[34]) is not assignable to reference type"
  (`out/logs/diag/RootConnectionLitmusTest.sc.log`, a run with `-Xlog:exceptions=info`). The whole class stays
  uninstrumented, including the synthetic accessors of its companion's static fields `obj` and `fs`. Under `sc` and
  `jmm`, `RootConnectionLitmusTest` then explores only 4 executions and reports outcomes no execution can produce:
  `proc=0`/`fs=0` are the values the warm-up stored before the run. The main thread overwrote them before it started
  either thread, so even an interleaving cannot return them. With
  `HUNT_JVM_ARGS="-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote"`, `jmm` explores exhaustively
  (39 consistent executions) and finds only the correct outcome. `tests/ToolGapVerifyErrorTest.kt` copies the method
  verbatim into a small class and reproduces the `VerifyError` warning, in a batch that holds the copy. Its outcome
  stays correct (`jmm` PASS), so the reduced test shows the instrumentation failure but not the wrong values.
  Effect: false failure.
- **G2: `kotlinx.coroutines.runBlocking` inside an operation breaks the experimental checker** (related to L19, which
  `GUIDE-RUN3.md` lists as fixed for `suspend` operations, and to L15/L20). The replay fails with "Expected to replay
  event ... Read^req(CombinedContext@21::element) but got Read^req(CombinedContext@53::element)" in
  `EventLoopImplBase.processNextEvent` ← `BlockingCoroutine.joinBlocking` ← `runBlocking`. The scenario minimization
  then ends with "Wow! You've caught a bug in Lincheck" ("Expected to replay event ... Read^req(Job::Key) but got
  Unlock(5)") on the single-threaded scenario `get(); set(3); set(3)`. `classic` passes. Reduced to
  `tests/ToolGapRunBlockingTest.kt`: a lazy load `value ?: runBlocking { 7 }` under a monitor plus a store under
  the same monitor, with no coroutine launch. Result: `jmm` FAIL, `sc` FAIL, `classic` PASS. It is the reason for the
  `sc`/`jmm` failures of `IntDBPropertyTest`, whose `get()` loads through `runBlocking` (DBConfig.kt:35).
  `FindingDBPropertyOrderTest` calls `get()` only after a `set`, never runs `runBlocking`, and its `sc`/`jmm` runs
  are clean. Effect: crash (internal error) / false failure.
- Not a gap but worth knowing: `coroutineScope.launch` with a direct dispatcher (kotlinx-coroutines 1.7.3) runs
  cleanly under all three checkers, as `FindingDBPropertyOrderTest` shows.

## Notes
- Stubs and fakes (none of them in the tested files, which are unmodified). In `kotlin-src/`:
  - `SettingsDaoFake.kt`: a **fake** `com.topjohnwu.magisk.core.data.magiskdb.SettingsDao`, the database
    collaborator, as an in-memory map with one `synchronized` block per statement. The real class runs
    `magisk --sqlite` through a root shell on `Dispatchers.IO`.
  - `InfoStub.kt`: `Info` with only `var isRooted`.
  - `ConstStub.kt`: `Const` with only `MODULE_PATH`.
  - `TimberStub.kt`: Timber 5.0.1's API, with logging doing nothing.
  - `ContextStub.kt`: androidx `Context.getSystemService<T>()`.

  In `java-src/`: `android.content.{Context, ContextWrapper, ComponentName, Intent, ServiceConnection}`,
  `android.os.{IBinder, IInterface, Binder}`, `android.app.ActivityManager`, `android.system.{Os, StructStat}`,
  libsu 6.0.0's `Shell`, `ShellUtils`, `ipc.RootService` and `nio.FileSystemManager`, and the AIDL-generated
  `IRootUtils`. Four stubs have behaviour the tests depend on:
  - `ShellUtils.onMainThread()` is `false`, as on every non-looper thread.
  - `RootService.bind()` does nothing; the test delivers `onServiceConnected` itself.
  - `FileSystemManager.getRemote(binder)` wraps the binder, so the test can tell which connection a file system came
    from.
  - `IRootUtils.Stub.asInterface()` returns a local binder itself, as generated AIDL code does.

  Everything else is never executed.
- `RootConnectionLitmusTest` builds each execution's `Connection` with `Unsafe.allocateInstance`. The real class is
  a Kotlin `object`, and its AQS queue would otherwise survive from one execution to the next (L20).
  `onServiceConnected` and `onServiceDisconnected` then bring the fresh instance into the "connected, then died"
  state. The worker awaits the fresh instance. The companion getters still await the singleton, which the warm-up
  releases once, so they pass at once. The happens-before edge under test is therefore the fresh instance's, built by
  the same code. Its `classic` PASS ran with `RootUtils` uninstrumented (G1 also shows in the classic log), so
  `classic` placed no thread switches at the accesses to `obj`/`fs` themselves. The `jmm` PASS with verification
  disabled is the meaningful result.
- `IntDBPropertyTest` uses Int values 2 and 3, and its property is named after `zygisk`. `Config.zygisk` itself is a
  `BoolDBProperty` over the same `IntDBProperty`. `bootloop`, `suMultiuserMode` and `suMntNamespaceMode` are
  `IntDBProperty` directly.
- Extra logs: `out/logs/noverify/` (the verification-disabled `jmm` run) and `out/logs/diag/` (the `sc` run with
  `-Xlog:exceptions=info` that names the method failing verification).
- `upstream/` (the sparse clone) was deleted at the end; `upstream-files.txt` lists the JVM files of the commit.
- After the runs, only comments were edited in `tests/MagiskSupport.kt` (the KDoc of `TestDbConfig`) and in the
  header of `tests/ToolGapVerifyErrorTest.kt` (the result of its run). Line numbers were kept, so the stack traces
  in the logs still point at the right lines, and `out/classes` was not rebuilt.
