# Verification — JunkFood02/Seal @5a4f5fb9 (`DownloaderV2Impl`)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `DownloaderV2Impl`: a progress callback during `cancel` puts the canceled task back into `Running` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Copied sources equal upstream at the pinned commit; racing lines read; constructor bypass, reflective lambda and fakes checked against the bytecode and the youtubedl-android sources; Compose `SnapshotStateMap` of runtime-desktop 1.8.0 equal to the app's runtime-android 1.8.0-rc02; classic/sc/jmm re-run (all FAIL, same outcome); **two real threads, no Lincheck: FAIL in 2518 of 3000 trials**; upstream: not found, present in the head of `main` and in the latest release v2.0.0-alpha.5 |
| G1 tool gap: reflection inflation breaks `sc` replay | genuine, androidutilcode G1 (recorded there as L29) | Not re-run (as briefed). The reported `DownloaderV2Test.sc` verdict is the workaround run |
| G2 tool gap: `DownloaderV2Test.jmm` TIMEOUT | genuine, L26 | Log read; not re-run |
| (G3, not reported by the agent) the retransformation note in RESULT.md | the agent's claim is wrong: two Compose classes ran uninstrumented (okhttp G1 mechanism) | One diagnostic `classic` run with Lincheck debug logging and `-Xlog:exceptions=info` |

## F1. DownloaderV2Impl: a progress line handled while the user cancels puts the canceled task back into Running

**Sources.** `kotlin-src/com/junkfood/seal/download/{DownloaderV2,Task,TaskFactory}.kt`, `util/VideoInfo.kt` and
`database/objects/CommandTemplate.kt` are byte-identical to
`https://raw.githubusercontent.com/JunkFood02/Seal/5a4f5fb920e668424b4ffffa321d36f269c2e019/app/src/main/java/com/junkfood/seal/...`.
The pinned commit is still the head of `main` (2026-11-25), and `DownloaderV2.kt` is also identical in the latest
release, `v2.0.0-alpha.5` (`b7a629e1`); its last change is `8da3f956` (2024-10-23).
`DownloaderV2Impl` is the app's Koin singleton (`App.kt:67`), and `DownloadPageV2` is the main screen (`AppEntry.kt:147`).

**The race, from the source** (`DownloaderV2.kt`):
- The progress callback that `download()` hands to youtubedl-android (lines 293-309) reads the state
  (`when (val preState = downloadState)`, line 295, through the getters at lines 195 and 189: `taskStateMap[this]!!`).
  If it is `Running`, it builds `preState.copy(progress = …)` (lines 297-298) and calls the setter, which reads the
  state again and puts `prevState.copy(downloadState = value)` (lines 197-198).
- `cancelImpl` (lines 352-363), reached from `cancel` (line 182), reads `Running` (353), calls
  `YoutubeDL.destroyProcessById` (355), and if it returned `true` cancels the job (357), removes the notification (359),
  writes `Canceled(action, progress)` (360-361) and returns `true` (363).
- Each map operation is atomic (`SnapshotStateMap.get`, `SnapshotStateMap.kt:76`; `put` through `mutate`, lines 92,
  156-172, with `attemptUpdate` under the global `sync` lock, 174-184). The check at line 295 and the put at line 198
  are separate operations with no lock around them. A `Canceled` written between them is overwritten with `Running`.
  `mutate`'s retry (line 169) re-runs the `put` on the new map with the *same* value, so it does not help; any map with
  atomic `get`/`put` gives the same result.
- The classic trace (`out/verify-logs/FindingDownloaderV2CancelProgressTest.classic.log`) is exactly this: T2 reads
  `Running#1`, builds `Running#2`, re-reads `State#1`, enters `mutate`; T1 runs all of `cancel()` → `true`;
  T2's `attemptUpdate` fails, iteration 2 puts `State#2`; post `state()` = `Running(progress=0.5)`.

**Threads in the app.** youtubedl-android 0.17.3 (sources jar from Maven Central): `YoutubeDL.execute` passes the
callback to `StreamProcessExtractor` (`YoutubeDL.kt:214`), a `Thread` that starts itself (`StreamProcessExtractor.kt:15,
22-24`) and calls the callback directly for every output line (lines 31-36, 46-48). Seal's `DownloadUtil.downloadVideo`
passes `progressCallback` straight to `execute` (`DownloadUtil.kt:799-801`). `cancel` runs on the main thread: the
list's Cancel action (`DownloadPageV2.kt:220`) and the notification's (`NotificationActionReceiver.kt:54`). Nothing
serialises the two threads.

**What the test setup changes (task-specific checks).**
- *Constructor bypass.* `DownloaderV2Impl` has exactly four fields (parsed from
  `out/java-classes/.../DownloaderV2Impl.class`): `appContext`, `scope`, `taskStateMap`, `snapshotFlow`. The test sets
  `taskStateMap` to a fresh `mutableStateMapOf()` (what line 98 does); `appContext`, `scope` and `snapshotFlow` stay
  `null`. Neither the callback nor `cancelImpl` reads them: the lambda class references only `access$getDownloadState`,
  `access$setDownloadState`, `access$getNotificationId`, `access$getViewState` and `NotificationUtil`; `cancelImpl`
  reads only the map, `YoutubeDL`, the job and `NotificationUtil`. The skipped init block (lines 101-122) launches two
  collectors: the backup collector only reads the map, and the scheduler (`doYourWork`, 219-236) starts only
  `Idle`/`ReadyWithInfo` tasks, so it never writes a `Running` or `Canceled` task. Skipping them removes no write on the
  race path.
- *Reflective lambda.* `DownloaderV2Impl$download$1$1` has the fields `this$0: DownloaderV2Impl` and
  `$this_download: Task`; the constant pool of `DownloaderV2Impl$download$1` (the coroutine that `download()` launches)
  references its `<init>(DownloaderV2Impl, Task)` and `DownloadUtil.downloadVideo…(…, Function3, …)`, and the log's
  stack shows `DownloaderV2Impl$download$1$1.invoke(DownloaderV2.kt:295)`. So the test calls the very object
  `download()` passes to youtubedl-android, built with the same two captures. The app's default `-Xlambdas=indy`
  compiles the same body into a synthetic method of `DownloaderV2Impl` instead; the code is the same.
- *Fake `destroyProcessById` = `true`.* Upstream returns `true` exactly when the task's process is registered and
  alive, after killing it and removing it from `idProcessMap` (`YoutubeDL.kt:125-142`). Progress lines come from a live
  process, so `true` is the case under test. When it returns `false`, `cancelImpl` writes nothing and returns `false`:
  no bug, and not the observed `cancel(): true`. The real call is slower (a shell pipeline and `waitFor`,
  lines 145-155); that only delays the `Canceled` write and does not shorten the output thread's window.
  The other fakes (notifications, `Job()` instead of the worker's job) do not touch the map.
- *Compose runtime.* The app uses compose-bom-alpha 2025.03.01 (`gradle/libs.versions.toml:4, 57`), whose
  `androidx.compose.runtime:runtime` is 1.8.0-rc02 (BOM POM from Google Maven). I diffed the `commonMain` sources of
  `runtime-android-1.8.0-rc02-sources.jar` against the kit's `sources/commonMain` (runtime-desktop 1.8.0):
  `SnapshotStateMap.kt`, `Snapshot.kt`, `SnapshotStateList.kt`, `SnapshotState.kt` are identical; the only difference in
  the whole tree is one `expect fun Long.toSnapshotId()` declaration in `SnapshotId.kt`. The platform `synchronized`
  is `kotlin.synchronized` on both (`Synchronization.android.kt` with `SynchronizedObject = Any`;
  `Synchronization.desktop.kt` with a dedicated `SynchronizedObject`). Same `mutate` retry logic, same version line.
- *Checker artefacts (addendum §B1/§B3).* Not a relaxed-memory outcome (classic fails). The static `SealSupport.TASK`
  and `INFO` are immutable data classes; reflection and `Unsafe` are used only in the test constructor, not in the
  parallel part. The real-thread run below needs none of Lincheck.

**Evidence without Lincheck's memory model.**
- `classic` re-run: FAIL, `cancel(): true ‖ progress(50)`, post `state(): Running(progress=0.5)` (8.5 s);
  `sc` FAIL (23.7 s) and `jmm` FAIL (25.4 s), same results table.
- `tests/FindingDownloaderV2CancelProgressRealThreadsTest.kt` (mine, plain JUnit, no Lincheck): 3000 trials, each with
  a fresh downloader holding a `Running` task, one thread calling the real callback for 200 lines and one calling
  `cancel` after a varying spin. Log: `trials=3000 cancelTrue=3000 stuckRunning=2518 stuckRunningWithCancelledJob=2518
  restartThrows=2518`. In 2518 trials `cancel` returned `true` and the task ended `Running`, holding a job that
  `cancel` had cancelled, and `restart` rejects it. (The back-to-back lines make the window wide; on a phone the lines
  are sparser, so the rate says nothing about the app's frequency, only that the interleaving runs on a real JVM.)

**Contract.** There is no KDoc on `cancel`; the contract is evident from the code and the UI:
`cancelImpl` writes `Canceled` exactly when it returns `true` (`DownloaderV2.kt:356-363`); the callback guards its
write with `is Running -> … else -> {}` (lines 295-308) so that a stopped task is left alone; `remove`'s KDoc,
"Noted the caller is responsible for stopping the [task] before removing it" (line 170), presumes that stopping works;
and the UI offers only Cancel for a `Running` task and Delete/Resume only for `Restartable` or `Completed` ones
(`ActionSheet.kt:320-335`, `VideoCardV2.kt:545-548`). `cancel()` returning `true` while the task stays `Running`
violates all of these.

**Consequences (source).** After the overwrite the task is `Running` with a dead process. The worker gets
`CanceledException` (`YoutubeDL.kt:227-229`, the process was removed at line 138) and returns without writing
(`DownloaderV2.kt:337-339`). A second cancel finds no process (`YoutubeDL.kt:126, 142`) and returns `false`. Delete and
Resume are not offered. The task counts as running (lines 152-154), so it holds one of `MAX_CONCURRENCY = 3` slots
(lines 43, 220) and keeps the foreground service started (line 107); `notifyProgress` (line 299) re-posts the ongoing
progress notification with its Cancel action (`NotificationUtil.kt`, `setOngoing(true)`). Only the next app start
repairs it (lines 136-138).

**Severity: high.** The cancel's update is lost (overwritten), and the task and its download slot leak until the app
restarts. Not critical: no data is lost or corrupted, and a single occurrence does not stop the queue.

**Upstream.** Not found. `gh api search/issues` in JunkFood02/Seal for "cancel progress", "cancel running",
"canceled still", "cancel stuck", "cannot cancel", "cancel not working", "progress canceled", "DownloaderV2": none is
about this (#1247 and #180 are about the process not being killed; #2666 is a Compose snapshot read crash). The open
community PR #2654 ("Milestone 1 v2 stabilization") edits `DownloaderV2.kt` but not the callback or `cancelImpl`.
The custom-command callback (lines 410-413) has the same shape; not run.

**Explanation and story.** `explanations/F1.md` checked against the source and the logs and corrected: the real-thread
result in the brief, a paragraph on why the map's retry does not help, the missing Delete/Resume for a `Running` task,
and the `SnapshotStateMap` lines of step 7. `stories/F1.json`: step 6 now cites `SnapshotStateMap.kt:169, 179`;
`--check-story`: 9 steps, 0 problems.

## G1. Reflection inflation breaks `sc` replay (androidutilcode G1)

Not re-run, as briefed. `out/logs/DownloaderV2Test.sc.default-inflation.log` (69.0 s) has four `Check failed` in
`EventStructure.inReplayPhase` and a "has hung" report; `out/logs/DownloaderV2Test.sc.log` (83.2 s, written 5 minutes
later, the agent's call 8 with `-Dsun.reflect.inflationThreshold=2147483647`) has none and reports the F1 outcome.
The `sc` verdict in RESULT.md and findings.json is the latter, i.e. the workaround run. (The log does not record the
JVM flag; the order of the logs and the call list agree.) Here the reflective call is `Constructor.newInstance` in the
test constructor, which `sc`/`jmm` analyse, rather than androidutilcode's `Method.invoke`. The finding test's logs have
no `Check failed`. F1 does not depend on `DownloaderV2Test`.

## G2. `DownloaderV2Test.jmm` TIMEOUT (L26)

`out/logs/DownloaderV2Test.jmm.run2-300.log`: scenario 1 of 8 unfinished at 120 s; every step takes the Compose `sync`
lock and builds a persistent map. Consistent with L26 (open). Not re-run; the custom scenario's `jmm` needs 25 s.

## G3. The agent's retransformation note is wrong

RESULT.md says the one-by-one retry after `Failed to retransform classes in batch …` "logs nothing, so every class was
retransformed". That silence is the okhttp G1 symptom (`repos/okhttp/VERIFY.md`, G1), and it holds here. One
diagnostic run (`out/verify-logs/diag/FindingDownloaderV2CancelProgressTest.classic.log`, `-Dlincheck.logLevel=debug
-Xlog:exceptions=info`): the batch of 3 triggered by the static read in `SnapshotKt.currentSnapshot` (`Snapshot.kt:1235`)
transforms `GlobalSnapshot` and `MutableSnapshot`, and `MutableSnapshot.apply()` fails verification ("Bad local variable
type … Type top (current frame, locals[65])" at bci 3977). After the warning only `MutableSnapshot$Companion` (after
the failing class in the batch) is transformed; `GlobalSnapshot` and `MutableSnapshot` are never transformed again,
and no "Failed to retransform class" follows, because their lazy-transformation requests were consumed by the failed
batch. So these two Compose classes ran uninstrumented in every run (the `sc`/`jmm` batch of 5 fails at the same read).
`MutableSnapshot.apply()` contains a non-local `return` out of the inline `sync { }` (`Snapshot.kt:830, 850`), the
shape of okhttp G2. Effect here: none on a verdict, since every seal run failed or timed out (no pass is claimed), and
F1 is also shown with real threads. Recorded in `verdicts.json` as a known run-3 defect (okhttp G1/G2), not reduced.

## Runs (6 of 10 `hunt-*` calls; no jcstress)

1. `HUNT_KOTLINC_ARGS="-Xskip-metadata-version-check -Xlambdas=class" bin/hunt-compile repos/seal repos/seal/tests/FindingDownloaderV2CancelProgressRealThreadsTest.kt`
2. `HUNT_LOG_DIR=repos/seal/out/verify-logs bin/hunt-run repos/seal FindingDownloaderV2CancelProgressRealThreadsTest realThreads 120` → FAIL (2.9 s)
3. `… FindingDownloaderV2CancelProgressTest classic 120` → FAIL (8.5 s)
4. `… FindingDownloaderV2CancelProgressTest sc 120` → FAIL (23.7 s)
5. `… FindingDownloaderV2CancelProgressTest jmm 120` → FAIL (25.4 s)
6. `HUNT_LOG_DIR=repos/seal/out/verify-logs/diag HUNT_JVM_ARGS="-Dlincheck.logLevel=debug -Xlog:exceptions=info" bin/hunt-run repos/seal FindingDownloaderV2CancelProgressTest classic 120` → FAIL (15.7 s)

Downloaded for reading only (into `upstream/`, deleted afterwards): the five copied Seal files, `DownloadUtil.kt`,
`NotificationActionReceiver.kt`, `NotificationUtil.kt`, `App.kt`, `AppEntry.kt`, `DownloadPageV2.kt`, `ActionSheet.kt`,
`VideoCardV2.kt`, `gradle/libs.versions.toml` at the pinned commit, `DownloaderV2.kt` at `v2.0.0-alpha.5`, the
compose-bom-alpha 2025.03.01 POM and `runtime-android-1.8.0-rc02-sources.jar` (Google Maven), and
`youtubedl-android/library-0.17.3-sources.jar` (Maven Central).
