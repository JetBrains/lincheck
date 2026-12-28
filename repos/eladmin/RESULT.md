# elunez/eladmin — github:elunez/eladmin@248ebd3268631727e2fccf8aacf66b7bf03e462e (eladmin-common, eladmin-system)

Not published as a library: the upstream sources at the pinned commit, which was also the head of `master` when the
sparse clone was made (`git rev-parse HEAD` of the clone; commit date 2026-12-12). JDK 17. The upstream files are
compiled from `java-src/` with `hunt-javac` against the versions eladmin's `pom.xml` selects (Spring Boot 2.7.18,
Spring Framework 5.3.39 by the `spring-framework.version` override, Spring Data Redis 2.7.18, Spring Security 5.7.11,
jjwt 0.11.5, hutool-all 5.8.35, fastjson2 2.0.66, Guava 33.8.0-jre, Lombok 1.18.30 (annotations only), SLF4J 1.7.36,
`javax.websocket-api` 1.1, `javax.servlet-api` 4.0.1). Coursier resolved spring-tx, spring-oxm and
spring-context-support at 5.3.31 (transitive, not on the tested paths). `coordinates.txt`, `fetch-commands.txt`.

Budget: 11 `hunt-*` calls of 18: 1 fetch, 1 `hunt-javac`, 3 compiles, 4 `hunt-run-class`, 2 `hunt-run` (`classic`).
No jcstress, no herd (no relaxed-memory candidate). The machine's load average was 19–25 on 8 CPUs during all runs.

## Scope
eladmin is a Spring Boot 2.7 administration backend (JPA, Spring Security with JWT, Redis, Quartz, WebSocket push);
the Vue front end `eladmin-web/` is JavaScript and out of scope. The repository has 342 Java files
(`upstream-files.txt`): eladmin-common 83, eladmin-system 167, eladmin-modules 81 (gen, quartz, tools),
eladmin-server 11, of which a handful are tests.

Survey (`GUIDE-RUN3.md` §2.1 grep over the production sources): 12 files match. Real hits: `WebSocketServer`
(4), `SpringBeanHolder` (4), `MonitorServiceImpl` (7), `ColUtil` (2), `StringUtils` (1). The other seven are words
in names (`notify` of Alipay's notify URL in `AliPayController`, `AliPayServiceImpl`, `AlipayConfig`,
`AlipayConfigForm`; `@ConditionalOn…` imports in `RedissonConfiguration` and `RemoveDruidAdConfig`;
`getMethodsCondition()` in `AnonTagUtils`). A second grep for `ThreadLocal|Executor|ThreadPool|@Async|new Thread|
Timer|Lock|tryLock|RateLimit|Limit|@Scheduled` and for mutable static or non-final fields of Spring singletons found
only configuration properties set at start-up, two thread-locals, the `@Async` pool configuration, JPA pessimistic
locks and the `@Limit` aspect.

So almost all state that request threads share lives outside the JVM: Redis holds the online sessions, captchas,
email codes, login-failure counters and locks, the user and permission caches (with a revision counter), the
configuration cache, the rate-limit counters, the WebSocket tickets and the Quartz sub-job results; MySQL holds the
rest; Quartz runs the jobs. The coordination in JVM memory is:

1. **`vip.eladmin.common.websocket.WebSocketServer`** — the registry of authenticated WebSocket connections, a static
   `CopyOnWriteArraySet` (line 49) used by every push (`SysNoticeServiceImpl` lines 584, 586) and by every forced
   logout. A connection consumes its one-time ticket, joins the set and then checks its login session again
   (`onOpen`, lines 75-87; the comment at line 85 says why: "会话可能在凭据校验与加入在线集合之间被撤销" — the session may be
   revoked between the ticket check and joining the set). A forced logout deletes the session in Redis and then
   closes every connection of the set that belongs to the session (`OnlineUserService.kickOutSessions` lines 141-142,
   `logout` lines 121-122, `kickOutForUsername` lines 177-178; `WebSocketServer.closeSession`, lines 173-179). "Write
   mine, then read yours" on both sides (category (c) of `GUIDE-RUN3.md` §2.3), plus plain fields (`session`, `sid`,
   `userId`, `sessionId`, `webSocketAuthApi`) published to other threads through the set. This is the
   online-user registry of the brief, and the only coordination protocol eladmin builds itself.
2. **`vip.eladmin.common.utils.SpringBeanHolder`** — the static holder of the Spring context, with a registry of
   "context ready" callbacks: `addCallBacks` (lines 99-116) checks the static flag `addCallback` and parks the
   callback in the static `CALL_BACKS` list, or runs it at once; `setApplicationContext` (lines 145-163) takes the
   parked callbacks, clears the flag under the same `synchronized (SpringBeanHolder.class)` and runs them after the
   lock. Check-then-act under a lock.
3. `MonitorServiceImpl`, `ColUtil`, `StringUtils.ipSearcher`: textbook lazy initialisation and a TTL snapshot cache
   (inventory).

Both 1 and 2 were tested at the class level (`GUIDE-RUN3.md` §2.4), with fakes for Redis, the WebSocket session and
the Spring context (`tests/Support.kt`):

- `FakeRedis`: a key space whose methods are `synchronized`, as Redis runs one command or Lua script at a time.
  `FakeRedisTemplate` (`hasKey`, `delete`) and `FakeStringRedisTemplate` (`execute` of the `TAKE_TICKET` script:
  GET and DEL in one step, `WebSocketTicketService.java:27-30`) put Spring Data's templates on it.
- `FakeWsSession`: `javax.websocket.Session` with the handshake's `ticket` parameter, `isOpen` and `close`, its state
  volatile like Tomcat's `WsSession.state`; every other method throws.
- `OneBeanContext`: an `ApplicationContext` whose `getBean(Class)` returns one bean (all that
  `SpringBeanHolder.getBean` calls, line 54).

**`WebSocketKickTest`** runs the real chain — `WebSocketServer`, `WebSocketTicketService` (`consumeTicket`,
`isSessionActive`), `RedisUtils` (`hasKey`, `del`), `TokenProvider.sessionKey`, `SpringBeanHolder.getBean` — on the
fake Redis. Operations: `open(i)` (the container calls `onOpen` for connection `i` of two browser tabs of one login
session, each with its own ticket; returns whether the connection is open when `onOpen` returns), `kick()`
(`OnlineUserService.kickOutSessions` for that session: `redisUtils.del(tokenProvider.sessionKey(id))`, then
`WebSocketServer.closeSession(id)`), and `openConnections()` in the post part (open connections; then `onClose` of
both endpoints empties the static set). It was too heavy for every checker (Results, G1, G2). **`WebSocketKickLightTest`**
keeps `WebSocketServer` and `SpringBeanHolder` and replaces the ticket service, `RedisUtils` and `TokenProvider` with
`FakeTicketService`, which does what `WebSocketTicketService.consumeTicket`/`isSessionActive` do (lines 54-72) in the
same order — take the ticket atomically, check the channel, check that the session key exists — without the format
checks (regular expressions) and Redis key prefixes. Scenarios: `open(0) ‖ kick()`, `open(0), open(1) ‖ kick()`
(sequentially, in any order, the kicked session keeps no open connection: `openConnections() = 0`), and
`open(0) ‖ open(1)` without a kick (`= 2`). Both tests start with a sequential check of the wiring in the companion
object (a valid ticket opens, `kick()` closes, a ticket of a kicked session does not open), so a broken fake cannot
make every scenario pass vacuously.

**`SpringBeanHolderCallbackTest`**: `register(i)` (`addCallBacks` with callback `i`, which counts its runs),
`inject()` (`setApplicationContext`), `runs()`; two custom scenarios (`register(0)` before, `register(1) ‖ inject()`;
`register(0), register(1) ‖ inject()`; sequentially `runs() = "1,1"`) and 8 random scenarios. The holder is static:
the test constructor calls `destroy()` (line 140), which resets it. Contract (Javadoc, lines 94-98): "注册 Spring
容器就绪后的回调；若容器已完成初始化则立即执行" (register a callback for when the Spring container is ready; if it has already
been initialised, run it at once). `addCallBacks` has no caller in eladmin's production code; the holder's
`getBean` is used by `WebSocketServer`, `ExecutionJob` and `StringUtils`.

Left out (inventory): every Redis- or database-backed check-then-act (races between Redis commands, which also run
across application instances, not races in JVM memory; two are described in Notes), Quartz, the thread pools,
`MonitorServiceImpl` (the cached call runs oshi's probes of the real OS), and the two textbook lazy initialisations.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `vip.eladmin.common.websocket.WebSocketServer` | registry | static `CopyOnWriteArraySet` of endpoints; plain fields written before `add`; add-then-check in `onOpen` against delete-then-scan in `closeSession`; `synchronized (session)` around send and close | `tests/WebSocketKickLightTest.kt`; `tests/WebSocketKickTest.kt` (too slow, G1/G2) |
| `vip.eladmin.system.auth.service.WebSocketTicketService` | other (one-time ticket) | Redis Lua script GET + DEL (atomic, lines 27-30), then session-key check | in `tests/WebSocketKickTest.kt` (real class); replaced by `FakeTicketService` in the light test |
| `vip.eladmin.system.auth.service.OnlineUserService` | registry (online sessions) | Redis keys `online_session:v2:…`; `SCAN`/`DEL`, then `WebSocketServer.closeSession` | its in-JVM half is the `kick()` operation of both WebSocket tests; the rest no: state in Redis |
| `vip.eladmin.common.utils.SpringBeanHolder` | registry (callbacks), lazy init (static context) | `volatile` static context; static `ArrayList` + flag under `synchronized (SpringBeanHolder.class)`; parked callbacks run outside the lock | `tests/SpringBeanHolderCallbackTest.kt` |
| `vip.eladmin.service.impl.MonitorServiceImpl` | cache (TTL snapshot) | `volatile` snapshot and time stamp, double-checked `synchronized (sampleLock / redisSampleLock)`, `System.currentTimeMillis`, TTL 1.5 s (lines 71, 103-144) | no: the cached call collects oshi probes of the real OS (`/proc`, JNA) and Redis `INFO`; monitoring data, fresh only within the TTL by design; textbook volatile DCL |
| `vip.eladmin.gen.utils.ColUtil` | lazy init | static `volatile Properties` + double-checked `synchronized (ColUtil.class)`, loads a class-path resource (lines 35, 54-75) | no: textbook volatile DCL, static, resource I/O |
| `vip.eladmin.common.utils.StringUtils` (`ipSearcher`) | lazy init | `static synchronized` getter of a Spring bean (lines 44-55) | no: fully synchronized |
| `vip.eladmin.system.auth.service.LoginSecurityService` | rate limiter (login lockout) | Redis `INCR`, `EXPIRE`, then `SET` lock / `DEL` counter (lines 70-88); checked by `AuthController` before the password check | no: state in Redis; TOCTOU described in Notes |
| `vip.eladmin.common.aspect.LimitAspect` | rate limiter | one Redis Lua script: GET, INCR, EXPIRE (lines 85, 97-107) | no: atomic in Redis, nothing in JVM memory |
| `vip.eladmin.controller.AuthController` (captcha, lines 107-109) | other (single-use code) | Redis GET, then DEL | no: Redis; described in Notes |
| `vip.eladmin.system.service.impl.VerifyServiceImpl` | other (single-use email code) | Redis GET, compare, DEL (`validated`, lines 72-78); GET then SET (`sendEmail`, lines 56-60) | no: Redis; described in Notes |
| `vip.eladmin.system.auth.service.UserCacheManager` | cache | Redis values guarded by an authorization revision counter (`INCR`, lines 89-106) | no: Redis |
| `vip.eladmin.system.service.impl.SysConfigServiceImpl` | cache | Redis cache-aside over MySQL with a null marker (lines 103-113) | no: Redis + database |
| `vip.eladmin.system.auth.token.TokenProvider` (`checkRenewal`) | other (session renewal) | Redis TTL read, then `EXPIRE` (lines 130-135) | no: Redis; an `EXPIRE` of a deleted key is a no-op |
| `vip.eladmin.quartz.service.impl.QuartzJobServiceImpl` (`executionSubJob`), `vip.eladmin.quartz.utils.ExecutionJob` | scheduler | Quartz; sub-job result in Redis, polled with `Thread.sleep(5000)` up to 12 times | no: Quartz scheduler, Redis, 5-second sleeps |
| `vip.eladmin.common.config.AsyncExecutor` (+ `LoginLogListener`, `LogRecordListener`) | scheduler (thread pools) | Spring `ThreadPoolTaskExecutor` configuration, `@Async` event handlers | no: configuration of JDK/Spring pools only |
| `vip.eladmin.quartz.task.QuartzTaskRegistry` | registry | two `HashMap`s filled in the constructor, final fields, read-only afterwards | no: immutable after construction |
| `vip.eladmin.common.model.DataScopeContextHolder`, `FileUtil.DF` | other (thread-local) | `ThreadLocal` (DataScopeContextHolder.java:26, FileUtil.java:73) | no: per-thread state |
| `vip.eladmin.tools.repository.AliPayRepository`, `EmailRepository` | lock | JPA `@Lock(PESSIMISTIC_WRITE)` (line 32 of both) | no: database row lock |

## Results
`hunt-run-class` runs `jmm`, then `sc` if `jmm` did not pass, then `classic` if `sc` did not pass; the `classic` runs
of the light test and of `SpringBeanHolderCallbackTest` are separate `hunt-run` calls. Checker timeout 120 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| WebSocketKickTest, v1 (`out/logs/v1/`) | vip.eladmin.common.websocket.WebSocketServer with WebSocketTicketService, RedisUtils, TokenProvider | `open(0) ‖ kick`; `open(0), open(1) ‖ kick`; `open(0) ‖ open(1)`; post `openConnections`; 3000 invocations each | TIMEOUT 120 s (scenario 1 unfinished) | FAIL 99 s (checker NPE at a thread start, then "hung"; G1) | FAIL 82 s ("hung" inside the checker; G2) | TOOL-GAP |
| WebSocketKickTest, v2 (`out/logs/`) | same | the two kick scenarios, 300 invocations each | TIMEOUT 120 s (scenario 1 unfinished) | FAIL 115 s (G1 again) | FAIL 109 s (G2 again) | TOOL-GAP |
| WebSocketKickLightTest | vip.eladmin.common.websocket.WebSocketServer (+ SpringBeanHolder.getBean), fake ticket service | the three scenarios of v1, up to 2000 invocations each | PASS 70 s (6000 invocations) | PASS 98 s (118 executions, fewest in one scenario 15, exhausted 3 of 3) | TIMEOUT 120 s (kick scenarios 1-2 passed; stopped in scenario 3, `open(0) ‖ open(1)`) | NO-FINDING |
| SpringBeanHolderCallbackTest | vip.eladmin.common.utils.SpringBeanHolder | `register(0\|1)`, `inject`, `runs`; 2 custom + 8 random scenarios (2 threads × 2, 1 before, 1 after) × 1000 | TIMEOUT 120 s (scenarios 1-7 passed, both custom ones included) | not run | PASS 60 s (10 scenarios, 37 executions, fewest 1, exhausted 10 of 10) | NO-FINDING |

Execution counts. The light test's `sc` pass explored every scenario to the end with 15 or more executions each. In
`SpringBeanHolderCallbackTest`'s `jmm` pass some random scenarios have a single execution: those whose parallel part
has no two conflicting operations (`runs()` against `runs()`, or one `register` against `runs()` before any
`inject`); the two custom scenarios `register ‖ inject` also passed `classic`, which explores interleavings.

Relaxed memory. `WebSocketServer`'s plain fields are written in `onOpen` before `webSocketSet.add(this)` (line 84:
the set's lock and the volatile store of its new array) and read by other threads only after they read that array
(`closeSession`, `sendInfo`, `sendToAll`, `sendToUserIds` iterate it): a volatile write–read pair orders them. The
two kick scenarios passed `jmm` (light test). `SpringBeanHolder` keeps all its state under one lock or in a volatile
field; `jmm` passed.

## Findings
None. Both protocols hold under every interleaving the checkers explored: a connection that races with a forced
logout ends closed (the session check after joining the set, line 86, and the scan after the delete, line 174, cannot
both miss each other under sequential consistency), and every registered callback runs exactly once.

## Tool gaps and limitations met
- **G1 (sc): `NullPointerException` in `ExecutionImpl.add` (`Execution.kt:198`, `threadMap[event.threadId]!!`) on a
  thread start**, reported as `[ERROR] java.lang.NullPointerException … EventStructure.addThreadStartEvent …
  EventStructureStrategy.onThreadStart`, after which the report says "The execution has hung" with both operations
  `<hung>` (the second thread never started). Seen with the full `WebSocketKickTest` in v1 and v2, scenario 1
  (`out/logs/v1/WebSocketKickTest.sc.log`, `out/logs/WebSocketKickTest.sc.log`); not with the light test, which runs
  the same `WebSocketServer`, static set and `SpringBeanHolder`. The extra code in each execution of the full test:
  two Spring Data `RedisTemplate` constructors in the test constructor, `RedisUtils`, six regular-expression matches
  (`TokenProvider.sessionKey`, `String.matches` in `consumeTicket`), string concatenations and hashing of fresh keys.
  Not reduced to a reproducer (no budget planned for it; the run-3 rules ask for one only for regressions). New as far
  as `LINCHECK-OPEN-DEFECTS.md` shows. Effect: crash.
- **G2 (jmm, classic): the full test is too slow.** Both `jmm` runs report "The execution has hung" with the active
  thread inside Lincheck's own code: v1 in class loading under `Injections.beforeWriteField` (from
  `FakeWsSession.close`), v2 in `LinkedHashMap.getOrDefault` under `Injections.lock` (from `FakeRedis.remove`); the v2
  `sc` dump shows the other thread inside `SequentialConsistencyChecker` during a monitor acquisition
  (`EventStructure.canAppendLockResponse` → `checkConsistency`). `classic` did not finish 300 invocations of one
  scenario in 120 s. The shape of L26 (lock-heavy code is slow under `sc`/`jmm`: every lock acquisition checks the
  consistency of the whole execution) and of the invocation timeout of L33; the machine's load (19–25 on 8 CPUs) adds
  to it. Effect: false hang, timeout.
- Performance: the light test's `jmm` timed out in its third scenario, and `SpringBeanHolderCallbackTest`'s `classic` in
  random scenario 8.
- `[WARN] Failed to get object field offset for field arg$1` / `arg$2` in every log (lambda capture fields, as in
  nacos); no effect seen.

## Notes
- **Changes to the copied sources** (`hunt-javac` compiles with `-proc:none`, so Lombok does not run). Hand-delombok,
  appended to one existing line so that every upstream line number stays valid: `WebSocketServer` (line 44) and
  `SpringBeanHolder` (line 35): the `@Slf4j` logger field; `WebSocketTicketService` (line 24): the
  `@RequiredArgsConstructor` constructor; `SecurityProperties` (line 31): the `@Data` getters and setters (not
  `equals`/`hashCode`/`toString`); `WebSocketAuthApi.Connection` (`@Value`, lines 17-19): `final` class, `private
  final` fields, constructor and getters (not `equals`/`hashCode`/`toString`). `TokenProvider`'s `@Slf4j` is unused and
  `BadRequestException`'s `@Getter` and `SocketMsg`'s `@Data` are not needed by the tested code, so these files are
  unmodified. **One stub**: `vip.eladmin.system.model.resp.JwtUserDto`, the parameter type of
  `TokenProvider.createToken` (never called; the real DTO pulls in the JPA model). Unmodified: `WebSocketServer`'s and
  `SpringBeanHolder`'s logic, `RedisUtils`, `TokenProvider`, `TokenAuthApi`, `BadRequestException`, `SocketMsg`,
  `MsgType`. `WebSocketTicketService`, `RedisUtils`, `TokenProvider`, `SecurityProperties`, `TokenAuthApi`,
  `BadRequestException` and the stub are used only by the full `WebSocketKickTest`.
- **Static state.** `WebSocketServer.webSocketSet` and `SpringBeanHolder`'s fields are static. The WebSocket tests
  set the holder's context and close leftover endpoints of the session in the test constructor, and empty the set in
  the post part (`onClose`); `SpringBeanHolderCallbackTest` resets the holder with `destroy()` in its constructor. The
  companion objects run the classes' initialisers outside the analysed executions.
- **Untested observations, not candidates: races between Redis commands.** (a) Single-use codes. `AuthController.login`
  reads the captcha (line 107) and deletes it (line 109) in two Redis commands, so two concurrent logins with the same
  captcha id can both read the code before either deletes it: one solved captcha admits several concurrent attempts.
  `VerifyServiceImpl.validated` does the same with the email codes (GET line 73, DEL line 77). eladmin already takes
  WebSocket tickets atomically with a Lua script, with the comment "在 Redis 中原子取出并删除凭据，避免并发握手使用同一张凭据"
  (take and delete the ticket atomically in Redis, so that concurrent handshakes cannot use the same ticket;
  WebSocketTicketService.java:27). (b) Login lockout. `AuthController.login` checks the lock (lines 122, 133) before
  the password check (line 135) and records the failure afterwards (line 136): `recordLoginFailure` increments the
  counter, sets its expiry and, at the limit, sets the lock and deletes the counter (LoginSecurityService.java:77-83).
  Wrong-password attempts that all pass the lock check before the counter reaches the limit are all verified, so a
  burst of parallel attempts gets more password checks than the "连续失败 N 次将锁定账号" (N consecutive failures lock the
  account, line 87) suggests; and a successful login's `clearLoginFailure` (lines 96-104) that falls between a failing
  attempt's increment and its `SET` of the lock leaves the account locked right after the successful login. These are
  races between Redis commands, possible across application instances too, not races in JVM memory; like vhr's
  `MailReceiver` they are outside what this run tests. Upstream: an issue search for "验证码 并发" found two unrelated
  issues (#464, #571), "websocket 踢" and "race condition" found none; further searches hit GitHub's rate limit.
- `upstream/` (the sparse clone) was deleted after the work; `upstream-files.txt` lists its Java files.
