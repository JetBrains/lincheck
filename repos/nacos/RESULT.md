# alibaba/nacos — com.alibaba.nacos:nacos-client:3.3.1, nacos-common:3.3.1 (nacos-api:3.3.1)

## Scope
JDK 17. The newest release on Maven Central (3.3.1, published 2026-11-27) of the two modules the brief names, fetched
with `bin/hunt-fetch repos/nacos com.alibaba.nacos:nacos-common:3.3.1 com.alibaba.nacos:nacos-client-basic:3.3.1
com.alibaba.nacos:nacos-client:3.3.1` (`fetch-commands.txt`); `nacos-api:3.3.1` came as a dependency.
`DefaultRequestFuture` is in both `nacos-api-3.3.1.jar` (first on the classpath) and `nacos-client-3.3.1.jar`; the two
class files are byte-identical. The pinned upstream commit `87d8e1e24f4ff63a25e151213f17ad6878efe5c6` (default
branch `develop`, unchanged since the brief) was cloned sparsely to compare and to read the server's use of
`DefaultRequestFuture` (`core/.../remote`): `CacheData`, `ConfigFuzzyWatchContext`, `ConfigFuzzyWatchGroupKeyHolder`,
`ConfigFuzzyWatcherWrapper`, `DefaultRequestFuture`, `NacosDelayTaskExecuteEngine` and `DefaultPublisher` are identical
to the 3.3.1 sources; `ClientWorker` differs only in the unshaded Gson import and the order of two branches of
`executeConfigListen`. So all three findings are present on the default branch.

Survey: the grep of `GUIDE-RUN3.md` §2 over the unpacked sources (`sources/com/alibaba/nacos`, excluding
`com.alibaba.nacos.shaded.*`, which is repackaged Guava, gRPC, protobuf and Gson, not Nacos code). Top files:
`ClientWorker` (82 hits), `CacheData` (49), `GrpcAgentWatchTransport` (40), `ConfigFuzzyWatchGroupKeyHolder` (34),
`RpcClient` (33), `AgentWatchManager` (30), `ConfigFuzzyWatchContext` (27), `NamingFuzzyWatchContext` (25),
`NamingGrpcRedoService` (24), `AbstractRedoService` (20), `DefaultPublisher` (18), `NotifyCenter` (14), `Observable` (13),
`DefaultRequestFuture` (10), then executors, caches and holders with fewer than 10. The code has no relaxed accesses
(`lazySet`, `setRelease`, `VarHandle`, `Unsafe`) outside the shaded libraries: Nacos's own coordination is
`synchronized`, `ReentrantLock`, `volatile` flags, `Atomic*` and JDK concurrent collections. The hinted cache classes
(`com.alibaba.nacos.common.cache.impl`: `SimpleCache`, `LruCache`, `SynchronizedCache`, `AutoExpireCache`) exist in
neither 3.3.1 nor the pinned commit (no `common/cache` path in `upstream-files.txt`).

Chosen, most valuable first:

- `com.alibaba.nacos.client.config.impl.CacheData` — the client's per-config state behind every config listener.
  Content, MD5 and key are volatile fields that its own comment requires to be "updated and read under this lock"
  (`CacheData.java:162-166`), and `checkListenerMd5()` reads them without it. Tested with the race between the task
  thread's check and another thread's update (F1).
- `com.alibaba.nacos.api.remote.DefaultRequestFuture` — a hand-written future (volatile `isDone`, plain `response`,
  `wait`/`notifyAll`), the server's wait for a client's ack (`GrpcConnection.request`). Tested with
  `setResponse` against `get(0)` (F2) and against the blocking `get()` (TIMEOUT: tool gap).
- `com.alibaba.nacos.client.config.impl.ConfigFuzzyWatchContext` — the watchers of a config fuzzy-watch pattern
  (Nacos 3.0) in a plain `HashSet` that the application thread adds to and the notification thread iterates. Tested
  with two adds (F3) and an add against a notification (F3, second test).
- `com.alibaba.nacos.common.task.engine.NacosDelayTaskExecuteEngine` (hinted) — the server's delay/merge task
  engine: `ReentrantLock` over a `ConcurrentHashMap`, merging tasks per key, and a processing pass that removes
  tasks under the lock and processes them outside it. Tested with one key (merge, remove, process, size).

Left out (details in the inventory): everything that needs a gRPC server or a running Nacos (`ClientWorker`,
`RpcClient`, the AI watch transports, the naming redo service), classes that are their own threads or start thread
pools in the constructor and only hand events to a JDK queue (`DefaultPublisher`, `TraceEventPublisher`,
`TaskExecuteWorker`), static singletons (`NotifyCenter`, `HttpClientBeanHolder`), and classes whose state sits under
one monitor with nothing left to race (`AiCapabilityCache`, `AgentWatchManager`, `AbstractRedoService`).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| com.alibaba.nacos.client.config.impl.CacheData | listeners, state machine | volatile content/md5/key + `synchronized (configLock)` writers, unlocked readers; `CopyOnWriteArrayList` of listener wraps with `AtomicBoolean inNotifying` and plain `lastCallMd5` | tests/FindingCacheDataMixedVersionTest.kt (F1) |
| com.alibaba.nacos.api.remote.DefaultRequestFuture | future | volatile `isDone` + plain `response`/`isSuccess`/`exception`; `synchronized` + `wait`/`notifyAll`; timeout task on a static scheduler | tests/FindingDefaultRequestFutureGetNowTest.kt (F2), tests/FindingDefaultRequestFutureTest.kt (TIMEOUT, tool gap) |
| com.alibaba.nacos.client.config.impl.ConfigFuzzyWatchContext | listeners, future | plain `HashSet` of watcher wrappers (no lock in the class); `ConcurrentHashSet` of keys; `AtomicBoolean` + `wait`/`notifyAll` init future | tests/FindingFuzzyWatchLostWatcherTest.kt, tests/FindingFuzzyWatchNotifyCmeTest.kt (F3) |
| com.alibaba.nacos.common.task.engine.NacosDelayTaskExecuteEngine | scheduler, map | `ReentrantLock` over `ConcurrentHashMap` of mergeable tasks; one scheduled thread; processors outside the lock | tests/NacosDelayTaskExecuteEngineTest.kt |
| com.alibaba.nacos.client.config.impl.ConfigFuzzyWatchGroupKeyHolder | registry | copy-on-write `AtomicReference<Map>` under `synchronized`; `synchronized (context)` only on removal; NotifyCenter subscriber | no: the race is in the context (F3), tested at that level |
| com.alibaba.nacos.client.naming.cache.NamingFuzzyWatchContext | listeners, future | plain `HashSet` of watchers: registration and removal under the context's monitor (`NamingFuzzyWatchServiceListHolder.java:155`), notification loops unlocked; `AtomicBoolean` + `wait`/`notifyAll` future | no: the twin of F3 with locked registration; only the notification-vs-registration CME shape remains (not tested, budget) |
| com.alibaba.nacos.client.config.impl.ClientWorker (+ ConfigRpcTransportClient) | state machine, registry | copy-on-write `AtomicReference<Map>` cache map, `synchronized (cacheMap)`, `synchronized (cache)`, per-task single-thread executors, `ArrayBlockingQueue` bell | no: needs an RPC client and server; its use of `CacheData` is F1 |
| com.alibaba.nacos.common.remote.client.RpcClient | state machine | CAS on `AtomicReference` status, volatile `currentConnection`, blocking queues, plain `ArrayList` listener/handler lists | no: needs a gRPC server |
| com.alibaba.nacos.common.notify.DefaultPublisher | event bus | is a `Thread`: `ArrayBlockingQueue`, volatile flags, `AtomicReferenceFieldUpdater` on the boxed `lastEventSequence` | no: `init` starts the thread itself (1-second sleep polls, blocking `take`); single consumer |
| com.alibaba.nacos.common.notify.DefaultSharePublisher | event bus | `ReentrantLock` check-then-act over `ConcurrentHashMap` of `ConcurrentHashSet`s | no: the same thread as DefaultPublisher; the map logic is under one lock |
| com.alibaba.nacos.common.notify.NotifyCenter | registry | static `ConcurrentHashMap` + `synchronized (NotifyCenter.class)` + `AtomicBoolean` | no: static singleton that starts publisher threads |
| com.alibaba.nacos.common.trace.publisher.TraceEventPublisher | event bus | the DefaultPublisher design | no: same reasons as DefaultPublisher |
| com.alibaba.nacos.common.task.engine.TaskExecuteWorker | queue | `ArrayBlockingQueue` + own thread + `AtomicBoolean` | no: delegates to a JDK queue, starts a thread |
| com.alibaba.nacos.client.redo.service.AbstractRedoService (+ RedoData, NamingGrpcRedoService) | registry, state machine | `synchronized` on per-type `ConcurrentHashMap`; three volatile flags in RedoData read together | no: the constructor starts a `ScheduledThreadPoolExecutor`; a torn read of the flags only causes one extra idempotent redo |
| com.alibaba.nacos.client.ai.remote.capability.AiCapabilityCache | cache | `synchronized` `LinkedHashMap` + `CompletableFuture` single-flight load, injectable clock | no: all state under one monitor; every `get` hashes its key with SHA-256 (heavy JDK code under the checkers); over the budget |
| com.alibaba.nacos.client.ai.watch.AgentWatchManager / GrpcAgentWatchTransport / AgentWatchListenerDispatcher | state machine, listeners | `synchronized` everywhere, scheduled and callback executors | no: need watch transports and executors; one monitor per object |
| com.alibaba.nacos.client.lock.NacosLockWatchdog | scheduler | `ConcurrentHashMap` + `AtomicBoolean` + scheduled executor | no: needs the gRPC lock client |
| com.alibaba.nacos.common.http.HttpClientBeanHolder | lazy init | double-checked locking over a plain static `HashMap` | no: static singleton state; the unlocked `HashMap.get` publication is the shape addendum B1 classes SPEC-ONLY on HotSpot (allocation barrier) |
| com.alibaba.nacos.common.remote.client.RpcClientConfigFactory | lazy init | double-checked locking on a volatile static | no: correct pattern, static |
| com.alibaba.nacos.client.auth.oidc.OidcClientAuthServiceImpl | lazy init | double-checked locking on volatile fields + `refreshLock` | no: OIDC discovery and token requests over the network |
| com.alibaba.nacos.common.utils.Observable | listeners | `synchronized` + `ConcurrentHashSet` + volatile counter | no: unused by the client; its counter is a sequential issue (see Notes) |
| com.alibaba.nacos.common.utils.LogRateLimiter | rate limiter | one CAS on an `AtomicLong` | no: a single CAS decides; nothing to interleave |
| com.alibaba.nacos.common.task.BatchTaskCounter | counter | list of `AtomicBoolean` | no: trivial |

## Results
Custom scenarios: 2 threads, up to 10 000 invocations; the engine test: 8 random scenarios × 1000 invocations
(2 threads × 2 operations, 1 before, 1 after) plus one custom scenario. Every row is one `hunt-run-class` call
(jmm, then sc if jmm did not pass, then classic if sc did not pass) unless said otherwise.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingCacheDataMixedVersionTest | com.alibaba.nacos.client.config.impl.CacheData | init store("A"); checkListenerMd5 ‖ delete; post checkAndReport | FAIL (18 s) | FAIL (21 s) | FAIL (21 s) | BUG-SC (F1) |
| FindingDefaultRequestFutureGetNowTest | com.alibaba.nacos.api.remote.DefaultRequestFuture | setResponse ‖ getNow (= get(0)); post getNow | FAIL (10 s) | FAIL (8 s) | FAIL (6 s) | BUG-SC (F2) |
| FindingDefaultRequestFutureTest | com.alibaba.nacos.api.remote.DefaultRequestFuture | setResponse ‖ get (blocking); post get | TIMEOUT 120 s | TIMEOUT 120 s | TIMEOUT 120 s | TOOL-GAP (hang after a failure with `wait()`, see below) |
| FindingFuzzyWatchLostWatcherTest | com.alibaba.nacos.client.config.impl.ConfigFuzzyWatchContext | addWatcher(w1) ‖ addWatcher(w2); post registered | FAIL (9 s) | FAIL (17 s) | FAIL (18 s) | BUG-SC (F3) |
| FindingFuzzyWatchNotifyCmeTest | com.alibaba.nacos.client.config.impl.ConfigFuzzyWatchContext | init addWatcher(w1); addWatcher(w2) ‖ notifyAdded; post notified | FAIL (12 s) | FAIL (17 s) | FAIL (14 s) | BUG-SC (F3) |
| NacosDelayTaskExecuteEngineTest, v3 | com.alibaba.nacos.common.task.engine.NacosDelayTaskExecuteEngine | addTask(v), removeTask, size (any thread); processTasks, processed (one "scheduler" group); one key | not run (unusable: v1/v2 hung, ToolGapOutsideLockTest) | PASS (84 s; 9 scenarios, 53 executions, all exhausted) | TIMEOUT 120 s (scenarios 1-5 passed) | NO-FINDING |
| NacosDelayTaskExecuteEngineTest, v1 and v2 (`out/logs/v1/`, `out/logs/v2/`) | same | v1: processTasks returned a slice of a shared log; v2: processTasks in two threads at once | HANG (custom scenario) | FAIL | FAIL | WRONG-TEST (fixed in v3) |
| ToolGapWaitInOperationTest | test-local `WaitBox` (correct wait/notify box) | set ‖ get; post get | not run | not run | PASS (6 s; 3 executions, exhausted) | control of the tool gap |
| ToolGapWaitFailureHangTest | test-local `EarlyFlagWaitBox` (DefaultRequestFuture's write order) | set ‖ get; post get | TIMEOUT 120 s | TIMEOUT 120 s | TIMEOUT 120 s | TOOL-GAP |
| ToolGapOutsideLockTest | `ReentrantLock` allocated before the run | inc ‖ inc, count; post count | HANG (34 s, `hunt-run … classic`) | not run | PASS (10 s; 4 executions, exhausted) | TOOL-GAP |

## Findings

### F1. CacheData.checkListenerMd5 notifies a listener with the old content and the new MD5, so the new content is never delivered — BUG-SC
- Test: `tests/FindingCacheDataMixedVersionTest.kt`; logs: `out/logs/com.alibaba.nacos.client.config.impl.FindingCacheDataMixedVersionTest.{classic,sc,jmm}.log`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | store(A): void | |
  | checkListenerMd5(): void | delete(): void |
  | checkAndReport(): listener=A cache=null | |

  The listener was registered while the config was absent (`setConfigContentAndKey(null, null)`, md5 ""). Sequentially
  `checkAndReport` returns `listener=null cache=null` (notified with "A", then with the deletion) or
  `listener=none cache=null` (the deletion came first).
- Explanation: `content`, `md5`, `encryptedDataKey` are volatile (`CacheData.java:137, 149, 151`) and written together
  under `configLock` (`setConfigContentAndKey`, lines 234-243). `checkListenerMd5()` (lines 441-447) reads `md5`
  for the comparison (line 443), then `content` and `md5` again as arguments of `safeNotifyListener` (line 444), all
  without the lock. The classic trace: md5 → md5("A"), lastCallMd5 → "", content → "A", switch, `delete()`,
  md5 → "", `safeNotifyListener("data", "group", "A", null, "", …)`. The notification calls
  `listener.receiveConfigInfo("A")` (line 567) and records `lastCallMd5 = ""` (line 577); the next check finds the
  MD5s equal and never calls the listener again. A plain interleaving; no reordering involved. In the client,
  `ClientWorker.refreshContentAndCheck` (config task thread) stores and then checks without the `CacheData` monitor
  (`ClientWorker.java:1214, 1226`), while `addTenantListenersWithContent` — called by
  `ConfigService.getConfigAndSignListener` on the application thread (`NacosConfigService.java:233`) — stores another
  version under `synchronized (cache)` only (`ClientWorker.java:235-238`). After the race the cache MD5 equals the
  server's, so the server reports no change and the listener keeps the stale content until the next change.
- Contract: `CacheData.java:162-166`: "Lock for atomic content/md5/encryptedDataKey updates and consistent snapshot
  reads. All three fields must be updated and read under this lock to prevent mixed-version reads (e.g., content A
  with md5/key from version B)." and `ConfigService.java:113-114` (`addListener`): "after the server modified the
  configuration, the client will use the incoming listener callback."
- Hardware: not applicable (an interleaving; reproduced by the classic checker on real memory).
- Upstream: not found (GitHub issue search for `checkListenerMd5`, `setConfigContentAndKey`, `mixed-version`; the lock
  came with PR #15817 in 3.3.0; #14960 fixed a different race on `inNotifying`). Present on `develop` at the pinned commit.
- Confidence: high for the race in `CacheData`; medium for its frequency in the client (it needs an application thread
  calling `getConfigAndSignListener`/`addTenantListenersWithContent` for a config while a refresh of the same config
  runs). A test through `ClientWorker` with a fake RPC client would raise it.

### F2. DefaultRequestFuture.get returns null for a future completed with a response — BUG-SC
- Test: `tests/FindingDefaultRequestFutureGetNowTest.kt`; logs: `out/logs/FindingDefaultRequestFutureGetNowTest.{classic,sc,jmm}.log`.
  The blocking variant `tests/FindingDefaultRequestFutureTest.kt` (`get()`) timed out under all three checkers
  (`out/logs/FindingDefaultRequestFutureTest.*.log`, tool gap below).
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | setResponse(): void | getNow(): null |
  | getNow(): r1 | |

  Sequentially `getNow()` (= `get(0)`) returns "timeout" (TimeoutException) or "r1".
- Explanation: `setResponse` writes `isDone = true` (volatile, `DefaultRequestFuture.java:91`) before
  `this.response = response` (plain, line 92). `get(timeout)` ends with `if (isDone) return response;` (lines
  163-164) and `get()` returns `response` right after its `while (!isDone) wait();` loop (lines 135-141): a reader
  between lines 91 and 92 sees the flag and returns `null`. The classic trace: `isDone = true`, switch, `getNow(): null`,
  then `response = HealthCheckResponse#1`. The monitor does not help because the flag is set outside it. On the
  server, `GrpcConnection.request()` returns `pushFuture.get(timeoutMills)` (`core/.../grpc/GrpcConnection.java:169-172`
  at the pinned commit) and `RpcAckCallbackSynchronizer.ackNotify` completes it from the gRPC thread (line 77).
- Contract: `RequestFuture.java:45-48` (`get(long)`): "get response with a given timeouts. … @return return response if
  done."; the same for `get()` (lines 37-39).
- Hardware: not applicable (an interleaving).
- Upstream: not found (issue search for `DefaultRequestFuture`: only #10155/#10156 about the timeout message).
  The two callers of `request()` in the server's `core/remote` package ignore the returned response
  (`ConnectionManager.java:307`, `RpcPushService.java:104`), so the visible impact today is limited to callers that
  read it; other server modules were not searched (sparse clone).
- Confidence: high for the contract violation; low-to-medium for current impact.

### F3. ConfigFuzzyWatchContext keeps watchers in an unsynchronized HashSet: a concurrent registration is lost, a concurrent notification fails — BUG-SC
- Tests: `tests/FindingFuzzyWatchLostWatcherTest.kt`, `tests/FindingFuzzyWatchNotifyCmeTest.kt`; logs:
  `out/logs/com.alibaba.nacos.client.config.impl.FindingFuzzyWatch{LostWatcher,NotifyCme}Test.{classic,sc,jmm}.log`.
- Scenarios and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | addWatcher1(): true | addWatcher2(): true |
  | registered(): w1=true w2=false (classic; sc/jmm: w1=false w2=true) | |

  | Thread 1 | Thread 2 |
  |---|---|
  | addWatcher1(): true | |
  | addWatcher2(): true | notifyAdded(): ConcurrentModificationException |
  | notified(): w1=false w2=false (classic, sc; jmm: w1=false w2=true) | |

  Sequentially both watchers are registered, and `notifyAdded()` returns normally having notified w1 (and w2 if it
  was added first).
- Explanation: `configFuzzyWatcherWrappers` is a plain `HashSet` (`ConfigFuzzyWatchContext.java:119`); `addWatcher`
  adds to it without a lock (lines 316-325); `notifyWatcher` iterates the live set for an empty uuid (lines 138-149,
  171-177). Lost add (classic trace): thread 1's `HashMap.putVal` reads `table` null and enters `resize()`, reads
  `threshold` 0, switch; thread 2 runs its whole add (own table with w2); thread 1 writes its own table over it
  (`HashMap.java:703`) and stores w1; `size` is 2 but w2 is gone. CME: the iterator records `modCount` 1, the add
  makes it 2, `next()` throws (`HashMap.java:1597`) before any watcher is called. Callers:
  `ConfigFuzzyWatchGroupKeyHolder.registerFuzzyWatcher` (the path of `ConfigService.fuzzyWatch`, via
  `ClientWorker.java:309`) calls `addWatcher` without a lock (`ConfigFuzzyWatchGroupKeyHolder.java:182`); `onEvent`
  (NotifyCenter publisher thread) calls `notifyWatcher` (lines 560-577); `removeFuzzyWatcher` locks the context
  (line 290), and the naming twin registers under the context's monitor (`NamingFuzzyWatchServiceListHolder.java:155`).
- Contract: no explicit thread-safety statement; the class is used from several threads by design (application
  threads register and cancel, the publisher thread notifies, the fuzzy-listen executor runs `syncFuzzyWatchers`),
  the removal path and the naming twin lock, and `ConfigService.java:292` documents the argument of `fuzzyWatch` as
  "The fuzzy watcher to be added".
- Hardware: not applicable (an interleaving).
- Upstream: not found (issue search for `ConfigFuzzyWatchContext`: #15228, a fix of the init future's wakeups, and
  #13956, a UUID filter bug; `fuzzy ConcurrentModificationException`: none). Present on `develop`.
- Confidence: high that the races exist; medium on the contract (evident multi-threaded use, not a documented
  guarantee).

## Tool gaps and limitations met
- **Hang after a failure in an execution that blocks in `Object.wait()`** (new): `ToolGapWaitInOperationTest` (a correct
  `synchronized`/`wait()`/`notifyAll()` box) passes under jmm in 6 s, while `ToolGapWaitFailureHangTest` (the same box with
  DefaultRequestFuture's flag-before-value order, so `get()` can return null) times out at 120 s under classic, sc and
  jmm without any report. `FindingDefaultRequestFutureTest` (blocking `get()`) behaves the same. Likely the checkers
  hang while replaying the failing execution to print its trace. The non-blocking `get(0)` reports the failure in seconds.
  Untimed `wait()` is otherwise listed as supported, so this hides real failures.
- **A `ReentrantLock` allocated before the run makes the classic checker hang** (`ToolGapOutsideLockTest`): with the
  lock created in a companion object, a contended `lock()` really parks in `AbstractQueuedSynchronizer.acquire`
  (`LockSupport.park`, not intercepted) while the holder is suspended by the checker; the classic checker reports
  "The execution has hung" (thread dump in the log). jmm passes the same test. It hit `NacosDelayTaskExecuteEngineTest`
  because the engine's constructor starts a scheduler thread and so must be created outside the run (the engine's
  lock is a `final` field). Related to L16 (objects allocated outside the instrumented code), which this build lists as fixed.
- Lock-heavy code is slow under jmm (L26): the engine test timed out at scenario 6 of 9 (sc passed all 9).
- `[WARN] Failed to get object field offset for field arg$1/arg$2` in the engine's sc/jmm logs and in
  `ToolGapOutsideLockTest.jmm.log` (lambda capture fields); it did not affect the results.

## Notes
- Wrong tests, fixed: `NacosDelayTaskExecuteEngineTest` v1 returned from `processTasks()` the part of a log that both
  threads appended to (sc/jmm reported both calls processing `[3]`); v2 let two threads call `processTasks()` at once,
  which the engine never does (its single scheduler thread calls it), and its test processor's `TreeMap` threw
  `ConcurrentModificationException`. v3 puts `processTasks` and `processed` in one non-parallel group. Logs of v1 and v2
  are in `out/logs/v1/` and `out/logs/v2/`.
- Test fixtures (no library code changed, no stubs): `CacheData.initSnapshot = false` (no snapshot files are read in the
  constructor) and `CacheData.scheduledExecutor = NoopScheduler()` (a `ScheduledThreadPoolExecutor` subclass whose
  `schedule` returns a finished future: the 60-second "slow listener" warning), both package-private statics set before
  the run; the `ConfigFilterChainManager`'s filter list is emptied by reflection before the run (the only registered
  filter, encryption, acts on `cipher-` data ids). Watcher wrappers (random UUID) are created once, outside the run.
  The delay engine is created once with an interval of `Long.MAX_VALUE / 4` ms and emptied by each test instance.
- `Observable.deleteObservers()` clears the set without resetting `observerCnt`, and `deleteObserver`/`addObserver`
  change the counter even when the set does not change, so `countObservers()` drifts; a sequential issue in an unused
  class, not tested.
- The shaded gRPC in `nacos-client` contains `io.grpc.internal.MaxConnectionIdleManager` and `KeepAliveEnforcer`; the
  earlier runs' grpc-java findings concern them as used by `grpc-okhttp`'s server transport, which Nacos does not ship.
  No JCTools/Agrona/Disruptor/CLHM copy is present.
- Budget: 16 `hunt-*` calls of 18 (1 fetch, 3 compiles, 11 `hunt-run-class`, 1 `hunt-run`); no jcstress or herd
  (all candidates fail under plain interleavings). `upstream/` was deleted after use; `upstream-files.txt` is kept.
