# macrozheng/mall — github:macrozheng/mall@dcaa93b3150352e5044708d7211b5bed0af4509f (mall-security)

Not published as a library: the upstream sources at the pinned commit, which is also the head of `master` on
2026-12-12 (`git rev-parse HEAD` of the sparse clone). JDK 17. The two tested files are compiled unmodified from
`java-src/` (`hunt-javac`) against the versions the root `pom.xml` selects: Spring Boot 3.5.14, hence Spring Framework
6.2.18 and Spring Security 6.5.10; hutool-all 5.8.40; jakarta.annotation-api 2.1.1 (`coordinates.txt`). No stubs.

Budget: **19 `hunt-*` calls, one over the limit of 18** (I miscounted a first compile that failed on a comment).
1 fetch, 1 `hunt-javac`, 6 compiles, 8 `hunt-run-class`, 3 `hunt-run`. No jcstress run.

## Scope
mall is a Spring Boot + MyBatis shop (admin backend, storefront, search). Its own code is controllers, services, DAO
interfaces and MyBatis-generated models (`mall-mbg`, 230 of the 524 Java files, not read). The survey grep of
`GUIDE-RUN3.md` §2 over all non-generated modules found no lock, latch, atomic, `volatile`, `synchronized`, executor
or concurrent collection of its own: 8 files matched, all false hits (`notify` URLs of Alipay, Spring's
`@ConditionalOn…`, Aliyun's `PolicyConditions`) except one `new ConcurrentHashMap<>()` in mall-admin's
`MallSecurityConfig`. Coordination lives in the database (MyBatis), Redis, RabbitMQ and MongoDB.

A second grep for mutable shared state (static non-final fields; non-injected fields of Spring beans) found two static
fields: `SpringUtil.applicationContext` (set once at startup) and **`DynamicSecurityMetadataSource.configAttributeMap`**,
the cache of the dynamic URL authorization rules of the admin backend. That cache is the only structure with its own
concurrency logic, and it is the one tested:

- `com.macro.mall.security.component.DynamicSecurityMetadataSource`: a lazily loaded cache in a plain static field.
  Requests check it for `null`, reload it, and read it again (lines 43-57); resource changes empty it and set it to
  `null` (lines 29-32). Category (c) of `GUIDE-RUN3.md` §2: check-then-act and lazy initialisation on shared state.

Tested at the class level as `GUIDE-RUN3.md` §2.4 asks. The tests build the bean directly and inject a fake
`DynamicSecurityService` by reflection (Spring's `@Autowired` field injection). The fake mirrors mall-admin's
`MallSecurityConfig.dynamicSecurityService()` (lines 36-47): a fresh `ConcurrentHashMap` from URL pattern to
`"id:name"` per call. It reads a fake resource table, one volatile field that stands for a committed row. The
operations model the two callers (`tests/MallSupport.kt`):

- `request()`: what `DynamicAuthorizationManager.check` (line 55) gets for `/brand/list`;
- `updateResource(name)`: `POST /resource/update/1`, i.e. the request's own authorization check, then
  `UmsResourceController.update` (lines 48-49): the row update, then `clearDataSource()`.

The static field is reset in every test instance's constructor through the bean's own methods (load, one request,
clear), so each invocation starts from "rules cleared by an earlier change".

The resource table has **one row with the URL pattern `/**`**. `getConfigAttributesWithPath` creates a new
`AntPathMatcher` on every call (line 46). For a pattern with a literal segment (`/brand/**`) the matcher compiles a
regular expression on every call (the `AntPathStringMatcher` constructor calls `getGlobPattern`, which calls `Pattern.compile`:
Spring AntPathMatcher.java:666, 707-709), and with two such patterns every checker timed out (G4). `/**` matches without
a regular expression. The race does not depend on the patterns.

Contract: the class has no Javadoc beyond "动态权限数据源，用于获取动态权限规则" ("dynamic permission data source, to
get the dynamic permission rules", DynamicSecurityMetadataSource.java:14-15). Its concurrent use is evident and
confirmed upstream. It is a singleton bean (CommonSecurityConfig.java:49-53). Every request thread calls it through
`DynamicAuthorizationManager.check` (DynamicAuthorizationManager.java:55; SecurityConfig.java:51-53 installs the
manager for `anyRequest()`). The resource controller clears it after every create, update and delete
(UmsResourceController.java:35, 49, 70). In issue #346 a user asked whether the static field is thread-safe in the
singleton bean; the maintainer answered "不会" ("no [problem]"): the field holds only the rules from the database,
with only "reload all" and "clear" operations
(https://github.com/macrozheng/mall/issues/346#issuecomment-630164570).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.macro.mall.security.component.DynamicSecurityMetadataSource` | cache | plain static field, `null` check then reload (`@PostConstruct` method reused), clear + `null` store; contents in a `ConcurrentHashMap` | `tests/DynamicSecurityMetadataSourceTest.kt`, `tests/FindingRulesClearRaceTest.kt`, `tests/FindingRulesLostReloadTest.kt` |
| `com.macro.mall.security.component.DynamicAuthorizationManager` | other (authorization) | stateless; one call into `DynamicSecurityMetadataSource` per request | no: no state of its own; its reaction to the cache's results is quoted in F1 |
| `com.macro.mall.config.MallSecurityConfig` (anonymous `DynamicSecurityService`, mall-admin) | other | builds a fresh `ConcurrentHashMap` from the database on every call | no: no shared state; mirrored by the tests' `FakeDynamicSecurityService` |
| `com.macro.mall.controller.UmsResourceController` (mall-admin) | other | database write, then `clearDataSource()` | no: modelled by the tests' `updateResource` |
| `com.macro.mall.security.util.SpringUtil` | lazy init | plain static field, set once if `null` in `setApplicationContext` | no: written once by Spring during context start-up, before requests are served |
| `com.macro.mall.portal.service.impl.OmsPortalOrderServiceImpl` (`lockStock`, lines 734-740) | counter (stock) | database read-modify-write: `selectByPrimaryKey`, add, `updateByPrimaryKeySelective`, no row lock | no: the race is in the SQL protocol and needs a database |
| `com.macro.mall.portal.service.impl.OmsPortalOrderServiceImpl` (`generateOrderSn`, lines 446-460) | id generator | Redis `INCR` | no: needs Redis (atomic on the server) |
| `com.macro.mall.portal.service.impl.UmsMemberCacheServiceImpl`, `com.macro.mall.service.impl.UmsAdminCacheServiceImpl` | cache | Redis | no: needs Redis |
| `com.macro.mall.portal.component.OrderTimeOutCancelTask`, `CancelOrderSender`, `CancelOrderReceiver` | scheduler, event bus | Spring `@Scheduled`, RabbitMQ | no: need the Spring scheduler and RabbitMQ; the work is database updates |

## Results
Random test: 2 threads × 2 operations, 1 before, 1 after, 8 scenarios × 1000 invocations, no minimization.
Finding tests: one custom scenario, 2000 invocations, no minimization, loop bounds raised to 300 (see G1).
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails;
the `classic` runs of `FindingRulesLostReloadTest` were started separately because `sc` passed in earlier versions.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| DynamicSecurityMetadataSourceTest | com.macro.mall.security.component.DynamicSecurityMetadataSource | request(), updateResource(name), random | TIMEOUT | FAIL | FAIL | BUG-SC (F1) |
| FindingRulesClearRaceTest | com.macro.mall.security.component.DynamicSecurityMetadataSource | init request(); request() ‖ updateResource(); post request() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingRulesLostReloadTest | com.macro.mall.security.component.DynamicSecurityMetadataSource | updateResource() ‖ touch(); post request() | PASS (not reached, G3) | FAIL | FAIL | BUG-SC (F2) |

`DynamicSecurityMetadataSourceTest` ran with the default loop settings. `classic` passed scenarios 1 and 2
(1000 invocations each) and timed out in scenario 3; `sc` found `request(): NullPointerException` and `jmm` found
`request(): null`, both in scenario 1 (`updateResource(2)` before; `updateResource(2); request()` in each thread;
`request()` after).

## Findings
### F1. A request during a resource change gets a NullPointerException, a `null` rule or no rules — BUG-SC
- Test: `tests/FindingRulesClearRaceTest.kt`; logs: `out/logs/FindingRulesClearRaceTest.{classic,sc,jmm}.log`.
- Scenario and results (`classic`):
  ```
  | request(): 1:r1                 |                      |
  | request(): NullPointerException | updateResource(): ok |
  | request(): 1:r3                 |                      |
  ```
  `sc` and `jmm` report `request(): null` in the middle row: a rule list that holds `null`.
  Sequentially every request returns `1:r1` or `1:r3`.
- Explanation. `getConfigAttributesWithPath` checks the plain static field for `null` (line 44), reads it again to
  iterate (line 47) and again for every matching pattern (line 52). `clearDataSource` empties the map (line 30) and
  then stores `null` (line 31). Nothing orders the two methods. The classic trace: the update's authorization check
  reads the map. The request reads it at lines 44 and 47 and matches `/**`. The update then renames the resource,
  empties the map and stores `null`. The request reads `null` at line 52: `Map.get` on `null`
  (`out/logs/FindingRulesClearRaceTest.classic.log`, lines 36-216). If line 52 reads the emptied map instead, `get`
  returns `null` and the list holds `null`. That is the `sc`/`jmm` result, and `DynamicAuthorizationManager.java:57`
  (`ConfigAttribute::getAttribute`) then throws. If line 47 already sees the emptied map, the list is empty and the
  manager denies the request (lines 63-69). By the same code, a second resource change that passed its authorization
  check before the first one's clear throws at line 30 (not run separately). Plain interleaving: no relaxed memory
  involved.
- Contract: no Javadoc. The concurrent use is evident (singleton bean called by every request and cleared by the
  resource controller; see Scope), and the maintainer states the static field is safe in the singleton bean (issue
  #346). Effect in the application: HTTP 500 or a wrong 403 for requests that arrive while an administrator creates,
  updates or deletes a resource.
- Hardware: not applicable (an interleaving).
- Upstream: issue #346 (2020, closed) asks about the field's thread safety in general and was answered "不会"; the
  check-then-use is not reported (GitHub issue search for `configAttributeMap`, `clearDataSource`,
  `DynamicSecurityMetadataSource`, `loadDataSource`). Unchanged on `master` (the pinned commit is the head).
- Confidence: high. Found by all three checkers; the classic trace is an interleaving that the source lines explain.

### F2. A reload that races with a resource change brings back the rules from before the change — BUG-SC
- Test: `tests/FindingRulesLostReloadTest.kt`; logs: `out/logs/FindingRulesLostReloadTest.{sc,jmm,classic}.log`.
- Scenario and results (`sc`; `jmm` the same):
  ```
  | updateResource(): ok | touch(): void |
  | request(): 1:r1      |               |
  ```
  The update renamed resource 1 to `r3` and returned; the later request still gets `1:r1`. Sequentially it gets `1:r3`.
- Explanation. Both threads find the field `null` (line 44) and reload (line 26). The update's reload reads `r1`,
  stores its map and passes the check. The request's reload has read `r1` too, but has not stored its map yet: line 26
  calls `dynamicSecurityService.loadDataSource()` (the database read, MallSecurityConfig.java:41) before the store.
  The update renames the resource (UmsResourceController.java:48), empties its map and stores `null` (lines 30-31).
  Only then does the request store the map built from the old row. Every later request finds the field not `null` and
  keeps the old rule until the next resource change or a restart. The `sc` graph shows exactly these events (update
  thread: read `null` at 44, `name` read `r1`, write at 26, `name` write `r3`, write `null` at 31; request thread: read
  `null` at 44, `name` read `r1`, write at 26 coherence-after the `null`; the post read at 44 reads the request
  thread's map).
- Contract: as F1; in addition, `UmsResourceController` calls `clearDataSource()` after each change so that the
  following requests use the changed rules (lines 35, 49, 70). Effect: a permission change (a resource moved to another
  URL pattern, renamed or deleted) is not enforced after the administrator got success, until the next change.
- Hardware: not applicable (an interleaving).
- Upstream: not found (same search as F1). Unchanged on `master`.
- Confidence: medium. `sc` and `jmm` find it, and the interleaving follows from lines 26, 30-31 and 44. But `classic`
  did not reach it in 2000 invocations, in either thread order (G3). `sc` reported "exploration exhausted" without it
  when the threads were the other way round (G2).

### F3. The update's authorization check reads the rules field as a map and then as the older `null` — JMM-SPEC-ONLY
- Test: `tests/FindingRulesLostReloadTest.kt` with the threads the other way round (touch in thread 1); logs:
  `out/logs/run3-loop-bound-300/FindingRulesLostReloadTest.jmm.log` (also `run2-default-loop-bound/`). `sc` passed.
- Result: `touch(): void | updateResource(): denied: NullPointerException`, then `request(): 1:r1`.
- Explanation: the update thread reads `configAttributeMap` at line 44 and gets the map that the other thread stored at
  line 26 (event `T0:79`). It reads the field again at line 47 and gets the initial `null` (`T-1:0`), which is
  coherence-before `T0:79`. Two plain reads of one location by one thread go backwards (CoRR). No other thread writes
  `null` in this scenario, so no interleaving gives it.
- herd: `herd/RulesMapCoRR.java.litmus`: JAM21 Sometimes; `herd/RulesMapCoRR.litmus`: Arm Never. JMM-SPEC-ONLY as in
  addendum B1.2. Not a bug.

## Tool gaps and limitations met
- **G1. `classic` misses F1 with the default loop settings (defect L24 b, the part that is still open).** With the default
  settings `FindingRulesClearRaceTest.classic` passed 2000 invocations (`out/logs/run2-default-loop-bound/`), and the
  random test's `classic` passed two scenarios of 1000 invocations each. The key `/**` has the hash 46511 and sits in
  bin 15 of the 16-bin map, so every walk of the map is a loop of more than 10 iterations. With
  `loopIterationsBeforeThreadSwitch = 300` (and `loopBound = 300`) the same test fails `classic` in 22 s. False negative.
  No separate reproducer.
- **G2. The experimental checker reports "exploration exhausted" without an execution that sequential consistency
  allows.** `FindingRulesLostReloadTest.sc` with touch in thread 1 and the update in thread 2: PASS, "exploration
  exhausted in 1 of 1 scenarios" after 73 executions with the default loop settings and after 67 with the raised ones
  (`out/logs/run2-default-loop-bound/`, `out/logs/run3-loop-bound-300/`). With the threads swapped, `sc` finds the
  F2 execution in 24 s (`out/logs/FindingRulesLostReloadTest.sc.log`). The execution is sequentially consistent (F2
  explanation), so the first verdict is a false negative of the exploration. The cause was not determined, and there
  is no reduced reproducer (no budget left). New as far as `LINCHECK-OPEN-DEFECTS.md` goes; possibly related to L20,
  because the racing location is a static field.
- **G3. `classic` does not reach F2** in 2000 invocations, in either thread order and with the raised loop bounds
  (`out/logs/run3-loop-bound-300/FindingRulesLostReloadTest.classic.log`,
  `out/logs/FindingRulesLostReloadTest.classic.log`). The F2 interleaving needs the update to run from its check
  to its clear while the request waits before its store at line 26. The F1 classic trace shows forced switches
  "(reason: active lock detected)" inside `StringTokenizer.skipDelimiters`, a loop of 2 iterations. Such switches
  would hand control back to the waiting request. That explanation is not verified.
- **G4. Slowness with `AntPathMatcher` regular expressions.** With the two patterns `/brand/**` and `/resource/**`,
  every request compiles a regular expression (Scope). All three checkers timed out on the random test, and `sc` and
  `classic` on the finding test. The `jmm` run of the finding test reported "The execution has hung": the thread dump
  shows the tested thread inside Lincheck's `Injections.lock` → `ArrayList.removeAll`, called from
  `ConcurrentHashMap.clear` (`out/logs/run1-two-patterns/`). This is a performance limit (L26-like), not a result.
  The tests switched to the single pattern `/**`.

## Notes
- Earlier versions, kept under `out/logs/`: `run1-two-patterns/` (G4); `run2-default-loop-bound/` (G1 and G2;
  F1 `jmm`/`sc` already failed there with `request(): null`); `run3-loop-bound-300/` (F2 with touch in thread 1:
  `jmm` F3, `sc` PASS (G2), `classic` PASS). The `classic` log of the swapped F2 run was written twice (two PASS runs
  with the same file; the second overwrote the first).
- `DynamicSecurityMetadataSourceTest.kt` is the version that ran (default loop settings). After the run only a
  comment was added inside `options()`.
- `FindingRulesLostReloadTest`'s `touch()` ignores its own result: its request may legitimately return `1:r1`, and
  without it an F1-type result of the reloading request could hide F2.
- Out of scope: the database read-modify-write of `lockStock` and the integration updates in
  `OmsPortalOrderServiceImpl` (lines 240, 290, 322). They look like lost-update races on the database, with no row
  lock and no conditional update. They need a database, and a fake would only test the fake's isolation level.
- `upstream/` was deleted after the work; `upstream-files.txt` lists the Java files at the commit.
