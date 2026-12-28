# shadowsocks/shadowsocks-android — github:shadowsocks/shadowsocks-android@ae28fd91931fe4d2d5aab044de9ceaf9ed07ad56 (app sources, not published)

JDK 17. No Maven artifact fetched. The tested files run one piece of library code: the kotlinx.coroutines `Channel(1)`
constructor (`LocalSocketListener.kt:45`). It comes from the Lincheck classpath (kotlinx-coroutines-core 1.7.3; the app
pins 1.10.2). 9 of the 18 `hunt-*` calls used (list under Notes). One structure tested, with three test classes.
Three candidates, all in `TrafficMonitor`: two interleaving bugs (F1, F3) and one relaxed-memory bug (F2). No tool gap.

## Scope
shadowsocks-android is an Android app. The proxy itself is shadowsocks-rust, a native process (`ss-local`). The JVM
code is 97 production Kotlin files under `core/`, `mobile/`, `plugin/` and `tv/` (`upstream-files.txt`; 6 more are
tests, 1 is a Gradle helper). The survey grep of `GUIDE-RUN3.md` §2 was widened by `Synchronized|Channel|withLock|by lazy|actor|
CompletableDeferred|thread(|Thread|Executor`. It matched 32 production files (`Core.kt`, 17 hits; `GuardedProcessPool.kt`,
13; `ProfilesFragment.kt`, 12; `CustomRulesFragment.kt`, 11; `AppManager.kt`, 9; …). Most hits are not coordination:
- `by lazy` system services and views (`Core.kt:70-77`, fragments);
- RecyclerView `notify…` calls and notification *channels*;
- coroutines confined to `Dispatchers.Main.immediate`.

The classes with their own logic are in the inventory.

Tested: **`com.github.shadowsocks.bg.TrafficMonitor`** (`core/.../bg/TrafficMonitor.kt`), together with the
listener thread it starts, **`com.github.shadowsocks.net.LocalSocketListener`**. It is the only class of the app
that shares mutable state between two threads without the main dispatcher in between, and it can be built without
Android:
- the listener thread stores the totals that ss-local reports every 500 ms into the plain fields of `current` and sets
  the plain flag `dirty` (lines 45-54);
- the service's main thread polls with `requestUpdate` (lines 64-89; `BaseService.kt:119, 150`);
- when the service stops, the main thread calls `persistStats` (lines 91-110; `ProxyInstance.kt:139-142`).

No lock, volatile or atomic access orders these accesses.

The class has no documentation; the contract used is the one evident from the code:
- the flag `dirty` exists to tell the poll that `current` changed (lines 47-54, 70-76), and the screen is
  updated only when a poll says so (`BaseService.kt:153`);
- `persistStats` on stop is there to "Make sure update total traffic when stopping the runner"
  (`ProxyInstance.kt:141`), and it guards against "Data loss occurred" (`TrafficMonitor.kt:93`).

Each of the three programs checks that one report of ss-local is seen as a whole, either before or after the
concurrent poll or stop. B4 of the addendum treats statistics as by design unless exactness is promised. These are
session byte totals, not estimates: ss-local sends exact totals, and F1/F2 keep them wrong until the traffic changes
(F3: for good). The verdict on the contract is the lead's to make (see Findings).

The tests compile `TrafficMonitor.kt`, `LocalSocketListener.kt` and `aidl/TrafficStats.kt` unmodified from
`kotlin-src/`. They use these stubs:
- **Behaviour fakes** (the tests rely on them):
  - `java-src/android/net/LocalServerSocket.java`: `accept()` returns the connection the test made with the hook
    `huntConnect`, and otherwise parks, as an idle server socket blocks.
  - `java-src/android/net/LocalSocket.java`: the bound socket, never connected. The tests subclass it as the
    connection from ss-local (`StatReport` in `tests/ShadowsocksSupport.kt`: 16 bytes, closes like a socket).
  - `java-src/android/os/SystemClock.java`: a manual clock that the test sets, as `GUIDE.md` §3 rule 4 asks;
    `requestUpdate` does nothing unless the clock moved (line 69).
  - `kotlin-src/stubs/ProfileManager.kt`: `Profile` with the four fields `persistStats` touches, and a fake store of one
    profile row (copy in, copy out).
- **Compile-only** (not reached by the tests):
  - `android/net/LocalSocketAddress`, `android/system/{ErrnoException, Os, OsConstants}`,
    `android/annotation/SuppressLint`;
  - `android/os/Parcelable` (empty; the kotlin-parcelize plugin is not applied, `kotlin-src/stubs/Parcelize.kt` is its
    annotation);
  - `timber/log/Timber` (`w(Throwable)`);
  - `kotlin-src/stubs/DataStore.kt`, `kotlin-src/stubs/DirectBoot.kt`: the direct-boot branch of `persistStats`.

In the programs, the real listener thread that `TrafficMonitor`'s constructor starts handles the report, through the
same `run()` loop as in the app (`LocalSocketListener.kt:54-66`). The program's own thread plays the main thread.

Not tested: see the inventory. Everything else needs the Android runtime (Binder, `ConnectivityManager`, `VpnService`,
Room, `Dispatchers.Main`) or real processes and sockets. Each such piece either runs confined to the main thread or
uses one monitor or volatile around all its accesses.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.github.shadowsocks.bg.TrafficMonitor` | counter (traffic totals, rates) | own listener thread stores plain `current.txTotal/rxTotal` and plain `dirty` (lines 47-54); main thread reads them in `requestUpdate` (70-76) and `persistStats` (97-100); no lock, no volatile | `tests/FindingTrafficLostUpdateTest.kt`, `tests/FindingTrafficStaleTotalsTest.kt`, `tests/FindingTrafficPersistTornTest.kt` |
| `com.github.shadowsocks.net.LocalSocketListener` | other (socket server thread) | `Thread` subclass; `@Volatile running` (line 47) checked between connections; `shutdown` shuts the socket down and waits for the end through a `Channel(1)` (lines 45, 65, 69-81) | in part: its `run()` loop and `accept` run in the three tests above; the shutdown handshake is not tested (Android `Os.shutdown`, a coroutine launched on the caller's scope; volatile flag plus channel, correct by reading) |
| `com.github.shadowsocks.net.ConcurrentLocalSocketListener` | scheduler (one coroutine per connection) | `launch { super.accept(socket) }` on `Dispatchers.IO` + `SupervisorJob` (line 33); `shutdown` cancels the scope (line 38) | no: runs connections on `Dispatchers.IO`, a thread pool the test cannot control. By reading: a connection accepted after `cancel()` gets a coroutine that never runs, so its socket is not closed until it is collected; only at shutdown (not a candidate) |
| `com.github.shadowsocks.bg.LocalDnsWorker` | scheduler | same pattern; resolves each DNS query in a coroutine (line 24) | no: as above, plus the Android DNS resolver |
| `com.github.shadowsocks.bg.VpnService` (`ProtectWorker`, `underlyingNetwork`) | other | `ConcurrentLocalSocketListener`; `@Volatile underlyingNetwork` written by the network callback (line 142), read by protect requests (line 75) | no: Android `VpnService`, file-descriptor passing over local sockets |
| `com.github.shadowsocks.bg.GuardedProcessPool` | other (process supervisor) | coroutine scope on `Dispatchers.Main.immediate`; `thread {}` readers; `Channel<Int>` exit code fed by `runBlocking` (lines 60-69); `withTimeoutOrNull` | no: real child processes, the Android main dispatcher, timed waits, `runBlocking` (pitfalls of `GUIDE-RUN3.md` §6) |
| `com.github.shadowsocks.bg.BaseService` (`Data`, `Binder`) | state machine (service state, bandwidth listeners) | plain `state`, `bandwidthListeners` map, `looper` job, all used on `Dispatchers.Main.immediate` (line 119); `getState()` (line 122) reads the plain `data?.state` on a Binder thread | no: Android `Service`/Binder; the Binder-thread read is a stale read of an enum, benign |
| `com.github.shadowsocks.net.DefaultNetworkListener` | event bus (actor) | `GlobalScope.actor(Dispatchers.Unconfined)` (line 51) owns the listener map; plain `fallback` (line 104) written in `register` (139-142), read in `get()` | no: static object around `ConnectivityManager` callbacks; coroutine actor |
| `com.github.shadowsocks.aidl.ShadowsocksConnection` | listeners | plain `callback` (line 68) written on the main thread (136, 155), read by the AIDL callback on Binder threads (71, 77, 81) and forwarded with `GlobalScope.launch(Dispatchers.Main.immediate)` | no: Android `ServiceConnection`/Binder and the main dispatcher; a stale read only delivers or drops one event around connect/disconnect |
| `com.github.shadowsocks.plugin.PluginManager` (`fetchPlugins`) | cache | `synchronized(this)` around the cache and its invalidation by a package-change receiver (lines 103-112) | no: one monitor around every access; `PackageManager` |
| `com.github.shadowsocks.AppManager` (`getCachedApps`, mobile) | cache | `synchronized(AppManager)` around the cache and its invalidation (lines 77-98) | no: same; an Activity |
| `com.github.shadowsocks.preference.RoomPreferenceDataStore` | listeners | plain `HashSet` of listeners, iterated by `fireChangeListener` (lines 77-80) | no: not documented or used as thread-safe (registration and preference writes on the main thread); Room DAO |
| `com.github.shadowsocks.subscription.SubscriptionService` | state machine | `worker` job, `counter` updated in `withContext(Dispatchers.Main)` (lines 155-157), `idle` LiveData | no: Android `Service`, HTTP, coroutines |
| `com.github.shadowsocks.Core`, `database.PrivateDatabase`/`PublicDatabase`, `net.DnsResolverCompat`, `plugin.ResolvedPlugin`, `utils` (`parseNumericAddress`) | lazy init | Kotlin `by lazy` (stdlib, synchronized) of system services, Room databases, resolvers, reflection | no: stdlib lazy (not instrumented, `GUIDE-RUN3.md` §6) around Android objects; nothing of their own |

## Results
The three programs (`tests/ShadowsocksSupport.kt`) create a `TrafficMonitor`, which starts its listener thread. The
listener waits in `accept()`. Then the program connects one report of ss-local, `StatReport(tx, rx)`.
- `pollDuringReport(tx, rx)`: the main thread polls (`requestUpdate`, clock 500) while the listener handles the report.
  It waits until the report is handled (the listener closes the connection), then polls again (clock 1000). The
  result is "first poll / second poll", each poll as "txTotal,rxTotal,updated".
- `persistDuringReport`: the profile holds (100, 200). The main thread calls `persistStats` while the listener handles
  the report (5, 7). Once the report is handled, the result is the profile's "tx,rx".

Each test explores three things under `sc` and `jmm`:
- a witness search that stops at the first wrong outcome and prints its execution graph;
- the histogram of all outcomes;
- under `sc` only, a control in which the poll or stop comes after the report.

Under `jmm`, F1 and F3 stop after a failing witness, since every interleaving is also a relaxed execution. The
`classic` method runs the control (2,000 invocations), then searches each wrong outcome separately (≤ 10,000
invocations). Every execution ends with the listener parked in `accept()`. The checkers abort it as a daemon, which
worked under all three.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingTrafficLostUpdateTest | com.github.shadowsocks.bg.TrafficMonitor | report (5, 7) ‖ `requestUpdate()`; then `requestUpdate()` | FAIL: both wrong outcomes found, `5,0,true / 5,0,true` and `5,0,true / 5,7,true` | FAIL: all 24 executions explored; `0,0,false / 5,7,true` ×4, `5,7,true / 5,7,true` ×12, `5,0,true / 5,0,true` ×4 (report lost), `5,0,true / 5,7,true` ×4 (torn, repaired); control 4/4 correct | FAIL: witness `5,0,true / 5,0,true` at the 7th execution | BUG-SC (F1) |
| FindingTrafficStaleTotalsTest | com.github.shadowsocks.bg.TrafficMonitor | report (5, 0) ‖ `requestUpdate()`; then `requestUpdate()` | PASS (2,000 + 10,000 invocations or exhaustion, 107 s) | PASS: all 8 executions explored, only `0,0,false / 5,0,true` ×4 and `5,0,true / 5,0,true` ×4; control 4/4 correct | FAIL: witness `0,0,true / 0,0,false` at the 9th execution; all 301 executions explored, 100 of them stale | BUG-JMM-WEAK (F2) |
| FindingTrafficPersistTornTest | com.github.shadowsocks.bg.TrafficMonitor | report (5, 7) ‖ `persistStats(2)` | FAIL: both mixed results found, `105,200` and `100,207` | FAIL: all 16 executions explored; `100,200`, `105,200`, `100,207`, `105,207` ×4 each; control 4/4 correct | FAIL: witness `100,207` at the 5th execution | BUG-SC (F3) |

Logs: `out/logs/<Class>.<method>.log`. `FindingTrafficLostUpdateTest.*.run1.log` are from the first version of that
test; the second version replaced its source in place. In run1, `jmm` had the control, histogram and witness in one
method, printed only at the end, and timed out at 120 s with no output. `sc` and `classic` failed as in the final
version (witness `5,0,true / 5,7,true`). The final version prints each exploration as it ends, searches the lasting
loss `5,0,true / 5,0,true` first, and gives classic one search per wrong outcome.

## Findings

### F1. `requestUpdate` can lose a stat report for good: it clears `dirty` after copying, between the listener's two updates — BUG-SC (candidate)
- Test: `tests/FindingTrafficLostUpdateTest.kt`; logs: `out/logs/FindingTrafficLostUpdateTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario: listener handles report (tx 5, rx 7) ‖ main thread `requestUpdate()` at clock 500; after the report,
  `requestUpdate()` at clock 1000. A report handled as a whole gives `0,0,false / 5,7,true` or `5,7,true / 5,7,true`.
  Observed: `5,0,true / 5,0,true` (sc: 4 of 24 executions; classic trace), and `5,0,true / 5,7,true` (4 of 24).
- Explanation: the listener stores `current.txTotal = tx; dirty = true` (`TrafficMonitor.kt:48-49`), then
  `current.rxTotal = rx; dirty = true` (52-53), all plain. `requestUpdate` reads `dirty` (70), copies `current` (71) and
  clears `dirty` (75), all plain. With the copy between 48 and 52 and the clear after 53, the poll publishes
  (5, 0) and erases the second flag. ss-local repeats the same totals every 500 ms while idle (shadowsocks-rust
  `crates/shadowsocks-service/src/local/mod.rs:645-653`, submodule `76551f56`). So `current.rxTotal != rx` stays false
  (51), and later polls only reset the rates (77-85). The screen (`StatsBar.kt:92-94`; per-profile totals,
  `ProfilesFragment.kt:158-162`) keeps the received total short by the last increment until the traffic changes.
- Contract: no documentation. Evident from the code: `dirty` signals a change of `current`, and the screen is updated
  only on `updated` (`BaseService.kt:153`). The lost value is an exact byte total, not an estimate.
- Hardware: an interleaving bug; no reordering needed.
- Upstream: not found. Issue searches "TrafficMonitor", "traffic stats", "traffic statistics", "traffic not updated":
  #1186 (2017, rate display of v4.1.3) is unrelated. `TrafficMonitor.kt` last changed in 27ca5fd5 "Fix rate calc"
  (2022-12-20).
- Confidence: high that it happens (all three checkers, an exhaustive SC exploration, a short and plain code path). Low
  to medium that it counts as a contract violation: the effect is a stale display of session totals, and nothing is
  documented.

### F2. `requestUpdate` can see `dirty` set and still read the old totals (plain flag publication) — BUG-JMM-WEAK (candidate)
- Test: `tests/FindingTrafficStaleTotalsTest.kt`; logs: `out/logs/FindingTrafficStaleTotalsTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F2.md`, story: `stories/F2.json`.
- Scenario: listener handles report (tx 5, rx 0): it sets `dirty` once, so no interleaving loses it. Main thread
  `requestUpdate()` at 500, then after the report at 1000. Allowed: `0,0,false / 5,0,true`, `5,0,true / 5,0,true`.
  Observed under `jmm` only: `0,0,true / 0,0,false` (100 of 301 executions). The first poll reports a change with
  the old totals, the second reports nothing, and the report is lost as in F1.
- Explanation: in the execution graph, the poll's plain read of `dirty` (`TrafficMonitor.kt:70`, T0:116) reads the
  listener's plain `dirty = true` (line 49, T1:33). Its next plain read of `current.txTotal` (line 71, in
  `TrafficStats.copy`; T0:124) reads the constructor's 0 (`TrafficStats.kt:33`, T0:81), not the listener's 5 (line 48,
  T1:30). The poll then clears `dirty` (T0:147), and the second poll reads that `false` (T0:182). This is message
  passing through a plain flag: plain accesses on both sides give no happens-before. The listener allocates nothing
  between lines 48 and 49, so no allocation barrier orders the two stores. The `if (dirty)` branch does not order the
  load on Arm.
- Contract: as F1 (evident only).
- Hardware / models: `herd/TrafficMonitorStaleTotals.java.litmus` (JAM21): `Sometimes`.
  `herd/TrafficMonitorStaleTotals.litmus` (AArch64, plain `STR`/`STR` against `LDR`/`CBZ`/`LDR`): `Sometimes`.
  `herd/TrafficMonitorStaleTotals.x86-litmus` (x86-TSO, `herd7 -model x86tso-mixed.cat`): `Never`, so not reproducible
  on x86 and no jcstress run. The Arm test models HotSpot's instructions. The app runs on Android's ART, whose code
  for these plain accesses was not checked; ARM is the usual Android CPU.
- Upstream: not found (as F1).
- Confidence: medium. The checker, JAM21 and the Arm model agree, and `sc`/`classic` pass. The effect on the screen is
  the same as F1. What would raise it: a check of ART's ARM64 code for `acceptInternal`/`requestUpdate`, or a
  reproduction on an ARM device.

### F3. On stop, `persistStats` reads the totals while the listener may still store the last report: the profile gets half a report — BUG-SC (candidate)
- Test: `tests/FindingTrafficPersistTornTest.kt`; logs: `out/logs/FindingTrafficPersistTornTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F3.md`, story: `stories/F3.json`.
- Scenario: profile (100, 200); listener handles the last report (5, 7) ‖ main thread `persistStats(2)`. Allowed
  (report as a whole): `105,207` or `100,200`. Observed: `105,200` and `100,207` (sc: 4 of 16 executions each;
  classic traces for both).
- Explanation: `ProxyInstance.shutdown` calls `thread.shutdown(scope)` and then `persistStats` (`ProxyInstance.kt:140-141`).
  `LocalSocketListener.shutdown` (lines 69-81) only clears the volatile `running` flag, shuts the server socket down
  and launches a coroutine that waits for the listener's end; nothing awaits it before `persistStats`. A connection
  already accepted is handled to the end, because `running` is read only between connections (line 56). So the
  listener's plain stores at `TrafficMonitor.kt:48` and `:52` race with the plain loads at `:98` and `:99`. The
  program leaves out `thread.shutdown(scope)` itself; its effects do not touch the accepted connection
  (`tests/ShadowsocksSupport.kt`, KDoc of `persistDuringReport`). The monitor is dropped at once
  (`ProxyInstance.kt:143`), so the missing bytes are never added.
- Contract: `ProxyInstance.kt:141`, "Make sure update total traffic when stopping the runner", and
  `TrafficMonitor.kt:93`, `check(persisted == null || persisted == current) { "Data loss occurred" }`.
- Hardware: an interleaving bug. The window is short: a report in flight at the moment of the stop, while ss-local is
  killed in parallel (`BaseService.kt:285-304`).
- Upstream: not found (as F1).
- Confidence: medium. It happens (three checkers, exhaustive SC), and the comment states the intent. The loss is at
  most one report's worth (500 ms of traffic) per stop.

## Tool gaps and limitations met
None that blocked a verdict.
- `jmm` is slow here: about 300 events per execution. The first exploration of each run takes 23-30 s, mostly
  instrumentation. The full `jmm` histogram of F2 took 52 s for 301 executions (504 invocations). The (5, 7) programs
  have more relaxed executions, and run1 of F1 timed out at 120 s. Hence the cap of 3,000 executions and the stop after
  a failing witness under `jmm` (`ShadowsocksSupport.kt`, `cap`).
- The classic logs show `[WARN] Cannot reproduce the interleaving: cannot walk along the given interleaving path in the
  interleaving tree` (FindingTrafficStaleTotalsTest ×1, FindingTrafficPersistTornTest ×2). They also show `[WARN] Failed
  to get object field offset for field arg$1` (FindingTrafficLostUpdateTest, FindingTrafficPersistTornTest). Neither
  changed a verdict: the failing searches printed full traces, and the passing one completed.
- The listener thread parks forever in the stub `accept()`. All three checkers abort it as a daemon at the end of
  each execution. This works only while it is the only user thread left: an extra thread started and joined by the
  program would keep the abort from happening (`ManagedStrategy.tryAbortingUserThreads`), which is why the program's
  own thread plays the main thread.

## Notes
- No copy of a library from earlier runs is vendored (no JCTools, Agrona, Disruptor or ConcurrentLinkedHashMap code).
- The connection is made only after the constructor has returned, as in the app (`ProxyInstance.kt:76` creates the
  monitor, and `:127` starts ss-local later). The constructor starts the listener thread (line 56) before it assigns
  `current`, `out` and `dirty` (lines 58-62). A report handled in that window would hit a null `current`, but no
  sender exists yet. Read, not tested.
- Read, not tested, sequential: `persistStats` adds the session totals each time it is called. It runs on
  `ACTION_SHUTDOWN` (`BaseService.kt:94`) and again on stop (`ProxyInstance.kt:141`). The check at line 93 compares
  `persisted` with the same `TrafficStats` object it was set to (line 94), so it never fails and cannot catch a second
  call. Whether a stop follows a shutdown broadcast in practice was not checked.
- On 32-bit ARM, `Long` fields may be written in two halves (JLS §17.7). The checker does not model that tearing.
- `hunt-*` calls (9): `hunt-javac` 1; `hunt-compile` 3 (first version, incremental printing, stop after a failing
  witness); `hunt-run-class` 4 (FindingTrafficLostUpdateTest twice, FindingTrafficStaleTotalsTest,
  FindingTrafficPersistTornTest); `hunt-run` 1 (FindingTrafficStaleTotalsTest classic). `hunt-herd` and
  `herd7 -model x86tso-mixed.cat` runs are free.
- `upstream/` (sparse clone) was deleted after copying; `upstream-files.txt` lists the files at the commit.
