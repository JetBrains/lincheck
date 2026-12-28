# bumptech/glide — com.github.bumptech.glide:glide:5.0.10, sqljournaldiskcache:5.0.10, cronet-integration:5.0.10, disklrucache:5.0.10 (AARs)

JDK 17 (the class files are version 52). 5.0.10 is the newest release on Maven Central (`maven-metadata.xml`,
lastUpdated 2026-11-16); its tag `v5.0.10` is commit `cd50607a7888c7b1cf0861ba7940ff4589329f6d`. The survey read
the sparse clone of the pinned commit `18cc84c71c338573c194d990c49d511ebc0d0d94`, which is still the head of
`master`. Every line number below is from the 5.0.10 sources jars (`sources/`). Compared with
`raw.githubusercontent.com` at the pinned commit: `EntryCache.java`, `JournaledLruDiskCache.java`,
`EngineResource.java`, `CachedHashCodeArrayMap.java` and `DiskCacheWriteLocker.java` are identical; `Engine.java`
differs only in Javadoc and a dropped `final`. `ChromiumRequestSerializer.java` gained two opt-in options after
5.0.10 (`discardBuffersOnCancel`, `catchBufferOutOfMemoryError`, both default `false`); with default options its
code paths for F3 and F4 are unchanged (details under the findings).

Artifacts (AAR URLs in `coordinates.txt`): the four Glide AARs above from Maven Central, `cronet-api-72.3626.96.aar`
and `androidx.core:core:1.8.0` (for `androidx.core.util.Pools`) from Google Maven, plus `collection-jvm:1.4.2`,
`annotation-jvm:1.8.1`, `guava:28.1-android`, `failureaccess:1.0.1` and `error_prone_annotations:2.36.0` through
`hunt-fetch`. Eight stubs of Android framework classes, listed under Notes.
Budget: 18 of 18 `hunt-*` calls (1 `hunt-fetch`, 1 `hunt-javac`, 5 `hunt-compile`, 10 `hunt-run-class`, 1 `hunt-run`);
4 `hunt-herd` runs; no jcstress (no store-buffering pattern; F2 needs a weakly ordered CPU).

## Scope

Glide is an image loader for Android. Most of its concurrency is lock-based request bookkeeping that needs Android
(`EngineJob`, `SingleRequest`, `RequestManager`). The JVM-testable shared structures are in the caches and in two
integration modules. Four structures were chosen:

- **`integration.sqljournaldiskcache.EntryCache`, as `JournaledLruDiskCache` drives it.** The journaled disk cache
  gives every key an entry with a `ReentrantReadWriteLock` that is created and dropped as the entry's lock count goes
  0 → 1 → 0, and `get` writes an entry's state while it holds only the read lock. `JournaledLruDiskCache` needs SQLite
  and an Android `Looper`, so `tests/EntryCacheSupport.kt` replays, call for call with the line numbers, what its
  `get`, `beginPut`/`commitPut`/`abortPutIfNotCommitted`, `delete` and `clear` do to `EntryCache`; the cache
  directory is a synchronized set of names. Contract: "This class is thread safe and may be accessed from multiple
  threads simultaneously" (`JournaledLruDiskCache.java:26`).
- **`integration.cronet.ChromiumRequestSerializer`**: one Cronet request per url, shared by every Glide load of the
  url, with listener lists, a `jobs` map and a pool of `Job` objects. The class Javadoc lists its goals
  (lines 30-52). Cronet is faked (`tests/ChromiumSupport.kt`): the request factory hands out fake `UrlRequest`s and
  `finish()` delivers the one terminal callback Cronet delivers for a request; the serializer's `GlideExecutor` runs
  tasks inline.
- **`load.engine.Engine` + `EngineResource` + `ActiveResources` + `LruResourceCache`**: the release race of
  bumptech/glide#5782 (open), whose experimental fix `experimentalSetEnableActiveResourceReleaseRaceFix` is off by
  default (`GlideBuilder.java:740-753`). Built with `Engine`'s package-private constructor and executors that drop
  the decode jobs. No result: every checker crashes on Lincheck defect G1.
- **`load.engine.cache.DiskCacheWriteLocker`** (from the brief): test written, not run (the budget went to F3/F4
  test fixes and G1). Reading the code: `release()` returns a `WriteLock` to the pool (line 64) before it unlocks it
  (line 68), so another key's `acquire()` may take a lock that is still held; it then only waits for the unlock,
  exclusion holds.

Left out, details in the inventory: `DiskLruCache`, `LruCache`, `LruArrayPool`, `DiskLruCacheWrapper`, the model
and key caches (every shared access under one monitor); `RequestFutureTarget` (monitor + `wait`; its untimed
`get()` waits once without a loop, `RequestFutureTarget.java:203-204`, so a spurious wakeup would throw
`TimeoutException`: an untested suspicion, Lincheck does not model spurious wakeups); `ActiveResources` alone
(GC-driven `ReferenceQueue`); singletons and Android-bound classes; `GlideFutures` (Guava) and the ktx `FlowTarget`
(coroutines).

## Inventory

Survey: the grep of `GUIDE-RUN3.md` §2 over the 5.0.10 sources jars and over `integration/`, `third_party/` and
`annotation/` of the pinned clone (777 JVM files listed in `upstream-files.txt`). Files with the most hits:
`EngineJob` 27, `RequestManager` 24, `SingleRequest` 19, `RequestFutureTarget` 19, `ChromiumRequestSerializer` 21,
`DecodeJob` 17, `DiskLruCache` 17, `ErrorRequestCoordinator` 16, `ThumbnailRequestCoordinator` 15,
`SingletonConnectivityReceiver` 12, `RecyclableBufferedInputStream` 12, `Glide` 12, `EntryCache` 11, `LruCache` 9,
`GlideExecutor` 8, `ActiveResources` 8, `Flows.kt` 6, `BufferQueue` 6. The rest are single `synchronized` methods,
`volatile` flags of request objects, and comments.

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `integration.sqljournaldiskcache.EntryCache` | lock | per-key `Entry` with a `ReentrantReadWriteLock` replaced in a plain field at `lockCount` 0 → 1 and dropped at 1 → 0 (counted under the entry's monitor); plain `state`/`file`; synchronized `ArrayMap` of active + `LruCache` of inactive entries | `tests/FindingEntryCacheClearTest.kt`, `tests/FindingEntryCacheGetRaceTest.kt` (`tests/EntryCacheTest.kt` written, not run: budget) |
| `integration.sqljournaldiskcache.JournaledLruDiskCache` | cache | `EntryCache` locks per key (read lock in `get`, write lock from `beginPut` to `abortPutIfNotCommitted`); `synchronized` `clear`/`openIfNotOpen`; SQLite journal | through `tests/EntryCacheSupport.kt` (its `EntryCache` calls replayed: the class needs SQLite and a `Looper`) |
| `integration.sqljournaldiskcache.Journal`, `EvictionManager`, `RecoveryManager`, `SizeJournal`, `SqliteStatementPool` | other | SQLite, `Handler` messages on a `HandlerThread` | no: SQLite and Android `Handler`/`Looper` |
| `integration.cronet.ChromiumRequestSerializer` | registry | synchronized `HashMap<GlideUrl, Job>`, pooled `Job`s, plain `ArrayList` of listeners notified outside the lock, `isCancelled`/`generation` under the serializer's monitor | `tests/FindingChromiumNotifyWhileCancelTest.kt`, `tests/FindingChromiumStaleCancelTest.kt`, `tests/ChromiumRequestSerializerGuardedTest.kt` |
| `integration.cronet.BufferQueue` | buffer | plain `ArrayDeque` of `ByteBuffer`s in a builder | no: used by one Cronet callback thread at a time |
| `integration.cronet.CronetEngineSingleton` | lazy init | static volatile `CronetEngine` + synchronized double-checked initialization | no: static singleton, needs a Cronet engine |
| `load.engine.Engine` + `EngineResource` + `ActiveResources` (#5782) | cache | `EngineResource` acquire count under its own monitor; the last `release` calls `Engine.onResourceReleased` outside it; `ActiveResources` map of weak references; `LruResourceCache` | `tests/EngineReleaseRace.kt`: no result, G1 |
| `load.engine.ActiveResources` | cache | synchronized `HashMap<Key, ResourceWeakReference>` + `ReferenceQueue` drained by a cleaner thread | no: GC-driven; a collaborator in `tests/EngineReleaseRace.kt` (cleaner never started) |
| `load.engine.cache.DiskCacheWriteLocker` | lock | `HashMap` of per-key `ReentrantLock` + interest count under the locker's monitor; locks pooled before unlock | no: budget (`tests/DiskCacheWriteLockerTest.kt` written, not run) |
| `disklrucache.DiskLruCache` | cache | `synchronized` methods, `LinkedHashMap`, `ThreadPoolExecutor(0, 1)` cleanup that synchronizes on the cache, files | no: every shared access under the cache's monitor |
| `load.engine.cache.DiskLruCacheWrapper` | lazy init | synchronized lazy creation of the `DiskLruCache`, `DiskCacheWriteLocker` around puts | no: synchronized |
| `util.LruCache` | cache | `synchronized` methods over a `LinkedHashMap` | no: fully synchronized |
| `load.engine.bitmap_recycle.LruArrayPool` | pool | `synchronized` methods, `GroupedLinkedMap`, `TreeMap` of sizes | no: fully synchronized |
| `load.engine.bitmap_recycle.LruBitmapPool` | pool | `synchronized` methods, Android `Bitmap` | no: synchronized; needs `android.graphics.Bitmap` |
| `request.RequestFutureTarget` | future | `synchronized` + `wait`/`notifyAll`; untimed `get()` waits once (`wait(0)`, line 204) | no: structure budget; spurious-wakeup suspicion untestable (not modelled); the timed loop hits the timed-wait pitfall |
| `load.engine.EngineJob` | state machine | `synchronized` state, `AtomicInteger pendingCallbacks`, volatile `isCancelled` | no: needs a `DecodeJob`, a `Registry`, executors |
| `load.engine.DecodeJob`, `SourceGenerator` | state machine | volatile fields (`currentGenerator`, `isCancelled`, `loadData`, `dataToCache`), the rest owned by the running thread | no: needs a `Registry`, model loaders, decoders |
| `request.SingleRequest` | state machine | `synchronized (requestLock)` status machine | no: needs targets, a `GlideContext`, Android |
| `request.ErrorRequestCoordinator`, `ThumbnailRequestCoordinator` | state machine | `synchronized (requestLock)` | no: lock-based, need `SingleRequest`s |
| `RequestManager` | registry | `synchronized` methods, Android lifecycle | no: Android `Lifecycle`, `ComponentCallbacks2` |
| `Glide` | lazy init | static volatile instance + synchronized initialization | no: static singleton, Android `Context` |
| `manager.SingletonConnectivityReceiver` | listeners | static volatile instance, synchronized `register`/`unregister`, `ConnectivityManager` | no: Android |
| `load.resource.bitmap.HardwareConfigState` | other | static volatile instance; synchronized fd-limit check | no: static state, Android |
| `util.Util` (`mainThreadHandler`) | lazy init | static volatile `Handler` + synchronized double-checked initialization | no: Android `Looper` |
| `util.GlideSuppliers` (`memorize`) | lazy init | volatile instance + synchronized double-checked locking | no: correct DCL with a volatile field |
| `load.model.LazyHeaders` | lazy init | volatile `combinedHeaders` + synchronized double-checked locking | no: correct DCL with a volatile field |
| `load.resource.bitmap.RecyclableBufferedInputStream` | buffer | `synchronized` stream methods | no: synchronized; one decoder per stream |
| `load.engine.cache.SafeKeyGenerator` | cache | `LruCache` under `synchronized (loadIdToSafeHash)` + a thread-safe digest pool | no: synchronized |
| `load.model.ModelCache` | cache | `LruCache`; keys recycled through a static `KEY_QUEUE` under `synchronized (KEY_QUEUE)` | no: synchronized; static state |
| `load.model.ModelLoaderRegistry`, `MultiModelLoaderFactory` | registry | `synchronized` methods | no: synchronized |
| `load.engine.LockedResource` | pool | `FactoryPools` pool, `StateVerifier` | no: confined to one load |
| `util.pool.StateVerifier` | other | volatile `isReleased` (debug) | no: debug check |
| `load.engine.executor.GlideExecutor` | scheduler | wraps a `ThreadPoolExecutor` | no: delegation to the JDK |
| `gifdecoder.StandardGifDecoder` | other | `synchronized` methods | no: synchronized; one decoder per GIF |
| `integration.ktx.FlowTarget` (`Flows.kt`) | listeners | `callbackFlow`, `@Volatile` fields, `synchronized(this)` around size callbacks | no: coroutines (`GUIDE-RUN3.md` §6) |
| `integration.concurrent.GlideFutures` | future | Guava `AbstractFuture` completed by a request listener | no: delegation to Guava |

(All names are under `com.bumptech.glide`.)

## Results

Custom scenarios, checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` does not pass, then
`classic` if `sc` does not pass either.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingEntryCacheClearTest | com.bumptech.glide.integration.sqljournaldiskcache.EntryCache (JournaledLruDiskCache protocol) | put(3) ‖ clear(), put(3); post get(3); 10,000 invocations | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingEntryCacheGetRaceTest | same | get(2) ‖ get(2); jmm 10,000 invocations; sc/classic 10,000, then sc 1,000 (`scThenClassic`) | TIMEOUT | TIMEOUT (twice) | FAIL | BUG-JMM-WEAK (F2) |
| FindingChromiumNotifyWhileCancelTest | com.bumptech.glide.integration.cronet.ChromiumRequestSerializer | start(0), start(1) on url A; cancel(0) ‖ finish(); post outcome(); default options | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingChromiumStaleCancelTest | same | startA(0); cancelA(0) ‖ finish(); post startB(2), stateB(); default options | FAIL | FAIL | FAIL | BUG-SC (F4) |
| ChromiumRequestSerializerGuardedTest | same, `guardActiveJobEviction` on | scenario 1 = F4's, scenario 2 = F3's | FAIL | FAIL | FAIL | BUG-SC (F3); scenario 1 passed under all three |
| FindingEngineReleaseRaceTest (`tests/EngineReleaseRace.kt`) | com.bumptech.glide.load.engine.Engine | loadAndHold(); release() ‖ load(); post evict(); default configuration | FAIL | FAIL | FAIL | TOOL-GAP (G1) |
| ToolGapSuperHashCodeTest | none (Lincheck) | hash() ‖ hash() of a class whose hashCode() calls super.hashCode() | FAIL | FAIL | FAIL | TOOL-GAP (G1) |
| EngineReleaseRaceFixTest, EntryCacheTest, DiskCacheWriteLockerTest | Engine (fix on), EntryCache (get/put/delete), DiskCacheWriteLocker | see the files | not run | not run | not run | — (budget; the first is also blocked by G1) |

The only pass is scenario 1 of `ChromiumRequestSerializerGuardedTest`: Lincheck ran scenario 2 after it (the log
prints the scenario headers in order and fails in scenario 2) under every checker. The tests use the
`LincheckSettings` API, which prints no execution counts; each scenario had a budget of 10,000 invocations
(the run took 96 s `classic`, 44 s `sc`, 60 s `jmm` for both scenarios).

## Findings

### F1. `clear()` during a `put` breaks the key's entry lock: the put and the next access of the key throw `NullPointerException` — BUG-SC
- Test: `tests/FindingEntryCacheClearTest.kt` (with `tests/EntryCacheSupport.kt`); logs:
  `out/logs/com.bumptech.glide.integration.sqljournaldiskcache.FindingEntryCacheClearTest.{classic,sc,jmm}.log`.
  Write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results. The cache directory holds no file for `k3`.

  `classic`:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(3): NullPointerException | clear(): void |
  | | put(3): true |
  | get(3): NullPointerException (post) | |

  `sc` and `jmm`: thread 1's `put(3): true`, thread 2's `put(3): NullPointerException`, post `get(3):
  NullPointerException`. In every sequential order every call completes.
- Explanation. `beginPut` takes the write lock of `entries.get(key)` (`JournaledLruDiskCache.java:297-298`);
  `abortPutIfNotCommitted`, which every caller must call, releases the lock of a *second* lookup,
  `entries.get(key)` (lines 399-400). `clear()` deletes the files and calls `entries.clear()` (lines 182, 185); it
  is `synchronized`, but `get`/`beginPut`/`abortPutIfNotCommitted` are not. `EntryCache.clear` empties both maps,
  locked entries included (`EntryCache.java:17-20`). After it, the second lookup returns a new entry E2 that the
  other thread's `put` created, locked and released (count 0, lock field `null`, lines 113-119). `releaseWriteLock`
  reads the `null` lock field (line 100), lowers `lockCount` to -1 (line 114) and throws at line 102. The next
  `get` raises the count from -1 to 0, which creates no lock (lines 106-110), and throws at line 85. The classic
  trace follows exactly these steps; the first entry stays write-locked for good. Monitors and the entry locks only:
  an ordinary interleaving. `clear()` runs from `Glide.clearDiskCache()` (`Glide.java:500-502`, via
  `GlideJournaledLruDiskCacheWrapper.clear`, lines 97-99) and from `beginPut`'s own `verifyCanaryOrClear` when the
  canary file has gone (lines 141-155, 296). The exception leaves the cache (`GlideJournaledLruDiskCacheWrapper.put`
  and `get`, lines 71-87, do not catch it) and `DecodeJob.run` fails the load (`DecodeJob.java:274-291`).
- Contract: `JournaledLruDiskCache.java:26` "This class is thread safe and may be accessed from multiple threads
  simultaneously."; `EntryCache.java:9-11` "...entries that are currently locked are guaranteed not to be evicted."
  `clear()`'s Javadoc (lines 174-176) allows only that "In progress writes may still complete and/or leave behind
  partial data."
- Hardware: not needed, all three checkers find it as an interleaving.
- Upstream: not found (issue and pull request search for `JournaledLruDiskCache`, `EntryCache`,
  `sqljournaldiskcache`; the hits are unrelated). The code is identical at the pinned commit.
- Confidence: high. Caveat: `JournaledLruDiskCache` itself was not run (SQLite, `Looper`); the replay follows its
  source line by line and the race is entirely in the `EntryCache` calls.

### F2. Two concurrent `get`s of a new entry: the second sees the state `PRESENT` but the file `null` and misses an existing file — BUG-JMM-WEAK
- Test: `tests/FindingEntryCacheGetRaceTest.kt`; logs:
  `out/logs/com.bumptech.glide.integration.sqljournaldiskcache.FindingEntryCacheGetRaceTest.jmm.log` (FAIL, 69 s),
  `...scThenClassic.log` (TIMEOUT in `sc`), `out/logs/first-version/...{sc,classic}.log` (TIMEOUT at 10,000).
  Write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (`jmm`). The file of `k2` exists; the cache has no entry for `k2`.

  | Thread 1 | Thread 2 |
  |---|---|
  | get(2): k2 | get(2): null |

- Explanation. `get` records an unknown entry's state while it holds only the read lock
  (`JournaledLruDiskCache.java:233-246`). `Entry.setPresent` writes the plain field `file` (`EntryCache.java:71`),
  then the plain field `state` (line 72); the other reader reads `state` (lines 63, 67) and then `file` (line 59).
  Read-lock acquisitions are CASes on the AQS state: they order what each thread did before its acquire, not thread
  1's two writes after it. The execution graph: `T0:217 Write Plain Entry.file` and `T0:220 Write Plain
  Entry.state` (thread 1); thread 2 holds the read lock (its CAS 65536 → 131072 reads thread 1's CAS), reads
  `state ➜ PRESENT` (rf `T0:220`, lines 63 and 67) and `file ➜ null` (rf `T0:36`, the initial write, line 59).
  Message passing with plain accesses: store-store reordering (JIT or Arm) or load-load reordering (Arm; the branch
  on `state` does not order the following load).
- Herd: `herd/EntryCacheGetRace.java.litmus` (JAM21, with the lock CASes): Sometimes; `herd/EntryCacheGetRace.litmus`
  (AArch64 as HotSpot compiles it: `CASAL`, `DMB ISHST` of the `File` constructor, `STR`, `STR` ‖ `CASAL`, `LDR`,
  `CBZ`, `LDR`): Sometimes; control `herd/EntryCacheGetRaceVolatileState.java.litmus` (volatile `state`): Never.
- Contract: `JournaledLruDiskCache.java:223` "Returns a File committed previously for the given key, or null if no
  such File exists." The file was committed in an earlier session. For Glide it is a spurious miss: the image is
  fetched and decoded again.
- Hardware: not reproducible on x86 (TSO keeps both store order and load order); needs an Arm core (every Android
  phone) or a JIT that swaps the stores. No jcstress.
- Upstream: not found. Code identical at the pinned commit.
- Confidence: medium. `sc` never passed: it timed out at 10,000 and at 1,000 invocations (G2), and `classic` timed
  out at 10,000, so the guide's "sc passes first" condition is not met. In every interleaving a reader that sees
  `PRESENT` also sees the file, because `setPresent` writes `file` first and no other code writes `state = PRESENT`.
  The checker's graph and herd7 agree. An `sc` pass (a faster `sc`, or an `explore`-style test of the two calls
  with execution counts) would raise it.

### F3. A cancel while the shared Cronet request ends shrinks the listener list under the unlocked notification loop: the loop throws and the other load is never told — BUG-SC
- Test: `tests/FindingChromiumNotifyWhileCancelTest.kt`; logs:
  `out/logs/com.bumptech.glide.integration.cronet.FindingChromiumNotifyWhileCancelTest.{classic,sc,jmm}.log`; with
  `guardActiveJobEviction`: `...ChromiumRequestSerializerGuardedTest.{classic,sc,jmm}.log` (scenario 2). Write-up:
  `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (`classic`):

  | Thread 1 | Thread 2 |
  |---|---|
  | start(0): void, start(1): void (initial) | |
  | cancel(0): void | finish(): IndexOutOfBoundsException |
  | outcome(): L0:c=0,f=1 L1:c=0,f=0 L2:c=0,f=0 reqA:live (post) | |

  `sc` and `jmm`: `finish(): NullPointerException` (line 417), same outcome. In the guarded test the completion
  task's exception is dropped as `GlideExecutor` drops it, and the failure is the outcome alone
  (`L0:c=0,f=1 L1:c=0,f=0`, all three checkers). In every sequential order L1 is told exactly once.
- Explanation. `notifyFailure` and `notifySuccess` loop over the plain `ArrayList` `listeners` with `size` read once
  and no lock (`ChromiumRequestSerializer.java:400-404, 415-418`). Their comment (lines 408-414) says "Locking isn't
  necessary because the Job is removed from the serializer's job set at the beginning of onRequestFinished. After
  that point, whatever thread we're on is the only one that has access to the Job." But `cancelRequest` reads the
  Job under the lock and calls `removeListener` after releasing it (lines 176-185), and `removeListener` calls
  `listeners.remove` (line 270) while the loop runs. Classic trace: the cancel reads the Job; the request ends,
  `jobs.remove` (line 367), the loop reads size 2 and tells L0; the cancel removes L0; `listeners.get(1)` on a list of
  size 1 throws (line 416). `jobPool.put` (line 388) is skipped. The serializer's executor is a `GlideExecutor`,
  whose default strategy only logs the exception (`GlideExecutor.java:371-372, 427-430`); L1's
  `ChromiumUrlFetcher` never calls its `DataCallback`, and the load hangs. `ChromiumUrlFetcher.cancel` (line 39)
  runs on the main thread whenever a load is cleared, for example when a list item scrolls away.
- Contract: `ChromiumRequestSerializer.java:44-45` "Subsequent requests for in progress urls do not make new requests
  to cronet, but are notified when the existing cronet request completes."; `DataFetcher.java:50-51` "You MUST use
  the DataCallback once the request is complete."
- Hardware: not needed (interleaving).
- Upstream: not found. At the pinned commit (after 5.0.10) the new opt-in options `discardBuffersOnCancel` and
  `catchBufferOutOfMemoryError` make `removeListener` return once `onRequestFinished` has set `isFinished` under the
  lock, which would close this window (read, not run). Default options and `guardActiveJobEviction` alone keep the
  5.0.10 code.
- Confidence: high.

### F4. A late cancel marks the pooled `Job` cancelled and the next load that reuses it is cancelled at start — BUG-SC
- Test: `tests/FindingChromiumStaleCancelTest.kt`; logs:
  `out/logs/com.bumptech.glide.integration.cronet.FindingChromiumStaleCancelTest.{classic,sc,jmm}.log` (third
  version; earlier versions in `out/logs/first-version/` and `out/logs/second-version/`, see Notes). Write-up:
  `explanations/F4.md`, `stories/F4.json`.
- Scenario and results, the same under all three checkers:

  | Thread 1 | Thread 2 |
  |---|---|
  | startA(0): void (initial) | |
  | cancelA(0): void | finish(): failed |
  | startB(2): void, stateB(): cancelled (post) | |

  In every sequential order B's request stays live: the pool's `clearListeners` resets the Job (lines 442-449).
- Explanation. `cancelRequest` reads the Job under the lock and calls `removeListener` after releasing it
  (`ChromiumRequestSerializer.java:176-185`). Meanwhile `onRequestFinished` returns the Job to the pool, whose
  `clearListeners` empties `listeners` and sets `isCancelled = false` (lines 388, 442-449). `listeners.remove(L0)`
  then returns `false`; with `guardActiveJobEviction` off the early return (lines 271-273) is skipped, the list is
  empty, and `isCancelled = true` is set on the pooled Job (lines 274-275). `JobPool.get` and `Job.init` do not reset
  it (lines 233-236, 461-467). The next `startRequest` of any url takes the Job, starts the new request, and
  `publishRequestOrShouldCancel` returns `true` (lines 256-258), so `startRequest` cancels it (lines 170-171).
  Cronet's `onCanceled` then reports a failure with no exception to L2 (lines 187-190, 380;
  `ChromiumUrlFetcher.java:58-60`): image B fails to load though nobody cancelled it.
- Contract: `ChromiumRequestSerializer.java:39-40` "A new request is made to cronet if a url is requested and no
  cronet request for that url is in progress", and lines 49-50 "cancelling all requests for a url does cancel the
  cronet request"; `DataFetcher.java:77-78`: `cancel` "may be called before a load starts or after it finishes."
- Hardware: not needed (interleaving).
- Upstream: not found as such. PR #5808 "Guard active-job eviction behind opt-in Options in Cronet integration"
  (merged, in 5.0.10) fixed a related race (a delayed `onCanceled` evicting a newer Job from `jobs`) behind the
  opt-in `setGuardActiveJobEviction`, default `false`. Its early return in `removeListener` prevents F4:
  `ChromiumRequestSerializerGuardedTest` scenario 1 passes under all three checkers. The default is unchanged at the
  pinned commit.
- Confidence: high.

## Tool gaps and limitations met

- **G1 (new Lincheck defect): a `hashCode()` that calls `super.hashCode()` recurses until `StackOverflowError`.**
  `ConstantHashCodeTransformer` (`lincheck-src/jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/
  ConstantHashCodeTransformer.kt:42-46`) replaces every call of `hashCode()I` in analysed code, the `invokespecial`
  of `super.hashCode()` included, by `Injections.hashCodeDeterministic(obj)`, which calls `obj.hashCode()`
  virtually (`Injections.java:1058-1059`). The override calls itself. Reproducer without a library:
  `tests/ToolGapSuperHashCodeTest.kt` (expected `hash() = 43`): "Wow! You've caught a bug in Lincheck",
  `StackOverflowError` alternating `Injections.hashCodeDeterministic` and `SuperHashDerived.hashCode`, under
  `classic`, `sc` and `jmm` (`out/logs/ToolGapSuperHashCodeTest.*.log`). In Glide it is
  `CachedHashCodeArrayMap.hashCode` (`hashCode = super.hashCode()`, the map inside every `Options`), reached from
  `EngineKey.hashCode` on every `Engine.load`: it blocked the #5782 test under all three checkers. Not in
  `LINCHECK-OPEN-DEFECTS.md` (L31 is the related value-1 problem of the same function). An untried workaround: a
  non-empty `Options` hashed before the run (an empty map hashes to 0, so the cache never sticks).
- **G2 (L26, partly fixed): `sc` and `classic` too slow on two `JournaledLruDiskCache.get` calls**
  (`ReentrantReadWriteLock`, synchronized `EntryCache`/`LruCache`/`ArrayMap`): `sc` TIMEOUT at 10,000 and at 1,000
  invocations, `classic` TIMEOUT at 10,000, each in 120 s; `jmm` found F2 in 69 s. It leaves F2 without an `sc` pass.
- **G3: Lincheck loads classes the program never loads.** `LincheckInstrumentation.ensureClassHierarchyIsTransformed`
  calls `Class.getEnclosingClass` along the hierarchy of every object the test reaches. A `Glide.RequestOptionsFactory`
  made it load `com.bumptech.glide.Glide`, which implements `android.content.ComponentCallbacks2`:
  `NoClassDefFoundError` while creating the verifier's instance, all three checkers
  (`out/logs/first-version/com.bumptech.glide.load.engine.FindingEngineReleaseRaceTest.*.log`). Worked around by
  passing `null` for the unused factory and the unused `ImageViewTargetFactory` (`tests/GlideContexts.kt`). Harmless
  on a full classpath; on an Android library it turns a missing class the code never touches into a crash.
- `[WARN] Failed to get object field offset for field arg$1` / `arg$2` in the logs (lambda fields), not analysed; no
  effect seen.

## Notes

- **Stubs** (`java-src/android/`, compiled into `lib/local-src.jar`; each file says why it exists):
  `android.util.Log` (no-ops, `isLoggable` false), `android.text.TextUtils` (`isEmpty` with the framework's
  semantics), `android.net.Uri` (`encode` returns its input, which is what Android returns for
  `https://example.com/a.png`; used by `GlideUrl.toStringUrl`), `android.content.Context` and `ContextWrapper`
  (types for `GlideContext`; `getApplicationContext()` returns `this`), `android.os.Looper` (`getMainLooper()`
  returns `null`), `android.os.Handler` and `android.os.Message` (`obtainMessage`/`sendToTarget` throw). The last
  three exist only so that `Engine`'s constructor can build its `ResourceRecycler`; no tested path posts to it
  (`LruCache.remove` does not call `onItemEvicted`), and a post would throw rather than silently do nothing.
- `org.chromium.net:cronet-api:72.3626.96` stands in for the POM's runtime dependency
  `com.google.android.gms:play-services-cronet:17.0.1`; the tests use only its abstract API classes
  (`UrlRequest`, `UrlRequest.Builder`, `UrlRequest.Callback`, `CronetException`) with fakes.
- Test-support classes live in the library's packages to reach package-private classes: `EntryCacheSupport.kt`,
  `ChromiumSupport.kt`, `GlideExecutors.kt` (a `GlideExecutor` over an inline or task-dropping executor, through the
  package-private constructor, `GlideExecutor.java:233`) and `GlideContexts.kt`.
- **Test versions.** `FindingChromiumStaleCancelTest` v1 compared every listener count and A's request state; it
  failed on a harmless overlap (L0 not told, A's finished request cancelled too), WRONG-TEST, logs in
  `out/logs/first-version/`. v2 compares only B's request; `classic` showed F4, but `sc`/`jmm` hit F3's race first
  (one listener, `NullPointerException` in the loop), logs in `out/logs/second-version/`. v3 drops the completion
  task's exceptions as `GlideExecutor` does (`logTaskErrors`), and all three checkers show F4. The same change went
  into `ChromiumRequestSerializerGuardedTest` before its only run; `FindingChromiumNotifyWhileCancelTest` keeps the
  exceptions (its run predates the change; the change only reads `cancelled` once, which no path of that test sets).
  `FindingEngineReleaseRaceTest` v1 crashed on G3 (`out/logs/first-version/`), v2 on G1.
  `FindingEntryCacheGetRaceTest`: `jmm` keeps 10,000 invocations (its FAIL is from that configuration); `sc` and
  `classic` were lowered to 1,000 after both timed out at 10,000, and `scThenClassic` runs them in one JVM to save a
  call; `sc` timed out again, so `classic` at 1,000 never ran.
- Not run for lack of budget: `EntryCacheTest` (get/put/delete without `clear`, lowered to 4 random scenarios × 250),
  `DiskCacheWriteLockerTest` (8 × 600, 2 threads × 2, plus two keys in opposite orders), `EngineReleaseRaceFixTest`
  (also blocked by G1).
- The `jmm` failure of `FindingEntryCacheClearTest` and `FindingChromium*Test` needs no relaxed behaviour: `sc` and
  `classic` fail the same way.
- Upstream checks used GET requests to `github.com` pages and `raw.githubusercontent.com` (the REST API returned 403,
  `gh` had no token). bumptech/glide#5782 was read the same way and is still open.
- One read-only `git log -1` ran in `./lincheck-src`, which resolved to the `.` repository; no other
  git command touched `.`. `upstream/` was deleted at the end.
