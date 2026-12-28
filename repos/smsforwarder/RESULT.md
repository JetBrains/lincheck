# pppscn/SmsForwarder — github:pppscn/SmsForwarder@a142f9270624e96b15ecfae53035581354fb6434 (app sources, not published)

A sparse clone made on 2026-12-12 got the pinned commit as `HEAD` of `main`, so the branch has not moved since the brief.
No class qualified for a class-level Lincheck test, so nothing was compiled or run:
0 of the 18 `hunt-*` calls were used (no fetch, no `hunt-javac`, no compile, no run). JDK: not applicable (17 by default).
No candidate, no tool gap. Three races found by reading are listed under Findings as observations, not candidates.

## Scope
SmsForwarder is an Android app. It forwards SMS, calls and app notifications to chat bots, mail, webhooks and so on.
All its JVM code is 341 Kotlin files under `app/src/main/kotlin/cn/ppps/forwarder` (`upstream-files.txt`).
There is no Java, no other module and no unit test.

The survey grep of `GUIDE-RUN3.md` §2 matched 51 files, but nearly all hits are false positives:
- `Condition` (25 files) is a domain term here (the trigger conditions of automatic tasks).
- `notify` (26 files) is `RecyclerView.Adapter.notifyDataSetChanged`/`notifyItem*` and `NotificationManager.notify`.

Only two files use a real concurrency building block:
`database/AppDatabase.kt` (`@Volatile` + `synchronized`) and `utils/mail/OpenKeychainHelper.kt`
(`@Synchronized` + `CountDownLatch`). There is no `Atomic*`, `ConcurrentHashMap`, lock, `Mutex`, `withLock`,
`VarHandle` or `Unsafe` anywhere.

So the search went on by reading for shared mutable state used from more than one thread. The patterns searched:
- `var` fields of `object`s and companion objects;
- `Thread {`, `Executors`, `CoroutineScope(`, `launch`, `withContext`, Rx `subscribeOn(Schedulers.io())`;
- the WorkManager workers (`workers/*.kt`), whose `doWork()` runs in `withContext(Dispatchers.IO)`;
- the services and receivers, the AndServer controllers, and the sender utilities.
Everything with its own coordination is in the inventory.

None of it can be tested at the class level (`GUIDE-RUN3.md` §2.3–2.4):
- **Background-thread code.** Each of these classes is either a WorkManager `CoroutineWorker`, or an Android
  component, or a static `object`/companion of `android.app.Application`.
  - A worker's `doWork()` switches to `Dispatchers.IO`, a real thread pool started inside the tested code
    (addendum B3: no thread pools). It is the same family as kotlinx.coroutines' `DefaultExecutor` thread, which hung
    all three checkers in v2rayng (L1 of `repos/v2rayng/RESULT.md`). Not tried here.
  - A worker also reaches Room through the static `Core` object (`Core.kt:16-23`), plus `SettingUtils`/`HistoryUtils`
    (Android `SharedPreferences`), xutil (`CipherUtils`, `ResUtils`) and WorkManager.
  - None of these can be replaced by a small fake without stubbing app code that the tested path depends on.
- **The two files with real primitives.**
  - `AppDatabase.getInstance` is a textbook volatile double-checked lock. It is correct by construction, and it
    builds a Room database from an Android `Context`.
  - `OpenKeychainHelper` coordinates with an Android service binding. Its callbacks arrive on the main thread, and it
    waits with a timed `await`. Faking the binder would stub exactly the behaviour under test.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `cn.ppps.forwarder.workers.SendWorker` (duplicate-message filter, `SendWorker.kt:70-83`) | rate limiter (duplicate filter) | read-compare-write of a per-message timestamp in `SharedPreferences` through the `HistoryUtils` delegate, no lock; runs in `withContext(Dispatchers.IO)` (line 44) | no: inline in `CoroutineWorker.doWork()`; needs `Dispatchers.IO`, Room via the static `Core`, WorkManager, xutil (see O1) |
| `cn.ppps.forwarder.workers.LoadAppListWorker` | lock (hand-rolled guard) + shared lists | plain static flag `App.LoadingAppList` checked and then set (`LoadAppListWorker.kt:20, 26`); plain `ArrayList`s `App.UserAppList`/`SystemAppList` cleared, filled and sorted (27-38); flag cleared only on success (41) | no: `CoroutineWorker` on `Dispatchers.IO`, static state of `App` (an `android.app.Application`), `PackageManager` (see O2) |
| `cn.ppps.forwarder.utils.mail.OpenKeychainHelper` | lazy init (service binding) | `@Synchronized bindBlocking()` (`OpenKeychainHelper.kt:50-80`) with `CountDownLatch` and a 10 s timed `await` (59, 72); plain `serviceConnection` (44); `unbind()` not synchronized (122-125) | no: Android service binding (`OpenPgpServiceConnection`, callbacks on the main thread), timed wait (see O3) |
| `cn.ppps.forwarder.database.AppDatabase.Companion` | lazy init | `@Volatile instance` + `synchronized(this)` double-checked locking (`AppDatabase.kt:45-50`) | no: a correct volatile DCL; building needs Room and an Android `Context` |
| `cn.ppps.forwarder.utils.HistoryUtils`, `cn.ppps.forwarder.utils.SharedPreference` | map (persistent key-value delegate) | `ReadWriteProperty` over a static `lateinit var preference: SharedPreferences`; `getLong`, `edit().putLong().apply()` | no: only delegates to Android `SharedPreferences`; no coordination of its own |
| `cn.ppps.forwarder.utils.SmsCommandUtils` (`system` command, `SmsCommandUtils.kt:95-109`) | rate limiter (duplicate filter) | same read-compare-write as `SendWorker` | no: runs on the main thread only (`SmsReceiver.onReceive` → `doSmsCommand` → `SmsCommandUtils.execute`, `SmsReceiver.kt:145`) |
| `cn.ppps.forwarder.App.Companion` | registry | plain static `var` maps and lists (`App.kt:99-122`); `SimInfoList` is replaced from workers, receivers and HTTP controllers (e.g. `SimWorker.kt:71`, `ConfigController.kt:28`, `SmsReceiver.kt:88`) | no: static fields of an `android.app.Application`; the values come from `TelephonyManager` |
| `cn.ppps.forwarder.core.Core` | lazy init | Kotlin `by lazy` repositories (`Core.kt:18-23`); WorkManager executors `applicationScope.launch { it.run() }` (33-34) | no: stdlib `lazy` (not instrumented, `GUIDE-RUN3.md` §6), static `object` over Room |
| `cn.ppps.forwarder.database.ext` (`ioThread`, `Executors.kt`) | scheduler | `Executors.newSingleThreadExecutor()` | no: only delegates to the JDK executor |
| `cn.ppps.forwarder.utils.Log` | other (file logger) | plain `logFile`/`initDate` (`Log.kt:23-25`) checked and set in `createLogFile()` (32-41) by one new `Thread` per log line (52-68) | no: static `object`, Android `Build`/`Context.cacheDir`, file I/O, raw threads; a lost race only picks the file again |
| `cn.ppps.forwarder.utils.sender.SocketUtils` (MQTT) | future | `suspendCancellableCoroutine` resumed from Paho callbacks `connectComplete`/`messageArrived`/`deliveryComplete`/`connectionLost` (`SocketUtils.kt:224-264`) | no: needs an MQTT broker and Paho's threads |
| `cn.ppps.forwarder.receiver.PhoneStateReceiver` | state machine | plain static `lastState`, `callStartTime`, `isIncoming`, `savedNumber` (`PhoneStateReceiver.kt:115-118`) | no: only touched in `onReceive`, on the main thread |
| `cn.ppps.forwarder.utils.VibrationUtils`, `cn.ppps.forwarder.utils.FlashUtils` | scheduler | plain flags + main-looper `Handler.postDelayed` | no: Android `Handler`/`Looper`, main thread only |
| `cn.ppps.forwarder.utils.task.CronJobScheduler` | scheduler | WorkManager `beginUniqueWork(..., KEEP)` (`CronJobScheduler.kt:39-43`) | no: delegates to WorkManager |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|

No test was written: no class with its own concurrency can be built and driven without the Android runtime
(Scope, Inventory).

## Findings
None. The checkers ran on nothing, so there is no candidate.

Observations from reading. **Not candidates and not run**: each needs the Android runtime, and none was reproduced.

### O1. The duplicate-message filter is a non-atomic check-then-act
- Code, `SendWorker.kt:71-82`. The key is `md5(type + from + content)` (73). Then:
  `var timestampPrev: Long by HistoryUtils(key, timestamp)` (75);
  `if (timestampPrev != timestamp && timestamp - timestampPrev <= duplicateMessagesLimits)` → drop the message (77-80);
  otherwise `timestampPrev = timestamp` (82) and forward.
  The default value of the delegate is the worker's own `timestamp`, so a missing key reads as "not a duplicate".
  The read (`getLong`, `HistoryUtils.kt:54`) and the write (`putLong(...).apply()`, `HistoryUtils.kt:65-75`) are separate
  calls with nothing held in between.
- Concurrency. Every producer calls a plain `WorkManager.enqueue` of a `SendWorker`, never unique work:
  `SmsReceiver.kt:112-117`, `NotificationService.kt:128-133`, `CallReceiver.kt:86-91, 131-136`.
  The body runs in `withContext(Dispatchers.IO)` (`SendWorker.kt:44`). Nothing in the app serialises two workers for
  the same message. If both read the key before either writes it, both forward the duplicate.
- Contract. The setting is "自动过滤多久内重复消息" ("automatically filter duplicate messages within [N s]"), with the tip
  "0=禁用，判断重复：类型+来源+内容" ("0 = disabled; duplicate = type + source + content")
  (`app/src/main/res/values/strings.xml:380-381`; English, `values-en/strings.xml:349-350`).
- Why duplicates come in pairs:
  - `SmsReceiver` listens to both `SMS_DELIVER` and `SMS_RECEIVED` (`AndroidManifest.xml:365, 367`).
  - Upstream issue #757 reports notifications forwarded twice "in a very short time". The maintainer answered that
    some systems really send the event twice, and pointed to this de-duplication setting
    (also the experimental change and the comment on #354).
  - No upstream issue reports the filter itself letting a pair through.
- A second, sequential gap: `timestampPrev != timestamp` also treats a stored value equal to the current millisecond
  as "missing". So two duplicates handled in the same millisecond both pass, even one after the other.
- Why it was not tested:
  - The logic is inline in `doWork()` and cannot be run unmodified (Scope).
  - A copy would not test the original (`GUIDE-RUN3.md` §3).
  - The checkers return the constant 1337 for `System.currentTimeMillis()`
    (`lincheck-src/.../strategy/nativecalls/DeterministicTimeMethodDescriptor.kt:21`), so a verbatim copy would read
    its own write as "missing" and never filter anything, in any order.

### O2. `LoadAppListWorker` guards itself with a plain static flag and shares plain `ArrayList`s
- `if (App.LoadingAppList) return` (`LoadAppListWorker.kt:20`) and `App.LoadingAppList = true` (26) are separate plain
  accesses of a static field (`App.kt:120`).
- The worker is enqueued as ordinary work from at least ten places, among them
  `ForegroundService.kt:289` at service start, `MainActivity.kt:308` and `SettingsFragment.kt:830, 844, 858, 1405`.
  So two instances can both pass the check, then `clear()` and `add()` into the same `ArrayList`s from two threads
  (27-36).
- The lists are also iterated while this happens: by `MsgInfo.replaceAppNameTag` on sender threads
  (`MsgInfo.kt:225-239`), and by `AppListFragment` on the main thread.
- `App.LoadingAppList = false` runs only on success (41). After an exception (caught at 45-48) the flag stays `true`,
  and every later load returns at line 20 until the process restarts.

### O3. `OpenKeychainHelper.unbind()` is not synchronized with `bindBlocking()`
- `bindBlocking()` is `@Synchronized` (`OpenKeychainHelper.kt:50`). `unbind()` is not, and it writes the same plain
  `serviceConnection` (122-125).
- In `EmailFragment`:
  - the helper is lazily created from a raw `Thread` on a plain field (`EmailFragment.kt:674-677`);
  - it is unbound on the main thread in `onDestroyView` (733-734).
- If the view is destroyed while `bindBlocking()` is still waiting at line 72, `unbind()` finds no connection.
  The binding made afterwards (78) is never released.
- `EmailUtils` (`EmailUtils.kt:240-262`) uses one helper per send and unbinds it in `finally` on the same coroutine,
  so the background forwarding path is single-threaded.

## Tool gaps and limitations met
None. No checker was run.
One fact for test authors: under the checkers `System.currentTimeMillis()` returns the constant 1337
(`$H/lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/nativecalls/DeterministicTimeMethodDescriptor.kt:21`,
like `nanoTime`; applied by `ManagedStrategy.kt:2201`). Read from the kit's Lincheck source tree, not run.
So timestamp-based de-duplication or rate limiting needs an injected clock.

## Notes
- **Calls: 0 of 18.** No `hunt-fetch`, `hunt-javac`, `hunt-compile`, `hunt-run`, `hunt-run-class` or `hunt-jcstress`.
- **Sources.** `upstream/` was a sparse clone (`--depth 1 --filter=blob:none`). Checked out: `app/src/main/kotlin/**`,
  `app/build.gradle`, `AndroidManifest.xml` and the `values`/`values-en` string resources. It was deleted after use;
  `upstream-files.txt` lists the 341 Kotlin files at the pinned commit.
- **Versions** (`app/build.gradle:327-338`): WorkManager 2.8.1, Room 2.5.2.
- **Upstream checks** were GET requests only: `gh api search/issues` and `gh api repos/pppscn/SmsForwarder/issues/{757,617,354}`.
- **No vendored library.** The app ships no copy of JCTools, Agrona, Disruptor or ConcurrentLinkedHashMap, so no
  earlier finding applies.
