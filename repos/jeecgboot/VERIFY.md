# Verification — jeecgboot/JeecgBoot @ 909c80430912d03b9ebd090b64919a3e187cf183

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ThreadLocalDataHelper` shares one map between all threads (BUG-SC) | REAL-BUG (BUG-SC, high) | source of the helper, `DynamicTableAspect` and the `MybatisPlusSaasConfig` handler against the test's model; contract comments; classic re-run FAIL; upstream #6270 |
| F2 `DySmsLimit.canSendSms` lets two concurrent requests both pass (BUG-SC) | REAL-BUG (BUG-SC, high) | source lines 77-109 and the three call sites; class comment; classic re-run FAIL; the checker's constant clock takes the real "inside the minute" branch; upstream |
| F3 route repository copies its synchronized map without the lock (BUG-SC) | REAL-BUG (BUG-SC, high), Spring Cloud Gateway's bug inherited by JeecgBoot | source vs SCG 5.0.2 and SCG `main`; JDK Javadoc; classic re-run FAIL on JeecgBoot's copy **and on SCG's own class**; SCG #2120/#2299 |
| F4 `ProvinceCityArea` publishes its area list before filling it (BUG-SC) | REAL-BUG (BUG-SC, medium) | source lines 24-175; the v3.9.5 comments; classic re-run FAIL; history (the publish-then-fill order predates v3.9.5) |
| G1 `sc` hang / `jmm` timeout on F4 (tool gap) | genuine, catalogued L26 (not an L33 regression) | the thread dump and the lock path in `EventStructure.kt` |
| G2 `ConcurrentModificationException` in `WritesBeforeOrder.compute` (tool gap) | genuine, new; not reduced | Lincheck source: the crash can only be a cross-thread race; two reduced probes did not trigger it; re-run of the original config timed out |

## Changes to the upstream files and the stubs

The four tested files were compared with the upstream files at the pinned commit (fetched with `curl` from
`raw.githubusercontent.com`): `ProvinceCityArea.java` and `ThreadLocalDataHelper.java` are byte-identical;
`DySmsLimit.java:20` and `MyInMemoryRouteDefinitionRepository.java:29` differ only by the appended
`private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(<Class>.class);`, which is exactly the
field Lombok's `@Slf4j` generates, so the logger behaves as in the real build. The logger only matters through
`log.info` (`DySmsLimit.java:81`, before the decision) and `log.warn` in `delete` (not in F3's scenario); with
`logback-test.xml` at `OFF` these calls only check the level and do not touch the racing state. The stubs do not affect
any finding: `oConvertUtils.readStatic` (the only stubbed code a test runs, for F4) and `isEmpty` are copied verbatim
from `oConvertUtils.java:936-946` and `:39-53` (`CommonConstant.STRING_NULL` = `"null"`, `CommonConstant.java:418`);
`RedisUtil` and `SpringContextUtils` serve only `canSendSmsToPhone`, which no test calls. F4's reduced `pca.json`
holds four areas (110000, 110100, 110101, 110102; `RESULT.md` says five), enough for the scenario.

The head of `main` is still the pinned commit (GitHub API, 2026-12-12), so every finding is present on the default branch.

## F1. ThreadLocalDataHelper shares one map between all threads: concurrent `@DynamicTable` requests read and clear each other's table name and version

- Source (`java-src/org/jeecg/config/mybatis/ThreadLocalDataHelper.java`): `DATA_MAP` is one static
  `ConcurrentHashMap` (line 22); `put` stores into it and sets the caller's `ThreadLocal` to that same map (lines 30-35);
  `get` reads it through the `ThreadLocal` (lines 43-49); `clear` empties it for every thread (lines 56-59). The test's
  `request` follows `DynamicTableAspect.around` (upstream lines 43-51: put version, put table name, proceed, clear) and
  the handler of `MybatisPlusSaasConfig` (lines 144-157; `ObjectUtil.isNotEmpty` written out for `String`/`null`);
  constants `CommonConstant.java:421, 423, 426`. Confirmed.
- Classic trace (re-run): T1 (Vue 3) stores `v3` and the table name; its `get("DYNAMIC_TABLE_NAME")` is interrupted;
  T2 (Vue 2) stores no version (line 31), reads T1's `v3`, returns `sys_role_index_v3` and clears the map; T1's read
  then returns `null`, so it returns `sys_role_index`. Sequentially a Vue 3 request always gets `_v3`.
- Contract: "本地线程变量存储工具类" (thread-local variable storage utility, `ThreadLocalDataHelper.java:9`),
  "线程的本地变量" (the thread's local variable, line 15), "存储版本号到本地线程变量" (`DynamicTableAspect.java:44`),
  and the handler's purpose (`MybatisPlusSaasConfig.java:139`). A per-thread store that other threads read and clear
  violates its own documentation.
- Checker artefacts: none; every racing access is a `ConcurrentHashMap` call or a `ThreadLocal` access, the failure is
  a plain interleaving under `classic`.
- Upstream: JeecgBoot #6270 (2024, "closed completed" without a code change): a user sharding by `YEAR_MONTH` through
  `@DynamicTable` and this helper saw 15 failed calls with 2 concurrent requests; the maintainer answered that the
  function is unrelated to JeecgBoot. The file is unchanged since bb918b742 (2024-06-23).
- Note for the lead: the shipped application does not reach it (all `@DynamicTable` uses are commented out:
  `SysRoleIndexController.java:89, 112, 204`, `SysPermissionController.java:248`); the aspect, the helper and the handler
  ship in base-core for projects built on JeecgBoot, as #6270 shows.
- Severity: high — a request's SQL is routed to another request's table (a wrong result of the core lookup).

## F2. DySmsLimit lets two concurrent requests from one IP both pass: six SMS within the minute against a documented limit of five

- Source (`DySmsLimit.java`): `canSendSms` reads the count once (line 80), writes `requestCount + 1` (line 96), and
  decides on the value it read (lines 97-107). Each `ConcurrentHashMap` call is atomic; the read-decide-write is not.
  Callers: `LoginController.java:374` (`/sys/sms`), `SysUserController.java:496`, `SysUserServiceImpl.java:2325`.
- Classic trace (re-run): after four allowed sends, T2 reads 4 and is interrupted inside its `put(ip, 5)`; T1 reads 4,
  writes 5 and returns `true`; T2 completes its `put` and returns `true`; the post-part send reads 5 and is refused.
- Clock: under the checker `System.currentTimeMillis()` is 1337 while the window start stored by
  `clearSendSmsCount` (outside the scenario) is the real time, so every call takes the `else` branch of line 94 — the
  branch every request inside a real minute takes. The outcome does not depend on the constant clock.
- Contract: "1、同一IP，1分钟内发短信不允许超过5次" (the same IP may not send more than 5 SMS within 1 minute,
  `DySmsLimit.java:10`). Not hedged.
- Upstream: not found (issue search `DySmsLimit`, `canSendSms`: only #8805, unrelated). Last change 2fc1ccb05
  (2026-10-13) added the Redis per-phone limiter and left `canSendSms` as is.
- Severity: high — the limiter's decision is wrong (a sixth SMS allowed) because an increment is lost; with more
  concurrent requests, more pass.

## F3. MyInMemoryRouteDefinitionRepository (a copy of Spring Cloud Gateway's InMemoryRouteDefinitionRepository) copies its synchronized map without the lock: a route saved during a refresh makes getRouteDefinitions() throw ConcurrentModificationException

- Source: `routes = Collections.synchronizedMap(new LinkedHashMap())` (line 30); `save`/`delete` use the locked
  methods (lines 41, 50-51); `getRouteDefinitions` copies with `new LinkedHashMap(this.routes)` (line 65), whose
  constructor (`HashMap.putMapEntries`) iterates the entry set; `SynchronizedSet.iterator()` does not lock
  ("Must be manually synched by user!", JDK 17 `Collections.java`). Confirmed.
- Classic trace (re-run, identical to the agent's): the iterator's first `next()` passes its modification-count check,
  T2's `put(route-2)` runs, the iterator's second `next()` throws at `LinkedHashMap.java:756`.
- **Whose bug.** The method is verbatim Spring Cloud Gateway's: SCG 5.0.2 `InMemoryRouteDefinitionRepository.java:60-63`
  (`sources/`) and SCG `main` (fetched) have the same `new LinkedHashMap<>(routes)` copy; JeecgBoot's file is a
  decompiled copy ("Source code recreated from a .class file by IntelliJ IDEA") that differs only in `delete`. The
  verifier ran the same scenario on SCG's own class (`tests/FindingRouteRepositoryCopyScgTest.kt`): classic FAIL with the
  same `ConcurrentModificationException` at `InMemoryRouteDefinitionRepository.java:61`. So the defect belongs to
  **Spring Cloud Gateway**, and **JeecgBoot** inherits it in the route store of its gateway (both are affected; the fix
  — copying while holding `synchronized (routes)` — belongs upstream in SCG and in JeecgBoot's copy).
- Contract: JDK `Collections.synchronizedMap` Javadoc, "It is imperative that the user manually synchronize on the
  returned map when traversing any of its collection views via Iterator, Spliterator or Stream … Failure to follow this
  advice may result in non-deterministic behavior." (openjdk/jdk17u `Collections.java:2609-2623`); SCG accepted the
  CME during refresh as a bug (#2120, "InMemoryRouteDefinitionRepository update during refresh fails with
  ConcurrentModificationException") and PR #2299 introduced the copy to fix it ("With `routesSafeCopy` the iterators in
  progress are not affected by routes changes"); the copy itself still iterates the live map.
- Reachability: SCG's `CachingRouteLocator` turns the error into "Refresh routes error !!!" and keeps the old routes
  (`CachingRouteLocator.java:99-100, 125-130`); in JeecgBoot, `DynamicRouteLoader` publishes `RefreshRoutesEvent`
  outside `DynamicRouteService`'s lock (lines 139-141, 170-185) while the Nacos listener calls the synchronized
  `DynamicRouteService.update` (line 343).
- Upstream: JeecgBoot not found. SCG: #2120 closed by #2299 (2021); search finds no report of the remaining window
  (#2007, 2020, predates the fix).
- Severity: high — the core read operation throws; the refresh fails and route changes stay unapplied until the next
  refresh.

## F4. ProvinceCityArea publishes its area list before filling it: a concurrent first call returns "" for a valid code

- Source: `initAreaList` stores a new empty `CopyOnWriteArrayList` into the `volatile` field (line 139) before parsing
  and adding (lines 141-163); the unlocked check is `areaList==null || areaList.isEmpty()` (line 135), so a reader that
  arrives after the first `add` skips the lock and searches a partial list (lines 32-35, 123-131). Confirmed.
- Classic trace (re-run, same as the agent's): T1 is inside the `add` of 东城区 (array not yet published, two areas
  visible); T2 passes the check, finds no `110102`, and `getText` returns `""`.
- Contract: the comments added with the double-checked locking in v3.9.5 — "列表在 initAreaList 完成后即不再修改"
  (the list is not modified after initAreaList completes, line 25) and "双重检查 + volatile:保证列表仅被一个线程初始化"
  (line 134) — present readers as seeing only the completed list; evident contract: a code in the file has a text.
- History: before v3.9.5 (9571e0b16) the field was a plain `ArrayList` filled the same way after publication
  (lines 131-132 there); a2be896f7 added `volatile`, `synchronized` and the copy-on-write list but kept the order.
  Upstream: not found (#2179 is unrelated).
- Severity: medium — a query returns a wrong value (`""`, or `null` from `getCode`) only while the first load runs.

## Tool gaps

### G1. `sc` "execution has hung" and `jmm` TIMEOUT on F4

The agent left it open between L33 and L26. The dump (`out/logs/FindingAreaListInitRaceTest.sc.log`) shows the tested
thread inside `Injections.lock` called from `CopyOnWriteArrayList.add` (`ProvinceCityArea.java:154`), not inside
`retransformClasses`, so it is not L33's signature. Every non-reentrant lock acquisition under the experimental strategy
calls `canAppendLockResponse` (`EventStructure.kt:1156-1159`), which copies the whole execution graph into a fresh
`MutableExtendedExecution` and runs a full consistency check (`EventStructure.kt:1297-1306`); after fastjson's parse the
graph is large and each `add` is slow. That is L26 (lock-based code slow under the experimental strategy, open):
genuine, catalogued, a false hang rather than a hang.

### G2. `ConcurrentModificationException` inside `WritesBeforeOrder.compute`

- What Lincheck does wrong (from the source, `lincheck-src/` = kit commit experimental build): the loop at
  `WritesBeforeOrder.kt:99` iterates `relations`, a `LinkedHashMap`; nothing in its body (`compute(location)`,
  `transitiveClosure`) adds events or calls `invalidate`, and `relations` changes only through `onAdd`/`onReset` →
  `invalidate()` → `relations.clear()` (lines 63-69, 89-93) or `initialize()`. A single-threaded re-entrant
  modification is impossible, so the crash is a race between the main (checker) thread, at
  `EventStructureStrategy.runNextExploration:181`, and a test thread still adding events to the same graph. The runner
  returns from an invocation on timeout without stopping the test threads (`ExecutionScenarioRunner.kt:346-347`;
  `ManagedStrategy.kt:252-254`: "some threads can still manipulate the current strategy"), and the event-structure
  strategy then aborts the exploration (`EventStructure.abortExploration` → reset of the graph) and runs a full
  consistency check (the reset invalidates the coherence order, so `SequentialConsistencyChecker.findInconsistency`
  always reaches `writesBeforeOrder.compute()`, line 169) without waiting for them. The original run used a 100 s
  invocation timeout and took 167 s, consistent with one timed-out invocation.
- Reduction attempts (both `sc`, logs in `out/verify-logs/`): `tests/ToolGapTimeoutCheckRaceTest.kt` (one thread,
  600 000 plain array writes, 1 s invocation timeout) and `tests/ToolGapTimeoutCheckCmeTest.kt` (two threads; the timed-out
  execution is the second one) both time out with the thread still adding events (thread dumps) and end with a clean
  "The execution has hung" report — no crash. A test thread that is between events when the reset happens does not
  race visibly; the original thread was most likely inside one long event addition (a lock acquisition's
  `canAppendLockResponse` full check, see G1) whose final `addEventToCurrentExecution` → `onAdd` landed in the middle of
  the checker's loop. A reproducer along that line (a large graph, then a loop of `synchronized` blocks, so that the
  thread is inside `canAppendLockResponse` when a short timeout fires) was not written: the budget was spent.
- Re-run of the original configuration (`FindingAreaListInitRaceTest.sc`, 100 s invocation timeout, 300 s run limit):
  TIMEOUT after 300 s, no crash, so the crash is not deterministic.
- Verdict: genuine Lincheck defect (an internal crash; no user code can modify the checker's own map), **new** (not in
  `data/lincheck-issues.json`), only after an invocation timeout, so it turns a G1/L26 false hang into a crash.
  Not reduced.

## Runs made (10 `hunt-*` calls, logs in `out/verify-logs/`)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` (all tests, incl. the two new ones) | OK |
| 2 | `FindingSharedThreadLocalMapTest classic` | FAIL (14 s), same results as the agent |
| 3 | `FindingSmsLimitBypassTest classic` | FAIL (10 s) |
| 4 | `FindingRouteRepositoryCopyTest classic` | FAIL (25 s) |
| 5 | `FindingRouteRepositoryCopyScgTest classic` (new, SCG's own class) | FAIL (19 s), CME at `InMemoryRouteDefinitionRepository.java:61` |
| 6 | `FindingAreaListInitRaceTest classic` | FAIL (42 s) |
| 7 | `ToolGapTimeoutCheckRaceTest sc` (new) | FAIL: "execution has hung" (7 s), no crash |
| 8 | `hunt-compile` of `ToolGapTimeoutCheckCmeTest.kt` | OK |
| 9 | `ToolGapTimeoutCheckCmeTest sc` (new) | FAIL: "execution has hung" (8 s), no crash |
| 10 | `FindingAreaListInitRaceTest sc` (original G2 config, 300 s limit) | TIMEOUT (300 s), no crash |

No herd or jcstress runs: all four findings are interleaving bugs shown by `classic`. Explanations and stories were
re-read against the sources and logs; F3's explanation now says that the bug is Spring Cloud Gateway's and cites the
control run. All four stories pass `--check-story`.
