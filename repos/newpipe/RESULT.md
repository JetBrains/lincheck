# TeamNewPipe/NewPipe — github:TeamNewPipe/NewPipe@a3e8fdeb0857f5854963a9ece9c3f099d78fc088

NewPipe is an Android application and publishes no JVM artifact. The tested class is copied unmodified from the pinned
commit, which was the head of `dev` when the sparse clone was made on 2026-12-12:
`app/src/main/java/org/schabi/newpipe/player/seekbarpreview/SeekbarPreviewThumbnailHolder.java`, under `java-src/`.
It is compiled with `hunt-javac` together with the stubs listed under Notes.
Fetched (intransitive, JitPack and Google Maven): `com.github.TeamNewPipe:NewPipeExtractor:v0.27.1` (the version in
`gradle/libs.versions.toml`, for `Frameset`), `androidx.collection:collection-jvm:1.5.0` (`SparseArrayCompat`;
NewPipe gets androidx.collection transitively, without a pinned version), `androidx.annotation:annotation-jvm:1.9.1`
and `com.google.guava:guava:33.4.0-jre` (only to compile: `Stopwatch` is never created, see Notes).
JDK 17. 6 `hunt-*` calls were used, counting each `hunt-run-class` once: 1 fetch, 1 `hunt-javac`, 2 compiles, 2 runs.
They started 4 test JVMs. No jcstress, no herd (the candidate is a plain interleaving).

## Scope
The production JVM code is `app/src/main` (280 Java and 159 Kotlin files) and the Kotlin Multiplatform module `shared`
(`commonMain`, `jvmMain`, `androidMain`: 149 Kotlin files), plus 5 build and debug files; `upstream-files.txt` lists
all 668 source files, with the 75 test and iOS files that are out of scope. The download manager is the vendored
`us.shandian.giga` package (29 files), which is NewPipe's own code.

The survey grep of `GUIDE-RUN3.md` §2 matched 62 production files, none in `shared` (its view models use
`MutableStateFlow` and `viewModelScope` only). A second grep looked for threads, executors, `Thread.sleep`,
`wait`/`notifyAll`, `@Synchronized`, kotlinx `Mutex`, `by lazy`, mutable static fields and the RxJava schedulers
`Schedulers.io()/single()/computation()`; that is how `SeekbarPreviewThumbnailHolder` (which the first grep ranks low:
3 matches) and `DownloaderImpl` were found. There are no relaxed accesses (`lazySet`, `VarHandle`, `Unsafe`, field
updaters), no lock-free structure and no vendored copy of a structure of the earlier runs (JCTools, Agrona,
Disruptor, CLHM). Almost all coordination is delegation: RxJava pipelines that observe on
`AndroidSchedulers.mainThread()`, Android's main thread, JDK atomics, `ConcurrentHashMap`, androidx `LruCache`
under a lock, Room, WorkManager and kotlinx coroutines.

One class implements its own coordination between threads and can be built without an Android runtime, and it was
tested: `SeekbarPreviewThumbnailHolder`, the cache of the seekbar preview frames of the player. Each `resetFrom` (main
thread, `VideoPlayerUi.java:1083`) stores a request id in a plain field and runs the frame generation on a new
single-thread executor. The tasks of overlapping resets coordinate through that id and a `synchronized`
`SparseArrayCompat`, with the stated goal "if the reset is still undergoing and another reset starts, only the last
reset is processed" (lines 40-41).

Left out, with the reasons in the inventory: the download manager (`DownloadMission` and its worker threads start
their own threads, open HTTP connections, write files and post to an Android `Handler`; every shared mutation is inside
one of two monitors), `PlayQueue` (main-thread confined), the caches `InfoCache`/`SerializedCache` (static, one
monitor), `DownloaderImpl`'s cookie map, and Android-bound classes.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.schabi.newpipe.player.seekbarpreview.SeekbarPreviewThumbnailHolder` | cache | plain `UUID` request id written by `resetFrom` (main thread) and read by the tasks; `synchronized(seekbarPreviewData)` around `clear`/`putAll`/reads of a `SparseArrayCompat`; one new single-thread executor per reset (lines 37-61, 66-68, 145-148, 227-245) | `tests/FindingSeekbarPreviewResetTest.kt` |
| `us.shandian.giga.get.DownloadMission` | state machine | `synchronized(this)` `notifyProgress`/`notifyError`/`notifyFinished`; `synchronized(LOCK)` block allocation and metadata write; `volatile` `done`, `psState`, `running`, `writingToFile`; plain `errCode`, `current`, `length` read by the download threads and the UI (DownloadMission.java:69-148, 178-206, 280-396, 570-576) | no: it starts its own threads (`runAsync`, lines 761-786), opens HTTP connections, writes its metadata file and posts to an Android `Handler`; building it would need about ten stubs (Handler, `StoredFileHelper`, `Postprocessing`, the four worker classes, ...), and what two download threads share (`acquireBlock`/`releaseBlock`, `notifyProgress`, `notifyFinished`) is entirely inside one monitor each |
| `us.shandian.giga.get.DownloadRunnable`, `DownloadRunnableFallback`, `DownloadInitializer`, `DownloadMissionRecover` | other (worker threads) | `Thread` subclasses that loop while the `volatile` `running` holds and plain `errCode` is unset; stopped by `interrupt()` and by closing the connection | no: HTTP and file I/O in every step |
| `us.shandian.giga.postprocessing.Postprocessing` (hold on a write error) | other (wait/wakeup) | `synchronized(this)` `while (psState == 3) wait()`, woken by `Thread.interrupt()` from `DownloadMission.psContinue` (Postprocessing.java:160-174, DownloadMission.java:652-656) | no: runs inside `CircularFileWriter` on real files; by reading, no lost wakeup (`psState` is `volatile` and written before the interrupt; an interrupt before `wait()` makes `wait()` throw) |
| `us.shandian.giga.service.DownloadManager` (+ `MissionIterator`) | registry | `synchronized(this)` around the pending and finished mission lists (DownloadManager.java:231-544, 610, 696) | no: needs a `Context`, the SQLite `FinishedMissionStore` and the file system; one monitor |
| `us.shandian.giga.service.DownloadManagerService` | other | Android `Handler` messages on the service's thread | no: Android `Service` |
| `org.schabi.newpipe.player.playqueue.PlayQueue` (+ `AbstractInfoPlayQueue`) | queue (playlist) | `synchronized` mutators, `AtomicInteger` index, unsynchronized readers (`getItem`, `size`), `enqueueNext` composed of three separate synchronized calls (PlayQueue.java:42, 131-528, 299-307) | no: no thread-safety promise in its Javadoc, and all callers run on the main thread (fetch results are observed on `AndroidSchedulers.mainThread()`: PlaylistPlayQueue.java:41, 46, ChannelTabPlayQueue.java:44, 49; `MediaSourceManager` and `Player` callbacks likewise); the `synchronized` keywords are defensive |
| `org.schabi.newpipe.player.playback.MediaSourceManager` | state machine | `AtomicBoolean isBlocked`, `Collections.synchronizedSet` of loading items, `synchronized maybeSynchronizePlayer` (lines 118-167, 305-356) | no: ExoPlayer; every signal is observed on `AndroidSchedulers.mainThread()` (lines 170, 373, 415) |
| `org.schabi.newpipe.player.mediasource.ManagedMediaSourcePlaylist` | other | `synchronized` methods over an ExoPlayer `ConcatenatingMediaSource` (lines 64-157) | no: ExoPlayer, main thread |
| `org.schabi.newpipe.util.InfoCache` | cache | static androidx `LruCache` (itself synchronized), every access also in `synchronized(LRU_CACHE)`; wall-clock expiry (InfoCache.java:44, 105-159) | no: static singleton, one monitor, `System.currentTimeMillis()` |
| `org.schabi.newpipe.util.SerializedCache` | cache | static `LruCache`, every access in `synchronized(LRU_CACHE)` (SerializedCache.java:22-91) | no: static singleton, one monitor |
| `org.schabi.newpipe.util.StateSaver` | registry | static `ConcurrentHashMap` of saved-state queues, `remove` then read (StateSaver.java:50-51, 112-115) | no: delegates to `ConcurrentHashMap`; Android `Bundle` and cache files |
| `org.schabi.newpipe.DownloaderImpl` (`mCookies`) | map | plain `HashMap`: `setCookie`/`removeCookie` on the main thread, `getCookies` from the extractor's I/O threads in `execute` (DownloaderImpl.java:42, 54, 78-100, 155) | no: only two keys exist, both set at start-up (App.kt:144-149), so later writes replace or remove an entry and never resize; a racing request can at most send the previous cookie value, and nothing promises more; needs OkHttp and Android resources |
| `org.schabi.newpipe.util.potoken.PoTokenProviderImpl` | lazy init / cache | `synchronized(WebPoTokenGenLock)` recreate-if-expired of a WebView-based generator; plain flag `webViewBadImpl` (PoTokenProviderImpl.kt:18-23, 57-95) | no: Android `WebView` and network; Kotlin `object` (static state) |
| `org.schabi.newpipe.util.potoken.PoTokenWebView` | registry | `synchronized(poTokenEmitters)` list of pending JavaScript callbacks (lines 254-277) | no: Android `WebView` |
| `org.schabi.newpipe.NewPipeDatabase` | lazy init | `@Volatile` field + `synchronized` double-checked locking (NewPipeDatabase.kt:27-61) | no: Room database; the textbook-correct pattern |
| `org.schabi.newpipe.local.feed.service.FeedLoadManager` | counter | `AtomicInteger` progress counters, `AtomicBoolean` cancel signal, RxJava `parallel()` (FeedLoadManager.kt:43-45, 101-133) | no: Room database and network; delegates to JDK atomics and RxJava |
| `org.schabi.newpipe.local.feed.service.FeedEventManager` | event bus | RxJava `BehaviorProcessor` + `AtomicBoolean ignoreUpstream` (FeedEventManager.kt:10-26) | no: delegates to RxJava; Kotlin `object` |
| `org.schabi.newpipe.util.debounce.DebounceSaver` | other | `AtomicBoolean` + `PublishSubject.debounce`, observed on the main thread (DebounceSaver.java:22, 64-80) | no: RxJava and the main thread |
| `org.schabi.newpipe.local.subscription.workers.SubscriptionImportWorker` | counter | kotlinx `Mutex` around `index++` (line 103) | no: WorkManager worker; delegates to `Mutex` |
| `org.schabi.newpipe.player.notification.NotificationUtil` | other | `synchronized` methods (lines 70-128) | no: Android notifications |
| `org.schabi.newpipe.player.helper.PlayerHolder` | lazy init | `static synchronized getInstance` (PlayerHolder.java:36-41) | no: trivially correct |
| `org.schabi.newpipe.util.DeviceUtils` (`isTV`, `isFireTV`) | lazy init | racy cache in plain static `Boolean` fields (DeviceUtils.java:37-38, 149-172) | no: idempotent, `Boolean` boxes are immutable; Android `PackageManager` |
| `org.schabi.newpipe.util.Localization` (`prettyTime`) | lazy init | plain static field (Localization.java:70) | no: set and used on the main thread; Android |

## Results
Checker timeout 120 s. Litmus test: up to 20000 executions per exploration under `sc`/`jmm`; under `classic`,
2000 invocations for the control and 10000 for each wrong outcome. `hunt-run-class` ran `jmm`, then `sc` (because
`jmm` failed), then `classic` (because `sc` failed); `classic` was then run again with one search per wrong outcome
(the log is that second run).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingSeekbarPreviewResetTest | org.schabi.newpipe.player.seekbarpreview.SeekbarPreviewThumbnailHolder | litmus: main thread resetFrom(A), resetFrom(B), each task on its own thread; after both: getBitmapAt(0); control: B requested after A's task finished | FAIL | FAIL | FAIL | BUG-SC (F1) |

Details: under `sc` and `jmm` both explorations are exhaustive. The control has 1 execution (outcome "b"); the two
overlapping resets have 11 executions, with outcomes `b=7, none=3, a=1` under both models. `classic` passes the
control in 2000 invocations and finds both wrong outcomes ("a" and "none"), each with a trace.

## Findings

### F1. Overlapping seekbar-preview resets leave the previous video's frames, or no frames, in the preview — BUG-SC
- Test: `tests/FindingSeekbarPreviewResetTest.kt`. Logs: `out/logs/FindingSeekbarPreviewResetTest.{classic,sc,jmm}.log`.
  Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results. Main thread: `resetFrom(A)`, then `resetFrom(B)`; task A and task B run
  `resetFromAsync` on their own threads; after both have finished, `getBitmapAt(0)`. Each video has one storyboard
  image with one frame at position 0, and the fake image loader returns a `Bitmap` that remembers its URL.

  | outcome of `getBitmapAt(0)` | sc (11 executions) | jmm (11 executions) | classic |
  |---|---|---|---|
  | frame of video B (expected) | 7 | 7 | — |
  | frame of video A | 1 | 1 | found (first trace in the log) |
  | no frame | 3 | 3 | found (second trace) |

  Control: when B is requested only after task A has finished, the only outcome is B's frame (sc and jmm:
  1 execution, exhaustive; classic: 2000 invocations).
- Explanation: each task first clears the shared map under its lock (SeekbarPreviewThumbnailHolder.java:66-68), then
  checks the request id (line 86, `isRequestIdentifierCurrent`, line 228: a plain read of
  `currentUpdateRequestIdentifier`), and for each storyboard image checks the id again (line 145) and copies its frames
  into the shared map under the lock (lines 146-148). The check on line 145 is outside the lock and separate from the
  copy. Outcome "a" (classic trace 1): task A passes its check on line 145; the main thread stores B's id (line 48)
  and task B clears the map, passes its checks and copies B's frame (lines 66-68, 86, 145-148); task A then copies A's
  frame over it (147). Outcome "none" (classic trace 2): task B runs completely first; task A then starts, clears the
  map (67), sees that it is no longer the latest request (86) and returns, leaving the map empty. All accesses to the
  map are under one monitor; the race is between the plain id and the map, under plain interleavings, so no access mode
  is involved. Under `jmm` the outcomes are the same: the plain id read may also be stale, but sequential consistency
  already allows every outcome. With real storyboards (many frames per video, at multiples of each video's frame
  duration), A's frames stay next to B's, and `getBitmapAt` returns whichever frame is closest (lines 231-245), so the
  seekbar of video B can show a frame of video A.
- Contract: the class has no Javadoc. The field comment states the guarantee: "This ensures that if the reset is still
  undergoing and another reset starts, only the last reset is processed"
  (SeekbarPreviewThumbnailHolder.java:40-41). Also "The data is not added directly to "seekbarPreviewData" due to
  concurrency and checks for "updateRequestIdentifier"" (lines 122-123) and "Check if we are still the latest request /
  If not abort method execution" (lines 143-144). The "a" outcome processes the earlier reset after the later one;
  the "none" outcome undoes the later one.
- How the test drives the class: `resetFrom` hard-wires `Executors.newSingleThreadExecutor()` (line 50), whose worker
  thread the test could not join. The test therefore performs `resetFrom`'s two steps itself: the plain store of the
  request id through a `VarHandle` on the private field (the same plain access as line 48), and the private
  `resetFromAsync` (through a `MethodHandle`) on a thread started after that store, as `submit` starts the task after
  it. Everything the tasks and the reader run is the unmodified upstream code.
- Hardware: not needed. This is an interleaving under sequential consistency.
- Upstream: not found. The GitHub issue search for `SeekbarPreviewThumbnailHolder` finds only crash reports (#10477,
  #11461, #11526, #13450, #10594, #11226); no open pull request touches the class. The request-id check exists since
  the class was added (`384d964827`, 2021); the file last changed on 2026-06-11 (`18d6ba3503`, a crash fix) and is
  unchanged at the pinned commit.
- Confidence: high that both interleavings are real for the class: the classic checker shows them on the unmodified
  code, and the control shows that the test's expectation holds when the resets do not overlap. Low for practical
  impact. Outcome "a" needs task B's `clear()` to fall between task A's check (line 145) and its lock (line 146), a
  window of a few instructions unless task A is preempted there. Outcome "none" needs task A to start only after task B
  copied its frames, which takes B's image download; it becomes plausible when B's storyboard is in Coil's cache. The
  effect is cosmetic: wrong or missing preview frames until the next reset. A fix: do the id check inside both
  `synchronized (seekbarPreviewData)` blocks (before `clear()` and before `putAll()`) and make the field `volatile`.

## Tool gaps and limitations met
- No tool gap. Every run logs `[WARN] Failed to get object field offset for field arg$1` (also `arg$2`, `arg$3`):
  these are the captured fields of lambda classes (the tasks' `Runnable`s and the frame suppliers), which Lincheck
  cannot locate. They are final values written before the lambda is used; the outcomes match the classic traces and
  the code, so the warnings did not change any result.
- `exhausted=true` with 1 execution for the control is expected: when task A is joined before B is requested, nothing
  runs concurrently except the main thread waiting in `join`.

## Notes
- Stubs under `java-src/` (none of them takes part in the coordination): `android.content.Context` (empty);
  `android.util.Log` (no-ops; `isLoggable` returns `false`, so the holder never creates a Guava `Stopwatch`, lines 110
  and 206); `android.graphics.Bitmap` (an immutable value that remembers the URL it was cut from, with the members that
  `createBitmapSupplier` uses: 1000x1000, never recycled, `createBitmap` returns a new instance);
  `org.schabi.newpipe.App` (`getInstance()` returns `null`; only passed to the image loader);
  `org.schabi.newpipe.util.image.CoilHelper` (a fake of the Coil download: returns `new Bitmap(url)` at once);
  `org.schabi.newpipe.player.seekbarpreview.SeekbarPreviewThumbnailHelper` (the three upstream constants of
  `SeekbarPreviewThumbnailType`, and `getSeekbarPreviewThumbnailType` returning the upstream default `HIGH_QUALITY`
  instead of reading `SharedPreferences`; the test passes `HIGH_QUALITY` directly).
- One frame per video keeps every `SparseArrayCompat.put` at the end of its arrays. With several keys, a put into the
  middle shifts the arrays through Kotlin's `copyInto`, which runs in uninstrumented `kotlin.*` code
  (`GUIDE-RUN3.md` §6), and the experimental checker could miss those writes.
- The holder's constructor calls `UUID.randomUUID()` (line 42) inside the explored code; Lincheck makes `SecureRandom`
  deterministic, and the test's `init` block runs the scenario once outside the checkers to load and link everything.
- `upstream/` (sparse clone) was deleted after the work; `upstream-files.txt` keeps the file list.
