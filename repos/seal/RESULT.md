# JunkFood02/Seal — github:JunkFood02/Seal@5a4f5fb920e668424b4ffffa321d36f269c2e019 (app sources, not published)

JDK 17. Seal's `DownloaderV2.kt`, `Task.kt`, `TaskFactory.kt`, `VideoInfo.kt` and `CommandTemplate.kt` are compiled
unmodified (`hunt-javac`, `HUNT_KOTLINC_ARGS="-Xlambdas=class -Xskip-metadata-version-check"`).
They run against the JVM build of Compose runtime `org.jetbrains.compose.runtime:runtime-desktop:1.8.0` (the app
uses `androidx.compose.runtime` 1.8.0-rc02 through compose-bom-alpha 2025.03.01).
kotlinx-coroutines-core-jvm 1.9.0, the app's pinned version, is in `lib-first/`.
8 of the 18 `hunt-*` calls used (list under Notes).
One candidate, `BUG-SC`. One tool gap, already known from androidutilcode (G1, reflection inflation).

## Scope
Seal is an Android app: a UI over youtubedl-android, which runs yt-dlp as a native Python process.
At the pinned commit (the head of `main` on 2026-12-12) its JVM code is 126 Kotlin files under
`app/src/main/java` plus 11 in the `color` module (`upstream-files.txt`).
The survey grep of `GUIDE-RUN3.md` §2 finds almost no concurrency building blocks.
It matches 7 production files: the `color` files only through the word `Condition` in `ViewingConditions`,
`NotificationUtil` through `notify…`, and `Downloader.kt`/`DownloaderV2.kt` through calls to `NotificationUtil.notify…`.
There is no `synchronized`, `volatile`, atomic, lock or concurrent collection in the repository.
A second grep for the Kotlin idioms (`launch`, `Dispatchers`, `MutableStateFlow`, `update {`, `mutableStateMapOf`,
`snapshotFlow`, `by lazy`, `withLock`, `Channel`) shows where the coordination really is:
coroutines on `Dispatchers.Default`/`IO`, `MutableStateFlow.update {}` (a CAS loop), and Compose snapshot state.

Tested: **`com.junkfood.seal.download.DownloaderV2Impl`**, the download queue (`download/DownloaderV2.kt:96-453`).
It is the only class with its own multi-thread logic. Every task's state lives in one Compose
`SnapshotStateMap<Task, Task.State>` (line 98). Each `get` and each `put` of that map is atomic (`synchronized` and a
copy-on-write persistent map, `SnapshotStateMap.kt:76, 92, 156-170`). But the class changes a task's state with
read-check-write sequences over several map operations, and they run on three kinds of threads:
- the main thread: `cancel`, `restart`, `remove`, `enqueue`, called from the download list
  (`DownloadPageV2.kt:220-222`), the format page (`FormatPage.kt:166`) and the notification action
  (`NotificationActionReceiver.kt:54`);
- `Dispatchers.Default` workers: `fetchInfo`/`download`/`execute` launch the yt-dlp calls (lines 252-278, 287-349,
  403-451), and the scheduler collector runs `doYourWork` (lines 102-108, 219-236);
- youtubedl-android's output thread: the progress callbacks (lines 293-309, 405-425). `StreamProcessExtractor` is a
  `Thread` that reads the process output and calls the callback for every line
  (youtubedl-android 0.17.3 `StreamProcessExtractor.kt:11-48`).

How the class is built in the tests (helpers in `tests/SealSupport.kt`):
- **Constructor bypassed.** The init block (lines 101-122) launches two collectors on `Dispatchers.Default` and
  `Dispatchers.IO`. These are real thread pools, which no checker controls. So the tests allocate the object with
  `Unsafe.allocateInstance` and set its `taskStateMap` field to a fresh `mutableStateMapOf()`.
  The other fields (`appContext`, `scope`, `snapshotFlow`) stay `null`, and the tested paths do not read them.
  The collectors only read the map, except that `doYourWork` starts tasks in the `Idle` or `ReadyWithInfo` state.
  The tests use a task that is already `Running`, so leaving the collectors out removes no write to that task.
- **The progress callback is the real lambda.** With `-Xlambdas=class` the lambda that `download()` passes to
  yt-dlp is the class `DownloaderV2Impl$download$1$1`. Its constructor takes the captured downloader and task.
  The tests create it by reflection and call it as the output thread would.
- **Fakes and stubs.** None of them takes part in the race. All are listed below.
  - `YoutubeDL.destroyProcessById` returns `true`. Upstream (YoutubeDL.kt:125-142) returns true when the task's process
    is alive and was killed. The tests call it only for a `Running` task, which has a live process.
  - `NotificationUtil.*` are no-ops (Android notifications).
  - `App.startService/stopService` are no-ops; only the bypassed collectors call them.
  - These stubs throw if called, and the tests never call them: `DownloadUtil.fetchVideoInfoFromUrl`, `downloadVideo`,
    `executeCustomCommandTask`, `DownloadPreferences.createFromPreferences`, `FileUtil.createIntentForOpeningFile`,
    `PreferenceUtil.encode/decodeTaskListBackup`.
  - `DownloadUtil.DownloadPreferences` is copied verbatim (DownloadUtil.kt:189-297), because `Task`, the map key, uses
    it in `equals`/`hashCode`.
  - `toHttpsUrl` is copied verbatim (TextUtil.kt:80-81).
  - `R.string` holds four arbitrary ids.
  - Compile-only Android stubs: `android.content.Context`, `android.content.Intent`, `android.app.PendingIntent`
    (`FLAG_IMMUTABLE` as AOSP), `android.util.Log`.
  - Files: `kotlin-src/stubs/{App,Util,YoutubeDL}.kt` and `java-src/android/**`.
- **Compose's global snapshot.** Each test instance first calls `Snapshot.sendApplyNotifications()`. In the app,
  Compose's `GlobalSnapshotManager` does this all the time; here it keeps the global snapshot's set of modified
  states from growing across executions.

The promise under test is the class's own state machine. There is no KDoc on `cancel`. The code shows the intent:
- `cancelImpl` writes `Canceled` exactly when it returns `true` (lines 356-363).
- The progress callback updates the progress only while the task is `Running`: `is Running -> … else -> {}`
  (lines 295-308).
- `remove` expects "the caller is responsible for stopping the [task] before removing it" (lines 169-173),
  so stopping is what `cancel` does.

Not tested (inventory): the V1 `Downloader` object, which still runs the custom-command tasks; the service-binding
flag of `App`; the ViewModels; the racy `SponsorUtil` cache. The worker side of `DownloaderV2Impl` (`fetchInfo`,
`download`, `execute` with their `launch(Dispatchers.Default)`) cannot run under a checker. One race there is
described under Notes, from reading only.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.junkfood.seal.download.DownloaderV2Impl` | queue (download queue with a per-task state machine) | Compose `SnapshotStateMap` (each get/put atomic: `synchronized` + copy-on-write persistent map); read-check-write sequences over it without a lock (`downloadState` property, lines 194-199; `cancelImpl`, 352-377; progress callbacks, 293-309 and 405-425); workers on `Dispatchers.Default`, callbacks on yt-dlp's output thread, UI calls on the main thread; `snapshotFlow` collectors on `Dispatchers.Default`/`IO` (101-122) | `tests/FindingDownloaderV2CancelProgressTest.kt`, `tests/DownloaderV2Test.kt` (constructor bypassed, see Scope) |
| `com.junkfood.seal.Downloader` (object; V1 downloader, still used for custom-command tasks and the task-log page) | registry (custom-command task list) + state holder | six `MutableStateFlow`s changed with `update {}` (CAS); `mutableStateMapOf` task list changed by unguarded read-modify-write: `updateTaskOutput` on yt-dlp's output thread (DownloadUtil.kt:966), `onProcessCanceled` on the main thread (NotificationActionReceiver.kt:60), `onTaskEnded`/`onTaskError` on an IO coroutine; plain `currentJob`, `downloadResultTemp` (Downloader.kt:148-149) | no: static singleton (its state survives executions) whose `init` launches a collector on `App.applicationScope`; Android `Context`, toasts and notifications in most methods. See Notes for what reading shows |
| `com.junkfood.seal.App` (companion) | other (service-binding flag) | plain `var isServiceRunning` (App.kt:134), checked and set in `startService`/`stopService` (146-161) from the collectors of `Downloader` and `DownloaderV2Impl` (two coroutines on `Dispatchers.Default`), set to true by `onServiceConnected` on the main thread (140) | no: Android `bindService`/`ServiceConnection`; static. A double `bindService` with the same connection is merged by Android |
| `com.junkfood.seal.util.SponsorUtil` | lazy init (cache) | plain `var sponsorData` checked, then fetched over HTTP and stored (SponsorUtil.kt:38-51) | no: a lost race only costs a second request for the same immutable data; OkHttp network; one caller (`SponsorPage.kt:124`) |
| `com.junkfood.seal.util.PreferenceUtil` | other (app settings state) | `MutableStateFlow.update {}` launched on `applicationScope` with `Dispatchers.IO` (PreferenceUtil.kt:407-437); MMKV | no: delegates to `MutableStateFlow` (CAS); MMKV is native |
| `com.junkfood.seal.util.NotificationUtil` | other | `lateinit var serviceNotification` (plain), built and re-posted for the foreground service (NotificationUtil.kt:40, 149-166) | no: Android `NotificationManager` |
| `DownloadDialogViewModel`, `HomePageViewModel`, `VideoListViewModel`, `CookiesViewModel` (`ui.page.*`) | other (UI state holders) | `MutableStateFlow.update {}` from `viewModelScope` coroutines on `Dispatchers.IO` and `Main` | no: delegate to `MutableStateFlow`; androidx `ViewModel`, the Main dispatcher, Room |
| `com.junkfood.seal.util.DatabaseUtil`, `UpdateUtil` | other | coroutines on `applicationScope` and flows on `Dispatchers.IO` around Room and OkHttp | no: no coordination of their own; Room/SQLite, network |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingDownloaderV2CancelProgressTest | com.junkfood.seal.download.DownloaderV2Impl | task `Running`; `cancel()` ‖ `progress(50)` (the real download progress callback); post `state()` | FAIL (18.8 s) | FAIL (47.4 s) | FAIL (56.9 s) | BUG-SC (F1) |
| DownloaderV2Test | com.junkfood.seal.download.DownloaderV2Impl | random, 8 scenarios × 300 invocations, 2 threads × 2 ops (+1 before, +1 after): main thread {`cancel`, `restart`, `state`} ‖ output thread {`progress`} | FAIL (35.4 s, scenario 1: same outcome as F1) | FAIL (83.2 s, scenario 1, same outcome as F1; run with `-Dsun.reflect.inflationThreshold=2147483647`. Without the flag: checker error G1, no verdict) | TIMEOUT (120 s, scenario 1 unfinished) | BUG-SC (F1 again) |

All three checkers report the F1 outcome for the custom scenario:

```
= Invalid execution results =
| --------------------------------------------------- |
|            Thread 1            |      Thread 2      |
| --------------------------------------------------- |
| cancel(): true                 | progress(50): void |
| --------------------------------------------------- |
| state(): Running(progress=0.5) |                    |
| --------------------------------------------------- |
```

The random test finds the same thing (`out/logs/DownloaderV2Test.classic.run2.log`).
It also shows that the UI really saw the cancel before it was undone:

```
| restart(): IllegalStateException |                                            |
| progress(11): void               | cancel(): true                             |
| progress(11): void [1,2]         | state(): Canceled(Download, progress=-1.0) |
| state(): Running(progress=0.11)  |                                            |
```

`restart()` before the parallel part throws, as it must for a `Running` task (lines 388-390).

## Findings
### F1. DownloaderV2Impl: a progress line handled during a cancel puts the canceled task back into Running — BUG-SC
- Test: `tests/FindingDownloaderV2CancelProgressTest.kt`. Logs: `out/logs/FindingDownloaderV2CancelProgressTest.{classic,sc,jmm}.log`.
  Plain-language explanation: `explanations/F1.md`. State diagram: `stories/F1.json`.
- Scenario: the task is `Running(progress=-1)`, the state that `download()` leaves (line 349).
  Thread 1 is the main thread and calls `cancel(task)`. Thread 2 is the output thread and calls the progress
  callback for 50%. The post part reads the state. Observed: `cancel(): true` and `state(): Running(progress=0.5)`.
  In any sequential order the task ends `Canceled`.
- Explanation (classic trace):
  - The callback reads the state, `Running(progress=-1)` (line 295, through the `downloadState` getter, lines 195 → 189).
  - It builds `Running(progress=0.5)` (lines 297-298) and starts the `put` of the setter
    (`val prevState = state; taskStateMap[this] = prevState.copy(…)`, lines 197-198).
  - Thread 1 runs all of `cancelImpl`: it reads `Running` (353), `destroyProcessById` (355), `job.cancel()` (357),
    `cancelNotification` (359), writes `Canceled(Download, progress=-1.0)` (360-361), returns `true` (363).
  - Thread 2's `put` then sees that the map has changed and retries (`SnapshotStateMap.mutate`, lines 156-170).
    It puts the value it built from the stale read, so the result is `Running(progress=0.5)`.
  - Each map operation is atomic, but the check (line 295) and the write (line 198) are two operations with no lock
    around them. This is a plain interleaving bug (check-then-act). The relaxed memory model plays no part:
    every shared access is inside the Compose map, under its lock or through its atomic snapshot records.
  - The sibling callback of custom-command tasks (lines 410-413) has the same shape. It was not run.
- Consequences in the app, from reading:
  - The task stays `Running` with a dead process. Cancel no longer works: youtubedl-android removed the process at
    the first cancel (YoutubeDL.kt:138), so `destroyProcessById` returns false and `cancelImpl` returns `false`.
  - The task keeps one of the `MAX_CONCURRENCY = 3` slots (lines 43, 152-154, 220), and the download service stays
    bound (line 107).
  - `notifyProgress` (line 299) re-posts the progress notification that `cancelNotification` (line 359) removed.
  - The worker gets `CanceledException` (YoutubeDL.kt:229) and returns without writing (lines 337-339).
  - Only the next app start repairs it: the backup turns `Running` into `Canceled` (lines 136-138).
- Contract: there is no prose documentation. The contract is evident from the code: `cancelImpl` writes `Canceled`
  exactly when it returns `true` (lines 356-363), and the callback guards its write with `is Running -> … else -> {}`
  (lines 295-308) so that a stopped task is not touched. `remove`'s KDoc (lines 169-173) expects callers to stop a task
  before removing it, which is what `cancel` is for.
- Hardware: not applicable (an SC interleaving; no herd7 or jcstress needed).
  How likely is it on a phone? The output thread's window is the time between the map read at line 295 and the put
  at line 198, a few microseconds. It must contain the main thread's write at line 360. That write comes after
  `destroyProcessById`, which runs `pstree … | xargs kill` through `/system/bin/sh` and waits for it
  (YoutubeDL.kt:145-150). The kill ends yt-dlp, and the output thread then drains the lines left in the pipe,
  calling the callback for each, close to the moment of that write. So the race is rare but reachable.
- Upstream: not found. Issue search (HTML search, the API was rate-limited) for "cancel progress",
  "canceled running", "cancel download stuck", "cancel not working". #1247 (custom-command download continues after
  cancel) and #180 (cancel does not stop a Crunchyroll download, closed) are about the process not being killed,
  not about the state. The pinned commit is the head of `main`.
- Confidence: high for the interleaving (all three checkers, on the unmodified class and lambda). Medium for the
  impact, because the test bypasses the constructor and fakes `destroyProcessById`.
  A real-device reproduction would raise it: cancel many downloads with fast progress output (aria2c).

## Tool gaps and limitations met
- **G1 (known, androidutilcode G1, L20): `sc` reports "Check failed" and then a hang when JDK 17 reflection inflates an
  accessor during an execution.**
  - In `DownloaderV2Test` run 2, `sc` logged `IllegalStateException: Check failed.` from
    `EventStructure.inReplayPhase` (`EventStructure.kt:1883`), in `addActorEndEvent` and `addThreadFinishEvent`.
    It then reported "The execution has hung", with `cancel(): <hung>` (`out/logs/DownloaderV2Test.sc.default-inflation.log`).
  - Under `sc`/`jmm` the test constructor runs inside the analysed execution: its allocations are events of `T0`
    (`FindingDownloaderV2CancelProgressTest.sc.log`, around line 2718). It calls `Constructor.newInstance` once per
    execution to create the callback. JDK 17 generates a bytecode accessor after 15 such calls.
  - The same run with `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"` (the androidutilcode workaround)
    gives a regular verdict: the F1 outcome (`DownloaderV2Test.sc.log`).
  - Not reduced further: androidutilcode already holds the analysis, and its reproducer attempt did not reproduce.
  - The custom-scenario finding test did not hit it.
- **Lock-heavy code is slow under `jmm` (L26):** `DownloaderV2Test.jmm` did not finish the 300 invocations of
  scenario 1 in 120 s (`DownloaderV2Test.jmm.run2-300.log`). Every map operation takes the Compose `synchronized`
  lock and builds a persistent map.
  Run 1 (1000 invocations, minimization on) found an invalid interleaving in scenario 1 under `jmm` and `classic`,
  then used up its 120 s minimizing (`DownloaderV2Test.*.run1-minimize.log`). That run used the default inflation
  threshold, so its `jmm` result is not used here.
- Every log starts with `[WARN] Failed to retransform classes in batch of size 3|5, retrying one by one` and a
  `VerifyError` (first read of `SnapshotKt.currentSnapshot`). The one-by-one retry logs nothing, so every class was
  retransformed (lincheck `LincheckInstrumentation.kt:474-496` logs "Failed to retransform class …" for each class that
  still fails). No class ran uninstrumented, and the runs are evidence.

## Notes
- **Calls (8):**
  1. `hunt-fetch` (Maven Central + Google Maven): runtime-desktop 1.8.0, koin-core-jvm 4.0.0,
     kotlinx-serialization-core-jvm 1.7.2, room-common 2.6.1.
  2. `hunt-javac`.
  3. `hunt-compile`.
  4. `hunt-run-class FindingDownloaderV2CancelProgressTest`.
  5. `hunt-run-class DownloaderV2Test` (run 1: 1000 invocations, minimization on; all three TIMEOUT).
  6. `hunt-compile tests/DownloaderV2Test.kt` (300 invocations, `minimizeFailedScenario = false`).
  7. `hunt-run-class DownloaderV2Test` (run 2).
  8. `hunt-run DownloaderV2Test sc` with the inflation flag (run 3).

  The coroutines jar was downloaded from Maven Central with `curl` into `lib-first/`, because `hunt-fetch` never
  copies kotlinx-coroutines. Every test was compiled with
  `HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check -Xlambdas=class"`.
- **Reproduce:** run the finding with `bin/hunt-run-class repos/seal FindingDownloaderV2CancelProgressTest 120`.
  For `sc`/`jmm` of `DownloaderV2Test`, add `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"` (G1).
- **Compilation differences from the app:**
  - The app builds with Kotlin 2.0.20 and the Compose and serialization compiler plugins; the kit uses Kotlin 2.2
    without plugins.
  - `DownloaderV2.kt` has no `@Composable` code, and the `@Serializable` classes only lose their generated
    serializers, which the tests do not use.
  - `-Xlambdas=class` changes only how the callback object is represented, not its body.
  - After the build, only a comment in `kotlin-src/stubs/YoutubeDL.kt` was edited (a source URL and the line range of
    `destroyProcessById`). This shifts that stub's line numbers by one, and no reported trace uses them.
- **Static task key.** `SealSupport.TASK` is built once, because `Task` reads the wall clock (`timeCreated`) in its
  constructor. It is immutable. Its allocation shows up as an event (`Alloc Task#2`) in the failing execution graphs
  of `sc` and `jmm`, because `SealSupport` is initialised inside the first execution and the object is reused after
  that. This had no visible effect.
- Observations from reading, outside the tested scope. **Not candidates and not run.**
  - `fetchInfo`/`download`/`execute` launch the worker and *then* set `FetchingInfo(job)`/`Running(job)` in `.also`
    on the launching thread (lines 278, 349, 451). The worker runs on another `Dispatchers.Default` thread.
    - If the worker finishes first (a fast failure, e.g. youtubedl-android not initialised yet after app start), the
      `.also` overwrites `Error`/`ReadyWithInfo` with a `FetchingInfo`/`Running` whose job is complete. The task is
      then stuck.
    - If the worker's `info = it` (line 261) interleaves with the `.also`'s read-modify-write, `info` is lost.
      `doYourWork` then calls `download()`, whose `check(... info != null)` (line 282) throws in the scheduler collector.
    - A main-thread `cancel` between `launch` and `.also` (state still `Idle`, lines 365-366) is overwritten too.
    - The window is from `launch` returning to the `.also`, microseconds. The checkers cannot reach it: the launch
      goes to the real `Dispatchers.Default`.
  - V1 `Downloader.updateTaskOutput` (Downloader.kt:200-212) writes `Running(progress)` without any check. So every
    output line handled after `onProcessCanceled` turns a canceled custom-command task back into Running. This is an
    ordering problem that is the same in a sequential run, so a linearizability test cannot show it.
  - A progress line handled after `cancel` *and* `remove` throws `NullPointerException` in the callback
    (`taskStateMap[this]!!`, line 189) on youtubedl-android's output thread. App.kt:111 routes uncaught exceptions to
    the crash-report activity.
- `upstream/` and `upstream-dl/` were deleted after use. `upstream-files.txt` lists the files at the pinned commit.
  The youtubedl-android sources that were read come from
  `https://repo1.maven.org/maven2/io/github/junkfood02/youtubedl-android/library/0.17.3/library-0.17.3-sources.jar`.
