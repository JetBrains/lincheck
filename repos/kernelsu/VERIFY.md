# tiann/KernelSU — verification (third run)

Verifier of `github:tiann/KernelSU@fdd2012b811825045f757d6dc502707558f140f7` (the manager app's Kotlin code), JDK 17.
Tests compiled with `HUNT_KOTLINC_ARGS="-Xfriend-paths=./repos/kernelsu/lib/local-src.jar"`
(`DownloadManager.markCompleted` is `internal`).
New logs are in `out/verify-logs/`; the scout's logs in `out/logs/` are untouched.

**Commit check.** `fdd2012b` is the tag `v3.3.2`, the newest release (published 2026-12-12).
`main` is at `bc3c423f` (two commits later: #4077 and #4071).
All eight copied files (`DownloadManager.kt`, `RandomAccessFileInterface.kt`, `KsuIO.kt`, `FileInputStreamInterface.kt`,
`FileOutputStreamInterface.kt`, `FileInterface.kt`, `DownloadIntegrity.kt`, `RegistryUrls.kt`) were fetched at both
commits: byte-identical at `fdd2012b` and `bc3c423f`, and identical to the copies in `kotlin-src/`.
The tests therefore cover the newest release and `main` alike.
The compare API lists `WebViewInterface.kt` among the files of #4077 (package queries); its `io()` and `destroy()`
are unchanged, only their line numbers move.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1: two concurrent `enqueue` calls for the same ZIP lose one completion callback (`DownloadManager`) | **REAL-BUG** (BUG-SC, high) | Source lines 79–141, 150–160 re-read; classic re-run FAIL with the scout's trace; fixed copy (line 120 merges) PASS under the same reset; static-state reset ruled out; callers and threads checked in the app; upstream |
| F2: `RandomAccessFileInterface.closeAll` drops a file opened concurrently without closing it | **REAL-BUG** (BUG-SC, high) | Source lines 14–26, 187–203 re-read; classic re-run FAIL with the scout's trace; fixed copy (siblings' `remove(id, raf)` loop) PASS; threads checked; libsu 6.0.0's backends read, so the scout's "open until the process ends" was corrected; upstream |

No tool gap was reported and none was met.

## F1. Two simultaneous requests for the same ZIP: one completion callback never runs

**Verdict: REAL-BUG, BUG-SC, severity high** (an update/notification is lost).

**Source** (`kotlin-src/me/weishu/kernelsu/ui/util/DownloadManager.kt`, identical upstream).
`enqueue` looks for an in-flight download of the same file, target, action, URL and verification (lines 80–86).
When it finds one, it merges its callback, `completionCallbacks.merge(existing.id, onCompleted) { a, b -> ... }`
(line 89), re-reads the state (line 92) and runs or drops the callback only if the download is COMPLETED or FAILED
(lines 93–97); then it returns the shared id (line 99).
Otherwise it takes a new id (line 102), publishes the PENDING download with `_downloads.update { it + (id to state) }`
(line 112), and only then stores its own callback with a plain put, `completionCallbacks[id] = onCompleted` (line 120),
and starts `DownloadService` (line 138).
`markCompleted` sets COMPLETED (lines 151–154), then `completionCallbacks.remove(id)` and posts what it removed
(lines 156–159).
A joiner that runs between lines 112 and 120 merges into an empty entry; the creator's put then replaces it.
The scout's explanation is correct, lines included.

**Contract.** No KDoc. The code states the intent: line 79, "Only share an in-flight download that is verified exactly
like this request.", and lines 90–91, "It may have finished in between; markCompleted / markFailed already drained the
callbacks then, so run (completed) or drop (failed) what was merged afterwards."
A callback merged into a download that then completes is to be run.
The merge and the re-check were added together by commit `f7bfa28d6a` (PR #3880), replacing
`if (existing != null) return existing.id`; the class is a process-wide `object` built on `MutableStateFlow.update`
and `ConcurrentHashMap`, and the app calls `enqueue` from two threads (below).
No usage protocol (`@MainThread`, single caller) restricts it.

**Checker artefacts.** None applies.
It is an interleaving: `classic` fails, so the relaxed-memory shapes of addendum §B1 are irrelevant.
§B3, static state: `DownloadManager` is a Kotlin `object`. `DownloadManagerState` (`tests/KsuSupport.kt`) uses
reflection only to *read* the references of `_downloads` and `completionCallbacks` (`Field.get`), and resets them in
the test constructor through `MutableStateFlow.value = emptyMap()` and `ConcurrentHashMap.clear()`, plus the fakes'
own `clear` methods. It cannot create the failure:
- the failing classic trace starts from `_downloads.getValue(): EmptyMap#1` and `idCounter.incrementAndGet(): 1`;
  the joiner's `merge` finds `tabAt(Array<Node>#1, 1): null` (no leftover callback); the creator's put reads
  `e.val ➜ Lambda#2` (A) and writes `e.val = Lambda#1` (B); `markCompleted`'s `remove(1)` returns `Lambda#1`;
- `FindingDownloadCallbackLostFixedTest` runs the same scenario and options against `DownloadManagerFixed`
  (`tests/FixedDownloadManagerCopy.kt`: the file verbatim, renamed, line 120 changed to the same `merge` as line 89),
  with the identical reflection-based reset: classic PASS, 5000 invocations, none exhausted.
The `Failed to get object field offset for field arg$1/arg$2` warnings concern captured variables of Kotlin lambdas
and appear in the passing contrast too.

**Evidence.** `verify-logs/FindingDownloadCallbackLostTest.classic.log`: FAIL, trace identical to the scout's.
Thread 2 `enqueueB` publishes download 1 and is switched inside `completionCallbacks.put(1, B)`;
thread 1 `enqueueA` finds download 1 PENDING, merges A, re-reads PENDING, returns 1;
thread 2 stores B over A and starts the service; post part: `complete()` → `markCompleted(1, uri)` posts B;
`callbacks()` = `A=0 B=1` (every sequential order gives `A=1 B=1`).
The scout's `sc` and `jmm` logs fail with the mirror image `A=1 B=0`.

**Threads and reach in the app** (read at `fdd2012b`).
`enqueue` has two callers, both through `download()` (`Downloader.kt:18-47`):
the module list's update confirmation, `scope.launch { download(...) }` with `scope = rememberCoroutineScope()`
(`ModuleScreen.kt:51, 122-123`), which reaches `enqueue` on the **main thread** before any suspension;
and the repository page's download confirmation, `launch(Dispatchers.IO) { download(...) }`
(`ModuleRepoScreen.kt:205-223`), on a **`Dispatchers.IO` thread**.
No Android `DownloadManager` or broadcast receiver is involved: completion comes from `DownloadService`'s coroutine on
`Dispatchers.IO` (`DownloadService.kt:80`, `markCompleted` at line 240), which posts the callbacks to the main thread.
Two overlapping `enqueue`s of the same ZIP need the same release confirmed on both screens, or twice, within the few
instructions between lines 112 and 120 (for registry ZIPs plus `RegistryUrls.isAllowedReleaseDownloadUrl`, line 114).
Each path goes through a confirmation dialog, only one screen is shown at a time, and the repository page disables its
button while downloading (`ModuleRepoMaterial.kt:865`, `ModuleRepoMiuix.kt:874`).
So the current UI practically never produces the overlap: a latent defect of the shared registry, low reach.

**Effect.** The screen does not wait forever: `download()` waits for COMPLETED or FAILED in the state flow, not for
the callback (`Downloader.kt:37-43`), so the losing coroutine returns normally and nothing reports an error.
What is lost is the screen's reaction: on the module list, the navigation to the flash screen
(`ModuleScreen.kt:134-139`); on the repository page, `handle.setDownloaded(uri)`, i.e. the Install button
(`ModuleRepoScreen.kt:211-213`).
`DownloadService` still posts its completion notification with an Install action (`DownloadService.kt:243-246,
377-385`), and the user can start the download again.
Severity by the rubric: a notification is lost → **high**.

**Upstream.** Not found: no issue or PR for `completionCallbacks`, `DownloadManager` or a lost download callback
(GitHub search, GET). The open PR #3643 (cancelled downloads) rewrites `markCompleted`/`markFailed` but not `enqueue`.
Present in v3.3.2 and on `main`.

**Explanation and story.** `explanations/F1.md` checked line by line against the source and the classic log; added
the two callers' threads (`ModuleScreen.kt:122-123`, `ModuleRepoScreen.kt:207-208`), the completion notification,
and the fixed-copy contrast. `stories/F1.json` matches the classic trace; `--check-story`: 8 steps, 0 problems.

## F2. `RandomAccessFileInterface.closeAll` drops a concurrently opened file without closing it

**Verdict: REAL-BUG, BUG-SC, severity high** (resources leak).

**Source** (`kotlin-src/me/weishu/kernelsu/ui/webui/file/RandomAccessFileInterface.kt`, identical upstream).
`open` checks `openFiles.size >= MAX_OPEN_FILES` (line 18), opens `SuRandomAccessFile.open(path, mode)` (line 22),
makes a UUID (line 23), registers it with `openFiles[id] = raf` (line 24) and returns the id (line 25).
`closeAll` closes what `openFiles.forEach` visits (lines 197–201) and then calls `openFiles.clear()` (line 202).
A registration between the walk and `clear()` is removed without being closed; `close(id)` then returns `false`
(line 189).
The siblings from the same commit (`bb5f9faaa8`, PR #3732) take one entry at a time and close only what their own
`remove(id, value)` removed (`FileInputStreamInterface.kt:63-75`, `FileOutputStreamInterface.kt:59-71`).
The scout's explanation is correct, lines included.

**Contract.** No KDoc on `RandomAccessFileInterface` or `KsuIO`.
The class is a `@JavascriptInterface` object, and Android's `WebView.addJavascriptInterface` documentation says:
"JavaScript interacts with Java object on a private, background thread of this WebView. Care is therefore required
to maintain thread safety."
(https://developer.android.com/reference/android/webkit/WebView#addJavascriptInterface(java.lang.Object,%20java.lang.String),
fetched and checked).
The class itself uses a `ConcurrentHashMap` and a monitor per file, and the evident contract of `closeAll`, closing
what it takes out of the registry, is exactly what its two siblings implement.

**Checker artefacts.** None applies: `classic` fails, and the failure is two whole Kotlin calls interleaved at one
point. The map is per instance (fresh per invocation); the static `FakeSuFiles` record is reset in the constructor,
and the trace shows `size ➜ 0` before the `add` of `Fake#1`.
`FindingRafCloseAllLeakFixedTest` runs the same scenario against `RandomAccessFileInterfaceFixed`
(`tests/FixedRandomAccessFileInterfaceCopy.kt`: the file verbatim, renamed, `closeAll` replaced by the siblings'
`remove(id, raf)` loop): classic PASS, 3000 invocations, none exhausted.
(That loop walks the table inside `entries.firstOrNull()`, where the classic checker forces a switch every 10
iterations, `GUIDE-RUN3.md` §6; the contrast is supporting evidence only.)

**Evidence.** `verify-logs/FindingRafCloseAllLeakTest.classic.log`: FAIL, trace identical to the scout's.
Thread 2's `forEach` reads `m.table ➜ null` (empty map) and enters `clear()`; switch;
thread 1's `open()` reads `size(): 0`, opens `Fake#1` and puts it in bin 6; thread 2's `clear()` reads the table and
removes the node; `leaked()` (`closeAll()` again, then count the unclosed fakes) = **1** instead of 0.
The scout's `sc` and `jmm` logs fail with the same results.

**Threads and reach in the app** (read at `fdd2012b`).
`closeAll` runs on the **main thread** when the WebUI composable leaves: `DisposableEffect { onDispose {
webUIState.dispose(activity) } }` (`WebUIActivity.kt:89-91`) → `webViewInterface?.destroy()` (`WebUIState.kt:80`) →
`KsuIO.destroy()` (`WebViewInterface.kt:295-297`) → `randomAccessFile.closeAll()` (`KsuIO.kt:43-47`).
`open` runs on the WebView's **JavaBridge background thread**: the page calls `ksu.io()` (`WebViewInterface.kt:290`)
→ `KsuIO.RandomAccessFile()` (`KsuIO.kt:33`) → `open`.
The WebView is destroyed only after `closeAll` (`WebUIState.kt:82-85`), so a page's script can still call `open`;
and `KsuIO` is one process-wide object shared by every module WebUI, which open as separate documents
(`AndroidManifest.xml`, `documentLaunchMode="intoExisting"`).
Reach: an `open` must land within the microseconds of one `closeAll` at WebUI dispose: low.

**Effect, corrected.** The scout wrote that the dropped root file handle "stays open until the manager app's process
ends". libsu 6.0.0 (the version KernelSU builds with) says otherwise:
`SuRandomAccessFile.open(String path, mode)` is `open(new File(path), mode)`, which returns a `RAFWrapper` around a
`java.io.RandomAccessFile` when the app process can open the file, and falls back to `ShellIO` only on
`FileNotFoundException` (`io/.../io/SuRandomAccessFile.java:58-76`, `internal/RAFWrapper.java:35, 93-94`).
`ShellIO` runs every access through shell commands and its `close()` is `/* We don't actually hold resources */`
(`internal/ShellIO.java:282`).
So for root-only files, such as the test's `/data/adb/modules/...` path (cosmetic: the fake ignores it), nothing leaks.
For files the app can open itself, the descriptor of the dropped `RandomAccessFile` stays open until the garbage
collector finalizes it: Android's `RandomAccessFile.finalize()` calls `guard.warnIfOpen()` and `close()`
(libcore `ojluni/src/main/java/java/io/RandomAccessFile.java:1252-1262`).
Writes are not lost (`RandomAccessFile` and `ShellIO` do not buffer).
Severity by the rubric for the effect the reproducer shows, a handle that the registry dropped and nobody closes:
resources leak → **high**; the lead may weigh that the leak is bounded by garbage collection and absent for root-only
files.

**Upstream.** Not found: no issue or PR mentions `RandomAccessFileInterface`, `KsuIO`, `closeAll` or `RandomAccessFile`
(GitHub search, GET); no review comment of PR #3732 (merged 2026-10-30) discusses it. Present in v3.3.2 and on `main`.

**Explanation and story.** `explanations/F2.md`: line numbers re-checked; the brief no longer says "with root rights";
the code sample uses `path` instead of the root-only test path; the paragraph on the leaked handle was rewritten from
libsu's sources (see above); added the Android threading sentence and the fixed-copy contrast.
`stories/F2.json`: the step `close(id1) → false` was not in the log and is now part of the outcome text; the id is the
log's `cefd9bbb…`; the final step is the test's `leaked() = 1`. `--check-story`: 5 steps, 0 problems.

## Runs (5 `hunt-*` calls of 10)

| # | Call | Result |
|---|---|---|
| 1 | `HUNT_KOTLINC_ARGS=-Xfriend-paths=… bin/hunt-compile repos/kernelsu` | compiled 10 files (the scout's six tests and support plus the four new files) |
| 2 | `hunt-run FindingDownloadCallbackLostTest classic 120` | FAIL, `A=0 B=1`, 8.7 s (`verify-logs/FindingDownloadCallbackLostTest.classic.log`) |
| 3 | `hunt-run FindingRafCloseAllLeakTest classic 120` | FAIL, `leaked() = 1`, 5.8 s (`verify-logs/FindingRafCloseAllLeakTest.classic.log`) |
| 4 | `hunt-run FindingDownloadCallbackLostFixedTest classic 120` | PASS, 5000 invocations, not exhausted, 94.9 s |
| 5 | `hunt-run FindingRafCloseAllLeakFixedTest classic 120` | PASS, 3000 invocations, not exhausted, 44.9 s |

All with `HUNT_LOG_DIR=repos/kernelsu/out/verify-logs`. No log contains `VerifyError` or `Failed to retransform`.
The `sc`/`jmm` methods of the new contrast tests were not run.
New files: `tests/FixedDownloadManagerCopy.kt`, `tests/FixedRandomAccessFileInterfaceCopy.kt`,
`tests/FindingDownloadCallbackLostFixedTest.kt`, `tests/FindingRafCloseAllLeakFixedTest.kt`.
The upstream and libsu files read for this pass were fetched into `upstream/`, which was deleted at the end.
