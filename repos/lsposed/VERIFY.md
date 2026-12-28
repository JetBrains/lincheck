# Verification — LSPosed/LSPosed @ df74d83eb03a44cc6ad268841ac2ada28d077c77

Verifier of the third run.
All three candidates are in the remote-preferences sync between the module app, the daemon and a hooked app.
They are three separate defects with three fix sites, all plain interleavings, and all confirmed.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `LSPosedRemotePreferences` constructor copies the reply after subscribing (BUG-SC) | REAL-BUG (BUG-SC, high) | Upstream file byte-identical (sha1 72dafa64…); source lines 22-55; oneway AIDL; binder thread pools (AOSP `app_main.cpp`); `classic` and `sc` re-run: FAIL, `read() = 0`; contract (wiki, libxposed Javadoc); Vector master still has it |
| F2 `LSPInjectedModuleService.requestRemotePreferences` snapshots before subscribing (BUG-SC) | REAL-BUG (BUG-SC, high) | Upstream files byte-identical; `ConfigManager` fake diffed against upstream lines 321-337, 444-518; `classic` and `sc` re-run: FAIL, `view() = 0`; Vector master still has it |
| F3 `LSPModuleService.updateRemotePreferences` stores and sends without a lock (BUG-SC) | REAL-BUG (BUG-SC, high) | Same files; binder oneway ordering (kernel `binder.c`); libxposed `Editor.commit/apply` in the 2023 and 2026 libraries; `classic` FAIL (stored 1, view 2) and `sc` FAIL (stored 2, view 1) re-run; Vector master still has it |
| TG1 classic replay warnings and timeout with `HashMap` walks | genuine, L24 (b), known | Matches shizuku's verified TG1 (`repos/shizuku/verdicts.json`); not re-run (lead's instruction); the agent's first-run log was overwritten |
| `jmm` TIMEOUT of `FindingDaemonPrefsLostUpdateTest` | genuine, L26, known | Log read (`TIMEOUT millis=120000`, no report); not re-run |

## What the tests run on

**The four files under test are unmodified.**
I fetched them with `curl` from `raw.githubusercontent.com/LSPosed/LSPosed/df74d83e…` and compared them with `cmp`.
All four are byte-identical to `java-src/`:
`LSPosedRemotePreferences.java` (sha1 72dafa64), `XposedBridge.java` (569c5c61), `LSPInjectedModuleService.java` (c3ae17d2)
and `LSPModuleService.java` (6b124d19).
`lib/local-src.jar` is newer than every file under `java-src/`, and `out/classes` is newer than every test.
`master` is still df74d83 (2024-01-07).
The GitHub API reports `archived: false` for LSPosed/LSPosed, but development has moved to JingMatrix/Vector.

**The `ConfigManager` fake keeps what the findings need.**
I compared `java-src/org/lsposed/lspd/service/ConfigManager.java` with upstream `daemon/.../ConfigManager.java`:

- Kept, the same as upstream:
  - the `cachedConfig` `ConcurrentHashMap`, created per (module, user) by `computeIfAbsent` (upstream 476, 516);
  - `config.compute(group, …)`, which installs a fresh `HashMap` copy (477-478, 503);
  - the put/remove rule for `Serializable` values (483-495);
  - `getOrDefault` as the snapshot (517);
  - the in-memory part of `deleteModulePrefs` (509-512).
  
  Upstream never changes an installed map, so the map returned at `LSPInjectedModuleService.java:41` is still the
  line-41 snapshot when the reply is parcelled after line 51, in the fake as upstream.
- Dropped:
  1. the SQLite writes in `executeInTransaction` (479-502). Its transaction lock is held only inside the `compute`
     lambda, which already orders the stores to one group;
  2. the size check (497-501). `Bundle.size()` counts entries, so it never fires;
  3. `fetchModuleConfig`'s database read (444-467). It runs inside `computeIfAbsent`, before the snapshot is returned;
  4. `getInstance()`'s lazy creation and its `synchronized (instance.cacheHandler)` read of the cache timestamps
     (321-337). That monitor is released before `getInstance()` returns, so before `getModulePrefs` (line 41) and
     before `updateModulePrefs` (line 220);
  5. the `Pair` key, replaced by a `"module:user"` string.

None of the dropped locks spans a racing window: F2's (`LSPInjectedModuleService.java:41` → 44), F3's
(`LSPModuleService.java:220` → 221) or F1's (subscription → the client's `putAll`).
Neither `onUpdateRemotePreferences` nor the subscription takes any of them.
So dropping SQLite cannot remove a lock or an ordering that the real class has.

**The binder stubs.**

- `Binder.getCallingUid()` returns 0. Upstream divides the caller's uid by `PER_USER_RANGE`. For the hooked app and
  the module app on user 0 this gives the same group store, as in the test. `ensureModule` passes with `appId = 0`.
- `linkToDeath` is a no-op. Upstream registers the death notification at `LSPInjectedModuleService.java:46`, after
  the subscription, and shares no lock with `onUpdateRemotePreferences`. It can only lengthen F1's window.
- The AIDL `Stub`s are local binders, so every call runs in the caller's thread. On the device the calls run like this:
  - The hooked app's `requestRemotePreferences` and the module app's `updateRemotePreferences` come from two
    processes, and the daemon's binder thread pool runs them. The daemon is started with
    `exec /system/bin/app_process … org.lsposed.lspd.Main` (`magisk-loader/magisk_module/daemon`), and
    `AppRuntime::onStarted()` calls `proc->startThreadPool()` (AOSP `frameworks/base/cmds/app_process/app_main.cpp:79-83`).
    So concurrent calls are realistic.
  - The callback is `oneway void onUpdate(in Bundle map)` (`IRemotePreferenceCallback.aidl:4`). In the hooked app
    (zygote-forked, `onZygoteInit` → `startThreadPool()`, `app_main.cpp:92-96`) a binder pool thread runs it.
    The constructor's thread cannot take it while it waits for its reply.
  - Oneway calls to one binder node are delivered one at a time in send order: `binder_proc_transaction` queues
    every further one on `node->async_todo` while `has_async_transaction` is set, and freeing the buffer moves the
    next one on (Linux v6.12 `drivers/android/binder.c:2854-2859, 2895, 4023-4030`). So the test's synchronous
    delivery (arrival order = send order) is what the device does. Delivery that is decoupled from the sender only
    adds interleavings.
- The `Bundle` stub is a map, and the fakes copy maps as parcelling would. On the device the reply is unparcelled
  lazily, which only lengthens F1's window.

**Checker artefacts (addendum §B1, §B3).** None apply. All three are `classic` failures with explicit interleavings.
In F1 and F3 the switch falls inside a `ConcurrentHashMap` method (`tryPresize`, `Traverser.advance`), but the
outcome does not depend on what that method reads. On the device the thread can be preempted anywhere in the
window (F1: between the daemon's line 44 and the client's put of the key; F3: between lines 220 and 84).
The test objects are created in the test instance. The static `ConfigManager.instance` is reset in each instance's
constructor, and every log shows one `ConfigManager#1` per invocation.
No `VerifyError`, no `Failed to retransform` and no replay warning appear in the re-run logs.

## Three findings, three fix sites

Take a commit as store S then send D, and an open as snapshot P (line 41), subscription B (line 44), then the
client's copy C (line 53).
The hooked app ends wrong when S comes after P and either D comes before B (F2: never sent) or D comes after B but
its `onUpdate` runs before C (F1: overwritten).
F3 is independent of opening: two commits interleave as S2 S1 D1 D2.

- **F1 is fixed only in the client.** The fake daemon of F1's test does each request and each commit atomically,
  and the change is still lost. A daemon-side lock cannot help either: the oneway `onUpdate` still runs on a
  binder thread before the constructor's line 53. The fix is a lock in the constructor (`synchronized (callback)`
  around lines 51-54).
- **F2 is fixed only in the daemon's open.** The change is never sent, so no client can recover it. The fix is to
  subscribe before the snapshot, or to take a per-group lock across lines 41-44.
- **F3 is fixed only in the daemon's commit.** The fix is a per-group lock across `LSPModuleService.java:220-221`.

F2's reordering does not fix F3, and F3's lock does not fix F2.
One per-group daemon lock taken in both methods would fix both, but that is still two changes in two classes.

## Contract

- LSPosed wiki, "Develop Xposed Modules Using Modern Xposed API"
  (https://github.com/LSPosed/LSPosed/wiki/Develop-Xposed-Modules-Using-Modern-Xposed-API, raw page line 25):
  the table header `|Name|API|Supported|Storage Location|Change Listener|Large Content|` and the row
  `|Remote Preferences|Modern|✅ Since v1.9.0|LSPosed database|✅|❌|`.
  Item 7 (line 11): "you can … **share SharedPreferences or blob file** across your module and hooked app".
- libxposed/api `XposedInterface.java` (e2588ee2 of 2023-08-15, line 449; master line 567):
  "Gets remote preferences stored in Xposed framework. Note that those are read-only in hooked apps."
- For F3, Android `SharedPreferences.Editor.commit()` (https://developer.android.com/reference/android/content/SharedPreferences.Editor#commit()),
  which libxposed's `RemotePreferences` implements: "This atomically performs the requested modifications, replacing
  whatever is currently in the SharedPreferences. Note that when two editors are modifying preferences at the same
  time, the last one to call commit wins."
  After F3, one commit wins in the database and the other in the hooked app.
- The successor states the intent of the callback outright. JingMatrix/Vector
  `services/daemon-service/src/main/aidl/org/matrix/vector/ipc/IRemotePreferenceCallback.aidl:6-8`: "Registered per
  (module, group, user) through {@link IModuleService#requestRemotePreferences}. Without it a hooked process would
  keep serving values the module app has already replaced, until the process restarts."

No documentation calls remote preferences approximate or best effort, and none restricts them to one thread.

## F1. `LSPosedRemotePreferences`' constructor copies the daemon's reply after the daemon has subscribed its callback: a change delivered in between is overwritten with the older value

- **Source** (`core/src/main/java/org/lsposed/lspd/impl/LSPosedRemotePreferences.java`):
  - the map is a `ConcurrentHashMap` (22);
  - the callback field `onUpdate` is `synchronized` on the Stub (26-28) and does `mMap.putAll(puts)` (39);
  - the constructor calls `service.requestRemotePreferences(group, callback)` (51) and then
    `mMap.putAll(reply map)` (53) without taking the Stub's monitor.

  The daemon subscribes at `LSPInjectedModuleService.java:43-44` and returns at 51. The call path is
  `LSPosedContext.getRemotePreferences` → `mRemotePrefs.computeIfAbsent(name, n -> new LSPosedRemotePreferences(service, n))`
  (`LSPosedContext.java:304-306`). That bin lock is not one `onUpdate` takes. The explanation is confirmed.
- **Evidence**: `classic` FAIL re-run (`verify-logs/FindingRemotePrefsOpenOverwriteTest.classic.log`, 20.1 s,
  `read(): 0`). The switch is in line 53's `putAll` (`tryPresize`), before the key is written. Thread 2 stores 1 and
  `onUpdate` puts `a=1`, then thread 1 puts `a=0`. `sc` FAIL re-run (`verify-logs/…sc.log`, `read(): 0`). The
  agent's `jmm` FAIL agrees. Sequentially, both orders give 1.
- **Effect**: the hooked app shows 0 while the daemon stores 1. No listener can hear of it, because none can be
  registered before the constructor returns. This lasts until the module app changes the key again. A delete is
  lost the same way. Severity **high** (an update is lost).
- **Upstream**: not found in LSPosed/LSPosed or JingMatrix/Vector. The searches were "remote preferences",
  "RemotePreferences", "requestRemotePreferences", "getRemotePreferences", "onSharedPreferenceChanged" and
  "preference race/listener".
  Related but different: LSPosed #2778 / PR #2794 (merged 2023-10-09, so in the pinned commit): system_server
  listeners, fixed by sharing one `LSPInjectedModuleService`. Vector #1083 (open, 2026-11-10): system_server keeps
  its boot values because it subscribes on a separate service instance.
  Still present in Vector master 7afa2b83: `xposed/src/main/kotlin/org/matrix/vector/impl/VectorRemotePreferences.kt:73-82`
  (request at 75, `map.putAll(initialMap)` at 80; the `@Synchronized` callback at 32-33 is not held by `init`).

## F2. `LSPInjectedModuleService.requestRemotePreferences` snapshots the group before it subscribes the callback: a commit in between is neither in the snapshot nor sent

- **Source** (`daemon/src/main/java/org/lsposed/lspd/service/LSPInjectedModuleService.java`):
  - the snapshot is taken at 41;
  - `computeIfAbsent` creates the group's set at 43, and `add` subscribes the callback at 44;
  - `onUpdateRemotePreferences` sends to the callbacks in the set at that moment (80-84).

  The commit stores at `LSPModuleService.java:220` (→ `ConfigManager.compute`) and sends at 221. No common lock.
  Confirmed.
- **Evidence**: `classic` FAIL re-run (`verify-logs/org.lsposed.lspd.service.FindingDaemonPrefsLostUpdateTest.classic.log`,
  21.7 s, `view(): 0`). The switch comes after line 43 has created the empty set (inside `addCount`). Thread 2
  installs `{a=1}`, finds the empty set and sends nothing. Thread 1 then adds the callback and returns `{a=0}`.
  `sc` FAIL re-run (102 s, `view(): 0`). The agent's `jmm` TIMEOUT is L26. The subscriber applies the snapshot and
  every diff in order, so the loss is the daemon's.
- **Effect**: the same as F1, lost in the daemon. Severity **high**.
- **Upstream**: not found (same searches). Still present in Vector master:
  `daemon/src/main/kotlin/org/matrix/vector/daemon/ipc/InjectedModuleService.kt:43-60` (snapshot 49-50, subscribe 52-56).

## F3. `LSPModuleService.updateRemotePreferences` stores and sends a commit without a lock: two concurrent commits can be stored in one order and sent in the other

- **Source**: `LSPModuleService.java:219-224`. The store at 220 is ordered per group by `ConcurrentHashMap.compute`
  (`ConfigManager.java:477`). The send at 221 → `LSPInjectedModuleService.java:84` is a oneway call, delivered in
  send order (see above). Nothing spans 220-221. Confirmed.
- **How concurrent commits arise** (I corrected the agent's text, which described only the 2026 library):
  - in libxposed/service of LSPosed's time (6e422596, 2023), `commit()` holds a per-instance `ReentrantLock.tryLock()`
    across the binder call (`RemotePreferences.java:222`; a second concurrent `commit()` returns `false`), while
    `apply()` runs `doUpdate` on the main looper without it (233). So a background `commit()` and an `apply()` reach
    the daemon together;
  - in the current library (master), `commit()` makes the call with no lock (219-236), so two committing threads do
    too.
- **Evidence**: `classic` FAIL re-run (`verify-logs/org.lsposed.lspd.service.FindingDaemonPrefsReorderTest.classic.log`,
  13.9 s, `stored(): 1`, `view(): 2`). Thread 2 stores 2 and takes the callback from the iterator. Thread 1 stores 1
  and sends 1. Thread 2 sends 2. `sc` FAIL re-run (`stored(): 2`, `view(): 1`). The agent's `jmm` FAIL agrees.
  Sequentially, the two values are equal.
- **Effect**: the hooked app keeps a value that the daemon's database (and every process that opens the group later)
  does not hold, until the next change of that key. For the hooked app, the winning update is lost. Severity
  **high**. Concurrent commits from one module app are uncommon, but severity follows the effect.
- **Upstream**: not found (same searches). The agent had not checked Vector. Still present in Vector master
  `daemon/src/main/kotlin/org/matrix/vector/daemon/ipc/ModuleAppService.kt:731-735` (store
  `PreferenceStore.updateModulePrefs` at 732, send at 733-734, no lock).

## Tool gaps

- **TG1** (L24 (b), open part, not new): the agent's first `classic` run of `FindingRemotePrefsOpenOverwriteTest` with
  the default loop settings printed "Cannot reproduce the interleaving: cannot walk along the given interleaving path"
  and timed out, according to `RESULT.md`. That log was overwritten. This matches shizuku's verified TG1 (a forced
  switch every 10th loop iteration; the warnings are its second symptom). The finding tests raise
  `loopIterationsBeforeThreadSwitch = 100`, `loopBound = 300`, and none of my three `classic` re-runs prints the
  warning. Not re-run, as instructed.
- **`jmm` TIMEOUT** of `FindingDaemonPrefsLostUpdateTest` (L26, slow experimental strategy on lock and `ConcurrentHashMap`
  code): `out/logs/org.lsposed.lspd.service.FindingDaemonPrefsLostUpdateTest.jmm.log` ends with `TIMEOUT millis=120000`
  and has no report. My `sc` re-run of the same test needed 102 s. The verdict rests on `classic` and `sc`. Not re-run.
- `[WARN] Failed to get object field offset for field arg$1` (the `linkToDeath` lambda at `LSPInjectedModuleService.java:46`):
  the lambda is never invoked under the stub, so it has no effect.

## Notes for the lead

- The agent's `RESULT.md` lists two suspected but untested races. Neither is a candidate:
  - `LSPNotificationManager`'s plain static counter, incremented inside `ConcurrentHashMap.computeIfAbsent`
    (duplicate notification ids);
  - `XSharedPreferences`' watcher thread, which iterates a plain `HashMap` of listeners.
- Explanations and stories reviewed:
  - F1: step 7 now says "until the module app changes `a` again" (not "never"), and the paragraph on the binder
    thread pool is clarified;
  - F2: the binder thread pool is grounded;
  - F3: the paragraph on concurrent commits is corrected for the 2023 library;
  - all three stories pass `--check-story`.

## Runs made (6 `hunt-*` calls, all with `HUNT_LOG_DIR=repos/lsposed/out/verify-logs`, timeout 120 s)

| Test | Method | Result | Outcome |
|---|---|---|---|
| FindingRemotePrefsOpenOverwriteTest | classic | FAIL (20.1 s) | `read(): 0` |
| org.lsposed.lspd.service.FindingDaemonPrefsLostUpdateTest | classic | FAIL (21.7 s) | `view(): 0` |
| org.lsposed.lspd.service.FindingDaemonPrefsReorderTest | classic | FAIL (13.9 s) | `stored(): 1`, `view(): 2` |
| FindingRemotePrefsOpenOverwriteTest | sc | FAIL (29.6 s) | `read(): 0` |
| org.lsposed.lspd.service.FindingDaemonPrefsLostUpdateTest | sc | FAIL (102.4 s) | `view(): 0` |
| org.lsposed.lspd.service.FindingDaemonPrefsReorderTest | sc | FAIL (39.4 s) | `stored(): 2`, `view(): 1` |

No compile was needed (`out/classes` and `lib/local-src.jar` are newer than every source). No jcstress and no herd
were run: these are plain interleavings. The upstream and reference files were fetched with GET requests into a temporary directory under `/tmp`,
deleted afterwards. No `upstream/` clone was made.
