# TelegramMessenger/Telegram-Android — github:TelegramMessenger/Telegram-Android@4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7

JDK 17. Telegram for Android is an app and publishes no JVM artifact of its own code. The tested files are copied
unmodified from the pinned commit, which is still the head of `master` on 2026-12-12 (`git ls-remote`), into
`java-src/`: `me/vkryl/core/reference/{ReferenceList,ReferenceUtils,ReferenceCreator}.java` (Telegram's copy of
Vyacheslav Krylov's X-Core) and `org/telegram/messenger/{AccountInstance,LruCache,AnimatedFileDrawableStream,
FileLoadOperationStream}.java`. They were compiled with one `hunt-javac` call, against `androidx.annotation:annotation:1.1.0`
and `androidx.collection:collection:1.1.0` from Google Maven (one `hunt-fetch`) and the stubs and the one fake listed
under Notes. 15 `hunt-*` calls were used: `hunt-fetch`, `hunt-javac`, two `hunt-compile`, ten `hunt-run-class`, one
`hunt-run`. They started 30 test JVMs. No jcstress run (the only relaxed-memory candidate needs store-store
reordering, which x86 does not do); three herd7 runs (free).

## Scope
The JVM code of the repository is 2616 Java/Kotlin files (`upstream-files.txt`): `TMessagesProj/src/main/java` holds
`org.telegram.ui` (1671 files: activities, views, cells), `org.telegram.messenger` (367: the controllers, loaders and
storage of the app), `org.telegram.utils` (144), `org.telegram.tgnet` (43: the Java side of the native network
library), `me.vkryl` (23, a copy of X-Core) and a vendored `androidx.recyclerview` (39); `TMessagesProj_Modules/webrtc`
is a vendored copy of WebRTC's Java API. The survey grep of `GUIDE-RUN3.md` §2 was run over `messenger`, `tgnet`,
`utils`, `me.vkryl` and the top-level package, and a second time over `ui`; the top files were read. A third grep looked
for `localInstance = Instance[`, the lazy per-account singleton shape that runs through the whole app.

Almost all of the app's concurrency is confinement: work is posted to the UI thread or to one of the
`DispatchQueue`/`DispatchQueue2` threads (Android `Looper`s), and the big controllers (`MessagesController`, over 23000
lines, `MessagesStorage`, `NotificationsController`, `ImageLoader`, `FileLoader`, `FileLoadOperation`) rely on that.
`TLRPC.java` and `MessagesController.java` top the grep only because of TL names containing "notify".
Four classes implement their own coordination, can be built without an Android runtime, and were tested:

- `org.telegram.messenger.AccountInstance` — the per-account entry point, created lazily by double-checked locking
  over a plain slot of a static array: the shape of 33 singletons of the app (`GUIDE.md` §3a item 2, hand-rolled
  double-checked locking with publication through an array slot). The one relaxed-memory candidate of the repository.
- `me.vkryl.core.reference.ReferenceList` — a listener list documented as thread-safe ("All methods are thread-safe,
  except iterator()") that may be changed during an iteration; `synchronized` plus deferred add/remove lists.
- `org.telegram.messenger.LruCache` — `ImageLoader`'s image memory cache, a copy of `android.util.LruCache` ("This
  class is thread-safe") with Telegram additions that skip its monitor.
- `org.telegram.messenger.AnimatedFileDrawableStream` — the blocking bridge between an animated file's decoder thread
  and its download: a plain `CountDownLatch` field, a volatile flag and a monitor. Tested with a fake download.

Left out (reasons in the inventory): `DispatchQueue2`/`DispatchQueue` (Android `Handler`/`Looper`, which the guide
forbids stubbing; `DispatchQueue2`'s hand-over of early tasks was read and looks correct), `DispatchQueuePriority`
(thread pool; its `pause`/`resume` have no caller), the settings and server-config entries (correct volatile
double-checked locking; a two-field read of the config entries is noted in the inventory), the commons-lang `FormatCache` copy
(correct `putIfAbsent` idiom), and the large Android/native classes (`FileLoadOperation`, `RLottieDrawable`,
`DictationAsr`, the wallet engine, `KeepAliveJob`). The repository vendors no JCTools, Agrona, Disruptor or
ConcurrentLinkedHashMap copy; `org.telegram.messenger.time.FastDateParser/FastDatePrinter/FormatCache` are an Apache
commons-lang 3.x copy, whose run also left them out.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.telegram.messenger.AccountInstance` | lazy init | double-checked locking: plain read of a slot of `static volatile AccountInstance[] Instance` outside `synchronized (AccountInstance.class)`, plain array store of the new object; its only field `currentAccount` is not final | `tests/FindingAccountInstanceDclTest.kt` |
| 32 more per-account singletons with the same `getInstance`: in `messenger` `MessagesController`, `MessagesStorage`, `ContactsController`, `MediaDataController`, `NotificationsController`, `NotificationCenter`, `SendMessagesHelper`, `SecretChatHelper`, `FileLoader`, `FileRefController`, `DownloadController`, `LocationController`, `StatsController`, `UserConfig`, `ChatThemeController`, `GiftAuctionController`, `MemberRequestsController`, `BotForumHelper`, `BotGuardHelper`, `BirthdayController`, `FactCheckController`, `HashtagSearchController`, `utils.EphemeralMessagesHelper`, `voip.GroupCallMessagesController`; `tgnet.ConnectionsManager`; in `ui` `Stars.StarsController`, `Stars.BotStarsController`, `Business.BusinessLinksController`, `Business.BusinessChatbotController`, `Business.QuickRepliesController`, `Business.TimezonesController`, `Wallet.GramWallet` | lazy init | the same double-checked locking over a plain array slot (28 declare the array `volatile`, as `AccountInstance` does; `ConnectionsManager`, `FileLoader`, `MemberRequestsController`, `ChatThemeController` declare it `final`, which changes nothing for the slots); many non-final fields set in constructors and field initialisers | no: same code as `AccountInstance` (F1 applies to each); their constructors need SQLite, `SharedPreferences`, the native network library or the UI. `BotGuardHelper` locks `BotForumHelper.class` (copy-paste; still one lock per creation) |
| `me.vkryl.core.reference.ReferenceList` | listeners | `synchronized (items)`; while an iteration runs (`isLocked`), add/remove go to plain `itemsToAdd`/`itemsToRemove` lists applied by `unlock()`; optional `Semaphore` for iterating threads; `WeakReference` entries | `tests/ReferenceListTest.kt`, `tests/FindingReferenceListReAddTest.kt`, `tests/FindingReferenceListAddRemoveTest.kt` |
| `me.vkryl.core.reference.ReferenceMap` | registry | `synchronized (map)` over a `HashMap` of `ReferenceList`s, recycled through a plain `reuse` chain; `iterator(key)` calls the list's `iterator()` (which may wait on the list's semaphore) while holding the map's monitor | no: delegates to `ReferenceList`; the app constructs it with `isThreadSafe = false` and uses it on the main thread (`LeakDetector`: "All public methods must be called on the main thread"; `GiftAuctionController`) |
| `org.telegram.messenger.LruCache` | cache | `synchronized (this)` for get/put/remove/trimToSize over an access-ordered `LinkedHashMap`; `moveToFront`, `contains`, `getFilterKeys` and the `mapFilters` index (plain `LinkedHashMap` of `ArrayList`s, updated by put/remove after the monitor) without it | `tests/LruCacheTest.kt`, `tests/FindingLruCacheMoveToFrontTest.kt`, `tests/FindingLruCacheFilterKeysTest.kt` |
| `org.telegram.messenger.AnimatedFileDrawableStream` | other (blocking stream, wakeup) | plain `countDownLatch` field created by the reader and opened/cleared by `newDataAvailable` on the download's stage queue; `volatile boolean canceled`; `synchronized (sync)` around the cancel checks | `tests/FindingStreamLostWakeupTest.kt`, `tests/FindingStreamReadZeroTest.kt` |
| `org.telegram.messenger.DispatchQueue2` | scheduler | tasks posted before the looper runs go to a pending list under `lock`; the thread hands them to its `Handler` and publishes the `volatile handler` inside the same lock; `CountDownLatch readyLatch` | no: Android `Handler`/`Looper`/`Message`/`SystemClock` (not to be stubbed). Read: every path re-checks `pending` under the lock and falls back to the published handler; no race found |
| `org.telegram.messenger.DispatchQueue` | scheduler | `Thread` + Android `Looper`; `volatile Handler`; posts wait on a `CountDownLatch` until the looper is ready | no: Android `Looper` |
| `org.telegram.DispatchQueuePriority` | scheduler | `ThreadPoolExecutor(1, 1)` over a `PriorityBlockingQueue`; `beforeExecute` waits on a `volatile CountDownLatch pauseLatch`; `pause()` is check-then-act on it | no: a real thread pool; `pause`/`resume` have no caller in the app (only `ImageLoader.cacheOutQueue` is created) |
| `org.telegram.messenger.FileLoadOperation` | other (download state machine) | confined to `Utilities.stageQueue`; `getDownloadedLengthFromOffset` posts to it and waits on a `CountDownLatch`; `synchronized (this)` around the parts file; `volatile` flags | no: network, files, 2800 lines; faked in the stream tests |
| `org.telegram.messenger.KeepAliveJob` | other (latch) | static `volatile CountDownLatch` + `volatile boolean startingJob` + `synchronized (sync)` | no: Android `JobIntentService`, static state |
| `org.telegram.utils.settings.BooleanSetting`, `IntSetting`, `LongSetting`, `FloatSetting`, `StringSetting`, `EnumSetting` | lazy init | `volatile loaded` + double-checked load under `synchronized (this)`; `synchronized` setters | no: correct volatile double-checked locking; needs `SharedPreferences` |
| `org.telegram.utils.server.config.ConfigIntImpl`, `LongValueEntry`, `ConfigDoubleImpl`, … | other (config value) | two `volatile` fields `hasValue`/`value`; one writer thread ("apply and load then run on one thread", `ConfigRegistry` Javadoc), readers on any thread | no: by reading, a reader paused between its two volatile reads while a key goes absent and then gets a new value can return the new value and, on its next read, the default; config updates come minutes apart, negligible |
| `org.telegram.messenger.time.FormatCache` (+ `FastDateParser`, `FastDatePrinter`) | cache | `ConcurrentHashMap` get, create, `putIfAbsent`; static caches (commons-lang 3.x copy) | no: correct idiom; static state |
| `org.telegram.messenger.ImageLoader` | cache + scheduler | three `LruCache`s, plain `HashMap`s of tasks confined to the UI thread and `imageLoadQueue`, `DispatchQueuePriority`/`DispatchQueue2` queues | no: Android, network; its `LruCache` is tested |
| `org.telegram.messenger.NotificationCenter` | event bus | `@UiThread`; observers in `SparseArray`s; `allowedNotifications` | no: main thread only, Android |
| `org.telegram.messenger.FileLog` | other (logger) | static `DispatchQueue2 logQueue`, `AtomicInteger pendingProtocolDumps` | no: static, files |
| `org.telegram.messenger.utils.BitmapsCache` | cache | `AtomicBoolean cancelled`, `AtomicInteger framesProcessed`, monitors on the cache file | no: Android `Bitmap`, files |
| `org.telegram.messenger.voip.VoiceLiveTap` | other (sink) | static `volatile Sink`; `clearSink` compares and then writes (not a CAS) | no: static, two statements |
| `org.telegram.utils.twidget.WidgetGate` | rate limiter | every method `synchronized`; `SystemClock` | no: every access under one monitor |
| `org.telegram.ui.Components.RLottieDrawable` | other (render pipeline) | `volatile` bitmaps and flags, `CountDownLatch frameWaitSync`, native renderer | no: native code, Android `Bitmap` |
| `org.telegram.ui.Dictation.DictationAsr`, `DictationModels` | registry + future | `volatile` model fields and native handles; static `CountDownLatch fetching` under `static synchronized` | no: native speech models, network |
| `org.telegram.ui.Wallet.GramWalletStorage`, `WalletEngine2` | other | `static synchronized` listener list, `synchronized (LOCK)` epochs; `synchronized` engine calls with `AtomicBoolean` cancel flags | no: network, Android storage |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, `sc` only if `jmm` fails, and `classic` only if `sc` fails
as well; `FindingAccountInstanceDclTest.classic` was run on its own (`hunt-run`). Custom scenarios: 5000 invocations.
Random tests: 8 scenarios × 1000 invocations, 2 threads × 2 operations (`ReferenceListTest`: 2 before, 1 after;
`LruCacheTest`: 1 before, 1 after). No log contains `Failed to retransform` or `VerifyError`.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingAccountInstanceDclTest | org.telegram.messenger.AccountInstance | account() ‖ account(), `account()` = `getInstance(1).getCurrentAccount()` | PASS (5000 invocations) | PASS (exhausted, 5 executions) | FAIL: account(): 1 ‖ account(): 0 | BUG-JMM-WEAK (F1) |
| ReferenceListTest | me.vkryl.core.reference.ReferenceList | add(i), remove(i), iterate() (one iterating thread), i ∈ 0..2 | FAIL | FAIL | FAIL | BUG-SC (F2): all three report the minimized scenario init add(1); iterate(): "1" ‖ remove(1): true, add(1): false |
| FindingReferenceListReAddTest | me.vkryl.core.reference.ReferenceList | init add(0); iterate() ‖ remove(0), add(0); post iterate() | FAIL: add(0): false, post "" | FAIL: same | FAIL: same | BUG-SC (F2) |
| FindingReferenceListAddRemoveTest | me.vkryl.core.reference.ReferenceList | init add(0); iterate() ‖ add(1), remove(1); post iterate() | FAIL: remove(1): false, post "10" | FAIL: same | FAIL: same | BUG-SC (F2) |
| LruCacheTest | org.telegram.messenger.LruCache (size 2) | put/get/remove/moveToFront(key ∈ a, b, a@1, a@2), filters() | FAIL | FAIL | FAIL | BUG-SC (F4): all three report filters(): "" ‖ put("a@1"): null |
| FindingLruCacheMoveToFrontTest | org.telegram.messenger.LruCache | init put(a); moveToFront(a) ‖ get(a); post get(a) | FAIL: get(a): null | FAIL: same | FAIL: same | BUG-SC (F3) |
| FindingLruCacheFilterKeysTest | org.telegram.messenger.LruCache | put(a@1) ‖ put(a@2); post filters() | FAIL: filters(): "2" | FAIL: same | FAIL: same | BUG-SC (F4) |
| FindingStreamLostWakeupTest | org.telegram.messenger.AnimatedFileDrawableStream | read() ‖ arrive(), result of read() not checked | FAIL: read() hung ("livelock" label, thread parked in `await`) | FAIL: read() hung (deadlock) | FAIL: read() hung (see Notes) | BUG-SC (F5) |
| FindingStreamReadZeroTest | org.telegram.messenger.AnimatedFileDrawableStream | read() ‖ arrive() | FAIL: read(): 0 | FAIL: read(): 0 | FAIL: read(): 0 | BUG-SC (F6) |

## Findings

### F1. `AccountInstance.getInstance` publishes the new instance through a plain array slot: another thread can see the instance of account 1 report account 0 — BUG-JMM-WEAK
- Test: `tests/FindingAccountInstanceDclTest.kt`. Logs: `out/logs/FindingAccountInstanceDclTest.{jmm,sc,classic}.log`;
  herd7: `herd/AccountInstanceDcl*.litmus`, results in `out/logs/herd.txt`. Write-up: `explanations/F1.md`,
  `stories/F1.json`.
- Scenario and results (`jmm`):

  | Thread 1 | Thread 2 |
  |---|---|
  | account(): 1 | account(): 0 |

  `account()` is `AccountInstance.getInstance(1).getCurrentAccount()`; no instance exists before. Every order gives 1
  to both threads.
- Explanation: `getInstance` (AccountInstance.java:12-23) reads `Instance[num]` outside the lock (line 13); the field
  `Instance` is `volatile` (line 11), but that makes only the read of the array reference volatile, the element
  access is a plain `aaload`. The creator stores the new object with a plain `aastore` (line 18) after the
  constructor's plain write `currentAccount = instance` (line 26; the field, line 10, is not final). In the graph,
  thread 2's read of the slot (T1:6, `Plain`) reads from thread 1's store (T0:19), and its read of `currentAccount`
  (T1:8, line 106) reads from the allocation (T0:17), not from the constructor's write (T0:18): no happens-before
  edge orders that write before the read. Pattern: unsafe publication (message passing through a plain slot).
  `classic` and `sc` pass (the constructor finishes before the store in every interleaving).
- Contract: no Javadoc. The evident contract of `getInstance(num)` is "the `AccountInstance` of account `num`", and
  every getter picks the account's controllers by `currentAccount` (e.g. line 30). The method is meant for concurrent
  use: the array is declared `volatile` (the double-checked-locking intent) and it is called from several threads —
  the native network thread through `ConnectionsManager.onBytesSent` (TgNetWrapper.cpp:371-372 calls it from
  ConnectionSocket.cpp:633; ConnectionsManager.java:901-903 calls `getInstance` directly), and `BaseController`'s
  constructor (BaseController.java:12) on whatever thread first creates a controller. JLS §17.4.5: without
  happens-before a read may see the default value; §17.5 gives that guarantee only to final fields.
- Model check: `herd/AccountInstanceDcl.java.litmus` JAM21 **Sometimes**. AArch64 for HotSpot's code:
  `herd/AccountInstanceDcl-c1.litmus` (C1: store-store barrier only after the allocation, none at the end of a
  constructor that writes no final field; the reader's second load depends on the first) **Sometimes**;
  `herd/AccountInstanceDcl-ctorbarrier-st.litmus` (the interpreter's `DMB ISHST` at the return of every void method,
  or C2 when it folds the constructor's store into the allocation, addendum B1) **Never**.
- Hardware: not reproducible on x86 (TSO does not reorder the two stores); no jcstress run. On Arm it needs C1-compiled
  `getInstance` (likely: `getInstance(0)` is hot long before account 1's instance is created). Telegram runs on ART,
  whose barriers were not checked.
- Upstream: not found (GitHub issue/PR search in TelegramMessenger/Telegram-Android for `AccountInstance`: 0 results);
  `master` = the pinned commit.
- Confidence: medium. The checker's execution is clean and herd7 allows it under JAM21 and on Arm for C1 code. The
  window is the first creation of an account's instance, and only accounts 1-3 are affected (0 is the right answer
  for account 0). The same pattern in the 32 other singletons, whose objects have many non-final fields, was not
  tested. A run on ART/Arm hardware would raise the confidence.

### F2. `ReferenceList`: changes made while another thread iterates ignore the pending lists — a listener removed and re-added is lost, a listener added and removed stays registered — BUG-SC
- Tests: `tests/FindingReferenceListReAddTest.kt`, `tests/FindingReferenceListAddRemoveTest.kt`, `tests/ReferenceListTest.kt`
  (the random test found the first shape by itself). Logs: `out/logs/<test>.{classic,sc,jmm}.log`.
  Write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* add(0): true | |
  | iterate(): "0" | remove(0): true |
  | | add(0): false |
  | *after:* iterate(): "" | |

  and (`FindingReferenceListAddRemoveTest`): init add(0); iterate(): "0" ‖ add(1): true, remove(1): false;
  after: iterate(): "10". In any order, `add` and `remove` both return `true` and the final list is "0" in both
  scenarios.
- Explanation: during an iteration (`isLocked`, set by `iterator()`, ReferenceList.java:236), `remove` records the
  reference in `itemsToRemove` (line 176) and `add` records a new one in `itemsToAdd` (line 155); `unlock()` applies
  both when the iteration ends (lines 104-117). But both methods first call `indexOf` (lines 119-131), which scans
  only `items`. A listener with a pending removal is still in `items`, so `add` returns `false` (lines 150-152)
  and line 156, meant to cancel the pending removal, is not reached; `unlock()` then removes it. A listener added
  during the iteration is only in `itemsToAdd`, so `remove` returns `false` (lines 169-171) and `unlock()` adds it.
  Plain interleavings, every access under `synchronized (items)`. The same steps happen on one thread when a
  listener re-registers itself from its callback during the iteration.
- Contract: ReferenceList.java:33-37, "Object that keeps references to items and allows modifying itself during
  iteration. All methods are thread-safe, except {@link #iterator()}."; `add`, lines 145-147: "@return False when
  item is already present in the list".
- Hardware: not needed, plain interleavings.
- Upstream: not found in Telegram-Android (issue/PR search for `ReferenceList`: 0). X-Core's current
  `ReferenceList` (TGX-Android/X-Core `main`, read for comparison) has the same `add` and `remove`; it differs only
  in the iterator's interrupt handling and in having `forEachItem`/`findFirst`.
- Confidence: high for the behaviour (all three checkers, contract quoted). In Telegram the lists are used on the
  main thread (`ViewOnPostDraw`, `Choreographer60FpsContent`, `GlassEngine`, `GiftAuctionController`), so the
  practical path is a callback that unregisters and re-registers (or registers and unregisters) during a
  notification loop.

### F3. `LruCache.moveToFront` removes and re-inserts the entry without the cache's lock: a concurrent `get` misses an image that is cached all the time — BUG-SC
- Test: `tests/FindingLruCacheMoveToFrontTest.kt`. Logs: `out/logs/FindingLruCacheMoveToFrontTest.{classic,sc,jmm}.log`.
  Write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *init:* put(a): null | |
  | moveToFront(a): void | get(a): null |
  | *after:* get(a): v | |

- Explanation: `moveToFront` (LruCache.java:76-81) runs `map.remove(key)` and then `map.put(key, value)` without the
  monitor that `get` holds (lines 59-64). The classic trace pauses thread 1 inside `remove` (after the node is
  unlinked from its bucket) and runs `get`, which finds nothing and returns `null` (line 65). `ImageLoader` calls
  `moveToFront` on the UI thread (`loadImageForImageReceiver`, ImageLoader.java:3393-3500; `ImageReceiver.moveImageToFront`
  and `moveLottieToFront`, ImageReceiver.java:3229-3247); `NotificationsController` reads the same cache on its
  notifications queue (`getImageFromMemory`, NotificationsController.java:4701, inside `showOrUpdateNotification`).
  The unlocked `remove`/`put` also modifies the `LinkedHashMap` while a locked `get` (access order) relinks it; that
  corruption was not tested.
- Contract: LruCache.java:18-24 ("Static library version of android.util.LruCache … See the framework SDK
  documentation for a class overview"); the framework class (AOSP `core/java/android/util/LruCache.java`): "This
  class is thread-safe." (line 48) and "A return value of null from get, put or remove is unambiguous: the key was
  not in the cache." (lines 55-57); the copy's `get` Javadoc (lines 47-52): "This returns null if a value is not
  cached".
- Hardware: not needed, a plain interleaving.
- Upstream: not found (issue/PR search for `moveToFront`: 0).
- Confidence: high for the race; impact low (a cache miss: a notification without the cached avatar, or a decode).

### F4. `LruCache.put` updates the filter-key index after leaving the lock: two filtered versions of one image lose one filter, and a reader sees an empty list — BUG-SC
- Tests: `tests/FindingLruCacheFilterKeysTest.kt`, `tests/LruCacheTest.kt`. Logs:
  `out/logs/FindingLruCacheFilterKeysTest.{classic,sc,jmm}.log`, `out/logs/LruCacheTest.*.log`.
  Write-up: `explanations/F4.md`, `stories/F4.json`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(a@1): null | put(a@2): null |
  | *after:* filters(): "2" | |

  Any order leaves "1,2". The random test (all three checkers): `filters(): ""` ‖ `put(a@1): null` — the index held
  an empty list for "a", which no sequential order produces (`null` before the put, `["1"]` after).
- Explanation: `put` updates `mapFilters`, a plain `LinkedHashMap` of `ArrayList`s, after its synchronized block
  (LruCache.java:103-113): `get` (line 105), create and `put` a list if none (lines 106-109), `add` the filter
  (line 111). Classic trace: thread 2 finds no list and is paused inside `mapFilters.put("a", A)`; thread 1's whole
  put creates list B = ["1"] and inserts it; thread 2's `put` then replaces B with A, and adds "2". `getFilterKeys`
  (lines 68-74) and `remove` (lines 178-188) use the index without the lock too. `ImageLoader.replaceImageInCacheInternal`
  (ImageLoader.java:2949-2968) renames every filtered version listed there when a photo gets a new key; a lost
  filter leaves that version under the old key, and an empty list renames nothing (its `else` branch runs only for
  `null`).
- Contract: as F3, "This class is thread-safe." (AOSP LruCache.java:48), by reference from LruCache.java:18-24.
- Hardware: not needed, plain interleavings.
- Upstream: not found (issue/PR search for `getFilterKeys`: 0).
- Confidence: high for the race. Practical impact low: the writers checked in the app (`ImageLoader`'s puts,
  `putImageToCache` callers, `replaceImageInCache` callers) run on the UI thread, so it needs a caller that the
  thread-safety promise allows but Telegram does not have today.

### F5. `AnimatedFileDrawableStream.read` loses the wakeup of a part that arrives between its length check and the creation of its latch: the decoder waits for bytes that are already there — BUG-SC
- Test: `tests/FindingStreamLostWakeupTest.kt` (the return value of `read` is not checked: only a hang can fail it).
  Logs: `out/logs/FindingStreamLostWakeupTest.{classic,sc,jmm}.log`. Write-up: `explanations/F5.md`, `stories/F5.json`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | read(): `<hung>` | arrive(): void |

  `read()` is `stream.read(0, 8)` on a download with no bytes yet; `arrive()` is the download's stage queue recording
  8 bytes and notifying the stream. In either order `read` returns.
- Explanation: `read` asks for the downloaded length (AnimatedFileDrawableStream.java:65), and if it is 0 creates a
  latch in the plain field `countDownLatch` (line 78) and waits on it (lines 97-99). `newDataAvailable` (lines
  179-184), called by the download for every part (FileLoadOperation.java:678, 687-693), opens the latch only if the
  field holds one. Classic trace: the length check returns 0, thread 2 records the part and finds no latch, thread 1
  stores its latch and parks in `await()`. `getDownloadedLengthFromOffset` runs on the same stage queue
  (FileLoadOperation.java:770-791), so the part can arrive right after the check. Nothing opens the latch until the
  next part or the "finished" notification (FileLoadOperation.java:1594) or a cancel; the decoder thread is blocked
  inside FFmpeg's read callback (gifvideo.cpp:260).
- Contract: no Javadoc; the evident contract of a blocking read over a download (`FileLoadOperationStream.newDataAvailable`)
  is that it returns once the requested bytes are downloaded.
- Hardware: not needed, a plain interleaving.
- Upstream: not found (issue/PR search for `AnimatedFileDrawableStream`: 0). The code logs "infinity stream reading!!!"
  for streams read too often after a cancel (line 54); no trace of this window.
- Confidence: high for the interleaving (all three checkers, with a fake download that keeps the stage queue's two
  steps atomic). Practical impact: a stalled animation until the next part arrives; a permanent stall needs the last
  part and the "finished" notification both to fall into the window.

### F6. `AnimatedFileDrawableStream.read` reads its latch field twice: a part arriving in between makes it call `await()` on null and return 0 bytes, which stops the decoder — BUG-SC
- Test: `tests/FindingStreamReadZeroTest.kt`. Logs: `out/logs/FindingStreamReadZeroTest.{classic,sc,jmm}.log`.
  Write-up: `explanations/F6.md`, `stories/F6.json`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | read(): 0 | arrive(): void |

- Explanation: `read` checks `countDownLatch != null` (line 97), sets `waitingForLoad` (line 98) and reads the field
  again for `countDownLatch.await()` (line 99). `newDataAvailable` counts the latch down and sets the field to `null`
  (lines 180-182). In between, the second read gets `null`; the `NullPointerException` is caught at line 105 and
  `read` returns `availableLength`, still 0 (line 108). The native decoder treats 0 as a request to stop: FFmpeg's
  read callback returns `AVERROR_EXIT` (gifvideo.cpp:260-266). Shared root cause with F5: the plain latch field is
  created, checked and cleared by two threads without a lock; one fix (do all three under `sync` and re-check the
  length after creating the latch) closes both.
- Contract: as F5; `read` returns 0 although the bytes it asked for are downloaded.
- Hardware: not needed, a plain interleaving.
- Upstream: not found (see F5).
- Confidence: high for the interleaving; the window is a few instructions wide.

## Tool gaps and limitations met
- None that changed a result. The finding tests that fail under `sc`/`jmm` fail the same way under `classic`, and the
  one `jmm`-only failure (F1) has a clean graph that herd7 confirms.
- `FindingStreamLostWakeupTest.jmm` reaches the hang through another execution: thread 2's `newDataAvailable` reads
  the latch at line 180 (from thread 1's write, T0:48) and `null` at line 181 (from the initial state, T0:4), so it
  throws `NullPointerException` and never counts down. Two plain reads of one field going backwards are allowed by
  JAM21 but by no hardware (addendum B1.2): this particular execution is `JMM-SPEC-ONLY`. It is not a candidate: the
  SC execution of F5 (classic, sc) gives the same hang.
- The classic checker labels F5's hang "All unfinished threads are in livelock due to non-terminating loops"; the
  trace ends with thread 1 parked in `CountDownLatch.await()` (its parks wake spuriously under `classic`); `sc` and
  `jmm` call it a deadlock.
- `[WARN] Failed to get object field offset for field arg$1` / `arg$2` in the `sc`/`jmm` logs of the two stream tests
  (captured fields of a lambda); no visible effect, as in shizuku.

## Notes
- Stubs under `java-src/` (none of them takes part in a tested race; every one is marked `STUB` or `FAKE` in its
  header): for `AccountInstance`, the classes its getters name — `MessagesController` (+ `getNotificationsSettings`),
  `GiftAuctionController`, `MessagesStorage`, `ContactsController`, `MediaDataController`, `NotificationsController`,
  `NotificationCenter`, `LocationController`, `SendMessagesHelper`, `SecretChatHelper`, `StatsController`,
  `FileRefController`, `MemberRequestsController`, `tgnet.ConnectionsManager`, `ui.Components.Paint.PersistColorPalette`
  (each `getInstance` throws), `UserConfig` (`MAX_ACCOUNT_COUNT = 4`, the upstream value) and
  `android.content.SharedPreferences`; for `AnimatedFileDrawableStream`, `tgnet.TLRPC` (three empty TL types),
  `ImageLocation` (the `location` field), `MessageObject`, `DownloadController` (`isDownloading` false; only reached
  for a `MessageObject` parent), `FileLog` (prints the stack trace), `androidx.media3.exoplayer.ExoPlayer` (an unused
  import), and `FileLoader` (hands the test's operation to the stream and registers the stream with it; the video
  bookkeeping calls do nothing).
- The one fake: `java-src/org/telegram/messenger/FileLoadOperation.java`, a download whose progress the test sets.
  The real class answers `getDownloadedLengthFromOffset` and records a part plus notifies its streams on one serial
  thread, `Utilities.stageQueue` (FileLoadOperation.java:678, 687-693, 770-791); the fake makes the same two steps
  atomic with its monitor, without a thread. F5 and F6 depend on this model; the windows they show are in
  `AnimatedFileDrawableStream`, between the two stage-queue steps.
- `ReferenceList`'s entries are `WeakReference`s (`ReferenceCreator.newReference`); the tests keep the listeners
  strongly reachable for the whole invocation, so no reference clears.
- Static state: `AccountInstance.Instance` is reset to `null` for account 1 in the test's constructor (the array is
  read once by reflection, outside the scenarios); `FileLoader.streamOperation` (a stub static) is set in the stream
  tests' constructors before the stream is created.
- `FindingStreamLostWakeupTest` first ran with the content that is now `FindingStreamReadZeroTest` (results checked;
  all three checkers reported F6's `read(): 0`). Since Lincheck stops at the first failing execution, the hang of F5
  needed a test that does not check `read`'s result; the class was renamed and the new `FindingStreamLostWakeupTest`
  written and run, which overwrote the first logs. `FindingStreamReadZeroTest`'s own logs reproduce F6.
- Header comments corrected after the runs, no code change: `LruCacheTest.kt` (line numbers of `contains` and of
  `remove`'s index update, and a thread claim about `CameraController` that could not be confirmed) and
  `FindingAccountInstanceDclTest.kt` (the number of singletons with the same `getInstance`: 32, not 21).
- Seen by reading, not tested: with `isThreadSafe = true` and `cacheIterator = false`, `ReferenceList.iterator()`
  acquires the semaphore and returns `Collections.emptyIterator()` for an empty list without releasing it
  (lines 229-245), so the next `iterator()` blocks for ever; no caller in the app uses that configuration (the same
  code is in X-Core).
- `upstream/` (the sparse clone) and `upstream-dl/` (the X-Core, AOSP and JNI files read for comparison) were deleted;
  `fetch-commands.txt` lists how to get them back.
