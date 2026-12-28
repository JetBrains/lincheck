# Droid-Deck/DroidDeck — github:Droid-Deck/DroidDeck@0b822d4fd4ed1b4455a499eb2c011499e7ec9b1f (the Android app's JVM code)

JDK 17. DroidDeck publishes no JVM artifact: it is an Android app built from source. The brief pinned
`851ee9cb9796f8a56b0363733c95a9feb02e5683`; `main` had moved 15 commits by the time of the clone, so the sources read
are those of `0b822d4f` (GUIDE-RUN3 §3). The three files tested are byte-identical at both commits (checked by SHA-1
against `raw.githubusercontent.com` at `851ee9cb`, and by the GitHub compare API, which does not list them).
They are copied unmodified into `kotlin-src/`:
`app/src/main/java/com/droiddeck/launcher/session/LatestRequestCoordinator.kt`,
`app/src/main/java/com/droiddeck/launcher/hud/GameFrames.kt` (class `FrameStats`), and `hud/HudFrames.kt`, which
`GameFrames.kt` needs to compile (FrameStats never touches it). No stub and no Maven artifact were needed: the files use
only kotlin-stdlib, which comes from the Lincheck classpath (2.2.0; the app builds with Kotlin 2.1.0).
`hunt-compile` ran with `HUNT_KOTLINC_ARGS="-Xfriend-paths=./repos/droiddeck/lib/local-src.jar"`, because
both classes are `internal`.
9 `hunt-*` calls were used: `hunt-javac`, two compiles (the first failed on a test-side visibility error), four
`hunt-run-class` and two `hunt-run` (`classic` of the two LatestRequestCoordinator tests).

## Scope
DroidDeck "brings the SteamOS experience to Android". The repository holds 1764 JVM source files (`upstream-files.txt`),
743 of them tests; the rest are the app (`app/src/main`, 992 files), `xr-core`, `shortcuts` and `tools/phantomlab`.
The C/C++/Rust, Python, shell and patch files of the Linux side are out of scope. The survey grep of GUIDE-RUN3 §2
matched 319 production files; none uses a relaxed access API (`lazySet`, `setRelease`, `getAcquire`, opaque or plain
VarHandle modes, `Unsafe`, field updaters: zero hits). A second pass looked for `wait/notify`, `CountDownLatch`,
`Semaphore`, read-write locks, double-checked locking, `by lazy` and caches with their own eviction.

Almost all of the app's concurrency is glue: Kotlin `object` singletons that guard file, process, network or Binder
work with one monitor, and that reach `Context`, `SharedPreferences`, `Handler(Looper.getMainLooper())` or JNI on every
path (`DownloadQueue`, `AutoComponents`, `ComponentsManager`, `GuestWorkers`, `ShaderPrecompManager`, `SessionState`).
The two places that share memory without the JVM's help — the input rings of `FakeInputWriter` and the hand-written
sequence lock of `SteamTouchDevice` — are memory-mapped files shared with native code in the guest (off-heap, not
modelled). What is left are a few small pure classes with their own coordination. Two were tested:

- `LatestRequestCoordinator`: a "latest request wins" hand-off to a single drain worker, used by
  `SessionActivity.refreshDrawerGameProfile` (SessionActivity.kt:2660-2679). Tested for linearizability and with a litmus
  test of the app's protocol (no request lost, never two workers, the worker turn always closes).
- `FrameStats`: the performance HUD's frame statistics, fed on the main thread and the compositor thread and read on
  `Dispatchers.IO`. Its `lows()` computes outside its monitor and caches the result, a check-then-act on shared state.

Left out, with reasons in the inventory: the singletons above (Android runtime), `StoreSizes.shared` (a lock-free request
coalescer, but reachable only through an object whose initialiser needs Compose state and DownloadQueue's Android
`Handler`), `Downloader.Cancellation` (a correct flag-then-check on atomics on both sides; its `attach` is private and
its disconnects go to a static thread pool), and the classes whose every method is one monitor (`HeldInput`,
`XboxLaunchLeases`, `GameProfileInventoryCache`, `XrActivityVisibility`). The repository vendors no copy of a structure
from the earlier runs (JCTools, Agrona, Disruptor, ConcurrentLinkedHashMap).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.droiddeck.launcher.session.LatestRequestCoordinator` | other (latest-wins hand-off to one worker) | `synchronized(lock)` around plain `generation`/`running`/`latest`/`pending` (LatestRequestCoordinator.kt:12-32) | `tests/LatestRequestCoordinatorTest.kt`, `tests/LatestRequestProtocolTest.kt` |
| `com.droiddeck.launcher.hud.FrameStats` | counter (statistics + cache) | `@Synchronized` ring buffers and counters; `@Volatile fps`/`count` read without the lock; `lows()` computes outside the lock and stores a 250 ms cache under it (GameFrames.kt:7-160) | `tests/FrameStatsTest.kt`, `tests/FindingFrameStatsLowsResetTest.kt` |
| `com.droiddeck.launcher.hud.GameFrameFeed` | other (frame feed) | `@Volatile fromGamescope`/`compositorFrames`, plain `lastCompositorNs`; `onCompositorFrame` (compositor thread, GameFrames.kt:247-258) against `poll` (main thread, 198-235) | no: `poll()` reads the native `HudFrames` ring through JNI; `onCompositorFrame` alone has a single writer |
| `com.droiddeck.launcher.stores.download.DownloadQueue` | scheduler | Kotlin `object`: `synchronized(lock)` + `wait`/`notifyAll` (timed wait in `stopForRemoval`, DownloadQueue.kt:124-138), `AtomicBoolean` cancel flags, one `Thread` per running item | no: its initialiser builds `Handler(Looper.getMainLooper())` (line 363); every operation reaches `Context`, `SessionPrefs`, `StoresState` and the download service; timed `Object.wait` |
| `com.droiddeck.launcher.stores.StoreInstalls` (discard registry) | registry | `synchronized(HashMap)` counting map + `wait`/`notifyAll` (`awaitDiscard`, StoreInstalls.kt:92-107), `ThreadLocal` thread collector, worker threads | no: object over `Context` and file-deleting threads; one monitor |
| `com.droiddeck.launcher.frontend.AutoComponents` | work queue | `PriorityBlockingQueue` + `synchronized(jobs)` + timed `wait(PAUSE_MS)` (AutoComponents.kt:92-205), synchronized key set, `@Volatile draining`/`worker` | no: object over `Context`, connectivity and power services; timed wait |
| `com.droiddeck.launcher.stores.StoreSizes` (`shared`) | cache (request coalescing) | `ConcurrentHashMap.computeIfAbsent` + `CompletableFuture`; failed results removed before completion (StoreSizes.kt:76-93) | no: internal function of an object whose initialiser needs Compose `mutableStateMapOf` and `DownloadQueue` (Android `Handler`); about 20 classes to stub |
| `com.droiddeck.launcher.core.Downloader.Cancellation` | other (cancellation token) | flag-then-check on both sides: `AtomicBoolean cancelled` + `AtomicReference` connection/input, all volatile (Downloader.java:54-99) | no: `attach` is private and reached only from HTTP downloads; disconnects go to a static cached thread pool |
| `com.droiddeck.launcher.session.SessionState` | registry (global session state) | Kotlin `object`: 53 `@Volatile` fields, `synchronized(this)` relaunch hand-shake (SessionState.kt:100-129), plain `@JvmStatic` HDR flags, Compose state | no: global singleton with Compose state; the hand-shake is one monitor |
| `com.droiddeck.launcher.input.FakeInputWriter` | buffer (event ring shared with the guest) | memory-mapped ring, native `storeFence`, `synchronized(RING_LOCK)` and per-slot monitors | no: off-heap memory shared with native code; native fences (not modelled) |
| `com.droiddeck.launcher.input.SteamTouchDevice` | other (sequence lock) | plain `MappedByteBuffer` puts and gets around a sequence counter (`publish`, SteamTouchDevice.kt:60-66; `state()`, 77-91) | no: off-heap memory shared with a native guest process (not modelled) |
| `com.droiddeck.launcher.input.PadBridge` | state machine | `synchronized` methods, static `AtomicIntegerArray` slot maps, `@Volatile` active controller, `AtomicBoolean` post guard | no: needs Android `InputDevice`/`KeyEvent`/`MotionEvent` and the native `FakeInputWriter` |
| `com.droiddeck.launcher.input.HeldInput` | other (multi-source key ownership) | `@Synchronized` per-key owner bit masks, emit callbacks under the monitor | no: one monitor around every method, nothing left to race |
| `com.droiddeck.launcher.stores.xbox.XboxLaunchLeases` | registry (leases) | `@Synchronized` `HashMap`, injected clock | no: one monitor around every method; `begin()` draws `UUID.randomUUID()` (not deterministic) |
| `com.droiddeck.launcher.session.GameProfileInventoryCache` | cache | `synchronized(lock)` around the revision check and `load()` | no: trivial memo, `load()` runs under the lock |
| `com.droiddeck.xr.XrActivityVisibility` | listeners | `@Synchronized` `IdentityHashMap` of visible owners | no: trivial, one monitor |
| `com.droiddeck.launcher.frontend.AddedGamesCache` | cache | `ConcurrentHashMap`s + `@Volatile changed` (set after the map write) + `@Synchronized save` | no: `android.util.AtomicFile` and the wall clock; the flag follows the map write, so a save cannot drop an entry (read) |
| `com.droiddeck.launcher.stores.SizeCache` | cache | `@Synchronized` `HashMap` written through to a file | no: trivial monitor plus file I/O |
| `com.droiddeck.launcher.session.CdpPage` | future (request matcher) | `AtomicInteger` ids, `ConcurrentHashMap` of `CompletableFuture`s completed by a reader thread, `@Volatile closed`, `AtomicBoolean tornDown` | no: the constructor connects a `LoopbackWebSocket` to a live DevTools endpoint |
| `com.droiddeck.launcher.runtime.GuestWorkers` | pool (worker processes) | `synchronized(slots)`/`(authorizing)`, concurrent sets, atomics, `CountDownLatch` | no: object over Android Binder services and guest processes |
| `com.droiddeck.launcher.session.ComponentsManager` | other (component store) | `synchronized(lock)` around file operations | no: object; every operation is file I/O under one lock |
| `com.droiddeck.launcher.session.ShaderPrecompManager` | scheduler | `synchronized(lock)`/`(admission)`, request counter, `AtomicBoolean` cancel flags, guard threads | no: object over `Context`/`SessionPrefs`; starts its own threads |
| `com.droiddeck.launcher.session.SessionSnapshots` | state machine | `synchronized(lock)` + `@Volatile` hold/saving fields | no: object over files and Android |
| `com.droiddeck.launcher.audio.PulseAudioComponent` / `DirectAudioRelayComponent` | other (process supervisors) | synchronized generation tokens, `ReentrantReadWriteLock`; `synchronized` + timed `wait(left)` on `micLock` | no: supervise native processes; timed waits |
| `com.droiddeck.launcher.wayland.WaylandCompositor` | listeners | static `volatile` listener fields, synchronized setters, JNI callbacks | no: JNI |
| `com.droiddeck.launcher.core.DownloadSource` | other (mirror probe) | `AtomicBoolean` probing + `AtomicLong` cooldown, `@Volatile lastGood`, probe threads | no: network probes, `SharedPreferences` |
| `com.droiddeck.launcher.sync.SyncthingProxy` | pool (request workers) | `Semaphore(16)`, `ConcurrentHashMap`-backed set of open sockets | no: real server and local sockets |
| `com.droiddeck.launcher.stores.gog.GogDownloadManager` | pool | fixed thread pool, atomic progress counters, `CountDownLatch` | no: network downloads |
| `com.droiddeck.launcher.input.InputRouter` / `DeckControls` | other (input routing) | `synchronized(router)` / `@Synchronized` object around plain routing state | no: one monitor each; `DeckControls` is an object publishing to the native `FakeInputWriter` |
| `com.droiddeck.launcher.core.LogRedactor` | cache | `ThreadLocal` access-ordered `LinkedHashMap` of `Matcher`s | no: thread-confined |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` only if `jmm` fails, then `classic` only if `sc`
fails as well; `classic` of the two LatestRequestCoordinator tests was run separately with `hunt-run`.
Execution counts of the passes: LatestRequestCoordinatorTest `jmm` exhausted 8 of 8 scenarios in 161 executions,
`classic` 8000 invocations; LatestRequestProtocolTest `jmm` exhausted in 15 executions (9 distinct outcomes, all
correct), `classic` 2000 invocations; FrameStatsTest `jmm` exhausted 8 of 8 scenarios in 45 executions. The counts are
small because every access sits in one monitor (few distinct orders), not because the exploration stopped early.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| LatestRequestCoordinatorTest | com.droiddeck.launcher.session.LatestRequestCoordinator | submit(v), takeLatest(), isLatest(gen); 8 random scenarios, 2 threads × 3 ops, 1 before, 1 after | PASS | not run | PASS | NO-FINDING |
| LatestRequestProtocolTest | com.droiddeck.launcher.session.LatestRequestCoordinator | litmus: request(2); request(3) ‖ request(4), each draining inline when submit() is true | PASS | not run | PASS | NO-FINDING |
| FrameStatsTest | com.droiddeck.launcher.hud.FrameStats | add(ms), reset(), lows(), count; 8 random scenarios, 2 threads × 2 ops, 2 before, 1 after | not run | not run | PASS | NO-FINDING (the random scenarios missed the F1 shape) |
| FindingFrameStatsLowsResetTest | com.droiddeck.launcher.hud.FrameStats | init add(10), add(20); lows() ‖ reset(); post lows() | FAIL | FAIL | FAIL | BY-DESIGN (F1) |

## Findings

### F1. `FrameStats.lows()` caches the 1%-low figures of frames that a concurrent `reset()` has just discarded — BY-DESIGN
- Test: `tests/FindingFrameStatsLowsResetTest.kt`; logs: `out/logs/FindingFrameStatsLowsResetTest.classic.log`,
  `.sc.log`, `.jmm.log`.
- Scenario and results (classic; the same table under `sc` and `jmm`):

  | Thread 1 (HUD reader) | Thread 2 (frame feed) |
  |---|---|
  | *init:* add(10): void, add(20): void | |
  | lows(): 50.0/50.0/50.0 | reset(): void |
  | *after:* lows(): 50.0/50.0/50.0 | |

  Every sequential order ends with `0.0/0.0/0.0` (`Lows.EMPTY`): `reset()` empties the ring and the cache.
- Explanation: `lows(nowNs)` (GameFrames.kt:130-148) checks the cache and copies the ring under the monitor
  (lines 132-136), sorts and computes outside it (137-142), and stores the result as its cache under the monitor again
  (143-146: `cachedLows = result`, `cachedLowsNs = nowNs`). It does not check whether `reset()` (lines 70-88; it sets
  `lowsSize = 0`, `cachedLows = Lows.EMPTY`, `cachedLowsNs = 0L` at lines 79-81) ran in between. In the classic trace the
  reader copies `[10 ms, 20 ms]`, the thread switches after `Lows(50, 50, 50)` is built, `reset()` runs whole, and the
  reader stores the old figures. The post-part `lows()` returns them from the cache (line 133, younger than
  `LOWS_RECOMPUTE_NS` = 250 ms, line 158) although the ring is empty. A plain interleaving of monitor-protected code; no
  access mode is involved. In the app the race is reachable: `reset()` runs on the main thread when the gamescope feed
  takes over (`GameFrameFeed.poll`, GameFrames.kt:219-221, from a Choreographer frame callback, DroidDeckHudHost.kt:108-114),
  while `lows()` runs on `Dispatchers.IO` for the HUD (DroidDeckHudView.kt:407-409) and in the bottom-screen telemetry
  page (BottomTelemetryPage.kt:310, 339).
- Contract: none found. `FrameStats` and `GameFrameFeed` have no KDoc. `lows()` is a statistic behind an explicit
  250 ms cache, so it already serves figures up to 250 ms old; the race only makes those figures the previous frame
  source's. The HUD refreshes every 500 ms (`REFRESH_MS`, DroidDeckHudView.kt:1354), so the stale value is shown at most
  by an early refresh within the 250 ms window. Addendum B4 (statistics and approximate caches): by design.
- Hardware: not needed (plain interleaving).
- Upstream: not found. A GitHub issue search for "lows" in Droid-Deck/DroidDeck gives 10 hits, all HUD feature or fix PRs
  (e.g. #2127, #3660), none about `reset()` or a stale cache.
- Confidence: high for the behaviour (all three checkers, an explicit classic trace); high that it is harmless.

## Tool gaps and limitations met
None. The `explore` logs of LatestRequestProtocolTest print `[WARN] Failed to get object field offset for field arg$1`
(the captured field of the `thread { }` lambda), which earlier agents recorded as benign; the outcomes are unaffected
(every execution returned a full outcome string). No `VerifyError` and no `Failed to retransform classes in batch` in
any log.

## Notes
- The first compile failed on the test side (`public` extension function exposing the `internal` FrameStats); the helper
  was made `internal` and the second compile succeeded.
- The protocol litmus drains inline in the thread whose `submit()` returned true. The app starts a new thread instead;
  `Thread.start` orders the submit before the drain, so the shared state seen is the same. The processed requests go to a
  plain `ArrayList`, so a missing happens-before edge through the coordinator's monitor would also have shown under `jmm`.
- Both tests pass a constant clock into `FrameStats` (the app passes `System.nanoTime()`); only `lows()` reads it, for the
  cache age.
- `upstream/` (sparse clone of the app's, `xr-core`'s, `shortcuts`' and `tools/phantomlab`'s JVM sources) was deleted at
  the end; `upstream-files.txt` lists every JVM file of the commit.
