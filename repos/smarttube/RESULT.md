# yuliskov/SmartTube — github:yuliskov/SmartTube@d0f199eee5db3b46e2a6af54c75bd3c1efea9831

SmartTube is an Android TV application and is not published as a library. The sparse clone's `HEAD` was the commit
pinned in the brief. Thirteen upstream files are copied **unmodified** into `java-src/` and compiled with
`bin/hunt-javac`: `SabrLivePrefetcher.java` from SmartTube's SABR module, and twelve classes of the vendored ExoPlayer
`exoplayer-amzn-2.10.6` (the list is in `coordinates.txt`). Eight minimal stubs replace Android and unpublished
collaborators (see Notes). The only fetched jars are two annotation artifacts
(`androidx.annotation:annotation:1.1.0` from Google Maven and `org.checkerframework:checker-qual:2.5.0`).
JDK 17. 16 of the 18 `hunt-*` calls were used: 1 fetch, 1 `hunt-javac`, 5 `hunt-compile` (two failed: a missing
`getName()` override, and a package-private call in the probe), 3 `hunt-run-class` before the fixes, 2 diagnostic
`hunt-run`, 2 `hunt-run-class` after them and 2 explicit `classic` runs. No jcstress, no herd (there is no candidate).

## Scope
At this commit the repository holds 1719 Java/Kotlin files, 1489 of them under `src/main` (`upstream-files.txt` lists all
of them). SmartTube's own code is the app (`smarttubetv`, 186 main files; `common`, 212; `leanbackassistant`, 17;
`slidableactivity`, `doubletapplayerview`, `filepicker-lib`). The SABR streaming module
`exoplayer-amzn-2.10.6/library/sabr` (79 files) is SmartTube's own code too, although it uses ExoPlayer's package
names. The rest is vendored: the Amazon port of ExoPlayer 2.10.6 (`library/core` 495 files, `dash`, `hls`,
`smoothstreaming`, `ui`, extensions, demos, test utilities), AndroidX `leanback-1.0.0` (225) and `fragment-1.1.0` (25),
and stfalcon ChatKit (`chatkit`, 24). The two git submodules, `SharedModules` (@3ba376dd) and `MediaServiceCore`
(@e762af8b), are separate repositories (yuliskov/SharedModules, yuliskov/MediaServiceCore). They were surveyed but are
not in scope: their concurrency is in V8/WebView-bound token providers (`TvPoTokenProvider`, `WebPoTokenProvider`,
`V8Locker`) and in `synchronized` caches of network responses (`AppServiceCoreCached`).

The survey grep of `GUIDE-RUN3.md` §2 finds 189 production files with at least one building block. None of them uses a
relaxed access (`lazySet`, `VarHandle`, `Unsafe`, field updaters, `setRelease`/`getAcquire`) or a lock-free structure.
In the app modules, almost every hit is a `CopyOnWriteArrayList` listener list, a `notify…` adapter call, Android
preferences or the UI thread. SmartTube's own concurrent logic is in the SABR module: a prefetcher with a thread pool and
a latch handoff, a session-refresh state machine, a CDN selector with a global failed-network registry, and volatile
fields of the stream state. The vendored ExoPlayer adds its classic lock-based primitives. Three structures were tested:

- `com.google.android.exoplayer2.source.sabr.SabrLivePrefetcher` (SmartTube's own, written in November 2026): the
  handoff of a live segment fetched ahead, from the prefetch thread to the player's chunk-loading thread. Class Javadoc,
  lines 35-37: "A response fetched ahead is the one the player's own request for that segment gets: it's read from memory
  then, not asked again. [...] Asked for on the playback thread, and on a seek's chunk's loading thread". `Fetch.load`
  (lines 196-229) writes the volatile `data` or `error` and then counts down a `CountDownLatch`. `Fetch.await`
  (lines 235-246, "@return the response, null when it failed or didn't come in time") waits up to 10 s and reads them.
  `PrefetchedDataSource` (lines 316-389, "Reads the response asked for ahead, else (it failed, or didn't come in time)
  asks upstream") serves the bytes or falls back to upstream. Three litmus programs: a successful handoff, a burst
  (`onBurst` runs, then the load fails, lines 208-211), and a refused request. `prefetch()`, `dataSourceFor()` and
  `clear()` (a `synchronized` `TreeMap`, lines 95-165) are not driven: `prefetch()` hands every `Fetch` to a static
  `ThreadPoolExecutor` (lines 72, 142, 167-177), a thread pool the test cannot control.
- `com.google.android.exoplayer2.util.TimestampAdjuster` (vendored ExoPlayer; byte-identical to the Amazon port's
  `amazon/r2.10.6` and to Google's `r2.10.6`). SmartTube plays HLS (`common/.../exoplayer/ExoMediaSourceFactory.java`),
  and HLS shares one adjuster per discontinuity sequence between the master chunk and the rendition chunks, each loaded on
  its own `Loader` thread. A non-master chunk calls `waitUntilInitialized()`; the master sets the first sample timestamp
  if it is still `DO_NOT_OFFSET` (`HlsMediaChunk.loadMedia`, hls/.../HlsMediaChunk.java:318-325). The offset
  (`timestampOffsetUs`, line 39) is a **plain** field. It is written before the monitor/volatile write of
  `lastSampleTimestampUs` (lines 142-150) and read by the other threads after they have seen that write (lines 93, 152).
  Comment, line 41: "Volatile to allow isInitialized to be called on a different thread to adjustSampleTimestamp."
  This is the only plain-field publication through a volatile in the HLS path (`GUIDE.md` §3a, item 2).
- `com.google.android.exoplayer2.decoder.SimpleDecoder` (vendored ExoPlayer, identical to both upstreams): "Base class
  for Decoders that use their own decode thread" (line 23). It is the base of ExoPlayer's subtitle decoders (SubRip,
  WebVTT, TTML, SSA, PGS, DVB, Tx3g through `SimpleSubtitleDecoder`) and of the FFmpeg/Opus/VP9/FLAC extension decoders.
  It is a bounded producer/consumer with its own thread. Input and output buffers are handed over under one lock, the
  decode thread waits with `wait()`/`notify()` (lines 181-185, 204-215), the buffer contents are written outside the lock
  (line 224), and `flush()` (lines 134-149) and `release()` (lines 152-162) race with an in-flight decode. Two programs:
  two samples through a single output buffer (the decode thread must be woken when the output is released), and a flush
  while sample 1 may be in flight (the first output after the flush must be sample 2's, decoded with `reset = true`).

Left out (details in the inventory): the SABR session-refresh state machine and request building (`SabrManifest` needs
protobuf-generated classes that have no published artifact, and the whole SABR parser), everything that runs on Android
`Handler`s/`Looper`s or the UI thread, the static failed-network registry (static state, addendum B3), the file-backed
cache, and classes whose every state access is under one monitor. Tests of such classes would only exercise the JDK
monitor.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.google.android.exoplayer2.source.sabr.SabrLivePrefetcher.Fetch`, `.PrefetchedDataSource` (sabr) | future | `CountDownLatch` + `volatile` `data`/`error` (lines 183-254), timed `await` (10 s) | `tests/SabrLivePrefetcherFetchTest.kt` |
| `com.google.android.exoplayer2.source.sabr.SabrLivePrefetcher` (`prefetch`, `dataSourceFor`, `clear`) | cache | `synchronized` `TreeMap` of fetches (lines 78, 95-165), `volatile pausedUntilMs` (line 83), static `ThreadPoolExecutor` (lines 72, 167-177) | no: `prefetch()` submits to a static thread pool the test cannot control; every map access is under the instance monitor |
| `com.google.android.exoplayer2.source.sabr.SabrLivePrefetcher.FirstSegmentDataSource` | other | plain `isDone` flag (line 272) | no: used on one loading thread only (Javadoc, lines 256-259) |
| `com.google.android.exoplayer2.source.sabr.manifest.SabrManifest` (session refresh, lines 354-512) | state machine | `synchronized` methods; lock released around `SessionRefresher.refresh` and its callback (lines 405-411); `volatile` `sessionOrigin`/`poToken`/config (lines 119-120, 139) | no: needs protobuf-generated classes (no published artifact, no `protoc` in the kit) and the SABR parser; all session state is under the manifest's monitor |
| `com.google.android.exoplayer2.source.sabr.manifest.SabrManifest` (request building, lines 540-640) | other | unsynchronized reads of the `HashMap` `sabrStreams` and of the other track's `SabrStream` state; `ConcurrentHashMap lastRequests` (line 161) | no: same build problem. The playback thread and the seek chunk's loading thread (`DefaultSabrChunkSource.prefetchAfterFirstSegment`, line 804) both build requests while the other track's loading thread updates its stream. The cross-thread read I found (`getInitializedFormat` of the discarded format, line 735 and lines 751-764) is not used for that format (`createFullBufferRange`); not a candidate |
| `com.google.android.exoplayer2.source.sabr.manifest.SabrCdnSelector` | state machine | `synchronized` `getCurrentUrl`/`maybeAdvance` (lines 34-66) over a list and an index | no: every access under one monitor; the shared state is `GoogleVideoHosts`' registry |
| `com.google.android.exoplayer2.source.sabr.GoogleVideoHosts` | registry | static `HashMap sFailedNetworks` guarded by `synchronized (sFailedNetworks)` (lines 28, 128-175), TTL from `System.nanoTime` (line 178) | no: static state (addendum B3) and a wall clock; one lock per access |
| `com.google.android.exoplayer2.source.sabr.parser.SabrStream` | other | `volatile` `isInitRequest`, `responseError`, `protectionStatus`, `nextRequestPolicyCount` (lines 115-133); static `volatile` listeners (lines 117-119) | no: single-value handoffs; `nextRequestPolicyCount++` (line 663) has one writer, the loading thread |
| `com.google.android.exoplayer2.source.sabr.parser.SabrProcessor` | other | `volatile` `poToken`, `liveMetadata` (lines 67, 75), `ConcurrentHashMap newestLiveHeaders` (line 85) | no: volatile publication of immutable protobuf messages; JDK concurrent map |
| `com.google.android.exoplayer2.source.sabr.DefaultSabrChunkSource.SessionWaitChunk` | other | `volatile canceled` + `Thread.sleep(50)` polling of `SabrManifest.isSessionRefreshPending` (lines 1327-1354) | no: sleep-polling; needs `SabrManifest` |
| `com.google.android.exoplayer2.source.sabr.SabrMediaPeriod` | map | `synchronized` access to the emsg-handler map "also accessed on the loading thread" (lines 228, 601-604) | no: one monitor (ExoPlayer's `DashMediaPeriod` pattern) |
| `SabrRefusedRequest`, `ValidatedNetwork`, `DefaultSabrChunkSource.liveHeadWaitListener` (sabr) | other | static `volatile` last value or listener (lines 14, 16, 131) | no: static state; single-value publication |
| `com.liskovsoft.smartyoutubetv2.common.utils.CopyOnWriteHashList` | other (list without duplicates) | `CopyOnWriteArrayList` subclass; `add` is `indexOf`/`contains`/`remove`/`super.add` in sequence (lines 7-31) | no: unused (no reference in the repository or its submodules) and undocumented, so no contract. Its `add` is not atomic: two concurrent `add(x)` can both insert `x` |
| `com.liskovsoft.smartyoutubetv2.common.misc.DialServer` | other (server) | `volatile` `mRunning`/`mAppRunning` (lines 61-62), `static synchronized startStop` (line 76) | no: a DIAL network server |
| `com.liskovsoft.smartyoutubetv2.common.autoframerate.internal.UhdHelper` | other | `AtomicBoolean` + `synchronized` on it (lines 48, 88, 188) | no: Android display-mode switching |
| `common/.../prefs/BlockedChannelData`, `GeneralData` | cache | `synchronized restoreState` (lines 173, 578) | no: Android `SharedPreferences` |
| `leanbackassistant/.../UpdateChannelsWorker` | other | static `volatile sIsWorkScheduled` (line 35) | no: Android WorkManager |
| `com.google.android.exoplayer2.util.TimestampAdjuster` (vendored) | lazy init | plain offset published through `volatile lastSampleTimestampUs` + `synchronized`/`wait`/`notifyAll` (lines 38-42, 134-164) | `tests/TimestampAdjusterTest.kt` |
| `com.google.android.exoplayer2.decoder.SimpleDecoder` (vendored) | buffer | own thread, one lock + `wait`/`notify`, buffers written outside the lock (lines 29-305) | `tests/SimpleDecoderTest.kt` |
| `com.google.android.exoplayer2.util.ConditionVariable` (vendored) | latch | `synchronized` + `wait`/`notifyAll`, timed `block` on `SystemClock` (lines 31-77) | no: one monitor; the timed wait is the known `Object.wait(t)` gap (gkd) |
| `com.google.android.exoplayer2.util.PriorityTaskManager` (vendored) | lock | `synchronized (lock)` + `PriorityQueue` + `wait`/`notifyAll` (lines 59-117) | no: one monitor, not used by SmartTube's code |
| `com.google.android.exoplayer2.source.SampleMetadataQueue` / `SampleQueue` (vendored) | queue | `synchronized` metadata, sample data in allocations handed over through it; unsynchronized index getters (lines 107-160) | no: needs `Format` (`Parcelable`) and most of ExoPlayer core |
| `com.google.android.exoplayer2.upstream.DefaultAllocator` (vendored) | pool | `synchronized` methods | no: one monitor |
| `com.google.android.exoplayer2.upstream.Loader` (vendored) | scheduler | `volatile` `executorThread`/`canceled`/`released` (lines 331-333), `Handler` messages | no: Android `Handler`/`Looper` |
| `com.google.android.exoplayer2.upstream.cache.SimpleCache`, `CachedContentIndex` (vendored) | cache | `synchronized` + `wait` in `startReadWrite`, static set of locked directories, `AtomicFile` | no: file system and static state; SmartTube's code does not use it |
| `com.google.android.exoplayer2.ExoPlayerImplInternal`, `PlaybackInfo` (vendored) | state machine | `Handler` playback thread, `volatile` positions (PlaybackInfo lines 70-80) | no: Android `Handler`/`HandlerThread` |
| `com.google.android.exoplayer2.trackselection.DefaultTrackSelector` (vendored) | other | `AtomicReference<Parameters>` (line 1381) | no: single-value publication of an immutable object |
| ExoPlayer chunks and loadables (`ContainerMediaChunk`, `DataChunk`, `InitializationChunk`, `ParsingLoadable`, `HlsMediaChunk`, vendored) | other | `volatile loadCanceled` / `volatile result` | no: cancellation flags |

## Results
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails. Checker timeout 120 s
(150 s for the explicit `classic` runs).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SabrLivePrefetcherFetchTest | com.google.android.exoplayer2.source.sabr.SabrLivePrefetcher.Fetch, .PrefetchedDataSource | litmus: `Fetch.load` (prefetch thread) ‖ `PrefetchedDataSource.open` + reads (loading thread); handoff, burst, refused | PASS | not run | PASS | NO-FINDING |
| TimestampAdjusterTest | com.google.android.exoplayer2.util.TimestampAdjuster | litmus: master (`setFirstSampleTimestampUs` if `DO_NOT_OFFSET`, 2 × `adjustSampleTimestamp`) ‖ rendition (`waitUntilInitialized`, `getTimestampOffsetUs`, `adjustTsTimestamp`) | not run | not run | PASS | NO-FINDING |
| SimpleDecoderTest | com.google.android.exoplayer2.decoder.SimpleDecoder | litmus: playback thread (dequeue/queue inputs, `flush`, poll/release outputs, `release`) ‖ the decoder's own thread | PASS | not run | PASS | NO-FINDING |
| ProbeTest | diagnostics of the first runs' timeouts (not a structure) | tiny budgets per program, with times | — | — | — | — |

Details:
- `SabrLivePrefetcherFetchTest`:
  - jmm (`out/logs/com.google.android.exoplayer2.source.sabr.SabrLivePrefetcherFetchTest.jmm.log`, 75 s), partial
    explorations (budgets 100/15/15): handoff completed 74 executions, all `123`; burst 10, all `9|B`; refused 10, all
    `9`. None of them was exhausted.
  - classic (`...classic.log`, 27 s): 100 invocations of each program, all as expected.
  - The first version (budget 5000 per program) timed out under every checker. Its `sc` run still printed one complete
    result before the timeout: the handoff, explored exhaustively, gave 223 executions, all `123`
    (`out/logs/first-run/...SabrLivePrefetcherFetchTest.sc.log`). That is the strongest evidence for the handoff.
- `TimestampAdjusterTest` (`out/logs/TimestampAdjusterTest.jmm.log`, 15 s): jmm explored exhaustively, 21 executions,
  all `1000000,1040000|-4000000,1020000`. The rendition thread always sees the master's offset (-4 000 000 µs),
  and its TS timestamp of 5.02 s always becomes 1.02 s.
- `SimpleDecoderTest`:
  - jmm (`out/logs/SimpleDecoderTest.jmm.log`, 31 s), budget 40 per program, partial: flush during decode completed
    39 executions, `21` ×30 and `-1` ×9 (`-1`: `release()` stopped the decode thread before it took sample 2). Two
    samples with two bounded polls each completed 39 executions, `""` ×37 and `10;20;` ×2. No stale pre-flush output
    (10/11), no missed reset (20), no reordering.
  - classic (`out/logs/SimpleDecoderTest.classic.log`, 23 s): 200 invocations of each program with **unbounded**
    polling, all `21` and `10;20;`. So no execution lost a wakeup of the decode thread (a lost wakeup would hang).
  - The first version (unbounded polling under every checker, budget 3000) timed out under every checker
    (`out/logs/first-run/SimpleDecoderTest.*.log`).
- `ProbeTest` (`out/logs/ProbeTest.prefetcher.log`, `out/logs/ProbeTest.decoder.log`) found that nothing hangs; the
  programs are only expensive. Times per step:
  - an execution of the prefetcher programs costs about 0.3-1 s under sc/jmm. For example, sc on the refused program
    took 21 s for 20 invocations (14 completed), and jmm on the handoff 36 s for 100 (74 completed);
  - the decoder programs run under all checkers with tiny budgets;
  - a busy-wait completed no execution under sc (`sc twoSamplesInOrder 5: exhausted=false completed=0`). The final
    versions therefore poll a bounded number of times under sc/jmm, and keep the unbounded polling for classic only.

## Findings
None. The three tested structures behave as their code and comments say:

- `SabrLivePrefetcher.Fetch` publishes its result safely. `data`/`error` are volatile and written before
  `done.countDown()` (lines 214, 218, 227). `await` reads them after `done.await` (lines 237-245), and the latch alone
  orders them. The bytes of the response are produced by `ByteArrayOutputStream.toByteArray()` before the volatile
  write. The player never saw a partial or empty response, and it fell back upstream for a burst and for a refused
  request.
- `TimestampAdjuster`'s plain `timestampOffsetUs` is safe in the HLS protocol. The master writes it before the
  `synchronized` block that writes the volatile `lastSampleTimestampUs` (lines 144-149). A rendition thread reads it only
  after `waitUntilInitialized()` has read that write under the same monitor (lines 160-164). Writing the offset before the
  monitor/volatile write, and reading it after the matching read, is what makes the plain field safe, and the relaxed
  model agrees exhaustively. The protocol does depend on a single master per adjuster: two threads that both found
  `lastSampleTimestampUs == C.TIME_UNSET` (line 139) would each write their own offset. HLS ensures one master per
  discontinuity sequence (`isMasterTimestampSource`), so this was not tested.
- `SimpleDecoder` hands every buffer over under its lock. The decode thread's writes to an output buffer outside the
  lock (line 224) are published by the `synchronized (lock)` block that queues it (lines 242-255). The `flushed` flag
  survives a flush that lands during a decode (lines 213-214, 243-244), so the next decode resets. `notify()` instead of
  `notifyAll()` is enough because only the decode thread ever waits on the lock.

## Tool gaps and limitations met
No new tool gap: every failure-free run completed executions, and no run produced a false failure. Limitations:
- **Cost.** Under sc/jmm an execution of the prefetcher programs takes about 0.3-1 s. `Fetch.load` allocates a 32 KiB read
  buffer (line 202), and the failure paths build exceptions. So the final explorations of `SabrLivePrefetcherFetchTest`
  and `SimpleDecoderTest` are samples (74/10/10 and 39/39 executions, not exhausted). Only the first version's sc
  handoff exploration (223 executions) and `TimestampAdjusterTest` (21) are exhaustive. This looks like the slowness of
  lock-heavy code (L26, partly fixed).
- **Busy-waits under sc/jmm.** A polling loop (`while (dequeueOutputBuffer() == null) Thread.yield()`) completed no
  execution in 5 sc invocations (`ProbeTest.decoder.log`), and with a budget of 3000 the first versions timed out. The
  sc/jmm programs were therefore changed to bounded polling and to `release()` as the synchronisation point. The
  liveness check (no lost wakeup) rests on classic.
- **The timeout branch of `Fetch.await` (10 s) was never taken.** The exhaustive sc exploration of the handoff gave
  `123` in all 223 executions, never `9`. The checker lets the timed latch wait end only when the latch opens, so the
  upstream fallback after a timeout is not covered. The fallback itself is covered by the burst and refused programs.
- L25's "named `Thread` subclass joined in tested code" did not reproduce. `SimpleDecoder` starts an anonymous `Thread`
  subclass in its constructor and joins it in `release()` through a field of type `Thread`. That worked under all three
  checkers, and so did `ProbeTest.subclassThread` (an anonymous subclass declared in the test).
- Every litmus run prints `[WARN] Failed to get object field offset for field arg$N` for the captured variables of
  lambdas (hidden classes), as in termux. It had no visible effect.

## Notes
- Stubs under `java-src/` (each file says why its behaviour does not matter):
  - `com.google.android.exoplayer2.C`: only the constants the copied classes use, with the real values. The real file
    pulls in `Util`, `PlayerMessage` and `android.media`, and javac inlines these constants.
  - `com.google.android.exoplayer2.decoder.CryptoInfo`: DRM parameters, only constructed by `DecoderInputBuffer`.
  - `com.liskovsoft.sharedutils.helpers.Helpers`: `setField`, reached only from `DataSpec.applyRangeQuery`, whose call
    is commented out (DataSpec.java:302).
  - `android.net.Uri`: a string holder.
  - `android.os.SystemClock`: a constant. In the tested code it only times a log message (SabrLivePrefetcher.java:197,
    216); `prefetch()`, which also reads it, is not driven.
  - `android.os.Looper`: for `Assertions.checkMainThread`, never called.
  - `android.util.Log`, `android.text.TextUtils`: no-op logging, `isEmpty`.
- `TimestampAdjuster.java`, `SimpleDecoder.java`, `DecoderInputBuffer.java`, `Buffer.java` and `OutputBuffer.java` in
  `java-src/` are byte-identical to the Amazon port (`amzn/exoplayer-amazon-port@amazon/r2.10.6`) and to Google's
  `google/ExoPlayer@r2.10.6` (checked with `curl` and `diff`). So the results hold for ExoPlayer 2.10.6 itself.
- `SabrLivePrefetcherFetchTest` runs `SabrLivePrefetcher`'s static initializer before each checker
  (`initPrefetcherClasses()`). `Fetch.load`'s log line reads `SabrLivePrefetcher.TAG`, and the initializer builds the
  static executor (no thread is started).
- The first versions' logs of `SabrLivePrefetcherFetchTest` and `SimpleDecoderTest` (all TIMEOUT) are kept in
  `out/logs/first-run/`. Their final versions passed `jmm`, so `hunt-run-class` did not run `sc`. The stale top-level
  `sc` logs of the first runs were removed (the copies are in `first-run/`).
- None of the first runs' findings applies: the repository carries no copy of JCTools, Agrona, Disruptor or
  ConcurrentLinkedHashMap.
- `upstream/` (the sparse clone and the two submodule clones) was deleted after the work; `upstream-files.txt` lists
  the 1719 Java/Kotlin files of the commit.
