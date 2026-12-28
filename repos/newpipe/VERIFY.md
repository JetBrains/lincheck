# Verification — TeamNewPipe/NewPipe @ a3e8fdeb0857f5854963a9ece9c3f099d78fc088

Verifier's re-check of the testing agent's one candidate (`RESULT.md`, `findings.json`).
JDK 17. 6 `hunt-*` calls of 10 (2 compiles, 4 runs), no `hunt-jcstress`, no herd (the candidate is a plain interleaving).
The tested file `java-src/org/schabi/newpipe/player/seekbarpreview/SeekbarPreviewThumbnailHolder.java` was downloaded
again from `raw.githubusercontent.com` and compared with `diff`: it is identical to the pinned commit, to the heads of
`dev` and `refactor`, and to the newest release `v0.29.3`. Its last change is `18d6ba3503` (2026-06-11, a crash fix).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 overlapping seekbar-preview resets leave the previous video's frame, or no frame, in the preview (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 37-148, 227-245 against upstream; the caller (`VideoPlayerUi.java:151-152, 597, 1083`, `Player.java:1385-1413, 1920-1935`); all six stubs and the `VarHandle`/`MethodHandle` emulation of `resetFrom`; classic re-run FAIL (both outcomes, traces read step by step); sc re-run FAIL; a new real-thread test that calls the unmodified `resetFrom` (FAIL: "none" in 244 of 10000 runs); upstream issues, PRs, release |

No tool gaps were reported, and none were met (`"tool_gaps": []`).

## Stubs and the emulated `resetFrom`

| Stub | Upstream | Effect on F1 |
|---|---|---|
| `android.util.Log` (no-ops, `isLoggable` false) | Android logging; `isLoggable(tag, DEBUG)` is false unless the tag's level is raised by a system property | none: no log call lies between the racing steps (145 → 146, 66-67 → 86); with `isLoggable` false the holder skips the Guava `Stopwatch` (lines 110, 206), as it does on a default device |
| `android.content.Context` (empty) | Android `Context` | only passed to the two stubs below |
| `android.graphics.Bitmap` (immutable, remembers its URL) | Android `Bitmap` | used only inside the frame supplier (lines 168-195), which runs in `getBitmapAt` after the race; the URL makes the outcome readable |
| `org.schabi.newpipe.App` (`getInstance()` = `null`) | `App.kt`, the `Application` | only passed to the image loader (line 212) |
| `CoilHelper` (returns `new Bitmap(url)` at once) | `CoilHelper.kt:29-37`, `@JvmOverloads loadBitmapBlocking` = Coil `executeBlocking` (network or cache) | timing only. The download (line 120) comes after task A's `clear()` and first check and before its check on line 145, so neither window contains it; a slow download only makes "none" need a longer delay of task A |
| `SeekbarPreviewThumbnailHelper` (constants, `HIGH_QUALITY`) | constants 0/1/2 at lines 44-48; `getSeekbarPreviewThumbnailType` returns `HIGH_QUALITY` by default (line 63) | the same values; the tests pass `HIGH_QUALITY` |

**The emulated `resetFrom`.** `FindingSeekbarPreviewResetTest` replaces `resetFrom` (lines 44-61) with: a plain
`VarHandle.set` of `currentUpdateRequestIdentifier` (the same plain store as line 48), then a new `Thread` whose run
calls the private `resetFromAsync` through a `MethodHandle` (the task of line 53). `Executors.newSingleThreadExecutor()
.submit` starts its worker thread after the store, so the store happens-before the task in both. The `MethodHandle`
runs the same instrumented bytecode, and the classic trace shows every access inside it (`currentUpdateRequestIdentifier ➜
UUID#2` / `UUID#3`, the map's `clear`/`putAll` under `MONITORENTER`). It skips line 45 (a preference read on the main
thread that shares nothing with the tasks). Addendum §B3: the handles are created outside the scenario but only access
the holder, which is created inside; the `VarHandle` write is a plain `set` (modelled; L13, MethodHandle writes, is
fixed); the `Failed to get object field offset for field arg$N` warnings concern the final captured fields of lambdas,
and `classic` runs on real memory, so they cannot change a value. To remove all of this from the evidence, the
verifier added `tests/VerifySeekbarRealThreadsTest.kt`: it calls the public, unmodified `resetFrom` (real executor,
real threads, no Lincheck, no handles) and finds the two executor threads by name to join them.

## F1. Overlapping seekbar-preview resets leave the previous video's frame, or no frame, in the preview

**Verdict: REAL-BUG, BUG-SC, severity high.**

**Source.** The agent's explanation is correct. `resetFrom` (main thread) stores a fresh id in the plain field
`currentUpdateRequestIdentifier` (line 48) and submits `resetFromAsync` to a new single-thread executor per call
(lines 50-60), so two video switches in a row run two tasks at once. Each task:

1. clears the shared `SparseArrayCompat` under its monitor (lines 66-68), *before* any check;
2. checks the id (line 86; `isRequestIdentifierCurrent`, line 228, a plain read and `UUID.equals`);
3. per storyboard image: downloads (120), builds a private map (124-141), checks the id again **outside** the monitor
   (145), and only then copies under the monitor (146-148).

Outcome "a": task A passes line 145; the main thread stores B's id; task B clears (67), passes 86 and 145, copies B's
frame (147); task A then takes the monitor (146) and copies A's frame over B's (key 0; with real storyboards A's
batch of frames). Nothing clears the map afterwards. Outcome "none": task B runs to the end first; task A then clears
(67), sees B's id at line 86 and returns, leaving the map empty. Every map access is under one monitor; the race is
between the id check and the map update, so no access mode is involved. The caller is
`VideoPlayerUi.onMetadataChanged` (line 1083), reached from `Player.updateMetadataWith` (line 1935) whenever the URL
of the current stream changes (`Player.java:1385-1413`); the holder is one instance per player UI (line 151-152) and
`getBitmapAt` serves the seekbar preview while dragging (line 597).

**Contract.** No Javadoc. The field comment states the guarantee the outcome breaks:
"This ensures that if the reset is still undergoing and another reset starts, only the last reset is processed"
(`SeekbarPreviewThumbnailHolder.java:40-41`), and "Check if we are still the latest request / If not abort method
execution" (lines 143-144). Evident too: after the switch to video B, the seekbar preview of B must show B's frames.
In "a" the earlier reset's frames are written after the later reset; in "none" the earlier reset's `clear()` undoes
the later one.

**Checker artefacts.** None of addendum §B1 applies (`classic` and real threads fail, so no relaxed-memory shape is
needed). §B3: handled above; the real-thread test does not use Lincheck at all.

**Evidence that does not depend on Lincheck's memory model.**
- `classic` re-run: FAIL, both outcomes found (`verify-logs/FindingSeekbarPreviewResetTest.classic.log`), control
  2000 invocations all "b". Trace "a": Thread 1 (task A) passes `isRequestIdentifierCurrent(UUID#2)` at line 145 and
  switches; main does `currentUpdateRequestIdentifier.set(UUID#3)` and starts Thread 2; Thread 2 runs `resetFromAsync`
  to the end (`clear` at 67, `currentUpdateRequestIdentifier ➜ UUID#3` at 86 and 145, `putAll` at 147: `Array[0] =
  Lambda#10`); Thread 1 resumes with `MONITORENTER` at 146 and `putAll` writes `Array[0] = Lambda#5` (A's supplier);
  `getBitmapAt(0)` returns `Bitmap("a")`. Trace "none": Thread 2 runs first to the end, then Thread 1 clears and
  returns at line 86; `getBitmapAt(0)` is empty.
- `sc` re-run: FAIL, exhaustive, 11 executions `b=7, none=3, a=1`; control 1 execution `b`
  (`verify-logs/FindingSeekbarPreviewResetTest.sc.log`). `jmm`: not re-run (the agent's log shows the same counts).
- Real threads, unmodified `resetFrom` (`verify-logs/VerifySeekbarRealThreadsTest.realThreads.log`): control (B
  requested after A's executor thread ended) 1000/1000 "b"; back to back ("free") `b=9756, none=244` of 10000; with
  the main thread holding the map's monitor until both tasks wait at line 66 ("gated", the monitor `getBitmapAt` also
  takes) `b=765, none=2235` of 3000. Outcome "a" needs task A to stop between lines 145 and 146 for as long as the main
  thread takes to start task B; the real-thread runs did not hit that window, so "a" rests on the classic, sc and jmm
  traces, whose emulation is equivalent (above).

**Upstream.** Not found. Issue and PR search (`SeekbarPreviewThumbnailHolder`, "seekbar preview wrong video",
"previous video", "thumbnail wrong", "not showing", "race"): only crash reports (#10477, #11461, #11526, #13450, #10594,
#11226) and the PRs that added or changed the class (#6434, #11596). The file is the same in `v0.29.3`, on `dev` and
on `refactor`.

**Severity.** High: after the last reset has finished, `getBitmapAt` returns the previous video's frame, or nothing
— the update of video B is lost or mixed with video A's frames, and it stays so until the next video change. In
practice the effect is cosmetic (wrong or missing seekbar thumbnails), "a" needs a preemption in a window of a few
instructions, and "none" needs task A to start only after task B has downloaded its storyboard (plausible when B's
image is in Coil's cache).

## Runs made by the verifier

| Call | Result |
|---|---|
| `bin/hunt-compile repos/newpipe repos/newpipe/tests/VerifySeekbarRealThreadsTest.kt` | compiled |
| `HUNT_LOG_DIR=repos/newpipe/out/verify-logs bin/hunt-run repos/newpipe FindingSeekbarPreviewResetTest classic 120` | FAIL, 8 s ("a" and "none" found) |
| `HUNT_LOG_DIR=… bin/hunt-run repos/newpipe FindingSeekbarPreviewResetTest sc 120` | FAIL, 24 s (11 executions, b=7 none=3 a=1) |
| `HUNT_LOG_DIR=… bin/hunt-run repos/newpipe VerifySeekbarRealThreadsTest realThreads 120` | TIMEOUT: first version (5000 + 30000 + 10000 runs, no progress output) printed only the control (5000/5000 "b"); it ran beside the two runs above; log kept as `VerifySeekbarRealThreadsTest.realThreads.first-timeout.log` |
| `bin/hunt-compile …` (smaller counts, progress output), then `HUNT_LOG_DIR=… bin/hunt-run repos/newpipe VerifySeekbarRealThreadsTest realThreads 200` | FAIL, 24 s (numbers above) |
