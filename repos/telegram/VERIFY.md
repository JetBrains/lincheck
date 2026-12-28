# Verification — TelegramMessenger/Telegram-Android @ 4a0740dc2a41e53bbb563eee9dafdcf3999bb8d7

Verifier of the third run. Pinned commit = `master` on 2026-12-12 (GitHub API, branch `master`).
10 `hunt-*` calls (one `hunt-run-class`, eight `hunt-run`, one `hunt-compile`), no jcstress, herd7 runs (free).
All re-runs log to `out/verify-logs/`; the agent's `out/logs/` are untouched.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `AccountInstance.getInstance` DCL over a plain array slot (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, medium) | Source lines 10-27, 106; jmm FAIL / sc PASS (exhausted) / classic PASS re-run; jmm graph read (T1:8 rf T0:17); herd7 re-run, two ART-shaped Arm litmus files added (optimizing compiler: Sometimes; interpreter: Never) from ART sources; callers on other threads checked |
| F2 `ReferenceList` add/remove during an iteration ignore the pending lists (BUG-SC) | **REAL-BUG** (reclassified BUG-SINGLE-THREAD, high) | Source lines 98-185, 228-291; both classic tests re-run FAIL; new plain one-thread test FAIL; origin X-Core, unchanged on X-Core `main`; Telegram's callers and threads |
| F3 `LruCache.moveToFront` without the monitor (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | Source lines 53-81; classic re-run FAIL; AOSP contract quote (line numbers corrected); UI-thread writer vs notifications-queue reader confirmed |
| F4 `LruCache.put` updates `mapFilters` outside the monitor (BUG-SC) | **REAL-BUG** (BUG-SC, low) | Source lines 89-121, 165-194; classic re-run FAIL; every `put` caller runs on the UI thread; one off-UI-thread `remove` path found |
| F5 `AnimatedFileDrawableStream.read` lost wakeup (BUG-SC) | **REAL-BUG** (BUG-SC, high), merged with F6 | Source lines 48-110, 179-184; classic re-run FAIL (hang); fake `FileLoadOperation` compared with the real stage-queue path: faithful |
| F6 `AnimatedFileDrawableStream.read` double read of the latch field (BUG-SC) | **REAL-BUG** (BUG-SC, high) — `merge_into: F5` | classic re-run FAIL (`read(): 0`); `gifvideo.cpp:265-266`; same field, racing pair, scenario and fix as F5 |

## Copied sources, stubs and the fake

The seven tested files in `java-src/` were fetched again (GET) from
`raw.githubusercontent.com/TelegramMessenger/Telegram-Android/4a0740dc…/TMessagesProj/src/main/java/` and compared
with `cmp`: `ReferenceList`, `ReferenceUtils`, `ReferenceCreator`, `AccountInstance`, `LruCache`,
`AnimatedFileDrawableStream`, `FileLoadOperationStream` are byte-identical.

Stubs: every `STUB` file only supplies names that the tested races never reach (`UserConfig.MAX_ACCOUNT_COUNT = 4`
matches upstream; the controller `getInstance`s throw and are not called; `FileLog` prints; `DownloadController`,
`MessageObject`, `ImageLocation`, `TLRPC` are reached only with null arguments).
`FileLoader.setLoadingVideo` is a no-op in the stub; the real one (FileLoader.java:298-307) only posts UI
bookkeeping, so nothing there wakes the stream.
The stub's `loadStreamFile` registers the stream synchronously; the tested `read(0, 8)` has `lastOffset == offset`
and `preview == false`, so `read` never calls it inside the scenario (line 79), which is the sequential-read path
FFmpeg takes (`gifvideo.cpp:260-261` advances `last_seek_p` by the bytes read).

The fake `FileLoadOperation` (F5, F6) serialises `getDownloadedLengthFromOffset` and "record a part + notify the
streams" with its monitor. In the real class:
`getDownloadedLengthFromOffset` posts its computation to `Utilities.stageQueue` and waits for it
(FileLoadOperation.java:770-791);
a downloaded part is recorded by `addPart`, which calls `notifyStreamListeners` (lines 678, 687-693), inside
`processRequestResult` (line 1997), which runs from the request's completion callback that `ConnectionsManager`
posts to `Utilities.stageQueue` (ConnectionsManager.java:488).
So each of the fake's two atomic steps is one stage-queue task in the real code, and the reader's windows
(lines 65-78 and 97-99) run on the decoder thread outside any task, in both.
The fake holds its monitor while calling `newDataAvailable`; the reader never takes that monitor in those windows.
**The fake cannot create an interleaving that the real code cannot.**
One difference makes the real code worse, not better: for the last part, `addPart`'s notification and
`onFinishLoadingFile`'s (line 1594, called at line 2088 in the same `processRequestResult`) belong to the same task,
so a last part that lands in the F5 window loses both and only `cancel()` wakes the decoder.

## F1. AccountInstance.getInstance publishes the new instance through a plain array slot

- **Source.** `AccountInstance.java`: field `currentAccount` not final (line 10);
  `private static volatile AccountInstance[] Instance` (line 11) — the volatile covers the array reference only;
  plain `aaload` of `Instance[num]` outside the lock (line 13); plain `aastore` of `new AccountInstance(num)`
  under `synchronized (AccountInstance.class)` (line 18) after the constructor's plain store (line 26);
  `getCurrentAccount` (line 106). The agent's explanation is right.
- **Graph.** `verify-logs/FindingAccountInstanceDclTest.jmm.log`: T1:6 reads the slot from T0:19 (the aastore),
  T1:8 reads `currentAccount` from T0:17 (the allocation), not from T0:18. Two threads, no relayed visibility,
  no read-back, no CAS: none of the addendum §B1 shapes. The static slot is reset in the test's constructor;
  `sc` explores exhaustively (5 executions) and passes, so no leftover state.
- **Contract.** No Javadoc; the evident contract of a lazy per-account singleton (the instance of account `num`,
  whose getters pick the controllers by `currentAccount`, lines 29-31). Cross-thread callers confirmed:
  `ConnectionsManager.onBytesSent` (ConnectionsManager.java:901-903) called from the native network thread
  (`TgNetWrapper.cpp:371-372`); `BaseController`'s constructor (BaseController.java:12). JLS §17.5 guarantees
  initialisation to final fields only.
- **ART, the app's runtime.** Read from ART sources (`github.com/LineageOS/android_art`, branch `lineage-24.0`, a
  mirror of AOSP `art`; AOSP's own host is not GitHub):
  - optimizing compiler (JIT and AOT): `HConstructorFence` right after `new-instance`, before `<init>`
    (`compiler/optimizing/instruction_builder.cc`, `BuildConstructorFenceForAllocation`, lines 1588-1638, called at
    line 3787), emitted as `DMB ISHST` (`code_generator_arm64.cc`, `VisitConstructorFence` lines 6673-6676,
    `kStoreStore` → `BarrierWrites` lines 2344-2346);
  - a fence at the end of `<init>` only when the class has a final instance field (`BuildReturn`, lines 917-928;
    `compiler/driver/dex_compilation_unit.cc`, `RequiresConstructorBarrier`, lines 60-82), and after a
    pattern-inlined constructor only if a stored field is final (`inliner.cc`, `kInlineOpConstructor`, lines
    1793-1843). `AccountInstance` has no final field, so compiled `getInstance` (constructor inlined or called) has
    `DMB ISHST; STR currentAccount; STR slot`;
  - interpreters: nterp's `return-void` runs `dmb ishst` ("Thread fence for constructor",
    `runtime/interpreter/mterp/arm64ng/control_flow.S`, lines 144-146), the switch interpreter's `RETURN_VOID` calls
    `QuasiAtomic::ThreadFenceForConstructor` (`interpreter_switch_impl-inl.h`, lines 663-664).
- **herd7** (`out/verify-logs/herd.txt`): `AccountInstanceDcl.java.litmus` JAM21 **Sometimes**;
  `AccountInstanceDcl-art-opt.litmus` (verifier, ART optimizing) **Sometimes**;
  `AccountInstanceDcl-art-interp.litmus` (verifier, ART interpreter) **Never**;
  `AccountInstanceDcl-c1.litmus` (HotSpot C1) **Sometimes**; `AccountInstanceDcl-ctorbarrier-st.litmus` (HotSpot
  interpreter, C2 folding the store into the allocation) **Never**. The agent's AArch64 files match addendum §B1
  (allocation barrier before the constructor's store, no other allocation before the publishing store, address
  dependency on the reader side).
  So the outcome is allowed on Arm whenever `getInstance` runs as optimized code, which is the usual state of a
  method this hot. **Not SPEC-ONLY for the app**: only the interpreted constructor orders it. x86 cannot show it.
- **Upstream.** No issue or PR mentions `AccountInstance`; `master` is the pinned commit.
- **Severity: medium.** The instance is correct; a thread racing its first creation (accounts 1-3 only) sees account 0
  for a while and sends that call to account 0's controllers (the cross-thread caller found is the bytes-sent
  statistics). About 30 other per-account singletons share the shape (not tested).
- **Explanation and story** corrected: ART paragraph replaces "ART … was not checked"; "32 more classes" → "about 30".

## F2. ReferenceList: add and remove during an iteration ignore the pending lists

- **Source.** Confirmed line by line: `iterator()` locks (line 236, `lock()` 98-102); locked `remove` defers into
  `itemsToRemove` (176) and locked `add` into `itemsToAdd` (155); `unlock()` applies both (104-117) from `hasNext`
  (270). `indexOf` (119-131) scans `items` only, so `add` of an item pending removal returns `false` at 152 and never
  reaches 156 (`removeReference(itemsToRemove, …)`, which would cancel it), and `remove` of an item pending addition
  returns `false` at 171 and never reaches 178.
- **Contract.** ReferenceList.java:34-36 "allows modifying itself during iteration. All methods are thread-safe,
  except {@link #iterator()}."; 49-50 (items removed during an iteration are not returned, items added "will be
  available on the next iteration"); `add` 145-147 "@return False when item is already present in the list".
- **Evidence.** classic re-runs FAIL with the agent's results (`verify-logs/FindingReferenceListReAddTest.classic.log`:
  `remove(0): true, add(0): false`, post `""`; `verify-logs/FindingReferenceListAddRemoveTest.classic.log`:
  `add(1): true, remove(1): false`, post `"10"`). New plain JUnit test without Lincheck and without a second thread,
  `tests/FindingReferenceListReentrantTest.kt` (`verify-logs/FindingReferenceListReentrantTest.singleThread.log`):
  `remove(a)=true add(a)=false after=[]`, `add(b)=true remove(b)=false after=[ba]`.
  Reclassified **BUG-SINGLE-THREAD**: no interleaving is needed, only a change made inside the loop.
  No §B1/§B3 shape (plain interleavings, every access under `synchronized (items)`; listeners strongly held).
- **Origin and upstream.** The file header says "This file is a part of X-Core, Copyright © Vyacheslav Krylov";
  the origin is `TGX-Android/X-Core` (Telegram X's library). X-Core `main` has the same `add` and `remove`
  (diff: only `final` modifiers, the iterator's interrupt handling, and the new `findFirst`/`forEachItem`); the file's
  last change is 8d9a553d0a (2026-10-26, "Add zero-allocation API for iteration"). No issue or PR for `ReferenceList`
  in X-Core, Telegram-X or Telegram-Android. Not fixed.
- **Does Telegram use it from more than one thread?** Mostly no: `ViewOnPostDraw`, `Choreographer60FpsContent`,
  `GlassEngine`, the glass sources, `ChatActivity`, `PhotoViewer` and `GiftAuctionController` (`new ReferenceList<>(false)`)
  are main-thread lists. Yes for two classes: `AnimatedFileDrawable` (`parents`, `secondParentViews`) and
  `RLottieDrawable` (`parentViews`) build theirs with `isThreadSafe = true`; `AnimatedFileDrawable.recycle` "is also
  called from ImageLoader / finalizer threads" (line 736) and `finalize()` clears `secondParentViews`;
  `checkRepeat` removes from `parents` inside its own loop. No caller was found that removes and re-adds (or adds and
  removes) the same item within one iteration, from any thread; the agent's confidence note holds. The practical
  path is a listener that re-registers from its own callback.
- **Severity: high** — a registration is lost for good (all later notifications) or an unregistered listener keeps
  being called.
- **Explanation** extended with the one-thread test and the X-Core origin.

## F3. LruCache.moveToFront removes and re-inserts the entry without the monitor

- **Source.** `get` holds the monitor (LruCache.java:59-64); `moveToFront` (76-81) calls `map.remove` and `map.put`
  without it. The classic trace (`verify-logs/FindingLruCacheMoveToFrontTest.classic.log`) pauses `moveToFront`
  inside `LinkedHashMap.afterNodeRemoval`; `get` returns `null`; post `get` returns `v`.
- **Contract.** LruCache.java:18-24 refers to `android.util.LruCache`'s overview; AOSP
  `core/java/android/util/LruCache.java` (fetched): line 48 "This class is thread-safe.", lines 56-58 "A return value
  of null from get, put or remove is unambiguous: the key was not in the cache." (the agent's 55-57 corrected).
  The copy's own `get` Javadoc, lines 47-52.
- **Reachability.** UI thread: `ImageLoader.loadImageForImageReceiver` (`memCache.moveToFront`, lines 3408-3500) and
  `ImageReceiver.moveImageToFront`/`moveLottieToFront` (3230-3247). Other thread: `NotificationsController.showOrUpdateNotification`
  (posted to `notificationsQueue`, e.g. line 3347) calls `getImageFromMemory` (line 4701) → `getFromMemCache`
  (ImageLoader.java:1816-1828) → `memCache.get`.
- **Severity: medium** — a transient spurious miss of `get` (the same rating as glide F2). Not tested: the unlocked
  structural change of an access-ordered `LinkedHashMap` while a locked `get` relinks it can corrupt the map.
- **Upstream.** Not found. **Explanation** line numbers corrected (AOSP 56-58, ImageReceiver 3230-3247).

## F4. LruCache.put updates the filter-key index outside the monitor

- **Source.** `put`'s index update (LruCache.java:103-113) is after the synchronized block (95-101);
  `getFilterKeys` (68-74) and `remove`'s update (178-188) are unlocked too. The classic trace
  (`verify-logs/FindingLruCacheFilterKeysTest.classic.log`) pauses thread 2 inside `mapFilters.put("a", A)` while
  thread 1's whole `put("a@1")` runs; A replaces B and filter "1" is lost: post `filters(): "2"`.
- **Contract vs. design.** The class is documented thread-safe only by reference to the framework overview
  (AOSP line 48), but `put` is a framework method and the copy keeps its synchronized block, so a thread-safe `put` must
  keep the class's state consistent: not BY-DESIGN.
- **Reachability.** Every `put` found runs on the UI thread: ImageLoader.java:863 and 1741-1776 inside
  `runOnUIThread`; ImageReceiver.java:3249; the `putImageToCache` callers in `SendMessagesHelper` (2190, 10565,
  11521, 11735, 12313, each inside `runOnUIThread`), `MessagesController.processUpdateArray` (19289, inside the
  `runOnUIThread` block opened at 18119), `ImageUpdater`, `ChatAvatarContainer`, `LinkPreview` (UI code), and
  `CameraController.takePicture` (453, 469: the JPEG callback, which Android delivers on the main Looper because
  the camera is opened on the controller's thread pool, lines 493-599; `Camera.open` documentation, not checked
  at run time). `replaceImageInCacheInternal` (2949-2970) runs on the UI thread or is posted there. So the
  `put ‖ put` race shown has no caller today. One index
  writer runs elsewhere: `getFromLottieCache` (3722-3731) calls `lottieMemCache.remove` for a recycled
  `AnimatedFileDrawable`, and the notifications queue reaches it through `getImageFromMemory`; that
  `remove ‖ put` shape was not tested.
- **Severity: low** — only the auxiliary index loses an entry (a cached version is not renamed after its photo gets a
  new key); the main cache stays correct.
- **Upstream.** Not found. **Explanation**: reachability paragraph rewritten, ImageLoader range corrected (2949-2970).

## F5. AnimatedFileDrawableStream: the latch field is shared without a lock (lost wakeup; F6 merged)

- **Source.** `read`: length query (AnimatedFileDrawableStream.java:65), latch created and stored in the plain field
  (78), null check (97), second read for `await()` (99), `catch (Exception)` (105-106), `return (int) availableLength`
  (108). `newDataAvailable` (179-184): check, `countDown`, clear — no lock. `canceled` is volatile and checked under
  `sync`, but the field is not.
- **Evidence.** classic re-run FAIL (`verify-logs/FindingStreamLostWakeupTest.classic.log`): `read(): <hung>` —
  the switch comes after `new CountDownLatch` and before the field store; `arrive()` finds `null`; `read` stores its
  latch and parks in `await()`. The classic report labels it a livelock (parks wake spuriously under `classic`, the
  open remainder of L32); `sc` and `jmm` (agent's logs) call it a deadlock.
- **Contract.** No Javadoc; the evident contract of `FileLoadOperationStream.newDataAvailable` and of a blocking
  read over a download.
- **One finding or two?** One. F5 and F6 are the same racing pair (`read ‖ newDataAvailable`) on the same unguarded
  field, in the same scenario `read() ‖ arrive()` (the agent's first `FindingStreamLostWakeupTest` reported F6's
  outcome, see below); where the part lands decides the outcome. One change closes both: create the latch before
  asking for the length, await a local copy, and clear the field under `sync`. `merge_into: F5` on F6; F5's title and
  explanation now cover both outcomes.
- **Severity: high** — a notification is lost (the decoder thread blocks until the next part, or, for the last part,
  until `cancel()`), or `read` returns 0 for downloaded bytes and FFmpeg's read callback returns `AVERROR_EXIT`
  (gifvideo.cpp:265-266).
- **Seen by reading, not tested** (same field): `cancel()` nulls it under `sync` (lines 120-123) while
  `newDataAvailable` reads it twice without the lock (180, 181); in between, the stage queue gets a
  `NullPointerException`, which `processRequestResult` catches and turns into `onFail(false, 0)`
  (FileLoadOperation.java:2092-2100): the download fails. The same fix covers it.
- **Upstream.** Not found.
- **Explanation** extended with F6's outcome and the last-part case; story unchanged (the hang).

## F6. AnimatedFileDrawableStream.read reads its latch field twice

Real: classic re-run FAIL, `read(): 0 || arrive()` (`verify-logs/FindingStreamReadZeroTest.classic.log`), the trace
switching between lines 97 and 99; the agent's `sc`/`jmm` logs agree; `gifvideo.cpp:265-266` confirmed.
Merged into F5 (see above). `explanations/F6.md` and `stories/F6.json` were checked and left as they are.

## Runs

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-run-class … FindingAccountInstanceDclTest 120` | jmm FAIL (10.6 s), sc PASS (exhausted, 5 executions) | `out/verify-logs/FindingAccountInstanceDclTest.{jmm,sc}.log` |
| 2 | `hunt-run … FindingAccountInstanceDclTest classic 120` | PASS (5000 invocations) | `out/verify-logs/FindingAccountInstanceDclTest.classic.log` |
| 3 | `hunt-run … FindingReferenceListReAddTest classic 120` | FAIL | `out/verify-logs/FindingReferenceListReAddTest.classic.log` |
| 4 | `hunt-run … FindingReferenceListAddRemoveTest classic 120` | FAIL | `out/verify-logs/FindingReferenceListAddRemoveTest.classic.log` |
| 5 | `hunt-run … FindingLruCacheMoveToFrontTest classic 120` | FAIL | `out/verify-logs/FindingLruCacheMoveToFrontTest.classic.log` |
| 6 | `hunt-run … FindingLruCacheFilterKeysTest classic 120` | FAIL | `out/verify-logs/FindingLruCacheFilterKeysTest.classic.log` |
| 7 | `hunt-run … FindingStreamLostWakeupTest classic 120` | FAIL (hung) | `out/verify-logs/FindingStreamLostWakeupTest.classic.log` |
| 8 | `hunt-run … FindingStreamReadZeroTest classic 120` | FAIL (`read(): 0`) | `out/verify-logs/FindingStreamReadZeroTest.classic.log` |
| 9 | `hunt-compile repos/telegram` | 12 files compiled | — |
| 10 | `hunt-run … FindingReferenceListReentrantTest singleThread 120` | FAIL (one thread, no Lincheck) | `out/verify-logs/FindingReferenceListReentrantTest.singleThread.log` |
| — | `hunt-herd` on the five `herd/AccountInstanceDcl*` files | see F1 | `out/verify-logs/herd.txt` |

No verify log contains `Failed to retransform` or `VerifyError`.

## Tool gaps

The agent listed none, and none needs a reproducer. Two observations, neither a new Lincheck defect:
the `jmm` hang of `FindingStreamLostWakeupTest` goes through two plain reads of `countDownLatch` in
`newDataAvailable` that see new then old (lines 180, 181), which JAM21 allows and no hardware shows (addendum §B1.2,
SPEC-ONLY for that one execution; the SC hang exists anyway); and `classic` labels a thread parked for ever in
`CountDownLatch.await()` a livelock, the known spurious-park behaviour of `classic` (`GUIDE-RUN3.md` §6).
`"tool_gaps": []` in `verdicts.json`.

## Notes

- **Overwritten first run.** `FindingStreamLostWakeupTest` first ran with the content that is now
  `FindingStreamReadZeroTest`; the class was renamed and the new `FindingStreamLostWakeupTest` written and run, which
  overwrote the first logs (RESULT.md, Notes). Only the logs that exist were used: F6 rests on
  `FindingStreamReadZeroTest`'s own logs and the verifier's re-run, F5 on the second `FindingStreamLostWakeupTest`.
- `upstream/` (sparse clone of the pinned commit, Java sources and `jni/gifvideo.cpp`) was used for the caller
  analysis and deleted. `verify-downloads/` (gitignored) keeps the raw files fetched for the comparison: the seven
  tested files, X-Core's `ReferenceList`, AOSP's `LruCache`, `TgNetWrapper.cpp` and the ART sources cited above.
