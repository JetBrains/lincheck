# Verification — alibaba/nacos (nacos-client 3.3.1, nacos-common 3.3.1, nacos-api 3.3.1)

Verifier's re-check of the testing agent's candidates and tool gaps (`RESULT.md`, `findings.json`).
Sources read: `sources/` (the 3.3.1 sources jars), JDK 17 `HashMap.java` (openjdk/jdk17u, the line numbers match the
stack traces of the logs), Lincheck `lincheck-src/` (verifier, managed strategy, parking transformer), and a sparse
clone of every `src/main` Java file of alibaba/nacos at `87d8e1e2` (the pinned commit, still the head of `develop`,
2026-12-11; 3097 files; deleted after use) for the server's callers of `DefaultRequestFuture`.
`CacheData`, `ConfigFuzzyWatchContext`, `ConfigFuzzyWatchGroupKeyHolder` and `DefaultRequestFuture` are identical in
3.3.1 and on `develop`. Upstream checked with GET requests only (GitHub search API).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `CacheData.checkListenerMd5` notifies old content with the new MD5 (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines and argument order; classic re-run FAIL; both client paths and their locks in `ClientWorker`; the listen round after the race (no re-notification when the application's version is the newer one); issue search |
| F2 `DefaultRequestFuture.get` returns null after `setResponse` (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | source lines; classic re-run FAIL; every caller of `request()`/`requestFuture()` in the repository: one reads the response (admin metrics endpoint); issue search |
| F3 `ConfigFuzzyWatchContext` plain `HashSet`: lost registration, CME in notification (BUG-SC) | **REAL-BUG** (BUG-SC, high), one finding | source lines, JDK 17 `HashMap` lines; classic re-runs of both tests FAIL; caller analysis (holds, with one correction); effects of each shape; issue search |
| Tool gap: hang after a failure with `Object.wait()` | **genuine, new** — but the cause is the verifier, not replay | watchdog thread dump at the hang; the same scenario with a non-blocking sequential specification FAILs in 3 s |
| Tool gap: `ReentrantLock` allocated before the run hangs `classic` | **genuine, new** (unfixed remainder of the L16 family in the classic checker, not a regression) | re-run FAIL (hang); control with the lock allocated per invocation PASSes |

No candidate was dropped. `NacosDelayTaskExecuteEngineTest` (NO-FINDING: `sc` PASS, 9 scenarios exhausted;
`jmm` TIMEOUT) was not re-checked.

## F1. `CacheData.checkListenerMd5` racing a config update notifies a listener with the old content but records the new MD5

**Source.** `content`, `md5` and `encryptedDataKey` are volatile (`CacheData.java:137, 149, 151`) and written together
under `configLock` by `setConfigContentAndKey` (234-243). `checkListenerMd5` (441-447) reads `md5` for the comparison
(443), then evaluates the arguments of `safeNotifyListener` left to right (444): `content`, `type`, `md5` again,
`encryptedDataKey` — all without the lock. `safeNotifyListener` calls `listener.receiveConfigInfo(contentTmp)` (567)
and then `listenerWrap.lastCallMd5 = md5` (577) with the MD5 it was passed. A store between the `content` read and the
second `md5` read gives the listener the old content and the new MD5; the next check compares the cache's `md5` with
that record (443), finds them equal, and does not call the listener. The agent's explanation and lines are correct.

**Can the two client paths run at once?** Yes. `refreshContentAndCheck` (`ClientWorker.java:1205-1232`) stores the
fetched version (1214) and calls `checkListenerMd5()` (1226) without any `CacheData` lock; it runs on the per-task
single-thread executor `nacos.client.config.listener.task-<id>` (1181-1190), submitted by `checkListenCache`
(1299, called at 1326 and 1337). `addTenantListenersWithContent` (229-251), called by
`NacosConfigService.getConfigAndSignListener` (229-234) on the application thread, stores its version under
`synchronized (cache)` (235-238), a lock the task thread never takes. The listen executor (`executeConfigListen`,
which checks under `synchronized (cache)` at 1080-1086) waits for the task futures (1371-1377), so it is not a third
writer; `checkLocalConfig`'s `setContent` (1149, 1174) runs on that same listen thread.

**Is the listener ever re-notified?** Only when the application thread's version is the older one. The permanent loss:
the config changes twice, the task thread fetched Y, the application fetched the current X. After the race the cache
holds X, the listener received Y, its `lastCallMd5` is md5(X). `addTenantListenersWithContent` set
`isConsistentWithServer` false (243), so the next listen round sends md5(X) (`buildConfigRequest`, 1413-1416); the
server's MD5 is the same, no change is reported, and the cache is marked consistent (1348-1352). From then on
`executeConfigListen` calls `checkListenerMd5` (1085-1086), which finds equal MD5s; a server push for X
(`handleConfigChangeNotifyRequest`, 917-923) leads to `refreshContentAndCheck` storing X again, with the same result.
The listener keeps Y until the server's content changes again. If X is the older version, the next round reports a
change and the listener is called again with Y (no loss). The test's `delete()` stands for the newer version.

**Contract.** `CacheData.java:163-165`: "Lock for atomic content/md5/encryptedDataKey updates and consistent snapshot
reads. All three fields must be updated and read under this lock to prevent mixed-version reads (e.g., content A with
md5/key from version B)." `ConfigService.java:113-114` (`addListener`): "after the server modified the configuration,
the client will use the incoming listener callback."

**Checker artefacts.** None: the failure is an interleaving shown by the classic checker on real memory. The test's
fixtures (`CacheData.initSnapshot = false`, a no-op notify-block monitor, the filter chain's list emptied by reflection,
all done once before the run) do not touch the racing fields.

**Evidence.** `verify-logs/com.alibaba.nacos.client.config.impl.FindingCacheDataMixedVersionTest.classic.log`: FAIL,
`store(A): void; checkListenerMd5(): void ‖ delete(): void; checkAndReport(): listener=A cache=null`. Trace:
`md5 ➜ "7fc56270e7a70fa81a5935b72eacbe29"`, `wrap.lastCallMd5 ➜ ""`, `content ➜ "A"`, switch, `delete()`,
`md5 ➜ ""`, `safeNotifyListener("data", "group", "A", null, "", null, ManagerListenerWrap#1)`. Sequentially the report
is `listener=null` or `listener=none`. The agent's `sc` and `jmm` logs show the same result.

**Upstream.** Not found. Search `checkListenerMd5`: #16102 (failover callbacks after a disconnect), #15727 (empty YAML
document), #14960 (the `inNotifying` race, fixed) — different bugs; `getConfigAndSignListener race`: nothing.

**Severity.** High: a notification is lost (the application keeps a stale config until the next server change).

**Story and explanation.** `explanations/F1.md` corrected: the loss needs the application thread's version to be the
newer one, and the listen-round lines are added; `stories/F1.json` now shows the logged MD5. Story check: 0 problems.

## F2. `DefaultRequestFuture.get` returns null for a future completed with a response

**Source.** `setResponse` writes `isDone = true` (volatile, `DefaultRequestFuture.java:91`) and then
`this.response = response` (plain, 92), outside the monitor; `notifyAll` comes later under `synchronized (this)`
(97-99). `get()` returns `response` right after `while (!isDone) wait()` (135-141); `get(timeout)` ends with
`if (isDone) return response;` (163-164). A reader between lines 91 and 92 returns `null`: one that enters `get` after
the flag (its loop condition is false at once), or one whose timed `wait` ends there. The agent's explanation is correct.
`setFailResult` also leaves `response` null (104-107), so a failed ack already makes `get` return `null`; the race
makes a successful ack look like a failure.

**Callers (the coordinator's question).** Searched in the sparse clone of all `src/main` Java files at `87d8e1e2`.
`DefaultRequestFuture` is used only by the server's `core/.../remote/grpc/GrpcConnection` (`sendRequestInner` 147-166,
`request` 169-179 returning `pushFuture.get(timeoutMills)` at 172, `requestFuture` 182-184) and completed by
`RpcAckCallbackSynchronizer.ackNotify` (77) on the gRPC thread. `request()` has three callers:
`ConnectionManager.loadSingle` (`core`, 307) and `RpcPushService.pushWithoutAck` (`core`, 104) ignore the response;
`MetricsControllerV3.getClientMetrics` (`config/.../controller/v3/MetricsControllerV3.java:236-239`, endpoint
`GET /v3/admin/cs/metrics/ip`, also reached through `/v3/admin/cs/metrics/cluster`, which calls `/ip` on every member)
calls `request1.getMetrics()` on it: a `NullPointerException`, logged and rethrown as `NacosException(SERVER_ERROR)`
(240-246). No server code calls `requestFuture()`; the client's `RpcClient.requestFuture` uses its own gRPC-backed
`RequestFuture` (`common/.../client/grpc/GrpcConnection.java:88-92`), not this class.

**Contract.** `RequestFuture.java:44-51` (`get(long)`): "get response with a given timeouts. … @return return response
if done."; `RequestFuture.java:36-42` (`get()`): "get response without timeouts. @return return response if done."

**Checker artefacts.** None. The test calls `get(0)`, which skips both wait loops and runs the same final read as the
server's `get(1000)`/`get(3000)` for a reader that arrives after line 91.

**Evidence.** `verify-logs/FindingDefaultRequestFutureGetNowTest.classic.log`: FAIL,
`setResponse(): void ‖ getNow(): null; getNow(): r1`; trace `isDone = true`, switch, `getNow(): null`,
`response = HealthCheckResponse#1`. Sequentially `get(0)` throws `TimeoutException` or returns `r1`. The agent's `sc`
and `jmm` logs agree. The blocking `get()` variant hung for the reason of tool gap 1, not because of the library.

**Upstream.** Not found. Search `DefaultRequestFuture`: #10155/#10156 (timeout message), #13539 (cancel the timeout
task), #15530 (jraft upgrade); `setResponse isDone`: nothing.

**Severity.** Medium, from the real impact: the wrong result of a core future method reaches one caller in the
repository, an admin diagnostics endpoint, which then fails with a server error although the client answered.

**Story and explanation.** `explanations/F2.md` corrected: the real callers (including the metrics endpoint), the
server's `get(timeout)` path, and the tool-gap sentence. `stories/F2.json` unchanged; story check: 0 problems.

## F3. `ConfigFuzzyWatchContext` keeps fuzzy watchers in an unsynchronized `HashSet`

**Source.** `configFuzzyWatcherWrappers` is a plain `HashSet` (`ConfigFuzzyWatchContext.java:119`), while the class
keeps its keys in a `ConcurrentHashSet` (80). `addWatcher` adds without a lock (316-325). `notifyWatcher` (158-163)
iterates the live set: `calculateListenersToNotify` returns it for an empty uuid (140-141) and loops over it for a
non-empty one (143-147); `doNotifyWatchers` loops (174). `syncFuzzyWatchers` (479-503) and `notifyLoaderWatcher`
(191) iterate it too; `removeWatcher` (295-309) removes through an iterator. JDK 17 `HashMap`: `putVal` reads `table`
and calls `resize()` (626-627); `resize()` reads `table` and `threshold` (676, 678) and writes `threshold` and its new
array into `table` (700-703); `++modCount` (659), `++size` (660); the iterator throws at 1597. Lines confirmed.

**Caller analysis (holds, with one correction).** `ConfigService.fuzzyWatch` → `NacosConfigService.doAddFuzzyWatch`
→ `ClientWorker.addTenantFuzzyWatcher` (309) → `ConfigFuzzyWatchGroupKeyHolder.registerFuzzyWatcher` (172-195), which
calls `addWatcher` with no lock (182). `removeFuzzyWatcher` holds the context's monitor (290-297), which excludes
nothing, since neither the add nor any iteration takes it. `onEvent` (560-599) runs on the NotifyCenter publisher's
thread and calls `notifyWatcher` (576) and `notifyLoaderWatcher` (596) unlocked. The naming twin registers under
the context's monitor (`NamingFuzzyWatchServiceListHolder.java:155`). Correction: not only events for all watchers
iterate the live set; the uuid-specific init events that `registerFuzzyWatcher` publishes itself (183-193) iterate it
in the filtering loop (143), so a second registration racing the delivery of the first watcher's init events is enough.

**One finding or two.** One. Both shapes come from the same unsynchronized set, and one change removes both, provided it
covers the iterations: a concurrent set (as for `receivedGroupKeys`), a `CopyOnWriteArraySet`, or iteration over a
snapshot taken under the lock. Locking only the add, as the naming twin does, fixes the lost registration but not the
`ConcurrentModificationException`.

**Effects.** Lost registration: `addWatcher` returned `true`, the watcher is not in the set, so it never receives an
event (the re-sync walks the same set), `cancelFuzzyWatch` cannot find it, and the set's `size` stays 2 with one
element. CME: caught and logged by the publisher (`DefaultPublisher.java:214-217`); the event misses the watchers not yet
reached, which normally get it later from `syncFuzzyWatchers`' diff of keys (486-499), run by the fuzzy-watcher executor
for consistent contexts (`ConfigFuzzyWatchGroupKeyHolder.java:372-375`).

**Contract.** `ConfigService.java:285-287` (`fuzzyWatch`): "Add a fuzzy listener to the configuration. After the server
modifies the configuration matching the specified fixed group name, the client will utilize the incoming fuzzy
listener callback." and 292: "@param watcher The fuzzy watcher to be added." No thread-safety sentence; concurrent use
is evident from the threads above, the `ConcurrentHashSet` of the same class, the locked removal and the locked naming
twin.

**Checker artefacts.** None: both are plain `HashMap` interleavings shown by the classic checker. The wrappers are
created once outside the run (their UUIDs are random) and serve only as keys.

**Evidence.** `verify-logs/com.alibaba.nacos.client.config.impl.FindingFuzzyWatchLostWatcherTest.classic.log`: FAIL,
`addWatcher1(): true ‖ addWatcher2(): true; registered(): w1=true w2=false` (trace: T1's `resize` reads `table` null and
`threshold` 0, switch, T2's whole add, T1 writes `threshold = 12` and its own table, stores w1, `size` 1 → 2).
`verify-logs/com.alibaba.nacos.client.config.impl.FindingFuzzyWatchNotifyCmeTest.classic.log`: FAIL,
`addWatcher1(): true; addWatcher2(): true ‖ notifyAdded(): ConcurrentModificationException; notified(): w1=false w2=false`
(stack `HashMap.java:1597` ← `ConfigFuzzyWatchContext.java:174`). The agent's `sc`/`jmm` runs of both FAIL the same way.

**Upstream.** Not found. Search `ConfigFuzzyWatchContext`: #15228 (init-future wakeups), #13956 (UUID filter);
`configFuzzyWatcherWrappers`, `fuzzy ConcurrentModificationException`, `fuzzyWatch thread safe`: nothing.

**Severity.** High: a registered watcher is silently dropped and never notified (as F84, Tomcat's lost listener).

**Story and explanation.** `explanations/F3.md` corrected: every notification iterates the live set, the two effects,
the single fix. `stories/F3.json` unchanged (lost-registration shape); story check: 0 problems.

## Tool gaps (step 4a)

### 1. A blocking operation of the sequential specification hangs the verifier (agent: "hang after a failure with `Object.wait()`")

**Genuine, new** (not in `data/lincheck-issues.json`; L14 is about blocking JDK queues inside litmus programs, L29 about
trace collection). The agent's diagnosis is wrong on the cause: there is no replay involved, and the failing execution
does not wait (its `get()` sees the flag and returns `null`).

What Lincheck does: every checker verifies the results against the test class run sequentially. For `get(): null` no
order with `set()` first matches, so the linearizability verifier also tries `get()` first on a fresh specification
instance, and that `get()` waits for a `set()` that never comes — in the verifier's own thread, with no timeout and no
message. `tests/ToolGapWaitSpecHangTest.kt`:

- `classicDump` (the agent's scenario, default specification, a watchdog that prints all stacks after 40 s):
  the main thread is in `EarlyFlagWaitBox.get` → `Object.wait`, called from `Actor.executeActor` (`Actor.kt:87`) ←
  `LTS.invoke` (`LTS.kt:196`) ← `LTS$State.nextByRequest` (`LTS.kt:87-92`) ← `AbstractLTSVerifier.verify`
  (`AbstractLTSVerifier.kt:36`) ← `Strategy.verify` (`Strategy.kt:202`); both Lincheck test threads are idle
  (`verify-logs/ToolGapWaitSpecHangTest.classicDump.log`).
- `classicNonBlockingSpec` (the same scenario with a sequential specification whose `get()` returns "blocked"
  instead of waiting): FAIL in 3 s with `set(): void ‖ get(): null; get(): x`
  (`verify-logs/ToolGapWaitSpecHangTest.classicNonBlockingSpec.log`).

The agent's control box passes because the verifier tries `set()` first and matches. Lincheck supports blocking in a
specification only for `suspend` operations (`LTS.kt:41-45`). Inferred but not run: a correct result can hang the same
way whenever the verifier tries the blocking operation first. Workaround: an explicit non-blocking
`sequentialSpecification`.

### 2. A `ReentrantLock` allocated before the run hangs the classic checker

**Genuine, new; not a regression of L16.** `ToolGapOutsideLockTest.classic` re-run: "The execution has hung" after 33 s
(`verify-logs/ToolGapOutsideLockTest.classic.log`). Thread 0 runs the real `Unsafe.park` from
`LockSupport.park` (`LockSupport.java:211`) in `AbstractQueuedSynchronizer.acquire` (715), with no Lincheck frame, so the
instrumented `park` was bypassed (`ParkingTransformer` falls back to the original call when
`Injections.inAnalyzedCode()` is false); thread 1 holds the lock and is parked by the scheduler in
`Injections.beforeReadArray`. Control `tests/ToolGapOutsideLockControlTest.kt`, identical except that the lock is a
field of the test instance: PASS, 1000 invocations (`verify-logs/ToolGapOutsideLockControlTest.classic.log`). So the
trigger is the lock being allocated and used before the run. The experimental checker passes the original (agent's
`jmm` log): it models `ReentrantLock` at the API level (`modelsLockApi` is true only in `EventStructureStrategy.kt:95`;
`ManagedStrategy.kt:145` keeps it false for classic, which explores `AbstractQueuedSynchronizer`).

Against L16 (listed as fixed in `GUIDE-RUN3.md` §1): L16's catalogued symptoms are experimental-checker crashes and
replay errors for objects the tracker never registered, and that part stays fixed here. This is an unfixed remainder
of the same family — an object allocated and used before the run — in the classic checker, which L16's fix (the experimental change) did
not address; there is no evidence that it ever worked (no earlier Lincheck build on the machine). The root cause inside
Lincheck (why `inAnalyzedCode()` is false at that `park`) was not determined.

Not re-checked (not presented as new defects): the slow `jmm` run of the engine test (L26) and the
`Failed to get object field offset for field arg$1/arg$2` warnings (known, see L16 in `LINCHECK-OPEN-DEFECTS.md`).

## Runs made by the verifier

All with `HUNT_LOG_DIR=repos/nacos/out/verify-logs`; 9 `hunt-*` calls of 10, no jcstress, no herd (every candidate is
an interleaving).

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/nacos` (adds `ToolGapWaitSpecHangTest.kt`, `ToolGapOutsideLockControlTest.kt`) | 11 files compiled |
| 2 | `FindingCacheDataMixedVersionTest classic 120` | FAIL (18.6 s) |
| 3 | `FindingDefaultRequestFutureGetNowTest classic 120` | FAIL (5.4 s) |
| 4 | `FindingFuzzyWatchLostWatcherTest classic 120` | FAIL (12.4 s) |
| 5 | `FindingFuzzyWatchNotifyCmeTest classic 120` | FAIL (15.2 s) |
| 6 | `ToolGapWaitSpecHangTest classicDump 120` | CRASH exit 3 (the watchdog's halt after its dump, as intended) |
| 7 | `ToolGapWaitSpecHangTest classicNonBlockingSpec 120` | FAIL (3.2 s), the expected `get(): null` |
| 8 | `ToolGapOutsideLockControlTest classic 120` | PASS (9.1 s, 1000 invocations) |
| 9 | `ToolGapOutsideLockTest classic 120` | FAIL: "The execution has hung" (33.1 s) |

None of the logs contains `VerifyError` or `Failed to retransform`.
