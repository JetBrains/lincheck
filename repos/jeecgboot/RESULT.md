# jeecgboot/JeecgBoot — github:jeecgboot/JeecgBoot@909c80430912d03b9ebd090b64919a3e187cf183 (jeecg-boot-base-core, jeecg-cloud-gateway)

Not published as a library (Maven Central has only `org.jeecgframework.boot:jeecg-boot-base-core:3.0` from 2021; the
pinned commit is 3.9.6): the upstream sources at the pinned commit, which was also the head of `main` when cloned
(`git rev-parse HEAD` of the sparse clone). JDK 17. The four tested classes are compiled from `java-src/` (`hunt-javac`)
against the versions the root `pom.xml` selects: Spring Boot 4.1.0, hence Spring Framework 7.0.8, Reactor 3.8.6,
SLF4J 2.0.18, Lombok 1.18.46; Spring Cloud 2025.1.2, hence Spring Cloud Gateway 5.0.2; fastjson 2.0.66, hutool 5.8.25,
MyBatis-Plus 3.5.16, commons-io 2.21.0, commons-lang3 3.20.0 (`coordinates.txt`).

Changes to the upstream files, stubs and test resources:
- **Delombok by hand** (`hunt-javac` compiles with `-proc:none`): `DySmsLimit.java:20` and
  `MyInMemoryRouteDefinitionRepository.java:29` get, at the end of the class declaration line, the field that
  `@Slf4j` generates (`private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(<Class>.class);`).
  The annotation and its import stay; line numbers are unchanged. The other two files are byte-identical copies.
- **Stubs** (`java-src/org/jeecg/common/util/`): `oConvertUtils` keeps only `readStatic` and `isEmpty`, both copied
  from `oConvertUtils.java` (lines 936-946 and 39-53; Lombok logger replaced, `CommonConstant.STRING_NULL` inlined as
  `"null"`); `readStatic` is the only stubbed code a test runs (ProvinceCityArea's resource read). `RedisUtil` (not in the
  repository: it ships in a JeecgBoot starter artifact that is not on Maven Central) and `SpringContextUtils` exist only
  for `DySmsLimit.canSendSmsToPhone`, which no test calls; their methods throw.
- **Test resources**: `tests/resources/static/pca.json`, five areas copied from the upstream
  `jeecg-boot-base-core/src/main/resources/static/pca.json` at the commit (Beijing → Beijing → Dongcheng, Xicheng; the
  full file has 404 keys); `tests/resources/logback-test.xml` switches logging off (see Notes: `logback-classic` is on
  the classpath).

Budget: **12 `hunt-*` calls** of 18: 1 fetch, 1 `hunt-javac`, 4 compiles (one failed on a Kotlin property setter, two
recompiles for the tool-gap probe and the longer invocation timeout), 5 `hunt-run-class`, 1 `hunt-run`. No jcstress run
(no store-buffering candidate), no herd run (no relaxed-memory candidate).

## Scope
JeecgBoot is a Spring Boot low-code platform (995 Java files: system module, AI/RAG module, demo, Spring Cloud
gateway, and a vendored copy of the XXL-JOB admin). The survey grep of `GUIDE-RUN3.md` §2 over all production sources,
followed by a grep for non-final static fields and a read of every hit, found no relaxed atomics (`lazySet`,
`VarHandle`, `Unsafe`, field updaters) and no lock-free structure: category (a) is empty. Coordination is
`synchronized`, `volatile` and JDK concurrent collections, used in caches, registries, a rate limiter and lazy
initialisation. Most hits are false (`QueryCondition`, `@Conditional…`, thread pools for async I/O). The four structures
with their own logic whose concurrent use is evident and that can be built without a server were tested, at the class
level (`GUIDE-RUN3.md` §2.4), each with one custom scenario aimed at the suspected interleaving:

- `org.jeecg.config.mybatis.ThreadLocalDataHelper` (base-core) — the "本地线程变量存储工具类" (thread-local variable
  storage utility, line 9) behind `@DynamicTable`: `put` stores into one static `ConcurrentHashMap` and points the
  calling thread's `ThreadLocal` at it (lines 22, 30-35). Category (c)/(d). The operation models the two callers:
  `DynamicTableAspect.around` (lines 43-51) and the table-name handler of `MybatisPlusSaasConfig` (lines 144-157), for
  a Vue 3 client (`X-Version: v3`, `CommonConstant.VERSION_V3`) and a Vue 2 client (no header).
- `org.jeecg.common.util.DySmsLimit` (base-core) — the per-IP SMS rate limiter of `/sys/sms`
  (`LoginController.java:374`), `SysUserController.changePassword` (line 496) and `SysUserServiceImpl.userLogOff`
  (line 2325): three static `ConcurrentHashMap`s, read-decide-write in `canSendSms` (lines 77-109). Category (c).
- `org.jeecg.loader.repository.MyInMemoryRouteDefinitionRepository` (jeecg-cloud-gateway) — the gateway's dynamic
  route store, a copy of Spring Cloud Gateway's `InMemoryRouteDefinitionRepository`: `Collections.synchronizedMap` over
  a `LinkedHashMap`, copied in `getRouteDefinitions` (lines 64-67). Category (b)/(d). Operations as
  `DynamicRouteService.add/delete` (`repository.save/delete(Mono.just(…)).subscribe()`) and a route refresh.
- `org.jeecg.common.constant.ProvinceCityArea` (base-core, bean `pca`) — area code ↔ text translation with a lazily
  loaded list: double-checked locking on a `volatile` field and a `CopyOnWriteArrayList` (lines 24-26, 133-175), added
  in v3.9.5 (upstream commit a2be896f7) to make the lazy load thread-safe. Category (b)/(c).

Left out (details in the inventory): everything that needs Redis, a database, Nacos, a websocket container or thread
pools (`DataSourceCachePool`/`DynamicDBUtil`, `SysTenantServiceImpl.tenantIdGenerate`, `DySmsLimit.canSendSmsToPhone`,
`DynamicRouteLoader`, `WebSocket`, the XXL-JOB helper threads); `DictTableWhiteListHandlerImpl` (a check-then-act
refill of a static `HashMap` like F4, but it needs a MyBatis-Plus service, the Lombok-generated `JeecgBaseConfig` and
minidao); the vendored XXL-JOB route strategies (static state, wall clock, `Random`; over the budget of four).
No copy of a library tested by the earlier runs (JCTools, Agrona, Disruptor, ConcurrentLinkedHashMap) is in the
repository; the vendored XXL-JOB admin and the Spring Cloud Gateway class do not appear in `data/findings.json`.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.jeecg.config.mybatis.ThreadLocalDataHelper` | registry (thread-local store) | one static `ConcurrentHashMap` shared by all threads + `ThreadLocal` pointing at it | `tests/FindingSharedThreadLocalMapTest.kt` (F1) |
| `org.jeecg.common.util.DySmsLimit` | rate limiter | three static `ConcurrentHashMap`s, get-then-put (`canSendSms`); Redis `INCR` (`canSendSmsToPhone`) | `tests/FindingSmsLimitBypassTest.kt` (F2); `canSendSmsToPhone` no: Redis |
| `org.jeecg.loader.repository.MyInMemoryRouteDefinitionRepository` | registry (routes) | `Collections.synchronizedMap(LinkedHashMap)`, copied without the lock | `tests/FindingRouteRepositoryCopyTest.kt` (F3) |
| `org.jeecg.common.constant.ProvinceCityArea` | lazy init (cache) | double-checked locking: `volatile` field + `synchronized` + `CopyOnWriteArrayList` filled after publication | `tests/FindingAreaListInitRaceTest.kt` (F4) |
| `org.jeecg.loader.repository.DynamicRouteService` | other (route writer) | `synchronized` methods that call the repository and publish `RefreshRoutesEvent` | no: no state of its own; its calls are F3's `save`/`delete` |
| `org.jeecg.loader.DynamicRouteLoader` | other (route loader) | loads routes from Nacos or Redis, calls `DynamicRouteService` | no: needs Nacos/Redis |
| `org.jeecg.common.system.util.ResourceUtil` | lazy init | static `volatile boolean` + `synchronized`, flag written after the static `HashMap` is filled (lines 66-73) | no: a correct double-checked locking by reading; needs classpath scanning |
| `org.jeecg.common.util.UUIDGenerator` | id generator | `synchronized (UUIDGenerator.class)` short counter + wall clock + IP | no: the counter is fully synchronized |
| `org.jeecg.common.util.YouBianCodeUtil` | id generator (tree codes) | `static synchronized` pure functions | no: no shared state |
| `org.jeecg.common.system.util.JeecgDataAutorUtils` | other (data rules) | `static synchronized` methods over request attributes | no: per-request data under one global lock (contention only) |
| `org.jeecg.config.firewall.SqlInjection.impl.DictTableWhiteListHandlerImpl` | cache (SQL whitelist) | static plain `HashMap` refilled from the database when empty, cleared on change; plain static `Boolean` lazy init | no: needs a MyBatis-Plus service, the Lombok-generated `JeecgBaseConfig` and minidao |
| `org.jeecg.common.util.dynamic.db.DataSourceCachePool` / `DynamicDBUtil` | pool (data sources) | static plain `HashMap` of Druid pools, get-then-create-then-put; lazily set static `RedisTemplate` | no: needs Redis and Druid |
| `org.jeecg.common.util.CommonUtils` (`getDatabaseTypeEnum`) | lazy init | plain static field written twice (`SQL_SERVER`, then `SQL_SERVER2005`) | no: needs a `DataSource` from the Spring context |
| `org.jeecg.modules.system.service.impl.SysTenantServiceImpl` (`tenantIdGenerate`) | id generator | `synchronized (this)` around a database max-id read; the insert happens after the lock | no: needs a database |
| `org.jeecg.common.util.dynamic.db.FreemarkerParseFactory` | cache (templates) | find-then-put on FreeMarker's synchronized `StringTemplateLoader` | no: the puts are idempotent |
| `org.jeecg.config.shiro.ignore.InMemoryIgnoreAuth` | registry | static `ArrayList` filled at start-up, read per request | no: written only during start-up |
| `org.jeecg.modules.message.websocket.WebSocket` | registry (sessions) | static `ConcurrentHashMap`; `synchronized (session)` around sends | no: needs `jakarta.websocket` sessions |
| `org.jeecg.common.util.ShiroThreadPoolExecutor` | scheduler | `ThreadPoolExecutor` subclass that binds the Shiro subject | no: thread pool and Shiro |
| `com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLRU` (vendored XXL-JOB) | cache | static `ConcurrentHashMap` of access-ordered `LinkedHashMap`s mutated without a lock; plain static expiry time | no: over the budget; static state and wall clock |
| `com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLFU` (vendored XXL-JOB) | cache | static `ConcurrentHashMap` of plain `HashMap`s mutated without a lock; `Random` | no: `Random` makes executions non-deterministic |
| `com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteRound` (vendored XXL-JOB) | counter | `ConcurrentHashMap` of `AtomicInteger`, get-then-put of a new random counter | no: `Random`; round robin is approximate |
| `com.xxl.job.admin.business.scheduler.thread.JobTriggerPoolHelper` (vendored XXL-JOB) | counter (statistics) | `volatile` minute + `ConcurrentHashMap` of `AtomicInteger` | no: thread pools; statistics that only pick the slow pool |
| `com.xxl.job.admin.business.scheduler.thread.JobScheduleHelper` (vendored XXL-JOB) | scheduler | `volatile` stop flags, `ConcurrentHashMap` time ring, two own threads | no: own threads and a database |
| `com.xxl.job.admin.business.scheduler.config.XxlJobAdminBootstrap` (`getExecutorBiz`) | cache | `ConcurrentHashMap` get-then-put of HTTP clients | no: a duplicate client is harmless |

## Results
Every test is one custom scenario (no random scenarios), 2000 invocations, loop bounds raised to 300
(`loopBound`, `loopIterationsBeforeThreadSwitch`), checker timeout 120 s. Each row is one `hunt-run-class` call
(`jmm`, then `sc` because `jmm` did not pass, then `classic` because `sc` did not pass) unless said otherwise.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingSharedThreadLocalMapTest | org.jeecg.config.mybatis.ThreadLocalDataHelper | request(vue3) ‖ request(vue2); post request(vue3) | FAIL (7 s) | FAIL (27 s) | FAIL (32 s) | BUG-SC (F1) |
| FindingSmsLimitBypassTest | org.jeecg.common.util.DySmsLimit | 4 × send(); send() ‖ send(); post send() | FAIL (12 s) | FAIL (32 s) | FAIL (30 s) | BUG-SC (F2) |
| FindingRouteRepositoryCopyTest | org.jeecg.loader.repository.MyInMemoryRouteDefinitionRepository | save(1); routes() ‖ save(2); post routes() | FAIL (21 s) | FAIL (37 s) | FAIL (46 s) | BUG-SC (F3) |
| FindingAreaListInitRaceTest | org.jeecg.common.constant.ProvinceCityArea | text(110101) ‖ text(110102); post text(110102) | FAIL (31 s) | FAIL: "execution has hung" (106 s, tool, G1); rerun with a 100 s invocation timeout: checker crash (167 s, G2) | TIMEOUT (120 s, G1) | BUG-SC (F4) |
| ToolGapFastjsonParseTest | fastjson 2.0.66 `JSONObject.parseObject` (probe for G1) | parse(), one thread | not run | not run | PASS (56 s; exhausted, 2 invocations: one thread) | — (G1 not reproduced) |

## Findings
None of the four needs relaxed memory: each is a plain interleaving that the classic checker shows with a trace.

### F1. ThreadLocalDataHelper shares one map between all threads: concurrent `@DynamicTable` requests read and clear each other's table name and version — BUG-SC
- Test: `tests/FindingSharedThreadLocalMapTest.kt`; logs: `out/logs/FindingSharedThreadLocalMapTest.{classic,sc,jmm}.log`.
- Scenario and results (`classic`):
  ```
  | request(true): sys_role_index    | request(false): sys_role_index_v3 |
  | request(true): sys_role_index_v3 |                                   |
  ```
  `sc` and `jmm`: `request(true): sys_role_index_v3 | request(false): sys_role_index_v3`. Sequentially a Vue 3 request
  (`true`) always resolves `sys_role_index_v3` and a Vue 2 request `sys_role_index`.
- Explanation: `put` stores every value in the static `DATA_MAP` and sets the caller's `ThreadLocal` to that same map
  (`ThreadLocalDataHelper.java:22, 30-35`); `get` reads the map through the caller's `ThreadLocal` (lines 43-49);
  `clear` empties `DATA_MAP` for every thread (lines 56-59). In the classic trace the Vue 3 request stores `v3` and
  the table name and starts the handler's `get(DYNAMIC_TABLE_NAME)` (line 46); the Vue 2 request then runs whole: it
  stores no version (line 31: empty value), reads the table name and the Vue 3 request's `v3`, resolves
  `sys_role_index_v3` (`MybatisPlusSaasConfig.java:146-153`) and clears the map; the Vue 3 request's read then
  returns `null` and it resolves the plain `sys_role_index` (line 156). No relaxed memory involved.
- Contract: class Javadoc "本地线程变量存储工具类" ("storage utility for thread-local variables",
  `ThreadLocalDataHelper.java:9`), field Javadoc "线程的本地变量" ("the thread's local variable", line 15),
  `put`: "设置请求参数" ("set a request parameter", line 25); the aspect: "存储版本号到本地线程变量" ("store the version
  in the thread-local variable", `DynamicTableAspect.java:44`); the handler is "用于适配vue2和vue3同一个表有多个的情况,
  如sys_role_index在vue3情况下表名为sys_role_index_v3" ("for the case where Vue 2 and Vue 3 have different tables, e.g.
  sys_role_index is sys_role_index_v3 under Vue 3", `MybatisPlusSaasConfig.java:139`).
- Impact: every SQL statement of an `@DynamicTable` request may go to another request's table. In this repository the
  annotation's uses are commented out (`SysRoleIndexController.java:89, 112, 204`, `SysPermissionController.java:248`),
  so the shipped application does not reach it; base-core offers it to projects built on JeecgBoot.
- Hardware: not applicable (an interleaving).
- Upstream: JeecgBoot issue #6270 (2024, closed): a user sharding by `YEAR_MONTH` through `@DynamicTable` and this
  helper saw 15 failed calls in 10 rounds of 2 concurrent requests; the maintainers answered that the function is
  unrelated to JeecgBoot and pointed to the MyBatis-Plus documentation. The shared map was not identified. The file is
  unchanged since 2024-06-23 (bb918b742) and identical at the head of `main`.
- Confidence: high. All three checkers; the classic trace follows the source lines.

### F2. DySmsLimit lets two concurrent requests from one IP both pass: six SMS within the minute against a documented limit of five — BUG-SC
- Test: `tests/FindingSmsLimitBypassTest.kt`; logs: `out/logs/FindingSmsLimitBypassTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):
  ```
  | send(): true ×4 (initial part)  |              |
  | send(): true                    | send(): true |
  | send(): false                   |              |
  ```
  Sequentially the fifth request is allowed and the sixth refused.
- Explanation: `canSendSms` reads the IP's count once (`DySmsLimit.java:80`) and, inside the minute, writes
  `requestCount + 1` back (line 96) before deciding `requestCount < MAX_MESSAGE_PER_MINUTE` (lines 97-99). In the
  classic trace thread 2 reads 4; thread 1 then reads 4, writes 5 and returns `true`; thread 2 writes 5 again and
  returns `true`. Each `ConcurrentHashMap` call is atomic; the read-decide-write sequence is not. The lost increment
  also delays the blacklist threshold of line 100. No relaxed memory involved.
- Contract: class comment, `DySmsLimit.java:8-11`: "防止刷短信接口 … 1、同一IP，1分钟内发短信不允许超过5次" ("prevents
  abuse of the SMS interface … 1. the same IP may not send more than 5 SMS within 1 minute").
- Impact (by reading): the per-IP limit is a weak control already: `IpUtils.getIpAddr` takes the IP from
  `x-forwarded-for` (`IpUtils.java:34`), and upstream commit 2fc1ccb05 (2026-10-13, GHSA-5qr3-c98m-9767) added a
  per-phone Redis limit "to prevent forged X-Forwarded-For". `/sys/sms` and `userLogOff` check both limits;
  `SysUserController.changePassword` checks only this one (lines 495-499).
- Test note: under the checker `System.currentTimeMillis()` returns 1337 (classic trace), while the constructor's
  `clearSendSmsCount` stores the real time; the difference is negative, so every call takes the "inside the minute"
  branch (line 94), the branch that real requests within a minute take.
- Hardware: not applicable. Upstream: not found (issue/PR search for `DySmsLimit`, `canSendSms`: only #8805, which asks
  to reuse this limiter for `passwordChange`); `canSendSms` unchanged at the head of `main`.
- Confidence: high.

### F3. MyInMemoryRouteDefinitionRepository copies its synchronized map without the lock: a route saved during a refresh makes `getRouteDefinitions()` throw ConcurrentModificationException — BUG-SC
- Test: `tests/FindingRouteRepositoryCopyTest.kt`; logs: `out/logs/FindingRouteRepositoryCopyTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):
  ```
  | save(1): void                                |               |
  | routes(): ConcurrentModificationException #1 | save(2): void |
  | routes(): route-1;route-2;                   |               |
  ```
  Stack: `LinkedHashMap$LinkedHashIterator.nextNode(LinkedHashMap.java:756)` ← `HashMap.putMapEntries(HashMap.java:511)`
  ← `LinkedHashMap.<init>(LinkedHashMap.java:385)` ← `MyInMemoryRouteDefinitionRepository.getRouteDefinitions(…java:65)`.
- Explanation: the routes are `Collections.synchronizedMap(new LinkedHashMap())` (line 30); `save`/`delete` use its
  locked methods (lines 41, 50-51); `getRouteDefinitions` makes the "safe copy" with `new LinkedHashMap(this.routes)`
  (line 65), whose constructor iterates the synchronized map's entry set, and that iterator does not lock. In the
  classic trace the copy's first `next()` checks the modification count, thread 2's `put` appends `route-2`, and the
  copy's next step throws. No relaxed memory involved.
- Contract: JDK `Collections.synchronizedMap`: "It is imperative that the user manually synchronize on the returned map
  when traversing any of its collection views via Iterator, Spliterator or Stream … Failure to follow this advice may
  result in non-deterministic behavior." The copy exists to make refreshes safe against concurrent updates: Spring Cloud
  Gateway PR #2299 ("Fix ConcurrentModificationException … With routesSafeCopy the iterators in progress are not
  affected by routes changes", fixes issue #2120 "InMemoryRouteDefinitionRepository update during refresh fails with
  ConcurrentModificationException").
- Impact (by reading, SCG 5.0.2): `CachingRouteLocator` logs "Refresh routes error !!!" and keeps its previous routes
  (`CachingRouteLocator.java:99-100, 125-130`), so a route change can stay unapplied until the next refresh. In JeecgBoot
  the route loader (`DynamicRouteLoader.java:137-141, 170-185`) saves routes and publishes refreshes from the Nacos or
  Redis listener.
- Hardware: not applicable. Upstream: JeecgBoot: not found. The method is identical in Spring Cloud Gateway's
  `InMemoryRouteDefinitionRepository` on `main` (fetched); after #2120/#2299 no report of the remaining window (issue
  search for `InMemoryRouteDefinitionRepository`, `routesSafeCopy`). JeecgBoot's copy differs only in `delete` (logs a
  missing route instead of returning `NotFoundException`).
- Confidence: high that it happens; the defect is Spring Cloud Gateway's, inherited by the copy.

### F4. ProvinceCityArea publishes its area list before filling it: a concurrent first call returns "" for a valid code — BUG-SC
- Test: `tests/FindingAreaListInitRaceTest.kt`; logs: `out/logs/FindingAreaListInitRaceTest.classic.log` (FAIL),
  `.sc.log` (hang, G1), `.jmm.log` (TIMEOUT, G1), `out/logs/invocation-timeout-100s/FindingAreaListInitRaceTest.sc.log`
  (checker crash, G2).
- Scenario and results (`classic`):
  ```
  | text(110101): 北京市/北京市/东城区 | text(110102):  |
  | text(110102): 北京市/北京市/西城区 |                |
  ```
  Sequentially `text(110102)` is `北京市/北京市/西城区` whenever it runs.
- Explanation: `initAreaList` stores a new empty `CopyOnWriteArrayList` in the `volatile` field (line 139) inside the
  lock, then reads and parses `pca.json` (lines 141-142) and adds the areas one by one (lines 148, 154, 163). The check
  outside the lock only asks `areaList==null || areaList.isEmpty()` (line 135). In the classic trace thread 1 has added
  the province and the city and is adding 东城区 when thread 2's check sees a non-empty list, skips the lock, searches
  the two areas for `110102` (lines 32-34, 123-131) and returns `String.join("/", [])` = `""` (line 35). `getCode`
  (lines 41, 63) returns `null` the same way. No relaxed memory: the racing accesses are the `volatile` field and the
  list's `volatile` array.
- Contract: the comments that came with the double-checked locking in v3.9.5: "使用 CopyOnWriteArrayList + volatile
  解决懒加载场景下并发 add / 遍历导致的 ConcurrentModificationException / 列表在 initAreaList 完成后即不再修改,迭代器为快照式,
  读路径无锁" ("CopyOnWriteArrayList + volatile solve the CME caused by concurrent add / traversal in the lazy load; the
  list is not modified after initAreaList completes …", lines 24-25) and "双重检查 + volatile:保证列表仅被一个线程初始化"
  ("double check + volatile: guarantees that the list is initialised by only one thread", line 134). Readers do not wait
  for `initAreaList` to complete. Evident contract: a valid code has a text.
- Impact: the first concurrent calls after start-up (e.g. the online-form Excel import that the comment at line 46
  names) translate valid areas to `""` or `null`.
- Hardware: not applicable. Upstream: not found (#2179, 2021, is about reading the file from a jar). The double-checked
  locking replaced an unsynchronized `ArrayList` in v3.9.5 (a2be896f7, 2026-08-21); unchanged at the head of `main`.
- Confidence: high from the classic trace and the source; `sc`/`jmm` could not confirm it (G1, G2).

## Tool gaps and limitations met
- **G1. `sc` reports a hang and `jmm` times out on `FindingAreaListInitRaceTest`.** `sc`: "The execution has hung"
  with both operations `<hung>` after the 30 s invocation timeout (106 s run). The log warns `Unable to transform
  com/alibaba/fastjson2/reader/ObjectReaderCreatorASM … MethodTooLargeException`, raised from
  `EventStructureMemoryTracker.interceptReadResult` (`EventStructureStrategy.kt:974`) →
  `LincheckInstrumentation.ensureObjectIsTransformed` → `retransformClasses` inside the execution, at
  `JSONFactory.getDefaultObjectReaderProvider` (fastjson's first class touched by the parse). At the dump the tested
  thread was not in the transformer but in `Injections.lock` inside `CopyOnWriteArrayList.add` at
  `ProvinceCityArea.java:154`: it was still progressing. `jmm`: the whole run exceeded 120 s (same warning).
  The classes were loaded (but not instrumented) by the companion warm-up. Likely the L33 pattern (lazy
  retransformation inside the timed execution) on the event-structure read path, plus L26 slowness; not determined.
  The probe `ToolGapFastjsonParseTest` (the same parse, one thread, no resource read) passes `jmm` in 2 invocations
  (56 s for the JVM, same warning), so G1 is **not reduced**. Effect: false failure (hang). Not counted as a finding.
- **G2. With `invocationTimeoutMs = 100_000` the `sc` checker crashes with a `ConcurrentModificationException` of its
  own** (`out/logs/invocation-timeout-100s/FindingAreaListInitRaceTest.sc.log`, 167 s):
  `LinkedHashMap$LinkedHashIterator.nextNode` ← `WritesBeforeOrder.compute(WritesBeforeOrder.kt:99)` ←
  `SequentialConsistencyChecker.findInconsistency(:169)` ← `ExtendedExecutionImpl.checkConsistency(ExtendedExecution.kt:248)`
  ← `EventStructureStrategy.runNextExploration(:181)`. Line 99 is the loop `for ((location, relation) in relations)`
  over a `mutableMapOf()`; something in the loop body changes `relations` (e.g. `invalidate()` → `relations.clear()`,
  which `onAdd` calls). Not in `LINCHECK-OPEN-DEFECTS.md`. Not reduced (budget). Effect: crash.
- Not a gap but a kit issue, already fixed: my fetch (12:46 UTC) ran the `hunt-fetch` in which `HUNT_INTRANSITIVE=1`
  made only the **first** coordinate intransitive, so the other 17 coordinates came with their dependencies (46 jars,
  among them Spring Boot 4.0.7 and `logback-classic` 1.5.34). `hunt-fetch` was changed at 13:03 to apply it to every
  coordinate (`GUIDE-RUN3.md` §6). The extra jars only matter through Logback (see Notes).

## Notes
- `logback-classic` (pulled in by the gateway) makes SLF4J bind to Logback; `tests/resources/logback-test.xml` sets the
  root level to `OFF`, so `DySmsLimit`'s `log.info` and the repository's `log.warn` only test a level inside the
  analysed code. Every test warms the classes up in its companion object, outside the analysed executions.
- `FindingAreaListInitRaceTest.kt` now sets `invocationTimeoutMs = 100_000`; the logs directly in `out/logs/` were
  produced by the version without it (default 30 s), `out/logs/invocation-timeout-100s/` by the current one (`sc`
  only, `hunt-run`). The `classic` result does not depend on it.
- `ToolGapFastjsonParseTest`'s pass is a probe result: one thread, so 2 invocations exhaust it.
- `FindingRouteRepositoryCopyTest` calls `RouteDefinition.setId` instead of the Kotlin property (`getId` is
  `@Nullable`, the setter is not, so Kotlin sees a `val`): the first compile failed on it.
- `upstream/` was deleted after the work; `upstream-files.txt` lists the Java files at the commit.
