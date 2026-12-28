# tiann/KernelSU — github:tiann/KernelSU@fdd2012b811825045f757d6dc502707558f140f7 (the manager app's JVM code)

JDK 17. KernelSU publishes no JVM artifact: the manager app is built from source, so the tested files are copied
unmodified from the commit pinned in the brief into `kotlin-src/` and compiled with `hunt-javac`, together with the
stubs and fakes listed under Notes. `main` moved two commits past the brief's commit on 2026-12-12
(`bc3c423f98`); neither commit touches a tested file (GitHub compare API), so both findings are present on `main`.
No Maven artifact was fetched: kotlinx-coroutines-core 1.7.3 and kotlin-stdlib 2.2.0 come from the Lincheck classpath.
KernelSU builds with Kotlin 2.5.0, kotlinx-coroutines 1.11.0 and libsu 6.0.0 (`manager/gradle/libs.versions.toml`).
The tests are compiled with `HUNT_KOTLINC_ARGS="-Xfriend-paths=<repo>/lib/local-src.jar"`, because they call
`DownloadManager.markCompleted`, which is `internal`, the way `DownloadService` does.
10 `hunt-*` calls were used: `hunt-javac`, two compiles, six `hunt-run-class` and one diagnostic `hunt-run`.

## Scope
KernelSU is mostly kernel C code and the Rust daemon `ksud` (out of scope). Its JVM code is the manager app: 281
Kotlin/Java files (`upstream-files.txt`), of which 266 are production code in `manager/app/src/main` and the rest
are unit and instrumentation tests. Most of the production code is Jetpack Compose UI.
The survey grep of `GUIDE-RUN3.md` §2 matched 23 production files. A second grep looked for `by lazy`,
`@Synchronized`, threads, executors, `runBlocking`, `GlobalScope`, `CoroutineScope(`, `SupervisorJob` and
`Handler.post`. The concurrency in the app is mostly delegation: kotlinx.coroutines (`Mutex`, `Semaphore`,
`MutableStateFlow`, scopes on `Dispatchers.IO`), JDK `ConcurrentHashMap`/atomics, Kotlin `lazy`, or confinement to
the main thread. The classes with their own coordination are registries keyed by ids, a request coalescer, two
single-flight loaders and a lock-protected extraction registry (inventory below).
Three of them can be built without an Android runtime and were tested, as `GUIDE-RUN3.md` §2.4 asks, at the class
level with fakes:

- `DownloadManager` (ui/util/DownloadManager.kt): the process-wide registry behind every module download
  (`download()`, Downloader.kt:18-47). `enqueue()` shares an in-flight download of the same file and URL and merges
  the caller's completion callback into it (lines 79-100), or registers a new download, stores the callback and starts
  `DownloadService` (lines 102-138). `markCompleted()` publishes the result and posts the callbacks to the main thread
  (lines 150-160). Tested with a fake main looper and a fake `ContextCompat` that records the started service intents;
  the test plays `DownloadService` and completes exactly the downloads it was started for.
- `RandomAccessFileInterface` (ui/webui/file/RandomAccessFileInterface.kt): the WebUI's registry of open
  random-access files, which module web pages reach through `ksu.io().RandomAccessFile()` (WebViewInterface.kt:290,
  KsuIO.kt:33). A `ConcurrentHashMap` from a random id to the file, `synchronized(raf)` around every file access,
  and `closeAll()` when the WebUI is disposed.
- `FileInputStreamInterface` (ui/webui/file/FileInputStreamInterface.kt), the same kind of registry for input
  streams, kept in the static map `KsuIO.openInputStreams`. It was written in the same commit (`bb5f9faaa8`) as
  `RandomAccessFileInterface`, but its `closeAll()` removes and closes one entry at a time instead of clearing the map.
  Tested as the contrast to the first finding. libsu's `SuRandomAccessFile` and `SuFileInputStream` are fakes that
  only record whether a handle was closed.

Left out, with the reasons in the inventory: `RegistryClient` (every operation parses JSON with kotlinx.serialization
and regexes through the final class `RegistryParser`, too heavy for the checkers), `ScriptRepository` and
`BlobDownloadHandler` (temporary files in every operation, which Lincheck refuses), `RepoIconLoader` (in a Compose
UI file), `SuperUserViewModel.loadApps` (a static scope on `Dispatchers.IO`), `FileOutputStreamInterface` (its
`open()` builds a `java.io.File`), and the Android-bound classes. The repository holds no vendored copy of a
structure from the earlier runs (JCTools, Agrona, Disruptor, ConcurrentLinkedHashMap).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `me.weishu.kernelsu.ui.util.DownloadManager` | registry | `MutableStateFlow.update` (CAS) of an immutable map of downloads; `ConcurrentHashMap` of completion callbacks, joined with `merge`; `AtomicInteger` ids; check-then-act between the in-flight lookup and the registration (DownloadManager.kt:41-46, 79-140) | `tests/DownloadManagerTest.kt`, `tests/FindingDownloadCallbackLostTest.kt` |
| `me.weishu.kernelsu.ui.webui.file.RandomAccessFileInterface` | registry | `ConcurrentHashMap` id → file, `synchronized(raf)` per access, `closeAll()` = `forEach { close }` then `clear()` (lines 14, 17-26, 187-203); size check-then-act against `MAX_OPEN_FILES` | `tests/RandomAccessFileInterfaceTest.kt`, `tests/FindingRafCloseAllLeakTest.kt` |
| `me.weishu.kernelsu.ui.webui.file.FileInputStreamInterface` (+ `ManagedInputStream`) | registry | static `ConcurrentHashMap` `KsuIO.openInputStreams`; `closeAll()` loops `entries.firstOrNull()` → `remove(id, stream)` → `close()` (lines 63-75); `@Synchronized` stream methods (lines 86-104) | `tests/FileInputStreamInterfaceTest.kt` |
| `me.weishu.kernelsu.ui.webui.file.FileOutputStreamInterface` | registry | the same `remove(id, bos)` loop over `KsuIO.openOutputStreams` (lines 59-71), `synchronized(bos)` per write | no: `open()` builds a `java.io.File` (`SuFile`, line 17), and Lincheck answers `java.io.FileSystem` calls with "File operations are not supported"; its `closeAll` is the loop tested in `FileInputStreamInterface` |
| `me.weishu.kernelsu.ui.webui.file.KsuIO` | registry | Kotlin `object` with two static `ConcurrentHashMap`s and one instance of each interface (lines 9-18); `canOpenStream()` size check-then-act against 50 (lines 39-41); `destroy()` closes every stream of every WebUI (lines 43-47) | through `FileInputStreamInterfaceTest`; the limit is a soft cap that concurrent opens can pass by one per opener |
| `me.weishu.kernelsu.ui.webui.BlobDownloadHandler` | registry | static `ConcurrentHashMap` of pending blob downloads, `synchronized(download)` around writes and completion, `@Volatile completed`, `@Volatile lastCleanupTime` check-then-act (lines 26-37, 40-91) | no: every operation creates, writes or deletes a temporary file (`File.createTempFile`, `FileInputStream`); `completed` is set under the monitor and read volatile |
| `me.weishu.kernelsu.data.registry.RegistryClient` | cache | kotlinx `Mutex` around catalog fetches, `@Volatile current`; the process shares one client (ModuleRepoRepositoryImpl.kt:47-54) | no: each operation runs kotlinx.serialization JSON parsing and regex validation through `RegistryParser`, a final class that cannot be faked (RegistryParser.kt:31); by reading, `current` is written only under the mutex, while detail and README cache writes (`writeDetail`, lines 134, 146, 166) are not, so a slow load of an older build could overwrite a newer cached detail, and the offline fallback (line 176) would then refuse it; not verified |
| `me.weishu.kernelsu.data.registry.FileRegistryCache` | cache | unique temp file, `fd.sync()`, `renameTo` (lines 22-37) | no: atomicity comes from the file system, not from shared memory |
| `me.weishu.kernelsu.data.script.ScriptRepository` | registry | `synchronized(extractions)` over a `HashMap` of extractions and a `HashSet` of early releases, kotlinx `Mutex` serialising preparations, deletions on a `Dispatchers.IO` scope (ScriptRepository.kt:65-74, 107-159, 193-198) | no: every path copies, extracts and deletes files and needs `ksuApp`; by reading, all map accesses are under one monitor; the only gap seen is an early-release token left in `released` when `release()` comes after a failed `prepare()` (a few bytes per failed preparation) |
| `me.weishu.kernelsu.ui.viewmodel.SuperUserViewModel` (companion `loadApps`) | lazy init | `synchronized(appsLock)` check of `appListScan?.isActive`, else `scanScope.async` (single flight); `synchronized(groupedAppsLock)` (SuperUserViewModel.kt:92-128) | no: `scanScope` is a static scope on `Dispatchers.IO` that cannot be replaced; AndroidX `ViewModel`, `PackageManager` |
| `me.weishu.kernelsu.ui.screen.modulerepo.RepoIconLoader` | cache | single flight: `synchronized(inFlight)` over a `HashMap` of `CoroutineStart.LAZY` requests with waiter counts, cancelled by the last waiter; file-level static `LruCache` (ModuleRepoScreen.kt:285-322) | no: it lives in a Compose UI file that cannot be compiled without the Compose compiler and runtime; by reading, every access to `inFlight` and `waiters` is under the monitor |
| `me.weishu.kernelsu.ui.util.AppIconCache` | lazy init | `@Volatile` + `synchronized(this)` double-checked locking of `cachedMainUserId`; copy-on-write `@Volatile` set under the monitor; kotlinx `Semaphore(4)` (AppIconCache.kt:37-93, 144-175) | no: Android `UserManager`, `Bitmap`, `LruCache`, HiddenApiBypass; textbook double-checked locking on a volatile field |
| `me.weishu.kernelsu.ui.util.DownloadService` | registry | `ConcurrentHashMap`s of active jobs and calls, `invokeOnCompletion` (DownloadService.kt:78-80, 266-278) | no: Android `Service`, OkHttp, MediaStore, notifications |
| `me.weishu.kernelsu.ui.viewmodel.ScriptRunViewModel` | other | `@Volatile owner` token, `synchronized(logContent)` around a `StringBuilder` (ScriptRunViewModel.kt:37-44, 53, 122-125) | no: AndroidX `ViewModel`; the token is compared on the main thread |
| `me.weishu.kernelsu.ui.viewmodel.ModuleViewModel`, `ModuleRepoViewModel` | other | kotlinx `Mutex` around list publication into a `MutableStateFlow` | no: AndroidX `ViewModel`s, delegation to kotlinx.coroutines |
| `me.weishu.kernelsu.ui.util.UidGroupUtils` (`ownerNameCache`) | cache | get-then-put on a `ConcurrentHashMap` (UidGroupUtils.kt:33-57) | no: a race only computes the same name twice; Android `PackageManager` |
| `me.weishu.kernelsu.ui.util.PinyinUtil` | lazy init | `by lazy` + `@Synchronized` (PinyinUtil.kt:7-13) | no: delegation to `kotlin.Lazy` and a monitor; Android ICU |
| `me.weishu.kernelsu.ui.webui.MonetColorsProvider` | other | one `AtomicReference<String?>` set from Compose effects (MonetColorsProvider.kt:21-25) | no: a single JDK atomic |
| `me.weishu.kernelsu.ui.webui.WebViewInterface` (`exec` with callbacks) | future | `CompletableFuture.supplyAsync { future.get() }` + `webView.post` (WebViewInterface.kt:148-179) | no: libsu shell jobs, `WebView`, the common pool |
| `me.weishu.kernelsu.ui.webui.WebUIState` | other | `@Volatile currentInsets`, Compose state, `dispose()` (WebUIState.kt:26-91) | no: main-thread UI state |

## Results
Checker timeout 120 s unless stated. `hunt-run-class` runs `jmm` first, `sc` only if `jmm` fails, and `classic`
only if `sc` fails as well. All scenarios have two threads.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| DownloadManagerTest | me.weishu.kernelsu.ui.util.DownloadManager | enqueueA / enqueueB (same file and URL, own callback), complete (the service finishes the started downloads), callbacks (main thread); custom "join while it finishes" scenario + 2 random scenarios, 150 invocations each | PASS (450 invocations, none exhausted) | TIMEOUT in scenario 1; with 300 s (`hunt-run`): scenario 1 passed, TIMEOUT in scenario 2 | TIMEOUT in scenario 1 | NO-FINDING on the paths it reached (the lost callback needs two enqueues of a new download, see F1). A first configuration with 6 random scenarios × 1000 invocations timed out under all three (`out/logs/first-config/`) |
| FindingDownloadCallbackLostTest | me.weishu.kernelsu.ui.util.DownloadManager | enqueueA ‖ enqueueB; post: complete, callbacks | FAIL | FAIL | FAIL | BUG-SC (F1) |
| RandomAccessFileInterfaceTest | me.weishu.kernelsu.ui.webui.file.RandomAccessFileInterface | open ‖ closeAll, open ‖ closeAll after an open, open; open ‖ closeAll; post: leaked (closeAll, then count unclosed files) | FAIL | FAIL | FAIL | BUG-SC (F2); every checker stops in scenario 1 |
| FindingRafCloseAllLeakTest | me.weishu.kernelsu.ui.webui.file.RandomAccessFileInterface | open ‖ closeAll; post: leaked | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FileInputStreamInterfaceTest | me.weishu.kernelsu.ui.webui.file.FileInputStreamInterface (+ KsuIO) | the three scenarios of RandomAccessFileInterfaceTest, 500 invocations each | PASS (1500 invocations, none exhausted) | TIMEOUT in scenario 2 (scenario 1 passed) | TIMEOUT in scenario 2 (scenario 1 passed) | NO-FINDING |

## Findings

### F1. Two screens download the same module ZIP at once: the download completes, but one screen's completion callback never runs — BUG-SC
- Test: `tests/FindingDownloadCallbackLostTest.kt`. Logs: `out/logs/FindingDownloadCallbackLostTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results. Every order of the two whole `enqueue` calls gives `A=1 B=1`: the first registers the
  download, the second joins it, and the completion runs both callbacks.

  | Thread 1 | Thread 2 |
  |---|---|
  | enqueueA(): void | enqueueB(): void |
  | *after:* complete(): void | |
  | *after:* callbacks(): A=0 B=1 | |

  `classic` reports `A=0 B=1`; `sc` and `jmm` report the mirror image, `A=1 B=0`.
- Explanation (classic trace): thread 2's `enqueue` finds no download in flight (DownloadManager.kt:80-86), takes id 1
  (line 102) and publishes the PENDING download (line 112: `_downloads.update { it + (id to state) }`). It is switched
  out inside `completionCallbacks[id] = onCompleted` (line 120), before the store. Thread 1's `enqueue` now finds
  download 1 in flight (lines 80-86) and merges its callback into the map (line 89: `merge(existing.id, onCompleted)`;
  there is no entry yet, so the map holds A). It reads the state again (line 92), sees PENDING, and returns id 1
  (line 99). Thread 2 resumes, and its store at line 120 replaces A with B: the `put` returns A as the old value in the
  trace. `markCompleted(1, uri)` then removes and posts only B (lines 156-159). The two maps are each thread-safe, but
  publishing the download (line 112) and storing its first callback (line 120) are two separate steps: the
  re-check at lines 90-97 covers a download that completes in between, not one whose creator has not stored its
  callback yet. No access mode is involved; this is an interleaving.
- Impact: `download()` waits for the terminal state in the flow, not for the callback (Downloader.kt:37-43), so the
  losing screen's coroutine returns normally and nothing reports an error. The callback it lost is the screen's
  reaction to the finished download: on the module list, opening the flash screen for the update
  (ModuleScreen.kt:134-139); on the module repository page, `handle.setDownloaded(uri)`, which shows the Install button
  and remembers the verified ZIP (ModuleRepoScreen.kt:211-213, 181-183). The callers run `enqueue` on the main thread
  (ModuleScreen.kt:122, `rememberCoroutineScope`) and on `Dispatchers.IO` (ModuleRepoScreen.kt:207), so two
  screens downloading the same release can overlap. The window is the few instructions between lines 112 and 120.
- Contract: no KDoc. The code states the intent: line 79, "Only share an in-flight download that is verified exactly
  like this request.", and lines 90-91, "It may have finished in between; markCompleted / markFailed already drained
  the callbacks then, so run (completed) or drop (failed) what was merged afterwards." A merged callback of a download
  that completes is to be run. Before commit `f7bfa28d6a` (2026-10-11) a second caller's callback was always dropped
  (`if (existing != null) return existing.id`); that commit added the merge and the re-check, so concurrent callers
  are expected. Confidence on the contract: high.
- Hardware: not needed; an interleaving under sequential consistency.
- Upstream: not found. No issue or pull request mentions `completionCallbacks` or a lost download callback; the open
  pull request #3643 (cancelled downloads) changes `markCompleted`/`markFailed` but not this path. Present on `main`.
- Confidence: high that the interleaving is real (all three checkers, and the classic trace walks through the
  lines above). Low practical impact: two downloads of the same file must start within microseconds of each other.
  A fix: store the callback before the download becomes visible (put `completionCallbacks[id]` before line 112), or
  `merge` it at line 120 instead of overwriting.

### F2. A file that a WebUI page opens while the WebUI closes is dropped from the registry without being closed — BUG-SC
- Test: `tests/FindingRafCloseAllLeakTest.kt`. Logs: `out/logs/FindingRafCloseAllLeakTest.{classic,sc,jmm}.log`;
  `RandomAccessFileInterfaceTest` fails the same way in its first scenario. Plain-language write-up:
  `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (the same under all three checkers). In every order of the two whole calls the file ends
  closed or registered, and the final `closeAll` of `leaked()` closes a registered one, so `leaked()` returns 0.

  | Thread 1 | Thread 2 |
  |---|---|
  | open(): true | closeAll(): void |
  | *after:* leaked(): 1 | |

  `open()` is `open("/data/adb/modules/m/state.bin", "rw")` and returns whether the page got an id. `leaked()` calls
  `closeAll()` once more and counts the fake files that were opened and never closed.
- Explanation: `closeAll()` closes the files it iterates over (RandomAccessFileInterface.kt:197-201:
  `openFiles.forEach { (id, raf) -> ... raf.close() }`) and then empties the map (line 202: `openFiles.clear()`).
  `open()` registers a new file with `openFiles[id] = raf` (line 24) and returns the id (line 25). When the
  registration lands after the iteration has passed and before `clear()` removes it, the file is neither closed nor
  registered. In the `sc` trace the whole `open()` runs between `forEach` and `clear()`; in the `classic` trace it
  runs while `clear()` is sweeping the map, in a bin that `clear()` has not reached yet. The `jmm` report prints
  `open()` first, but its `forEach` reads the map without the new entry, which is the `sc` execution again (the reads
  are not ordered after the `put`). No relaxed behaviour is needed. The page then holds
  an id that `close(id)` rejects (line 189 returns `false`), and no later `closeAll` sees the file. The two siblings
  from the same commit avoid this: `FileInputStreamInterface.closeAll` and `FileOutputStreamInterface.closeAll` take
  one entry at a time and close only what their own `remove(id, stream)` removed (FileInputStreamInterface.kt:63-75,
  FileOutputStreamInterface.kt:59-71), and `FileInputStreamInterfaceTest` passes `classic` with the same scenarios.
- Impact: `closeAll` runs on the main thread when the WebUI is disposed (WebUIActivity.kt:89-91 →
  WebUIState.dispose → `webViewInterface?.destroy()` at WebUIState.kt:80 → `KsuIO.destroy()`, WebViewInterface.kt:295-297,
  KsuIO.kt:43-47). The WebView is destroyed only afterwards (WebUIState.kt:82-85), so the page can still call into
  `ksu.io()` from the WebView's JavaBridge thread. `KsuIO` is one object for the whole process, and WebUIs open as
  separate documents (`documentLaunchMode="intoExisting"`, AndroidManifest.xml:74-81), so the opener can also be another
  module's page. The leaked object is an `SuRandomAccessFile`, a file opened through libsu with root rights; it stays
  open until the manager's process ends.
- Contract: no KDoc on `RandomAccessFileInterface` or `KsuIO`. The evident contract of `closeAll` is that every file
  it takes out of the registry is closed, and the class makes concurrent use explicit: a `ConcurrentHashMap` and a lock
  per file. The two sibling interfaces of the same commit implement exactly that. Confidence on the contract: medium.
- Hardware: not needed; an interleaving under sequential consistency.
- Upstream: not found (no issue or pull request mentions `RandomAccessFileInterface`, `KsuIO` or `closeAll`; the review
  comments of pull request #3732, which added the interfaces, do not discuss it). Present on `main`.
- Confidence: high for the interleaving (all three checkers). Low practical impact: a page must open a file during
  the short window of `closeAll`, and the cost is one root file handle until the process ends. A fix: the
  `remove(id, raf)` loop of the siblings, or `openFiles.remove(id)?.let { close }` per key instead of `clear()`.

## Tool gaps and limitations met
- No new tool gap. No log contains `VerifyError` or `Failed to retransform classes`.
- `sc`/`jmm` are slow on `DownloadManager` (known, L26, partly fixed). One execution of the finding test has about
  800 events (`MutableStateFlow.update`, which takes `StateFlowImpl`'s monitor and copies the map; the callback map;
  the intent's extras). Under `jmm` the custom scenario of `DownloadManagerTest` (1 + 2 + 2 operations) did not finish
  150 executions in 120 s; under `sc` it passed within the 300 s diagnostic run, which then timed out in a random
  scenario of 6 operations. `FileInputStreamInterfaceTest` passed its first scenario under `sc` and `jmm` and timed out
  in the second. The finding tests are not affected: all three checkers report the failure within 62 s.
- Recurring warnings, without effect on the results: `Failed to get object field offset for field arg$1/arg$2`
  (captured variables of Kotlin lambdas), `Irreducible CFG detected for kotlinx.coroutines.flow.StateFlowImpl::collect`
  (never called in the tests).
- `classic` passes are bounded: 450 (`DownloadManagerTest`) and 1500 (`FileInputStreamInterfaceTest`) invocations,
  no scenario exhausted. `FileInputStreamInterface.closeAll` walks the map's bins inside `entries.firstOrNull()`, a
  loop that the classic checker interrupts every 10 iterations (`GUIDE-RUN3.md` §6). Its NO-FINDING rests on the code
  as much as on the run: a stream leaves the map only through `remove(id, stream)` in `closeAll` or `remove(id)` in
  `close(id)`, and both close what they removed.

## Notes
- Stubs and fakes (the tested files are unmodified). In `kotlin-src/`:
  - `DownloadServiceStub.kt`: `enum class DownloadCompletionAction` and the intent constants of `DownloadService`,
    copied verbatim (DownloadService.kt:42-45, 53-72). The service class itself is not compiled.
  - `RegistryExceptionsStub.kt`: `RegistryException` and `RegistryFormatException`, copied verbatim from
    RegistryParser.kt:11-14 (the rest of that file needs kotlinx.serialization). `RegistryUrls` is compiled but never
    runs: the tests enqueue without an `ExpectedFile`, so `enqueue` skips the URL check (line 114).

  In `java-src/`: `android.content.{Context, Intent}`, `android.net.Uri`, `android.os.{Handler, Looper}`,
  `androidx.core.content.ContextCompat`, `android.util.{Base64, Log}`, `android.webkit.JavascriptInterface`,
  `org.json.JSONArray`, and libsu 6.0.0's `com.topjohnwu.superuser.io.{SuFile, SuFileInputStream, SuFileOutputStream,
  SuRandomAccessFile}` plus `FakeSuFiles` (the record of fake handles). Behaviour the tests depend on:
  - `Handler.post` queues the runnable on the fake main `Looper`; the test's `callbacks()` runs the queue, as
    Android's main thread runs its messages.
  - `ContextCompat.startForegroundService` records the intent instead of starting `DownloadService`; the test's
    `complete()` calls `markCompleted` for exactly the recorded download ids, as the service learns about a download
    only from its intent (DownloadService.kt:96, 240). Completing downloads whose intent was not started yet would be
    a wrong test: the callback is stored before the intent is sent (lines 120 and 138).
  - `Intent` keeps its extras, so the test reads the id back with `getIntExtra`.
  - `SuRandomAccessFile.open` and `SuFileInputStream.open` hand out fakes that remember `close()`; reads after close
    throw `IOException`, like a closed file.

  Everything else is never executed.
- `DownloadManager` is a Kotlin `object`, so its maps are static fields. `DownloadManagerState.reset()`
  (`tests/KsuSupport.kt`) empties them in every test constructor, before Lincheck starts the invocation: it reaches the
  private `_downloads` and `completionCallbacks` by reflection and resets them through `MutableStateFlow.value` and
  `ConcurrentHashMap.clear()`. A one-time warm-up allocates the tables of the static collections first, so that every
  invocation starts from the same layout (L20). The same warm-up exists for `KsuIO`'s maps (`KsuIOWarmUp`).
  `RandomAccessFileInterface` keeps its map in the instance; each invocation gets a fresh one.
- Seen while reading, not tested: `KsuIO.destroy()` closes the files and streams of every WebUI in the process, not
  only those of the WebUI being disposed, although several module WebUIs can be open at once (separate documents). A
  page of a second WebUI loses its open handles when the first one closes. This is a scoping issue of the design, not a
  race.
- Extra logs: `out/logs/first-config/` (the first `DownloadManagerTest` configuration, TIMEOUT under all three),
  `out/logs/timeout-120s/` (the 120 s `sc` and `jmm` logs of the second configuration; `out/logs/DownloadManagerTest.sc.log`
  is the 300 s diagnostic run).
- `upstream/` (the sparse clone) was deleted at the end; `upstream-files.txt` lists the JVM files of the commit.
- `java-src` stubs and test comments were not edited after the runs.
