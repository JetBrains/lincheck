# signalapp/Signal-Android — github:signalapp/Signal-Android@a012ce59ad3838d4fa90c0e899cf4c59774abb6f

Signal-Android is an Android application and publishes no JVM artifact. The pinned commit is the head of `main` on
2026-12-12 (checked with the GitHub API). The tested classes are copied unmodified from it, with their package
directories:

- `core/util-jvm`: `org.signal.core.util.ResettableLazy` (`kotlin-src/`), `org.signal.core.util.concurrent.SettableFuture`
  and `ListenableFuture` (`java-src/`);
- `core/util`: `org.signal.core.util.eventbus.EventBus`, `EventHandler`, `ThreadMode`, `MainThreadPoster` (`kotlin-src/`);
- `lib/storage`: `org.signal.storage.keyvalue.KeyValueStore`, `KeyValueDataSet`, `KeyValueReader`,
  `KeyValuePersistentStorage` (`kotlin-src/`).

They are compiled with `hunt-javac` together with five stubs (listed under Notes) against
`androidx.annotation:annotation-jvm:1.10.0` (Google Maven, intransitive; Signal declares `androidx.annotation:annotation:1.10.0`).
JDK 17 (the sources are compiled with `-jvm-target 17`; Signal itself targets 21, nothing here needs it).
16 of the 18 `hunt-*` calls were used: 1 fetch, 1 `hunt-javac`, 3 compiles, 11 `hunt-run-class`. They started 29
test JVMs. No jcstress and no herd: every candidate is a plain interleaving bug that the classic checker reproduces.

## Scope
The production JVM code is the `app` module (4560 Java/Kotlin files under `app/src`) plus about 60 library, core and
feature modules (`upstream-files.txt` lists all 7045 source files of the commit; 5781 production files were checked
out). The survey grep of `GUIDE-RUN3.md` §2 matched 458 production files. Most matches are delegation: Room/SQLCipher
tables (`MessageTable`, `RecipientTable`, …), RxJava and coroutine pipelines, Android services, WebRTC and the
websocket stack. There are no relaxed accesses (`lazySet`, `VarHandle`, `Unsafe`, field updaters, atomicfu) and no
vendored copy of a structure of the earlier runs (JCTools, Agrona, Disruptor, CLHM). Pure-JVM coordination lives in
`core/util-jvm`, `core/util` and `lib/storage`; the app-side classes with their own coordination either use one
monitor for everything or need an Android runtime (`Handler`, `Application`, the database).

Four structures were tested, all from the categories (b)–(d) of `GUIDE-RUN3.md` §2:

- `ResettableLazy` (core-util-jvm): hand-rolled double-checked lazy initialisation with an unsynchronized `reset()`.
  The app keeps its network object graph in two of them (`AppDependencies._libsignalNetwork`, `_networkModule`) and
  resets them from `resetNetwork()`.
- `SettableFuture` (core-util-jvm): a future built on a monitor, `wait`/`notifyAll` and a listener list notified
  outside the monitor. `get()` blocks and was left out (`GUIDE-RUN3.md` §6).
- `EventBus` (core/util): Signal's own event bus (it replaced greenrobot EventBus on 2026-10-19): check-then-act on a
  `CopyOnWriteArrayList` of subscriptions and a `ConcurrentHashMap` of sticky events. Only `ThreadMode.POSTING` is
  tested; `ThreadMode.MAIN` posts to Android's main looper.
- `KeyValueStore` (lib/storage): the write-through cache behind `SignalStore`, "safe to read and write to on the main
  thread", with change listeners called after the monitor is released. Built through its `@VisibleForTesting`
  constructor with an in-memory storage and a direct executor.

Left out (details in the inventory): the serial executors (`SerialExecutor`, `LatestPrioritizedSerialExecutor`,
`KeyedSerialMonoLifoExecutor`, `SerialMonoLifoExecutor`: every access under one monitor), `JobController` (needs the
job database and `Application`, uses timed waits), the websocket/network classes (real network, libsignal native
code), `SoftHashMap` (garbage-collector dependent), Kotlin `object` singletons such as `RemoteConfig` (static state),
and classes built on Android's `Handler`/`Looper`.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.signal.core.util.ResettableLazy` (core-util-jvm) | lazy init | `@Volatile` field + `synchronized` double-checked initialisation; `reset()` writes the field without the lock (ResettableLazy.kt:25-43) | `tests/ResettableLazyTest.kt`, `tests/FindingResettableLazyResetTest.kt` |
| `org.signal.core.util.concurrent.SettableFuture` (core-util-jvm) | future | `synchronized` completion + `wait`/`notifyAll`; volatile `result`/`exception`; `LinkedList` of listeners copied under the monitor and notified outside it (SettableFuture.java:35-145) | `tests/SettableFutureTest.kt`, `tests/FindingSettableFutureDoubleNotifyTest.kt` |
| `org.signal.core.util.eventbus.EventBus` (core/util) | event bus | `CopyOnWriteArrayList` of subscriptions, `ConcurrentHashMap` of sticky events, `@Volatile active` per subscription (EventBus.kt:25-140) | `tests/EventBusStickyTest.kt`, `tests/FindingEventBusStaleStickyTest.kt` |
| `org.signal.storage.keyvalue.KeyValueStore` (lib/storage) | cache | `@Synchronized` reads and `beginRead()` snapshot; `synchronized` cache update in `write()`, listeners (`CopyOnWriteArrayList`) called after the monitor is released; database writes queued on an executor inside the monitor (KeyValueStore.kt:39-181) | `tests/KeyValueStoreTest.kt`, `tests/FindingKeyValueStoreListenerOrderTest.kt`, `tests/KeyValueStoreSameValueWritesTest.kt` |
| `org.signal.core.util.eventbus.MainThreadPoster` (core/util) | scheduler | `synchronized(queue)` `ArrayDeque` + `scheduled` flag, coalesced main-looper posts (MainThreadPoster.kt:31-58) | no: needs the Android main looper (`ThreadMode.MAIN`); by reading no lost wakeup: the drain's `finally` re-checks the queue under the same lock (lines 52-58) |
| `org.signal.core.util.concurrent.SerialExecutor` (core-util-jvm) | scheduler | `synchronized` `ArrayDeque` + `active` (the `java.util.concurrent.Executor` Javadoc example) | no: every access under one monitor |
| `org.signal.core.util.concurrent.LatestPrioritizedSerialExecutor` (core/util) | scheduler | `synchronized` `PriorityQueue` + `active`, replaces pending tasks of the same priority | no: one monitor, same pattern as `SerialExecutor` |
| `org.signal.core.util.concurrent.KeyedSerialMonoLifoExecutor` (core/util) | scheduler | `@Synchronized` map of per-key active/next pairs, entry removed when idle | no: one monitor; by reading, an entry is removed only by the `scheduleNext` of its last active task (lines 46-58) |
| `org.thoughtcrime.securesms.util.concurrent.SerialMonoLifoExecutor` (app) | scheduler | `synchronized` `next`/`active` | no: one monitor |
| `org.signal.core.util.concurrent.LimitedWorker` (core/util) | other | `Semaphore` + `CountDownLatch` around an `ExecutorService` | no: delegates to JDK primitives and a thread pool |
| `org.signal.core.util.ListenableFutureTask` (core/util) | future | `FutureTask` + `synchronized` listener list | no: by reading, `addListener` and `done()` are both `synchronized` and `FutureTask` is done before `done()` runs, so each listener is called once |
| `org.signal.core.util.SoftHashMap` (core/util) | cache | `ConcurrentHashMap` of `SoftReference`s, `ConcurrentLinkedQueue` + `ReentrantLock` for the strong references | no: behaviour depends on the garbage collector; retention documented as "best-effort" |
| `org.signal.core.util.concurrent.DeadlockDetector`, `AnrDetector` (core/util) | other | own watchdog threads, `@Volatile` flags, `Handler` | no: own threads, Android `Handler`/`Debug` |
| `org.signal.core.util.logging.Scrubber` (`identifierHmacKey`) (core-util-jvm) | lazy init | racy `@Volatile` cache of a provider's key (Scrubber.kt:84-89, 279-283) | no: Kotlin `object` (static state); idempotent |
| `org.signal.core.util.tracing.Tracer` (core/util) | other | `AtomicInteger` + `ConcurrentHashMap` | no: static singleton, delegates to JDK classes |
| `org.signal.core.util.FlowExtensions.throttleLatest` (core-util-jvm) | other | coroutine operator: `Channel(CONFLATED)`, `PendingValues`, `delay` | no: coroutines launched from plain code and `delay` break the event-structure checker (`GUIDE-RUN3.md` §6) |
| `org.signal.remoteconfig.RemoteConfig` (lib/remote-config) | registry | `ReentrantLock` double-checked init, `@Synchronized` update, `@Volatile` overrides | no: Kotlin `object` (static state), needs its disk-backed dependencies |
| `org.thoughtcrime.securesms.jobmanager.JobController` (app) | scheduler | `synchronized` + `wait`/`notifyAll` (also timed `wait`) over the job queue and runners | no: needs `Application`, `JobStorage` (database), `Scheduler`; timed waits (`GUIDE-RUN3.md` §6) |
| `org.thoughtcrime.securesms.jobmanager.JobTracker` (app) | listeners | `synchronized` + `LRUCache` | no: one monitor |
| `org.thoughtcrime.securesms.database.DatabaseObserver` (app) | event bus | observer maps, notifications on a `SerialExecutor` | no: Android `Application`/`Uri`; delegates its ordering to `SerialExecutor` |
| `org.thoughtcrime.securesms.recipients.LiveRecipientCache` (app) | cache | `synchronized` + `LRUCache` + database loads | no: database |
| `org.thoughtcrime.securesms.recipients.RecipientIdCache`, `util.EarlyMessageCache`, `groups.GroupsV2AuthorizationMemoryValueCache` (app) | cache | `synchronized`/`@Synchronized` methods | no: one monitor each |
| `org.thoughtcrime.securesms.util.LeakyBucketLimiter` (app) | rate limiter | `synchronized` bucket level + Android `Handler.postDelayed` drips | no: the behaviour is in `Handler` timing; a stub would decide the outcome |
| `org.thoughtcrime.securesms.net.CallRequestController`, `CompositeRequestController` (app) | future / other | `synchronized` + `wait`/`notifyAll`; cancel through `AsyncTask.THREAD_POOL_EXECUTOR` | no: Android `AsyncTask`, OkHttp `Call`; by reading the wait loop checks both conditions |
| `org.thoughtcrime.securesms.gcm.FcmFetchManager` (app) | counter | `synchronized` `activeCount`, `@Volatile` flags | no: Android foreground service |
| `org.thoughtcrime.securesms.messages.IncomingMessageObserver` (app) | state machine | `ReentrantLock` + `Condition`, `@Volatile` connection state | no: Android service, websockets |
| `org.whispersystems.signalservice.internal.websocket.OkHttpWebSocketConnection`, `LibSignalChatConnection`, `api.websocket.SignalWebSocket` (lib/libsignal-service) | state machine | `synchronized` + `wait`/`notify`, `@Volatile` connection, coroutines | no: real network (OkHttp WebSocket, libsignal native `ChatConnection`) |
| `org.signal.core.util.contentproviders.BlobProvider` (core/util) | registry | `synchronized` methods, `volatile initialized` | no: Android `Context`, files, `MemoryFile` |

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after, 8 scenarios × 1000 invocations (KeyValueStoreTest: see
Notes). Finding tests: one custom scenario, 5000 invocations. Checker timeout 120 s. `hunt-run-class` runs `jmm`, then
`sc` if `jmm` fails, then `classic` if `sc` fails.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ResettableLazyTest | org.signal.core.util.ResettableLazy | get (delegated property), reset, isInitialized | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingResettableLazyResetTest | org.signal.core.util.ResettableLazy | init get(); get() ‖ reset(); post get() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| SettableFutureTest | org.signal.core.util.concurrent.SettableFuture | set, setException, cancel, addListener, isDone, isCancelled, notified | not run | not run | PASS | NO-FINDING (the 8 random scenarios never had set ‖ addListener followed by notified; 71 executions, all exhausted) |
| FindingSettableFutureDoubleNotifyTest | org.signal.core.util.concurrent.SettableFuture | set(1) ‖ addListener(); post notified() | FAIL | FAIL | FAIL | BUG-SC (F2) |
| EventBusStickyTest | org.signal.core.util.eventbus.EventBus | postSticky, post, subscribeSticky (POSTING), removeSticky, seen | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingEventBusStaleStickyTest | org.signal.core.util.eventbus.EventBus | init postSticky(1); postSticky(2) ‖ subscribeSticky(); post seen() | FAIL | FAIL | FAIL | BUG-SC (F3) |
| KeyValueStoreTest | org.signal.storage.keyvalue.KeyValueStore | put, remove, putBoth, get, snapshot (beginRead), notified (listener of k1) | TIMEOUT | TIMEOUT | TIMEOUT | TIMEOUT (two runs; see tool gaps) |
| FindingKeyValueStoreListenerOrderTest | org.signal.storage.keyvalue.KeyValueStore | put(1) ‖ put(2) on k1; post get(), notified() | FAIL (run 1, default loop settings: TIMEOUT) | FAIL | FAIL | BUG-SC (F4, weak contract) |
| KeyValueStoreSameValueWritesTest | org.signal.storage.keyvalue.KeyValueStore | init putBoth(2); putBoth(2), putBoth(2) ‖ put(1, 2); post putBoth(1), notified() | not run | not run | PASS | NO-FINDING (diagnostic, 4 executions, exhausted) |

## Findings

### F1. `ResettableLazy.getValue()` returns its private "uninitialized" marker when `reset()` runs concurrently — BUG-SC
- Tests: `tests/FindingResettableLazyResetTest.kt` (custom scenario) and `tests/ResettableLazyTest.kt` (random; it found
  the second shape below). Logs: `out/logs/FindingResettableLazyResetTest.{classic,sc,jmm}.log`,
  `out/logs/ResettableLazyTest.{classic,sc,jmm}.log`. Write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* get(): 1 | |
  | get(): ClassCastException | reset(): void |
  | *after:* get(): 2 | |

  The random test (all three checkers): `reset(): void ‖ get(): ClassCastException` on a fresh holder.
  `get()` reads `private val value: Int by holder`; the initializer returns `++created`.
- Explanation: `getValue` checks the volatile field on ResettableLazy.kt:29 and reads it again for the return on line
  38 (`return value as T`). `reset()` stores `UNINITIALIZED` on line 42 without the lock. The classic trace: thread 1
  reads 1 on line 29 and skips the lock; thread 2's `reset()` runs; thread 1 reads the marker on line 38 and returns it.
  The cast on line 38 is unchecked (erased `T`); the property getter's `checkcast` throws
  `ClassCastException: class java.lang.Object cannot be cast to class java.lang.Number`. The random test's shape: the
  value is computed under the monitor (lines 30-34), the monitor is released, `reset()` runs, line 38 returns the
  marker. All accesses are volatile or locked, so `jmm` adds nothing. Kotlin's `SynchronizedLazyImpl` reads its field
  once into a local (`val _v1 = _value`) and returns the local; that is the fix here too.
- Contract: "Identical to Kotlin's built-in [lazy] delegate, but with a `reset` method that allows the value to be reset
  to it's default state (and therefore recomputed upon next access)." (ResettableLazy.kt:10-13). Kotlin's default
  `lazy` is synchronized and never returns anything but a computed value. The field comment "We need to distinguish
  between a lazy value of null and a lazy value that has not been initialized yet" (line 24) shows the marker is
  internal.
- In the app (by reading): `AppDependencies.resetNetwork()` (AppDependencies.kt:520-525) resets `_libsignalNetwork`
  and `_networkModule`; it runs on proxy enable/disable and when a failed proxy is restarted (SignalProxyUtil.kt:38,
  52, 64) and from `DeviceTransferBlockingInterceptor`. A concurrent read of `signalServiceNetworkAccess`,
  `protocolStore`, `signalServiceMessageSender`, … (lines 333-345) that falls into the window throws
  `ClassCastException` (the marker is not a `NetworkDependenciesModule`). The window is two volatile reads wide.
- Hardware: not needed, plain interleaving.
- Upstream: not found (issue search for `ResettableLazy`: 0 results). The class is unchanged since it was added in
  `b6a4e1f145` (2024-06-05, "Rewrite the AppDependencies system"); it was only moved in `e162eb27c7` (2026-01-08).
  Unchanged at the head of `main`.
- Confidence: high (all three checkers on the unmodified class, the classic trace matches the code). Practical impact:
  a rare crash during network resets.

### F2. A `SettableFuture` listener registered while `set()` runs is notified twice — BUG-SC
- Test: `tests/FindingSettableFutureDoubleNotifyTest.kt`; logs: `out/logs/FindingSettableFutureDoubleNotifyTest.{classic,sc,jmm}.log`.
  Write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | set(1): true | addListener(): void |
  | *after:* notified(): [1, 1] | |

- Explanation: `set()` stores the result and `completed = true` in the monitor (SettableFuture.java:56-63) and calls
  `notifyAllListeners()` after leaving it (line 65), which takes the monitor again to copy the list (lines 133-135) and
  notifies the copy (137-139). `addListener()` adds the listener in the monitor (line 122) and, when `completed` is
  already true (line 124), notifies it itself after leaving the monitor (line 127). The classic trace switches right
  after `set()` leaves the monitor: `addListener()` adds and notifies the listener, then `set()` copies a list that
  contains it and notifies it again.
- Contract: none written. `ListenableFuture` (core-util-jvm) has no documentation. It copies the shape of Guava's
  `ListenableFuture`, whose `addListener` says the listener "will run when the Future's computation is complete or, if
  the computation is already complete, immediately" (guava `ListenableFuture.java:132-134`, master): one run per
  listener. The contract is evident, not stated.
- In the app (by reading): in the call sites read (`IdentityUtil.getRemoteIdentityKey`, `SystemProfileUtil`,
  `SignalMapView.snapshot`), `set()` runs on the main thread (`SimpleTask`'s callback, SimpleTask.java:88;
  `AsyncTask.onPostExecute`) and listeners are added on the main thread, so the window does not open there.
- Hardware: not needed, plain interleaving.
- Upstream: not found (issue search `SettableFuture`: 4 old closed issues, none about listeners). Unchanged since the
  module reorganisation `e162eb27c7` (2026-01-08).
- Confidence: high that the behaviour is real; medium that it breaks a contract the maintainers accept (no written
  contract), low practical impact.

### F3. `EventBus.subscribeSticky()` racing `postSticky()` delivers the older sticky event after the newer one, or one event twice — BUG-SC
- Tests: `tests/FindingEventBusStaleStickyTest.kt` and `tests/EventBusStickyTest.kt`. Logs:
  `out/logs/FindingEventBusStaleStickyTest.{classic,sc,jmm}.log`, `out/logs/EventBusStickyTest.{classic,sc,jmm}.log`.
  Write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* postSticky(1): void | |
  | postSticky(2): void | subscribeSticky(): void |
  | *after:* seen(): [2, 1] (classic) / [2, 2] (sc, jmm) | |

  The random test (all three checkers): `subscribeSticky() ‖ postSticky(1)`, then `seen(): [1, 1]`.
  Sequentially `seen()` is `[1, 2]` or `[2]` (custom scenario), `[1]` (random scenario).
- Explanation: `subscribe` adds the subscription to the `CopyOnWriteArrayList` (EventBus.kt:55) and afterwards reads
  the `ConcurrentHashMap` of sticky events and delivers the matching ones (line 58). `postSticky` stores the event
  (line 74) and then posts it to the current subscriptions (line 75, lines 64-70); `ThreadMode.POSTING` calls the
  handler on the spot (line 119). Each collection is thread-safe, but the two two-step operations interleave freely.
  Classic trace: thread 2 adds its subscription and reads the sticky values (it holds event 1); thread 1 stores event
  2 and delivers it to the new subscription; thread 2 then delivers event 1. The `sc`/`jmm` trace: thread 1 stores
  2 before thread 2 reads the sticky values, and thread 1's post walks a list that already holds the subscription:
  2 twice. No relaxed access is involved (CHM/COW only).
- Contract: "Like [subscribe], but the most recent sticky event of a matching type (if any) is delivered immediately."
  (EventBus.kt:42) and "Posts [event] and retains it so that future sticky subscribers of its type receive it on
  subscribe." (line 72). Event 1 is not the most recent sticky event when it is delivered after 2.
- In the app (by reading): every `subscribeSticky` call uses `ThreadMode.MAIN` (e.g. `WebRtcCallActivity.kt:157`,
  `ConversationFragment.kt:5945-5946`, `TransferControlView.kt:61`); sticky events are posted from background threads
  (`SignalCallManager.java:356`, `AttachmentDownloadJob.kt:343`, …). With a main-thread subscriber the sticky event is
  handled directly and posts from other threads are queued behind it (MainThreadPoster), so the order is right but
  the same event can be handled twice. A subscriber that subscribes off the main thread (e.g.
  `NotInCallConstraintObserver.register`) queues both deliveries, in the wrong order. `ThreadMode.MAIN` was not tested.
- Hardware: not needed, plain interleaving.
- Upstream: not found (issue search `subscribeSticky`: 0). The class was added in `98ccd844b8` (2026-10-19, "Replace
  EventBus with our own") and last changed in `04b6792ea0` (2026-10-22); unchanged at the head of `main`. greenrobot
  EventBus, which it replaces, also adds the subscription before delivering sticky events; that was not checked.
- Confidence: high for the behaviour (all three checkers, two scenarios); medium-high for the contract violation
  (stale delivery contradicts "most recent"; duplicates are only implicitly excluded).

### F4. `KeyValueStore` change listeners hear two concurrent writes of a key in the opposite order — BUG-SC (weak contract)
- Test: `tests/FindingKeyValueStoreListenerOrderTest.kt`; logs: `out/logs/FindingKeyValueStoreListenerOrderTest.{classic,sc,jmm}.log`
  (run 2, with `loopIterationsBeforeThreadSwitch = 100`; run 1 with the default settings is kept as
  `*.run1-defaultloops.log`: sc and jmm FAIL with the same result, classic TIMEOUT, see tool gaps).
  Write-up: `explanations/F4.md`, `stories/F4.json`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1): void | put(2): void |
  | *after:* get(): 1, notified(): [1, 2] (classic) | |
  | *after:* get(): 2, notified(): [2, 1] (sc, jmm) | |

  `put(v)` is `beginWrite().putInteger("k1", v).apply()`; the listener on `k1` (default 0) records each value.
  Sequentially: `get() = 2, [1, 2]` or `get() = 1, [2, 1]`.
- Explanation: `write()` computes the changes, updates the cache and queues the database write inside
  `synchronized(this)` (KeyValueStore.kt:166-176) and calls the listeners after leaving it (lines 178-180,
  `listener.onChanged(mapper(value))` on line 304). Classic trace: thread 2 updates `k1` to 2, leaves the monitor and
  is paused inside the notification (before the listener records 2); thread 1 updates `k1` to 1 and notifies 1;
  thread 2 then notifies 2. The cache holds 1, the listener's last value is 2.
- Contract: "Registers [listener] to be told whenever a write changes the value of [key], where an absent key is
  treated as [defaultValue]. It is called synchronously on the writing thread with the new value, after the in-memory
  cache has been updated." (KeyValueStore.kt:132-135); the class is "safe to read and write to on the main thread"
  (line 22). Every notification carries the value of a real change, and no order is promised in words; the reading
  that is violated is "with the new value": the late call delivers 2 when the cache already holds 1. A maintainer may
  call this by design.
- In the app: one listener (SignalStoreChangeListeners.kt:22-26) acts when `RESTORE_DECISION_STATE` becomes terminal;
  little practical effect.
- Hardware: not needed, plain interleaving.
- Upstream: not found. Listeners were added in `c4b0ed3839` (2026-11-09, "Add change listeners to KeyValueStore");
  unchanged at the head of `main`.
- Confidence: high for the behaviour; low for the contract.

## Tool gaps and limitations met
- **Classic replay warnings on `HashMap` walks (known: shizuku TG1, mall `ToolGapAwaitLoopTest`).**
  `FindingKeyValueStoreListenerOrderTest.classic` with the default loop settings printed 601
  "[WARN] Cannot reproduce the interleaving: cannot walk along the given interleaving path in the interleaving tree"
  and timed out at 120 s (`out/logs/FindingKeyValueStoreListenerOrderTest.classic.run1-defaultloops.log`). Every write
  walks `HashMap`s (`KeyValueDataSet.putAll`, a 16-slot bucket scan). With
  `loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }` the same test printed no warning and
  failed in 26 s with a full trace. Not a new defect; no extra reproducer.
- **`KeyValueStoreTest` (random) timed out under all three checkers, twice** (`out/logs/KeyValueStoreTest.*.run1-8x1000.log`:
  8 × 1000; `out/logs/KeyValueStoreTest.*.log`: 4 × 300 without minimization). `jmm` and `sc` never left the first
  scenario (three `putBoth` and a `beginRead()` snapshot: monitors, `HashMap` copies and resizes; L26), `classic`
  reached scenario 4 of 4 without a failure in run 2. In run 1, `sc` printed "Invalid interleaving found, trying to
  minimize the scenario" in the first scenario and was cut off while minimizing, so no report exists. That scenario
  (`putBoth(2); putBoth(2), putBoth(2) ‖ put(1, 2), snapshot(); putBoth(1)`) writes only values already stored, so its
  results cannot differ from a sequential run, and `snapshot()` copies the data set under the monitor
  (KeyValueStore.kt:107-113). Run 2's `sc` did not report it again before its timeout. The candidate the minimizer
  was trying when it was cut off (without `snapshot()`) passes `jmm` exhaustively (`KeyValueStoreSameValueWritesTest`,
  4 executions). Unexplained and unreproduced; most likely a hang verdict on a slow invocation, not a library
  result. Not counted as a candidate. Recorded in `tool_gaps` as unconfirmed.
- `[WARN] Failed to get object field offset for field arg$1` in the ResettableLazy logs: the captured `this` of the
  initializer lambda. No effect: all three checkers report the same execution as the classic trace.

## Notes
- Stubs under `java-src/` (none takes part in a tested path): `org.signal.core.util.ThreadUtil` (only
  `PRIORITY_BACKGROUND_THREAD = 10`, `isMainThread()` and `postToMain()`, which throw: they are used by
  `ThreadMode.MAIN` only), `android.os.SystemClock` (throws; only `MainThreadPoster`'s production constructor),
  `org.signal.core.util.concurrent.SignalExecutors` (throws; only `KeyValueStore`'s production constructor),
  `org.signal.core.util.Util` (`toIntExact`, copied verbatim from Util.java:434-439), and
  `org.signal.core.util.logging.Log` (`tag` copied from Log.kt:113-121, `w` a no-op like the default `NoopLogger`).
- The tests create every object in the test instance and warm the classes up in a companion `init` outside the
  checker. Listeners and handlers are named classes, not lambdas.
- `KeyValueStoreTest` was changed between its two runs (fewer scenarios and invocations, `minimizeFailedScenario =
  false`); the run-1 logs are kept with the suffix `.run1-8x1000`. `FindingKeyValueStoreListenerOrderTest` and
  `KeyValueStoreTest` got the raised loop settings after the first finding run (logs `.run1-defaultloops`).
- `SettableFuture` also deviates from `java.util.concurrent.Future` sequentially (by reading, not tested, not a
  concurrency finding): `cancel()` sets `canceled` but neither `completed` nor `notifyAll()` (lines 35-43), so
  `isDone()` stays `false` after a cancel and a thread blocked in `get()` (line 99) is never woken, where `Future`
  says `get()` throws `CancellationException`.
- `upstream/` (sparse clone) was deleted after the work; `upstream-files.txt` keeps the file list.
