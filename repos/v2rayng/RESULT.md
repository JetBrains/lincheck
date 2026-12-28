# 2dust/v2rayNG — github:2dust/v2rayNG@ea08ab06671a72de70b3c915d512e7ff06de1f44 (app sources, not published)

JDK 17. kotlinx-coroutines-core-jvm 1.11.0 (the version pinned by `V2rayNG/gradle/libs.versions.toml`) in `lib-first/`;
every log starts with `kotlinx.coroutines.Job loaded from …/lib-first/kotlinx-coroutines-core-jvm-1.11.0.jar`.
15 of the 18 `hunt-*` calls used (list under Notes). No candidate. One tool gap with a reproducer, one limitation.

## Scope
v2rayNG is an Android app. The proxy core is Go, shipped as a native library (`libv2ray`). The JVM code is
240 Kotlin files under `V2rayNG/app/src/main/java` (`upstream-files.txt`; 43 more are unit tests).
The survey grep of `GUIDE-RUN3.md` §2, widened by `Synchronized|Channel|withLock|by lazy`, matched 41 production files.
Most hits are not coordination: `by lazy` intent extras in activities, notification *channel* names, and
kotlinx.coroutines `Mutex`/`Channel` objects that view models use as they are.
The classes with their own logic are listed in the inventory.

Tested: **`com.v2ray.ang.service.RootServiceLifecycle`** (`service/CoreRootService.kt:88-214`). It is the only class with
its own multi-thread coordination that can be built without Android or the native core. It uses
`synchronized(stateLock)`, a `@Volatile` stop flag, a setup `Job` field read and written under the lock, an
`AtomicBoolean` teardown guard, and `SupervisorJob.cancelAndJoin()` inside `runBlocking { withTimeoutOrNull(...) }`.
Upstream made it injectable for tests (dispatcher, timeout, every collaborator as a lambda;
`app/src/test/.../service/CoreRootServiceTest.kt` drives it with real threads).
In the app it runs on three threads. `onStartCommand()` and `onDestroy()` run on the main thread. The setup
(`startCoreLoop`, then `startRootProxy`, which installs iptables rules) runs on `Dispatchers.IO`.
`requestStop()` is also called from a `Dispatchers.Default` coroutine (`CoreServiceManager.kt:511`, the
`MSG_STATE_RESTART` branch).

The promises under test:
- KDoc, `CoreRootService.kt:84-87`: "Coordinates [CoreRootService] start/stop transitions and keeps core startup and root
  routing setup off the main thread while preserving foreground-first and teardown invariants."
- `onDestroy()`, lines 153-158: "Wait for any in-flight async setup to finish before tearing down. … if a stop arrives
  during that window, teardown would run first and the setup would then re-install the rules + tun pointing at a
  now-dead core, blackholing all traffic until the next start/stop cycle clears it. Bound the wait to avoid an ANR if su
  or setup hangs during traffic-leak-safe teardown."
- Lines 165-166: "Remove routing rules BEFORE stopping the core so traffic is never redirected to a dead listener."
- Teardown runs once (`hasTornDown.compareAndSet`, line 164). Setup is not duplicated. Upstream asserts both in
  `repeatedStopAndDestroyTearDownOnceAndRejectLateStarts` and `consecutiveStartsWhileSetupInFlightOrRunningDoNotDuplicateSetup`.

The tests copy `CoreRootService.kt` and `contracts/ServiceControl.kt` unmodified into `kotlin-src/`. Everything else
the file names is a **compile-only stub**, and none of it runs, because the tests pass their own lambda for every
collaborator: `java-src/android/{app/Service, content/Context, content/Intent, os/IBinder, net/Network}.java`
(`Service.START_STICKY = 1` and `START_NOT_STICKY = 2`, as in AOSP `core/java/android/app/Service.java:413, 437`),
and `kotlin-src/stubs/*.kt` for `AppConfig` (only `TAG`), `CoreServiceManager`, `NotificationManager`,
`AppLocaleManager`, `RootProxyManager` and `LogUtil` (signatures as upstream).

Not tested: see the inventory. The notable one is `DialerNativeService`.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.v2ray.ang.service.RootServiceLifecycle` | state machine (service start/stop/teardown) | `synchronized(stateLock)`, `@Volatile isStopping`, `setupJob` under the lock, `AtomicBoolean hasTornDown`, `SupervisorJob.cancelAndJoin()` in `runBlocking { withTimeoutOrNull }` | `tests/RootServiceLifecycleTest.kt` |
| `com.v2ray.ang.service.DialerNativeService` (+ inner `ControlSocketListener`) | state machine (pool of one idle control WebSocket) | `AtomicInteger controlSocketState` IDLE/OPENING CAS (line 190), `AtomicBoolean running/taskAccepted/closed/done`, `ConcurrentHashMap.newKeySet`, `@Volatile scope/serviceJob/controlUrl/taskKind`; plain `client`, `upstreamSocket`, `upstreamCall`, `timeoutJob`, `textHandler`, `binaryHandler`, written in coroutines (e.g. `upstreamCall = call`, lines 539, 626) and read in OkHttp listener callbacks (`cleanup`, line 357) | no: the listener is a private inner class (line 271), created only by `openControlSocket()`. That needs the `client` that only `start()` sets (line 135): a real `OkHttpClient` plus a control loop on `Dispatchers.IO` that probes the dialer over HTTP. The listener's task and cleanup paths launch on `scope`, which is `Dispatchers.IO` (lines 352, 537, 607, 623). Driving it would take reflective writes to private fields (not modelled) and a real thread pool |
| `com.v2ray.ang.service.DialerWebviewService` | lifecycle (version-checked main-thread updates) | `AtomicLong lifecycleVersion` (line 18) checked inside a `FutureTask` posted to the main `Handler` (lines 94-118) | no: relies on Android `Handler`/`Looper`/`WebView` behaviour (`GUIDE-RUN3.md` §3 forbids stubbing it) |
| `com.v2ray.ang.root.RootLanSharing` | lifecycle (LAN-sharing helper start/stop) | plain fields `lanSharingStarted`, `lanShareJob` (lines 16-17), `runBlocking { lanShareJob?.cancelAndJoin() }` (line 46) | no: a static `object` (state survives executions), MMKV (native) and `su` (`RootProxyManager`). Called from `CoreVpnService.kt:116` (start, main thread) and `:331` (stop, also reached from the restart coroutine) |
| `com.v2ray.ang.handler.SettingsChangeManager` | flags | `AtomicBoolean.set` / `compareAndSet(true, false)` (lines 12-13, 46, 57) | no: two independent atomic flags, trivially linearizable; a static `object` |
| `com.v2ray.ang.util.LogUtil` | lazy init | double-checked `@Volatile cachedMinPriority` + `synchronized(this)` (lines 13-14, 33-49) | no: a volatile DCL of an `Int`, correct by construction; static; the first read goes to MMKV |
| `com.v2ray.ang.util.PackageUidResolver` | cache | `ConcurrentHashMap` get-then-put of an idempotent value (lines 11, 16-22) | no: delegates to `ConcurrentHashMap`; a lost race only resolves twice; needs `PackageManager` |
| `com.v2ray.ang.root.RootManager` | cache | `@Volatile cached` (lines 17-18) | no: one volatile field; the probe spawns `su` |
| `com.v2ray.ang.core.CoreNativeManager` | lazy init (once) | `AtomicBoolean initialized` CAS, reset on failure (lines 20, 28-38) | no: static wrapper of the native core; callers are service `onCreate` paths (`CoreServiceManager.kt:67`, `SubscriptionUpdateService.kt:49`, `CoreTestService.kt:56`) |
| `com.v2ray.ang.core.CoreServiceManager` | registry (singleton service manager) | `@Volatile isReloading`; plain `currentConfig`, `browserDialer`, `networkMonitor`, `serviceControl` | no: static `object` around the native `CoreController` and Android broadcasts |
| `com.v2ray.ang.core.CoreConfigManager` | cache | plain `initConfigCache`, `initConfigCacheWithTun` (lines 28-29, 494, 500) | no: racy cache of immutable `String`s read from Android assets (benign) |
| `com.v2ray.ang.service.CoreVpnService` | lock | `AtomicBoolean isStartingLock`, `tryLockStart`/`unlockStart` (lines 35, 363-371) | no: Android `VpnService` |
| `com.v2ray.ang.service.RealPingWorkerService` / `RealPingExecutionLimiter` | scheduler | own `Executors.newFixedThreadPool` dispatcher (line 53), `AtomicInteger runningCount/totalCount` (56-57, a progress string), `Mutex` (27) | no: own thread pool, MMKV and native measurements; the limiter only delegates to `Mutex` |
| `com.v2ray.ang.service.SubscriptionUpdateService` | counter (stop when idle) | `AtomicInteger runningTasks`, `Collections.synchronizedList`, `Semaphore(2)` (lines 40-45, 106-109) | no: Android `Service`, MMKV, network |
| `com.v2ray.ang.vm.MainViewModel` | cache | `Mutex cacheMutex`, `ConcurrentHashMap` of per-group `Mutex` (`computeIfAbsent`, lines 198-202, 475), `Channel.UNLIMITED` | no: `AndroidViewModel`, MMKV |
| `com.v2ray.ang.handler.SettingsManager` | other (`refreshRuntimeSocksPort`) | `@Synchronized` around MMKV reads and writes (line 270) | no: MMKV (native) |
| `com.v2ray.ang.handler.MmkvManager` | other | `synchronized(mainStorage)` around MMKV operations (lines 81, 591) | no: MMKV (native) |
| `com.v2ray.ang.ui.mobile.main.MainTestRequests` | other (request ids) | plain fields, no synchronization (`MainContract.kt:97-128`) | no: not documented or used as thread-safe |

## Results
Litmus programs: each builds the lifecycle with fakes and drives one race. The fakes are atomics: the core flag, the
rules flag, a `stopSelf()` counter, and an event log in a `ConcurrentLinkedQueue`. The `ioDispatcher` queues the
dispatched setup, and the program runs it on its own "IO" thread. Each program joins every thread and then throws
when a promise is broken. The checks: rules still installed or core still running after `onDestroy()`; teardown not
exactly once; core stopped before the rules were removed; rules installed or core started after teardown; setup
twice; rules installed although the core did not start; a dispatched task never ran.
`teardownTimeoutMs = Long.MAX_VALUE` (see L1 below).

- `stopDuringSetup`: `onStartCommand()`; then the IO thread runs the setup ‖ another thread runs `requestStop(); onDestroy()`.
- `secondStartVersusStop`: `onStartCommand()`; then IO ‖ `onStartCommand()` ‖ `requestStop()`; then `onDestroy()` on a fresh thread.
- `setupFailureVersusDestroy`: the core fails to start, so the setup calls `stopSelf()`. `onStartCommand()`; then IO ‖ `onDestroy()`, with no stop request.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| RootServiceLifecycleTest | com.v2ray.ang.service.RootServiceLifecycle | the 3 litmus programs above | PASS (200 interleavings each, 31.6 s / 32.2 s / 21.4 s) | FAIL: checker replay divergence in all 3 programs (G1), no verdict | FAIL: same (G1), no verdict | NO-FINDING (classic); TOOL-GAP under sc/jmm |
| ToolGapCoroutineLaunchReplayTest | none from v2rayNG: a kotlinx.coroutines `launch` on a queue dispatcher | `launch { ran++ }`; IO thread runs it ‖ `runBlocking { parent.cancelAndJoin() }` | PASS (200) | FAIL (G1); `scPrimed` FAIL (G1) | not run | TOOL-GAP (G1 reproducer) |

The one execution that each `sc`/`jmm` exploration completed before diverging gave an allowed outcome, for example
`startCore,startRules,stopRules,stopCore | core=false rules=false stopSelf=1` (`out/logs/RootServiceLifecycleTest.{sc,jmm}.log`).
Warm-up runs on real threads reached both orders of `stopDuringSetup`: the stop before the setup ran
(`stopRules,stopCore`), and the setup before the stop.

Earlier versions of the test, kept as `out/logs/RootServiceLifecycleTest.*.run{1,2,3}-*.log` (their sources were edited in place):
- run1: production timeout of 10 s, one new thread per dispatched task. TIMEOUT under all three checkers: the
  `DefaultExecutor` timer thread (L1).
- run2: `Long.MAX_VALUE` timeout, still one thread per task. `jmm`/`sc` TIMEOUT after G1. `classic` passed
  `stopDuringSetup` with 500 interleavings in 68.8 s, then ran out of time.
- run3: queue dispatcher, separate one-execution priming exploration. `jmm`/`sc` TIMEOUT after G1. `classic` PASS,
  200 interleavings each.

## Findings
None.

`classic` passes all three programs, and reading the code agrees.
- `onDestroy()` sets `isStopping` under the lock (line 151), then waits for the setup with `serviceJob.cancelAndJoin()`
  (161), and only then tears down (164-169).
- `onStartCommand()` checks `isStopping` under the same lock before it launches (118-135). So a setup is either a
  child of `serviceJob` before the cancel, or it is never launched.
- `runSetup()` checks `isStopping`/`isActive` again before each step (174, 184). It does not suspend, so the join
  waits until it returns.
- `setupJob` is read and written only inside `synchronized(stateLock)` (lines 123, 133, 144). `isStopping` is volatile.
  Everything else is atomics or coroutine internals (volatile/CAS). So the class has no access that could behave
  differently under `jmm` than under `sc` (`GUIDE.md` §3a, item 4). The missing `sc`/`jmm` verdict loses little beyond
  a second opinion on the interleavings.

Not tested, read only: the bounded wait. When the setup outlives `teardownTimeoutMs` (10 s in production), teardown
runs anyway. A `startRootProxy` still in progress then installs the rules after `stopRootProxy`. A `startCoreLoop` still
in progress leaves the core running after `stopCoreLoop`, and `runSetup` returns at line 184 without stopping it.
The comment at 157-158 accepts this trade-off ("Bound the wait to avoid an ANR"), so it is not a candidate. The checkers
cannot reach this branch anyway: `System.nanoTime()` does not advance under them.

## Tool gaps and limitations met
- **G1 — under the experimental checker, a coroutine launched from plain code and dispatched to another thread diverges
  on the first replay** (`sc` and `jmm`).
  - `Expected to replay event with label [1, 50] Read^req(CombinedContext@45::element) but got
    Read^req(CombinedContext@176::element)`, in `kotlin.coroutines.CombinedContext.get` ← `kotlinx.coroutines.DispatchedTask.run`
    (`DispatchedTask.kt:91`) on the thread that runs the dispatched task. Then `Check failed`, and
    `Expected to replay event … but got ThreadFinish` (an exception in that thread). After the invocation timeout
    (10 s in the final lifecycle runs, Lincheck's default 30 s elsewhere) comes "Concurrent test has hung".
  - Every exploration completes its first execution and diverges when it replays for the second.
  - The classic checker passes the same blocks.
  - Reproducer without v2rayNG code: `tests/ToolGapCoroutineLaunchReplayTest.kt` (`launchCancelJoin`, 11 lines):
    `out/logs/ToolGapCoroutineLaunchReplayTest.sc.log` (`CombinedContext@26` vs `@110`), `classic` PASS.
  - **Not the restart on lazy instrumentation.** The plain explorations show `#Restarted = 1` (lincheck
    `EventStructureStrategy.kt:163-174`). Each harness `explore()` call is a new instrumentation install, so a separate
    priming exploration does not help (run3 logs). `tests/PrimedExplore.kt` runs one priming invocation and the
    exploration inside **one** install. The exploration then has `#Restarted = 0` and diverges the same way
    (`ToolGapCoroutineLaunchReplayTest.scPrimed.log`, final `RootServiceLifecycleTest.{sc,jmm}.log`).
  - Same family as L19 ("`suspend` operations and `startCoroutine` under the experimental strategy", listed as fixed
    in this kit). `launch` creates the coroutine through `createCoroutineUnintercepted` in
    `kotlin.coroutines.intrinsics.IntrinsicsKt`, which Lincheck runs as an ignored section (`isCoroutineInternalClass`,
    lincheck `jvm-agent/.../TransformationUtils.kt:625-628`). Whether that explains the divergence was not established.
- **L1 (limitation) — `withTimeoutOrNull` inside `runBlocking` starts kotlinx.coroutines' `DefaultExecutor` thread, which
  never ends under the checkers.**
  - With a finite timeout the timer goes to `DefaultDelay` (`Delay.kt:52-53`, `DefaultExecutor.kt:94-95`).
  - That thread waits for its keep-alive time, and Lincheck keeps `System.nanoTime()` constant.
  - Result: "Concurrent test has hung" under all three checkers (`out/logs/RootServiceLifecycleTest.*.run1-timeout10s.log`;
    the `classic` trace shows the thread as `INSTANCE.setEventLoop(DefaultExecutor#1)`).
  - The same log has `Failed to retransform classes in batch of size 2, retrying one by one: java.lang.VerifyError`,
    at the allocation of the timer task (`EventLoopImplBase.scheduleInvokeOnTimeout`). It had no visible effect.
  - Workaround: `teardownTimeoutMs = Long.MAX_VALUE`, which schedules no timer (`EventLoop.common.kt:236-246`).
    It belongs to the known category "timers/threads started inside the tested code" (addendum B3).
- `[WARN] Failed to get object field offset for field arg$1` for Kotlin 2's `invokedynamic` lambdas (run1, run2). Gone
  with `-Xlambdas=class`. G1 is unchanged by it.

## Notes
- **Calls (15):** (1) `hunt-javac`; (2) `hunt-compile` (error: a public property exposed the internal type);
  (3) `hunt-compile`; (4) `hunt-run-class` run1; (5) `hunt-compile`; (6) `hunt-run-class` run2; (7) `hunt-compile`;
  (8) `hunt-run-class` run3; (9) `hunt-run ToolGapCoroutineLaunchReplayTest sc`; (10) `hunt-compile` (error:
  `EventStructureStrategy`'s supertype is only in the agent's bootstrap jar); (11) `hunt-compile`;
  (12) `hunt-run … scPrimed`; (13) `hunt-compile`; (14) `hunt-run-class` final; (15) `hunt-run … classic` (tool-gap test).
  No `hunt-fetch`: the coroutines jar comes from Maven Central by `curl` (`coordinates.txt`), because `hunt-fetch` never
  copies kotlinx-coroutines into `lib/`. Its sources are unpacked in `sources/kotlinx-coroutines-1.11.0/`.
- **Compile flags.** `hunt-javac` ran with `HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check"` (a precaution).
  `hunt-compile` ran with `HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check -Xlambdas=class
  -Xfriend-paths=./lincheck-libs/lincheck-4.1-SNAPSHOT.jar,./repos/v2rayng/lib/local-src.jar"`.
  `RootServiceLifecycle` is `internal`, hence the friend path to `local-src.jar`. `PrimedExplore.kt` uses the same
  internal Lincheck classes as the harness, hence the friend path to the Lincheck jar.
- The app is compiled with Kotlin 2.5.0, the kit with Kotlin 2.2. The two copied files compiled unchanged.
- `upstream/` was deleted after use. `upstream-files.txt` lists the files at the pinned commit (equal to the default branch head on 2026-12-12).
- Observations from reading, outside the tested scope. **Not candidates and not run**:
  - `MainViewModel.loadGroup` (line 478): `return@withLock it` returns from the inner `cacheMutex.withLock` lambda, not
    from the outer `loadMutex.withLock`, so a cache hit is discarded and the group is rebuilt anyway. This is a
    sequential issue.
  - `SubscriptionUpdateService` (lines 106-109): the batch that brings `runningTasks` to 0 calls `stopSelf()` without a
    start id. A start command handled between that decrement and `stopSelf()` launches a batch that the following
    `onDestroy()` (`serviceJob.cancel()`) cancels.
