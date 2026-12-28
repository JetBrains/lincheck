# dataease/dataease — github:dataease/dataease@22b2fe0ea91ca630e1190fee6652dd68805ce501 (core-backend export service and AI admission)

Not published as a library: the upstream sources at the pinned commit, which is still the head of `dev-v3` on
2026-12-12 (`git rev-parse HEAD` of the sparse clone, and the GitHub API). **JDK 21** for compiling and running
(`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` on every script call): dataease targets Java 21
(`<java.version>21</java.version>` in the root `pom.xml`) and `AiAdmission` uses Java 21 APIs (`Thread.ofPlatform()`,
`List.getFirst()`).

Upstream files compiled unmodified from `java-src/` with `hunt-javac`:
`io.dataease.exportCenter.manage.ExportTaskExecutionService`, `ExportTaskState` (core-backend);
`io.dataease.ai.engine.runtime.AiAdmission`, `io.dataease.ai.dao.repository.CoreAiSettingRepository`,
`io.dataease.ai.support.AiErrors` (core-backend); `io.dataease.exception.ErrorCategory`, `io.dataease.result.ResultCode`
(sdk/common). Dependencies at the versions of dataease's parent, the Spring Boot 3.5.15 BOM: spring-context and
spring-tx 6.2.19, spring-data-jpa and spring-data-redis 3.5.12, jakarta.persistence-api 3.1.0, jakarta.annotation-api
2.1.1 (`coordinates.txt`, `fetch-commands.txt`).

Stubs (all under `java-src/`, each marked `STUB` in its header) — none carries behaviour the tested code relies on:
- `io.dataease.ai.dao.entity.CoreAiSetting`: the JPA entity gets its accessors from Lombok (`@Getter/@Setter`), and
  `hunt-javac` compiles with `-proc:none`; the stub declares the six fields `AiAdmission` reads (`id`, `rowVersion`,
  `revision`, `interactiveTimeoutSeconds`, `interactiveMaxWaitSeconds`, `interactiveConcurrency`) with plain accessors.
- `io.dataease.exception.DEException`: Lombok `@Data @Accessors(chain = true)`; the stub keeps the public constructor
  and the fields with the accessors Lombok would generate (`AiErrors.Failure` calls `setCategory`, `setMessageKey`).
- `io.dataease.i18n.Translator`: the real one reads the Spring `MessageSource`; the stub returns the key (only the
  text of exception messages depends on it).

Budget: 7 `hunt-*` calls of 18 — 1 `hunt-fetch`, 1 `hunt-javac`, 1 `hunt-compile`, 2 `hunt-run-class`, 2 `hunt-run`
(`FindingExportQueuedCancelTest.sequentialLeak`, `AiAdmissionLocalTest.classic`). No jcstress, no herd (the candidate
is a plain/sequential bug, not a relaxed-memory one).

## Scope
DataEase is a Spring Boot BI application (`core/core-backend`, 620 Java files) with an SDK (`sdk/`, ~840 files of APIs,
common utilities and extension points); the Vue front end is out of scope. The survey grep of `GUIDE-RUN3.md` §2 over
the 1458 production Java files matches 95 files (many only through names such as `…Condition`); **no file uses
relaxed accesses** (`lazySet`, `VarHandle`, `Unsafe`, field updaters, `getAcquire`, …): every hand-written
coordination is `synchronized`, `volatile`, JDK atomics or JDK concurrent collections. Most of it lives in the new AI
subsystem (`io.dataease.ai.*`: conversation manager, admission queue, task runner, transport deadlines, audit writer)
and in the export centre; the rest is static registries, double-checked lazy initialisation and per-key lock maps,
or coordination that lives in the database (row locks, `SELECT … FOR UPDATE`) or in Redis (a Lua script).

Two structures were testable at the class level (`GUIDE-RUN3.md` §2.4) and were tested:

- **`ExportTaskExecutionService`** — the export centre's executor: a registry of task handles (`ConcurrentHashMap`),
  a per-handle state machine under the handle's monitor (`tryStart`/`cancel`/`complete`), `volatile` `state`, `future`
  and `exited`, and a `ThreadPoolExecutor`. Built directly; its private `executor` (created by the Spring
  `@PostConstruct init()`) is replaced through a `VarHandle` by `ManualPool` (`tests/ExportSupport.kt`), a
  `ThreadPoolExecutor` whose `execute` queues the `FutureTask` and whose `runQueued()` runs the queue on the calling
  thread, as the pool's worker would (no thread is ever started).
- **`AiAdmission`, local mode** — the admission queue of interactive AI attempts on a single node: capacity
  `interactiveConcurrency`, FIFO waiting in a `LinkedHashMap`, an update barrier for configuration changes, all under
  the `AiAdmission` monitor plus a per-ticket monitor (AiAdmission.java:151-272). Built as Spring builds it on a single
  node (`spring.cache.type=ehcache`, profile `standalone`, no Redis factory), with fakes (`tests/AdmissionSupport.kt`):
  a repository whose `admissionPolicy(rowVersion)` returns the configuration row; a transaction manager without a
  database that activates Spring's `TransactionSynchronizationManager` for each transaction and reports the outcome to
  `afterCompletion` (the only callback `AiAdmission` registers). Capacity 1, 60 s queue wait, 60 s execution.

Left out (details in the inventory): the conversation manager, task runner, socket delivery, transport and audit of
the AI subsystem (each starts scheduler or pool threads in its constructor or needs the database, Spring AI, Spring
Security identity or an HTTP client); `AiAdmission`'s cluster mode (its queue is a Redis Lua script); static
registries and static lazy initialisation (static state survives between executions); coordination that is database
rows or files; trivially monitor-protected counters.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `io.dataease.exportCenter.manage.ExportTaskExecutionService` (+ `ExportTaskHandle`) | state machine, registry | `ConcurrentHashMap` of handles; `synchronized` `tryStart`/`cancel`/`complete` per handle; `volatile` `state`, `future`, `exited`; `ThreadPoolExecutor` `FutureTask`s, `cancel(false/true)` | `tests/FindingExportQueuedCancelTest.kt` (F1) |
| `io.dataease.ai.engine.runtime.AiAdmission` (local mode) | queue (admission) | `synchronized` on `AiAdmission` + per-`Ticket` monitor; FIFO `LinkedHashMap`; `volatile` `startedAt`/`closed`; Spring transaction synchronisation closes a ticket on rollback | `tests/AiAdmissionLocalTest.kt` |
| `io.dataease.ai.engine.runtime.AiAdmission` (cluster mode) | queue, lease | Redis Lua script (atomic in Redis), `ConcurrentHashMap` `leased`, `AtomicLong` lease (`updateAndGet`, "never revive a lost lease"), renewal `ScheduledExecutorService` | no: the queue lives in Redis; a fake would have to re-implement the Lua script |
| `io.dataease.ai.engine.conversation.AiConversationManage` (+ `State`, `EditorActivity`, `EditorBinding`, `Run`, `OperationBinding`) | registry, state machine | `synchronized` on sessions/state/editor/operations, `ConcurrentHashMap`, `ConcurrentLinkedQueue` `waiting`, `AtomicBoolean` `executing`, `volatile` flags, timed `wait`/`notifyAll` | no: the constructor starts a `ScheduledExecutorService` (expiry, promotion) and needs scenes, runtime, `AiAccess` (Spring Security identity) and Spring AI prompts; timed `Object.wait` is a known checker pitfall |
| `io.dataease.ai.engine.task.AiTaskManage` | scheduler, lease | `leaseLock` monitor, `Semaphore` wake-up, `ConcurrentHashMap` `running`, `volatile` fields, three schedulers and a worker pool, database leases | no: `EntityManager`/transactions and its own threads |
| `io.dataease.ai.server.AiConversationSocket` | registry (socket clients) | `synchronized(clients)` / `synchronized(client)`, `ConcurrentHashMap`, `ScheduledThreadPoolExecutor` timers | no: `subscribe` schedules on a final `ScheduledThreadPoolExecutor` (starts threads). Untested observation in Notes |
| `io.dataease.ai.engine.runtime.AiTransport` (`ExchangeDeadline`, `RequestCancellation`, worker pools) | other (deadlines, cancellation) | `synchronized` attach/cancel/alarm, `ScheduledThreadPoolExecutor`, Apache HttpClient | no: HTTP client and timer threads; `RequestCancellation` is a monitor-protected attach/cancel pair |
| `io.dataease.ai.engine.runtime.AiRuntimeManage` (`Lifecycle`, `Streaming`, `ToolStreaming`) | state machine | `synchronized`, `volatile` ticket/slot | no: needs Spring AI, request attributes, `AiAccess`, configuration beans |
| `io.dataease.ai.engine.runtime.AiRecovery` | counter, state | `synchronized(this)` and `synchronized(usage)`, `CompletableFuture.runAsync` on virtual threads, `Thread.sleep` back-off | no: starts virtual threads and sleeps; state is monitor-protected counters |
| `io.dataease.ai.engine.runtime.AiModelUsage` | counter (request budget) | `synchronized` | no: one monitor around a list and a flag |
| `io.dataease.ai.engine.runtime.AiToolProtocol.Budget` | counter | `synchronized` methods | no: trivial |
| `io.dataease.ai.engine.conversation.EditorStepHistory` | other (history) | `synchronized` `LinkedHashMap` | no: trivial, one monitor |
| `io.dataease.ai.audit.AiAuditManage` (`Session`, gaps, `TaskAttempt`) | other (audit writer) | `ReentrantLock`, `synchronized(gaps)`, `CompletableFuture` writes, scheduled gap repair | no: `REQUIRES_NEW` database transactions and a scheduler thread |
| `io.dataease.ai.configuration.AiModelTestManage` | rate limiter | two `Semaphore`s, `tryAcquire`/`release` | no: JDK `Semaphore` only |
| `io.dataease.font.manage.FontManage` (`uploadPermit`) | lock | `Semaphore(1)` `tryAcquire` around file writes | no: JDK `Semaphore` only; file I/O |
| `io.dataease.utils.SnowFlake` | id generator | `synchronized nextId()` over plain `sequence`/`lastStmp` | no: one monitor; wall clock (the checker's constant clock would make the 4096-ids overflow branch spin) |
| `io.dataease.utils.DelayQueueUtils` | scheduler (de-duplicating) | static `synchronizedSet` of pending keys + static `ScheduledThreadPoolExecutor` | no: static state and a thread pool |
| `io.dataease.utils.HttpClientUtil` | lazy init | static `volatile` double-checked locking of connection managers | no: static; correct DCL with `volatile` |
| `io.dataease.utils.EncryptUtils` | lazy init | static `volatile` check-then-act `initKeys` | no: static, called once at start-up |
| `io.dataease.dataset.manage.DatasetSQLBotManage` (`getDeEngine`) | lazy init | `volatile` double-checked locking | no: correct DCL; Spring beans |
| `io.dataease.datasource.provider.CalciteProvider` (`take()`, `schemaMonitor`, `sourceLocks`) | lazy init, lock | `volatile` DCL, a monitor, `StampedLock`s in a Guava weak-values map | no: needs Calcite and JDBC pools; GC-dependent lock map |
| `io.dataease.datasource.manage.EngineManage` (`pendingPoolRefresh`, `parserMap`) | other (de-dup), lazy init | `ConcurrentHashMap.newKeySet` + `CommonThreadPool`; static `volatile` DCL | no: thread pool and Calcite; static |
| `io.dataease.extensions.datasource.provider.Provider.getLport`, `io.dataease.extensions.sync.provider.SyncProvider.getLocalPort` | id generator (local ports) | instance-`synchronized` scan over a static `ConcurrentHashMap`, real socket probes | no: opens sockets. Untested observation in Notes |
| `io.dataease.share.manage.XpackShareManage` (`switcherLocks`), `io.dataease.map.manage.MapManage` (`MAPPING_FILE_LOCKS`) | lock (per-key lock map) | `ConcurrentHashMap.computeIfAbsent` + `synchronized` | no: the guarded work is database/file I/O; the maps only grow |
| `io.dataease.sensitive.SensitiveServer` (`verifyPassword`) | counter (lock-out) | Guava `Cache` of `AtomicInteger` + `synchronized` | no: needs the cache's expiry/eviction, HTTP response and verifier beans |
| `io.dataease.substitute.permissions.login.CommunityCurrentPasswordVerifier` | counter (lock-out window) | `synchronized` `ArrayDeque` | no: one monitor; static user context (`V3UserUtil`) and static configuration |
| `io.dataease.datasource.server.DatasourceTaskServer` (`existUnderExecutionTask`) | other (check-then-act) | `synchronized` method around database reads/writes | no: the state is database rows |
| `io.dataease.resource.DatabaseResourceMoveGuard` | lock | `SELECT … FOR UPDATE` in the transaction | no: a database lock |
| `io.dataease.utils.CommonThreadPool` | other (executor wrapper) | `ThreadPoolExecutor` + `ScheduledThreadPoolExecutor` timeouts | no: thread pools |
| `io.dataease.utils.RemoteTransfer` | other (deadline) | `volatile` flag set by a static timer thread | no: static timer thread; the flag is `volatile` |

## Results
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails; the other entries are single
`hunt-run` calls. Checker timeout 120 s. All runs on JDK 21.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingExportQueuedCancelTest` | `io.dataease.exportCenter.manage.ExportTaskExecutionService` | `submit(2)` ‖ `cancel(2)`; post `runQueued()`, `drain()`, `active()` (one custom scenario) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| `FindingExportQueuedCancelTest.sequentialLeak` | same | plain JUnit, one thread: `submit`, `cancel`, run the queue, `drainCompleted`, `activeCount`, again | — | — | — | PASS: asserts the leak (F1) |
| `AiAdmissionLocalTest` | `io.dataease.ai.engine.runtime.AiAdmission` (local mode) | `enter0/1`, `start0/1` (`Ticket.tryStart`), `close0/1`, `begin`/`finish` (update barrier); 8 random scenarios (2×2, 1 before, 1 after) + 3 custom | PASS (5042 invocations, 11 scenarios) | not run | PASS (39 executions, exhausted in 11 of 11 scenarios) | NO-FINDING |

## Findings
### F1. A queued export task cancelled with `cancel()` is never drained: its handle stays registered for good — BUG-SC
- Test: `tests/FindingExportQueuedCancelTest.kt` (methods `classic`, `sc`, `jmm`, `sequentialLeak`); support
  `tests/ExportSupport.kt`. Logs: `out/logs/FindingExportQueuedCancelTest.{classic,sc,jmm,sequentialLeak}.log`.
- Scenario and observed results (identical under `classic`, `sc` and `jmm`):
  ```
  | submit(2): ok  | cancel(2): QUEUED_CANCELLED |
  | runQueued(): 1 |                             |
  | drain(): [2]   |                             |
  | active(): 0    |                             |
  ```
  The two sequential orders give `cancel = NOT_FOUND, drain = [2], active = 0` (cancel first) and
  `cancel = QUEUED_CANCELLED, drain = [], active = 1` (submit first). The classic trace has the cancel run inside
  `submit`, after `handles.put` (ExportTaskExecutionService.java:53) and before `handle.future = future` (line 74):
  `cancel()` reads `future ➜ null` (line 162), so the pool later runs the wrapper, `tryStart()` returns false
  (line 151) and `handle.exited = true` (line 71), and the handle is drained. `sequentialLeak` (one thread, no
  checker) prints `cancel=QUEUED_CANCELLED ran=1 drained=[] active=1 state=CANCELLED exited=false
  futureCancelled=true`, and a second run of the queue plus drain still returns `[]` with `active = 1`.
- Explanation. `cancel()` of a `QUEUED` handle sets `CANCELLED` and, when `handle.future` is set, calls
  `future.cancel(false)` (lines 159-165). A cancelled `FutureTask` never calls its task: `cancel` moves it from `NEW`
  to `CANCELLED` (`FutureTask.java:164-167`, JDK 21) and `run()` returns at once when the state is not `NEW`
  (lines 307-310). So the wrapper built in `submit` (lines 56-73) never runs: neither its `tryStart()` check, written
  for exactly this case ("排队阶段已被原子取消，不执行任务体" — cancelled while queued, do not run the body, line 59),
  nor its `finally { handle.exited = true; }` (lines 69-72). `drainCompleted()` removes only handles with `exited`
  (lines 108-118), so the handle stays in `handles`, `get(taskId)` keeps returning it and `activeCount()` (and the
  `active=` metric of `logMetrics`, line 126) never drops. Nothing else removes it: `ExportCenterDownLoadManage`
  only drains (line 197) and its and `ExportCenterManage`'s cancel paths delete the export's directory and database
  row but not the handle (`ExportCenterDownLoadManage.java:225-228`, `ExportCenterManage.java:425, 445-446`).
  Whether a cancelled queued handle is reclaimed thus depends on whether `cancel()` ran before `submit()` stored the
  `Future` — the checkers' non-linearizable outcome. All accesses are `synchronized`, `volatile` or CHM/`FutureTask`
  operations: a plain (even sequential) bug, no relaxed memory involved.
- Contract. ExportTaskExecutionService.java:19-21: "导出任务统一执行服务：提交、登记、查询、移除执行句柄。取消请求只把
  状态置为 CANCELLING；任务真正退出后由包装器移除句柄。" (submits, registers, looks up and removes execution handles;
  … after the task has really exited, the wrapper removes the handle); line 107, `drainCompleted`: "返回已结束并被移除的
  taskId，供上层推送状态与清理。" (returns the task ids that have ended and been removed, for the caller to push status
  and clean up); line 141, `exited`: "工作线程真正退出后才置为 true；drainCompleted 以此回收句柄。"; the wrapper's
  queued-cancel branch (lines 58-60) and `tryStart`'s comment (line 149: "若排队阶段已被取消则返回 false，任务体不执行")
  show that the design expects the wrapper to run for a task cancelled in the queue.
- Impact: a small, unbounded in-memory leak (one handle plus its cancelled `FutureTask`, whose callable the JDK clears)
  per export cancelled while queued, and a wrong active-task count; the export's files and database row are cleaned
  up by the callers. No user-visible failure was found.
- Hardware: not applicable (no relaxed-memory behaviour; reproduced sequentially).
- Upstream: not found (GitHub issue search for `ExportTaskExecutionService`, 2026-12-12: 0 results). A regression:
  commit 71fb198 (2026-11-30, "fix: 【导出中心】重复取消或跨节点取消会提前清理运行中的任务") changed `drainCompleted`
  from `handle.future != null && handle.future.isDone()` — true for a cancelled `FutureTask` — to the `exited` flag;
  before it, the cancelled queued handle was drained. Still present at the `dev-v3` head (= the pinned commit).
- Confidence: high for the behaviour (deterministic sequential reproduction; the `FutureTask` behaviour is the JDK's
  documented one, `Future.java:91-95`: "Otherwise, if this task has not started when `cancel` is called, this task
  should never run.");
  the impact is low. A fix: remove the handle (or set `exited`) when `future.cancel(false)` succeeds, or do not
  cancel the queued `Future` and let the wrapper's `tryStart()` reject it.

## Tool gaps and limitations met
None that affected a result.
- The logs carry `[WARN] Failed to get object field offset for field arg$1…arg$4` (captured arguments of lambda
  classes) and, in `AiAdmissionLocalTest.jmm.log`, `… for field businessCode` / `category` (fields of the
  `AiErrors.Contract` record): the record/hidden-class fallback of `UnsafeHolder` (the record part of L25). No
  crash and no failure followed.
- `AiAdmissionLocalTest.jmm` explored only 39 executions in 11 scenarios (fewest: 1, a scenario whose threads touch
  disjoint slots). Every shared access of `AiAdmission` is under one monitor, so the event-structure checker only
  distinguishes lock orders; because the count is small, `classic` was run as well (5042 invocations, PASS).
- JDK 21 with the stream pipelines of `AiAdmission` (`local.values().stream().filter(…)`) ran without the
  `InaccessibleObjectException` of L25.

## Notes
- `ManualPool` keeps `FutureTask` semantics intact: `ExportTaskExecutionService.submit` calls
  `AbstractExecutorService.submit`, which builds the `FutureTask` and passes it to the overridden `execute`; a real
  `ThreadPoolExecutor` queues the same object and its worker calls the same `run()`. `runQueued()` clears the
  thread's interrupt status at the end, as `ThreadPoolExecutor.runWorker` does.
- `FindingExportQueuedCancelTest` deliberately keeps the worker (`runQueued`) out of the parallel part: a cancel that
  lands while the task body runs returns `RUNNING_MARKED`, which no sequential order (where a whole run is one
  operation) can produce, so such scenarios would fail by construction.
- `AiAdmissionLocalTest` keeps its own bookkeeping (tickets per slot, update owner) in atomics so the test adds no
  racy plain accesses, and keeps each slot's `enter` in its own non-parallel group (one ticket per slot).
  `AiAdmission.state()` is left out (it returns a `record`).
- Untested observations (not candidates):
  - `AiConversationSocket.subscribe` (AiConversationSocket.java:77-96) publishes the client in `clients` (line 88)
    and only then writes the plain field `client.timer` (lines 89-92), under the `clients` monitor but not the
    client's; `remove()` reads `client.timer` under the client's monitor (lines 205-210). A `SessionDisconnectEvent`
    for the same STOMP session handled in that window (`disconnect`, lines 195-203, iterates `clients`) would remove
    the client without cancelling the editor heartbeat timer, which then fires every 4 s for good (each run returns
    at once). Not testable here: the executor is a final field that starts threads.
  - `Provider.getLport` (Provider.java:300-312) and `SyncProvider.getLocalPort` are `synchronized` on the provider
    instance, while the port maps they check (`lPorts`, `LOCAL_PORTS`) are static and the port probe opens a socket:
    two provider instances can choose the same local port for SSH tunnels.
  - `ExportTaskHandle.cancel()`'s comment (line 158) says only a missing handle yields `NOT_FOUND`, but a handle in
    `SUCCESS` or `FAILED` also returns `NOT_FOUND` (line 177).
- `upstream/` was deleted after the work (the commit is in `coordinates.txt`); `upstream-files.txt` lists its files.
