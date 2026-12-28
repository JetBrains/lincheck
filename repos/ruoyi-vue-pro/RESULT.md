# YunaiV/ruoyi-vue-pro — github:YunaiV/ruoyi-vue-pro@8a508568ae57887b5cd45ccc9485561343200459 (yudao-spring-boot-starter-websocket)

Not published as a library: the upstream sources at the pinned commit, which was also the head of `master` when cloned
(`git rev-parse HEAD` of the sparse clone; `master` is the JDK 8 / Spring Boot 2.7.18 line, revision
`2026.11-jdk8-SNAPSHOT`). JDK 17. The tested files are compiled from `java-src/` with `hunt-javac`, against the
versions that the root `pom.xml` and `yudao-dependencies/pom.xml` select: Spring Framework 5.3.31 (Spring Boot 2.7.18),
hutool 5.8.48 (only `hutool-core` is needed), transmittable-thread-local 2.14.5, Lombok 1.18.48 (annotations only),
slf4j-api 1.7.36, jackson-annotations 2.13.5 (`coordinates.txt`, `fetch-commands.txt`).

Changes to the copied sources, none of them in the code under test:

- **Hand-delombok** (`scripts/delombok.py`): `hunt-javac` compiles with `-proc:none`, so the members Lombok would
  generate are appended to one existing line of each file, and every upstream line number stays valid.
  `LoginUser` (`@Data`: getters and setters of the 8 fields, line 74; no `equals`/`hashCode`/`toString`, which the
  tested code does not call), `UserTypeEnum` (line 30), `DocumentEnum` (line 20), `SseCloseReasonEnum` (line 28)
  (constructor and getters), `SseMessage` (`@Data`, line 49), `SseEmitterSessionManager` (`@Slf4j` logger field,
  line 28), `SseConnection` (logger field, line 24; `@Getter` getters, line 231).
- **One stub**: `cn.iocoder.yudao.framework.common.util.json.JsonUtils` holds only `toJsonString(Object)`, which returns
  `String.valueOf(object)` instead of Jackson JSON. `SseEventEncoder` calls it to build the data of the close event;
  the tests only look for the close reason in that text. Upstream's class relies on Lombok's `@SneakyThrows`, and
  Jackson's serializer caches would run inside every analysed execution.
- Unmodified: `WebSocketSessionManager`, `WebSocketSessionManagerImpl`, `WebSocketFrameworkUtils`,
  `TenantContextHolder`, `ArrayValuable`, `SseEventEncoder`, and the logic of `SseConnection` and
  `SseEmitterSessionManager`.

Budget: 14 `hunt-*` calls of 18: 1 `hunt-fetch`, 1 `hunt-javac`, 4 `hunt-compile`, 7 `hunt-run-class`, 1 `hunt-run`.
No jcstress run, no herd test (no relaxed-memory candidate).

## Scope

ruoyi-vue-pro is a Spring Boot admin platform: 8495 Java/Kotlin files at the pinned commit, in yudao-framework
(starters) and business modules (system, infra, pay, IoT, AI, report, CRM, ERP, …). I checked out every `src/main`
tree (7562 files) and ran the survey grep of `GUIDE-RUN3.md` §2: 311 files match. The files with the most matches are
false hits: `Condition` and `notify` in the payment notification, notify-template and IoT rule-condition code
(`PayTransferServiceImpl`, `PayNotifyServiceImpl`, `IotTimerConditionEvaluator`, …). Most real hits are Spring beans
with a `ConcurrentHashMap` cache, `@Async`/executor plumbing, or thread-confined context (`TransmittableThreadLocal`).
Coordination with locks, CAS or flags of their own lives in the WebSocket/SSE starter, the IoT gateway (Vert.x) and the
AI streaming runtime; idempotency, rate limiting and distributed locks use Redis/Redisson.

Tested, at the class level (`GUIDE-RUN3.md` §2.4), with fakes and no Spring context:

- `cn.iocoder.yudao.framework.websocket.core.session.WebSocketSessionManagerImpl`: the registry of open WebSocket
  connections (by id, and user type → user id → list), used by every WebSocket sender. Check-then-act on concurrent
  maps (category c). Fake: `FakeWebSocketSession` (an id and the attributes map in which the handshake stores the login
  user).
- `cn.iocoder.yudao.framework.sse.core.session.SseEmitterSessionManager`: the SSE connection index. Changes under one
  lock, lock-free queries, a `volatile` shutdown flag checked before and after registration, and replacement of the
  connection with the same client id (categories b, c, d: the comments of `register` promise "不会残留" and
  "回滚注册，避免残留", SseEmitterSessionManager.java:71, 91).
- `cn.iocoder.yudao.framework.sse.core.session.SseConnection`: one SSE stream, with a send lock taken by a timed
  `tryLock`, a CAS-ed `closed` flag, and the promise that no event follows the close event (categories a, b, d).

The SSE emitters are real Spring `SseEmitter`s, initialised with a recording handler (`tests/SseRecordingSupport.kt`,
in Spring's package because `ResponseBodyEmitter.Handler` is package-private) instead of an HTTP response.

Left out (details in the inventory): the IoT gateway's connection managers, schedulers and queues need Vert.x
contexts, sockets and timers; `IotRhinoScriptExecutor` needs Rhino and real pool threads; the AI streaming runtime is
bound to Spring AI, the database and SSE; idempotency and rate limiting are Redis operations; the client factories
(SMS, pay, file) need the vendor SDKs to build a client.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `cn.iocoder.yudao.framework.websocket.core.session.WebSocketSessionManagerImpl` | registry | two `ConcurrentHashMap`s and a `CopyOnWriteArrayList` per user; `get`/`putIfAbsent` on add, `isEmpty` then `remove(key, value)` on remove | `tests/FindingWebSocketSessionLostTest.kt` |
| `cn.iocoder.yudao.framework.sse.core.session.SseEmitterSessionManager` | registry | index changes under `synchronized (indexLock)`; lock-free queries on `ConcurrentHashMap` + `CopyOnWriteArraySet`; `volatile` shutdown flag checked before and after registration | `tests/SseTests.kt` (`SseSessionManagerTest`, `SseSessionManagerLeakTest`) |
| `cn.iocoder.yudao.framework.sse.core.session.SseConnection` | state machine | `ReentrantLock` send lock with timed `tryLock`; CAS on an `AtomicBoolean` closed flag; `AtomicInteger` failure counter; `synchronized` `SseEmitter` | `tests/SseTests.kt` (`SseConnectionCloseTest`, `SseConnectionTest`) |
| `cn.iocoder.yudao.framework.websocket.core.session.WebSocketSessionHandlerDecorator` | other | calls the manager on connect/close; `closeReplacedSessions` looks old sessions up in the manager, then removes them | no: no state of its own; modelled as the caller in F1 |
| `cn.iocoder.yudao.framework.sse.core.scheduler.SseHeartbeatScheduler` | scheduler | `synchronized` start/stop, `volatile` running flag, single-thread `ScheduledExecutorService` | no: lifecycle only; the heartbeats run on a real executor thread |
| `cn.iocoder.yudao.module.ai1.service.session.runtime.AiSessionStreamRuntime` (and `RunContext`) | registry, state machine | `ConcurrentHashMap` of run contexts, `synchronized (runContexts)`, `synchronized` methods of `RunContext`, `volatile` running flag, executors | no: 1524 lines bound to Spring AI streaming, the database and SSE; `RunContext`'s state is behind `synchronized` methods |
| `cn.iocoder.yudao.module.ai1.service.session.runtime.AiSessionMessagePartBuffer` | buffer | every public method `synchronized` | no: one monitor around all state, nothing beyond mutual exclusion |
| `cn.iocoder.yudao.module.iot.core.script.rhino.IotRhinoScriptExecutor` | other (script executor with watchdog) | `ThreadPoolExecutor` + `ScheduledThreadPoolExecutor` timer, `ConcurrentHashMap` of running tasks, `ThreadLocal` runtimes, `volatile` counters | no: needs Rhino and real pool threads (timeouts act on worker threads) |
| `cn.iocoder.yudao.module.iot.gateway.protocol.modbus.common.manager.IotModbusTx` | future | `AtomicBoolean` done (CAS once) with Vert.x timers | no: needs a Vert.x context; completion is one CAS |
| `cn.iocoder.yudao.module.iot.gateway.util.IotWorkerTaskQueue` | queue | serial task queue on a Vert.x `Context` | no: needs Vert.x |
| `cn.iocoder.yudao.module.iot.gateway.protocol.modbus.tcpclient.manager.IotModbusTcpClientConnectionManager.ModbusConnection` | other (connection) | `volatile` retired flag, `AtomicInteger` raw-request counter, Redisson `RLock`, `ConcurrentHashMap` | no: needs Redisson and a j2mod TCP connection |
| `cn.iocoder.yudao.module.iot.gateway.protocol.modbus.tcpserver.manager.IotModbusTcpServerPendingRequestManager` | registry | `ConcurrentHashMap` of `ConcurrentLinkedDeque` per device (`computeIfAbsent`) | no: delegates to JDK concurrent collections; Vert.x |
| `cn.iocoder.yudao.module.iot.gateway.protocol.modbus.common.manager.AbstractIotModbusPollScheduler` | scheduler | `ConcurrentHashMap`s and a `ConcurrentLinkedQueue` per device, Vert.x timers | no: driven by Vert.x timers |
| `cn.iocoder.yudao.module.iot.gateway.protocol.tcp.manager.IotTcpConnectionManager` (and the MQTT and WebSocket managers) | registry | two `ConcurrentHashMap`s; `synchronized` register; unregister with `remove(deviceId, socket)` | no: needs Vert.x sockets; read for the TCP manager: the register is atomic and the unregister keeps a newer socket, no race found |
| `cn.iocoder.yudao.module.iot.gateway.protocol.udp.manager.IotUdpSessionManager` | registry | `synchronized` register | no: needs Vert.x UDP |
| `cn.iocoder.yudao.module.iot.gateway.protocol.AbstractIotProtocolDownstreamSubscriber` | queue | per-device command queues under `synchronized (deviceCommandQueues)`, Vert.x `executeBlocking` | no: needs Vert.x |
| `cn.iocoder.yudao.module.iot.gateway.service.device.spool.IotDeviceMessageSpoolServiceImpl` | buffer | `volatile` spooling flag, `synchronized (lock)`, drain on a scheduled executor | no: SQLite store and a real executor |
| `cn.iocoder.yudao.module.iot.gateway.service.device.message.spool.IotDeviceMessageSpoolStore` | other (store) | `synchronized` JDBC methods | no: SQLite |
| `cn.iocoder.yudao.module.iot.core.messagebus.core.local.IotLocalMessageBus` | event bus | `ConcurrentHashMap.computeIfAbsent` + `CopyOnWriteArrayList`, Spring events | no: delegates to JDK concurrent collections and Spring |
| `cn.iocoder.yudao.module.system.framework.sms.core.client.impl.SmsClientFactoryImpl`, `cn.iocoder.yudao.module.pay.framework.pay.core.client.impl.PayClientFactoryImpl`, `cn.iocoder.yudao.module.infra.framework.file.core.client.FileClientFactoryImpl` | cache | `get`, then create and `put` on a `ConcurrentHashMap` (check-then-act) | no: building a client needs the vendor SDKs; the race creates a duplicate client |
| `cn.iocoder.yudao.module.report.framework.ureport2.core.cache.UReport2ReportDefinitionCache` | cache | `ConcurrentHashMap` of versioned definitions, `ThreadLocal` pending versions | no: needs UReport2 types; entries are replaced whole |
| `cn.iocoder.yudao.module.ai1.service.knowledge.index.elasticsearch.AiKnowledgeKeywordIndexer` | lock, lazy init | per-knowledge `ReentrantLock` in a `ConcurrentHashMap` (`computeIfAbsent`); double-checked locking on a `volatile` client | no: needs Elasticsearch; the double-checked locking uses a `volatile` field |
| `cn.iocoder.yudao.module.system.service.member.MemberServiceImpl` | lazy init | `volatile` field, lazy lookup of the member API bean by reflection | no: Spring context lookup; a double lookup is harmless |
| `cn.iocoder.yudao.framework.mybatis.core.type.EncryptTypeHandler` | lazy init | plain static field `aes`, `null` check and store without synchronization (lines 67-76) | no: needs hutool-crypto (JCE) and a Spring environment (`SpringUtil.getProperty`); see Notes |
| `cn.iocoder.yudao.framework.datapermission.core.aop.DataPermissionAnnotationInterceptor` | cache | `ConcurrentHashMap` `get`, then `put` | no: idempotent cache of annotation lookups |
| `cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder`, `cn.iocoder.yudao.framework.tenant.core.job.TenantJobAspect` | other (context) | `TransmittableThreadLocal`; per-tenant results in a `ConcurrentHashMap` | no: thread-confined state |
| `cn.iocoder.yudao.framework.idempotent.core.aop.IdempotentAspect`, `cn.iocoder.yudao.framework.ratelimiter.core.redis.RateLimiterRedisDAO` | rate limiter | Redis `setIfAbsent`; Redisson `RRateLimiter` | no: needs Redis |
| `cn.iocoder.yudao.module.report.framework.ajreport.core.datasource.jdbc.AjJdbcManager` | pool | `ConcurrentHashMap` of pool holders, `AtomicReference` failure, bounded executor | no: JDBC data sources |
| `cn.iocoder.yudao.module.ai1.tool.method.PersonServiceImpl` | id generator | `AtomicInteger` + `ConcurrentHashMap` | no: demo data for AI tool calls; atomic increment |

## Results
Custom scenarios only (one per class), no minimization, loop bounds raised to 300
(`loopBound = 300; loopIterationsBeforeThreadSwitch = 300`). 5000 invocations, except `SseSessionManagerLeakTest` and
`SseConnectionCloseTest` (1000; see Notes). Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if
`jmm` fails, then `classic` if `sc` fails.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingWebSocketSessionLostTest | cn.iocoder.yudao.framework.websocket.core.session.WebSocketSessionManagerImpl | init add(s0); add(s1) ‖ remove(s0); post state() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| SseSessionManagerTest | cn.iocoder.yudao.framework.sse.core.session.SseEmitterSessionManager | init register(A); register(B) ‖ shutdown(); post state() (close reasons) | FAIL | FAIL | FAIL | BY-DESIGN (F2) |
| SseSessionManagerLeakTest | cn.iocoder.yudao.framework.sse.core.session.SseEmitterSessionManager | init connect(A); connect(B) ‖ shutdown(); post check() (no connection left, both streams completed) | TIMEOUT (1000 invocations); PASS with 200 (`classicShort`, not exhausted) | FAIL ("hung": the checker's own slowness, L1) | FAIL ("hung", L1) | TOOL-GAP (limitation L1; no finding) |
| SseConnectionCloseTest | cn.iocoder.yudao.framework.sse.core.session.SseConnection | init connect(A); send(A) ‖ clientClose(A); post check() (no event after the close event), send timeout 0 | not run | not run | PASS (exhausted, 15 executions, 112 s) | NO-FINDING |
| SseConnectionTest | cn.iocoder.yudao.framework.sse.core.session.SseConnection | init register(A); send(A) ‖ clientClose(A); post state(), send timeout 1000 ms | TIMEOUT | FAIL | FAIL | WRONG-TEST |

- `SseSessionManagerTest` records the close events each stream received. Sequentially either `register(B)` is true,
  A gets `close(REPLACED)` and B gets `close(SHUTDOWN)`, or `register(B)` is false, A gets `close(SHUTDOWN)` and B
  nothing. All three checkers report `register(B): false` with A's close reason `REPLACED` (F2).
- `SseSessionManagerLeakTest` checks what the class promises, without the close reasons. It adds the controller's
  handling of a refused connection (SseController.java:105-110). Expected `n=0 u=0 A=closed B=closed`. No checker
  found a violation, but only `classicShort` finished, with 200 interleavings and no exhaustion (L1). The first run
  with 5000 invocations ended the same way (`out/logs-first/`).
- `SseConnectionCloseTest` uses a send timeout of 0 ms, so a contended `tryLock` (SseConnection.java:189) gives up at
  once, as the documented timeout path does. It checks that no event follows the close event or the completion, and
  that A leaves the index. `jmm` explored every execution (15 in all, in 112 s) and found no violation.
- `SseConnectionTest` is the first version of the same scenario. Its sequential specification expected the close event
  in every run. But `closeWithLastEvent` documents that a close whose lock wait times out ends the emitter without
  the close event (SseConnection.java:152-157). `sc` and `jmm` found exactly that run
  (`send(0): SUCCESS`, `A=[msg complete]`). `classic` timed out (L2).

## Findings
### F1. A user's new WebSocket connection is lost from the user index when it opens while the user's last connection closes — BUG-SC
- Test: `tests/FindingWebSocketSessionLostTest.kt`; logs: `out/logs/FindingWebSocketSessionLostTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):
  ```
  | add(0): void              |                 |
  | add(1): void              | remove(0): void |
  | state(): user=[] ids=[s1] |                 |
  ```
  `state()` lists the sessions in `getSessionList(2, 3L)` (the user's list) and those found by `getSession(id)`.
  Sequentially, in either order, it is `user=[s1] ids=[s1]`.
- Explanation. `removeSession` removes the session from the user's `CopyOnWriteArrayList` (WebSocketSessionManagerImpl.java:83),
  checks the list is empty (line 84), and then removes it from the per-user `ConcurrentHashMap` with
  `remove(user.getId(), sessions)` (line 85). `addSession` gets the same list from the map (line 56) and appends to it
  (line 63). The classic trace: thread 2 removes `s0`, finds the list empty and enters `remove(3, list)`. Thread 1's
  `addSession(s1)` reads the map without a lock, gets the same list and appends `s1`. Thread 2 then unlinks the list,
  which now holds `s1` (`out/logs/FindingWebSocketSessionLostTest.classic.log`, lines 31-70). The empty check is stale
  by the time of the removal. Plain interleaving: no relaxed memory involved.
- Effect: every sender finds a user's connections through this map. `AbstractWebSocketMessageSender` calls
  `getSessionList(userType, userId)` (line 135) and `getSessionList(userType)` (line 139). So `s1` stays open and
  is found by id, but it gets no message for its user or user type until it reconnects. Nothing repairs it: a later
  `addSession` creates a new list, and `removeSession(s1)` finds no list.
  `WebSocketSessionHandlerDecorator` calls `addSession` on connect (line 56) and `removeSession` on close (line 61),
  on the threads that handle the two connections. Its replacement of the connection with the same client id
  (`closeReplacedSessions`, lines 72-90) does not help: it finds the old connection through the same list (line 78),
  which `removeSession` may already have emptied. The window is short (lines 84-85 against lines 56-63). It opens
  whenever a user's last connection closes as a new one opens, e.g. a page reload or a reconnect after a network drop.
- Contract: the interface says "添加 Session" / "移除 Session" / "获得指定用户编号的 Session 列表"
  (WebSocketSessionManager.java:15, 22, 45-51). The implementation uses concurrent collections throughout. The comment
  at line 80 ("重复移除时，可能已经被移除，保证幂等": a repeated removal may find it already removed; keep it
  idempotent) shows that concurrent and repeated calls were considered. The class is one Spring bean shared by all
  connection threads.
- Hardware: not applicable (an interleaving).
- Upstream: not found. GitHub issue search (`WebSocketSessionManager`, `removeSession`; a third query hit the rate
  limit) and Gitee issue search of `zhijiantianya/ruoyi-vue-pro` (`WebSocketSessionManager`, `removeSession`,
  `websocket`) returned nothing related. The file on `master` is identical to the pinned commit. Its last change is
  da4b1b4c57 (2026-11-22, "feat(websocket): 同步 SSE 推送能力到 JDK8"); 08ff391f78 (2023-12-29) fixed an earlier
  removal bug ("Websocket 断开时，未删除会话缓存 bug").
- Confidence: high. All three checkers find it, and the classic trace is an interleaving that the source lines
  explain. A fix would do the empty check and the removal atomically, e.g. `userSessionsMap.computeIfPresent` for the
  removal and `compute` for the add (not tried).

### F2. A connection refused during shutdown still closes the old connection of the same client with reason REPLACED — BY-DESIGN
- Test: `tests/SseTests.kt` (`SseSessionManagerTest`); logs: `out/logs/SseSessionManagerTest.{classic,sc,jmm}.log`.
- Scenario and results (`classic`; `sc` and `jmm` the same, except that B also received `close(SHUTDOWN) complete`):
  ```
  | register(0): true                              |                  |
  | register(1): false                             | shutdown(): void |
  | state(): n=0 A=[close(REPLACED) complete] B=[] |                  |
  ```
- Explanation. `register(B)` finds A, the connection with the same client id, removes it from the index and puts B
  (SseEmitterSessionManager.java:73-86). Outside the lock it closes A with `REPLACED` (line 89). It then sees the
  shutdown flag and rolls B back (lines 91-95: "注册期间已停机，回滚注册，避免残留"). A's client is told that its
  connection was replaced (`REPLACED`, `reconnect = false`: SseCloseReasonEnum.java:15). But the replacing connection
  was refused, and `SHUTDOWN` (`reconnect = true`, line 17) would have been the right reason. In the `sc`/`jmm` run,
  `shutdown()` also closed B before the rollback.
- Why by design: the index is left clean in every run, and no client sees the wrong reason. B is refused with HTTP 503
  (SseController.java:105-110). Events written to B's emitter before the response is returned are buffered and never
  sent (comment at line 94). A belongs to the same client (same client id), which has already given A up when it opens
  B. In the reference front end (yudao-ui-admin-vue3, `src/views/infra/sse/index.vue`), `handleClose` (lines 318-324)
  and `onerror` (lines 386-399) close the old `EventSource` before they open a new one. The front end handles the 503
  through its reconnect path.
- Contract: the code comments promise a clean index ("避免残留"), which holds. The close reasons are documented per
  value (SseCloseReasonEnum.java:15-18), with no promise about this race.
- Hardware: not applicable.
- Upstream: not reported (new code, added in da4b1b4c57 on 2026-11-22).
- Confidence: high that it happens; low impact.

## Tool gaps and limitations met
- **L1. The SSE manager scenario is too slow for every checker.** `SseSessionManagerLeakTest` runs Spring's
  `SseEmitter` (event building, `MediaType`, `synchronized` sends), a `ConcurrentHashMap` snapshot and hutool string
  code in each operation. `sc` and `jmm` report "The execution has hung" with thread 1 finished and thread 2 still
  progressing: inside the checker's `SequentialConsistencyChecker`/`CoherenceOrder` computation (first run,
  `out/logs-first/SseSessionManagerLeakTest.sc.log`), and in `ConcurrentHashMap.replaceNode` /
  `ResponseBodyEmitter.complete` (second run). The 30 s invocation timeout (`LincheckSettings.invocationTimeoutMs`
  default) is exceeded; it is not a library hang. `classic` did not finish 1000 invocations in 120 s (about 300 ms
  per invocation in the 200-invocation run). Effect: no complete exploration of the shutdown/registration race; the
  partial `classic` sweep and the reasoning in Notes are the only evidence of the no-leak promise.
- **L2. Timed `tryLock(1000 ms)` under `classic`**: `SseConnectionTest` (contended send lock, 1000 ms timeout) timed out
  under `classic` after 120 s without a report. With a 0 ms timeout (`SseConnectionCloseTest`) the contended path ends
  at once; that class's `classic` run was not needed (`jmm` passed). Suspected real-time waiting of the timed park
  under `classic`, not verified with a reduced reproducer.
- **L3.** Every SSE run prints `[WARN] Failed to get object field offset for field arg$1` / `arg$2`. These are the
  captured fields of the hidden lambda class `reason -> close(connection, reason)` (SseEmitterSessionManager.java:70).
  Accesses to them may not be tracked. They are written once before the lambda is published, so the tests do not
  depend on them.

## Notes
- The WebSocket test was first written as `WebSocketSessionManagerTest` with an older `state()` format; it found the
  same failure under all three checkers and was renamed to `FindingWebSocketSessionLostTest` (logs of the first name:
  `out/logs-first/WebSocketSessionManagerTest.*.log`).
- `SseSessionManagerLeakTest` first ran with 5000 invocations (logs in `out/logs-first/`): `classic` and `jmm` timed
  out, `sc` reported the same checker-side hang. The second run used 1000 invocations, and a `classicShort` method
  with 200 invocations was run with `hunt-run`.
- Why I believe the no-leak promise holds (not shown by a complete exploration, L1). `register` writes B into the
  `ConcurrentHashMap` under the lock and reads the `volatile` flag afterwards (line 92). `shutdown` writes the flag
  (line 216) and then copies `connections.values()` (line 217). This is the Dekker pattern on volatile/CAS accesses.
  Either `register` sees the flag and removes B itself, or `shutdown`'s copy contains B and closes it. A is removed
  by `register` under the lock and closed by whoever wins `markClosed`.
- `SseConnectionCloseTest`'s `jmm` pass explored 15 executions, a small number. They cover the distinct paths of
  `send` against `close`: send first; close first; close's `tryLock` failing while send holds the lock; send's
  `tryLock` failing (SKIPPED); send's re-check after the lock (line 136).
- `EncryptTypeHandler.getEncryptor()` (lines 67-76) publishes a hutool `AES` object through a plain static field with
  an unsynchronized `null` check: the unsafe-publication pattern that earlier runs reported as JMM findings. I did not
  test it: it needs hutool-crypto with JCE and a Spring environment, and JCE initialisation would run inside the
  analysed executions. I did not check whether `AES`'s fields are final.
- `upstream/` (sparse clone) was deleted at the end; `upstream-files.txt` lists the repository's Java/Kotlin files at
  the pinned commit.
