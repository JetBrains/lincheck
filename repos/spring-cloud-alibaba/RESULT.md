# alibaba/spring-cloud-alibaba — com.alibaba.cloud:spring-alibaba-nacos-config:2025.1.0.0, spring-cloud-starter-alibaba-nacos-discovery:2025.1.0.0, spring-cloud-alibaba-commons:2025.1.0.0 (with com.alibaba.nacos:nacos-api:3.1.1)

## Scope
JDK 17: the 2025.1.0.0 class files are version 61. That release is tag `2025.1.0.0`, commit
`09d0a1a767e21571fd5df83c57326e7b08ce14c6`. The jars were fetched without transitive dependencies
(`HUNT_INTRANSITIVE=1`), plus what class loading asked for: nacos-api 3.1.1 (the version in the release's BOM),
Spring Core/Beans/Context 7.0.1, Spring Cloud Commons 5.0.0, Commons Logging 1.3.5 and SLF4J API 2.0.17
(`coordinates.txt`, `fetch-commands.txt`). No upstream code was compiled.
The nacos-client jar was not fetched. Its `NacosNamingService` is replaced by a stateless fake
(`tests/FakeNacosNamingService.kt`).

The survey read the sources of the pinned commit `9bb0335d7f9109d7ab2394d269c0e69b156298e7` (a sparse clone, listed
in `upstream-files.txt`; the clone has been deleted). The release and the pinned commit differ for the two tested classes
only in `@Nullable` annotations, in `md5("")` (returns `""` instead of `null`), and in the null checks that the
default branch adds to `NacosServiceManager.getNamingService()` (see F2). Line numbers below are those of the release
sources (`sources/`).

The modules are Spring Boot starters: most of their concurrency is a `ConcurrentHashMap`, a Spring event, or a call into
the Nacos, Sentinel or RocketMQ client. These modules have no relaxed access mode (`lazySet`, `VarHandle`, `Unsafe`).
The brief's starting points were checked:

- `com.alibaba.cloud.nacos.refresh.NacosRefreshHistory` (nacos-config): the bounded history of config refreshes.
  The Nacos listener writes it and the actuator endpoint reads it. A plain `LinkedList` with no lock. Tested.
- `com.alibaba.cloud.nacos.NacosServiceManager` (nacos-discovery): the lazily built `NamingService` that the
  registry, the discovery client, `NacosWatch` and the health indicator share. Its shutdown runs on context close and
  on a restart. A `volatile` field with double-checked locking. The shutdown takes no lock. Tested.
- `NacosContextRefresher` (the listener map and the refresh counter): one `AtomicBoolean` CAS guards the
  registration. The listener's only shared state is the tested history.
- `com.alibaba.cloud.nacos.discovery.NacosWatch` (the running flag and the index): an `AtomicBoolean` CAS and a
  `ConcurrentHashMap`; `SmartLifecycle` runs start and stop one after the other.
- Sentinel adapters: static `ConcurrentHashMap`s, plus one static plain `HashMap` (`SentinelContractHolder`, left
  out, see the inventory). The Sentinel modules were not fetched.

Left out, with details in the inventory: `NacosConfigManager`, a static singleton that needs a `ConfigService` built
by reflection; classes that need RocketMQ, Druid, the Alibaba Cloud SDK or a Reactor scheduler; and startup-only maps.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `c.a.c.nacos.refresh.NacosRefreshHistory` | buffer | plain `LinkedList` (addFirst, trim to 20 with removeLast) returned live by `getRecords()`; per-instance `ThreadLocal<DateFormat>`; plain `MessageDigest`; no lock | `tests/NacosRefreshHistoryTest.kt`, `tests/FindingRefreshHistoryReadDuringAddTest.kt`, `tests/FindingRefreshHistoryLostRecordTest.kt` |
| `c.a.c.nacos.NacosServiceManager` | lazy init | `volatile` `NamingService`/`NamingMaintainService`; double-checked locking on `NacosServiceManager.class`; unlocked check-shutDown-clear in `nacosServiceShutDown()` | `tests/NacosServiceManagerTest.kt`, `tests/FindingServiceManagerGetDuringShutdownTest.kt` |
| `c.a.c.nacos.endpoint.NacosConfigEndpoint` | other | puts the live history list into its result map (`NacosConfigEndpoint.java:70`) | `tests/FindingRefreshHistoryReadDuringAddTest.kt` (reader side of F1: `records()` iterates `getRecords()` as the JSON writer does) |
| `c.a.c.nacos.registry.NacosAutoServiceRegistration` | state machine | Spring Cloud `AbstractAutoServiceRegistration` (`AtomicBoolean` running); `restart()` = stop + start | no: the shutdown side of F2, whose call chain was read; the rest is Spring Cloud Commons |
| `c.a.c.nacos.NacosConfigManager` | lazy init | static plain `INSTANCE` and `service`; double-checked locking on the class, with `INSTANCE` assigned before `createConfigService`; unsynchronised static check-then-act on `service` | no: static singleton, needs a `ConfigService` built by reflection (nacos-client), runs at startup |
| `c.a.c.nacos.refresh.NacosContextRefresher` | listeners | `AtomicBoolean` CAS for registration; `ConcurrentHashMap` of listeners; static `AtomicLong` refresh count | no: one CAS; its shared state is the tested history or a JDK atomic |
| `c.a.c.nacos.refresh.NacosSnapshotConfigManager` | cache | static `ConcurrentHashMap`; size check-then-evict | no: a `ConcurrentHashMap`; its comment says the size limit should never be reached ("Theoretically … will never be triggered") |
| `c.a.c.nacos.NacosPropertySourceRepository` | registry | static `ConcurrentHashMap` | no: delegates to `ConcurrentHashMap` |
| `c.a.c.nacos.annotation.NacosAnnotationProcessor` | listeners | `ConcurrentHashMap`s + `synchronized(this)` double-checked locking | no: the gap between getting the config and adding the listener depends on Nacos client internals; startup |
| `c.a.c.nacos.annotation.AbstractConfigChangeListener` (and `NacosPropertiesKeyListener`, `NacosConfigRefreshableListener`) | listeners | plain `lastContent` / target fields | no: the Nacos client notifies one listener wrapper at a time |
| `c.a.c.nacos.annotation.CustomDateDeserializer` | other | shared `SimpleDateFormat` | no: the race would be inside the JDK class |
| `c.a.c.nacos.refresh.NacosPropertySourceRefreshListener` | listeners | plain `HashMap` filled at startup | no: written only at startup |
| `c.a.c.nacos.proxy.druid.NacosDruidConfigFilter` | other | plain `HashSet` contains-then-add | no: needs Druid and the static `NacosConfigManager` |
| `c.a.c.nacos.discovery.NacosWatch` | state machine | `AtomicBoolean` CAS + `ConcurrentHashMap` of listeners | no: `SmartLifecycle` start/stop run one after the other; CAS-guarded |
| `c.a.c.nacos.discovery.NacosDiscoveryHeartBeatPublisher` | scheduler | real `TaskScheduler` thread; one `AtomicLong.getAndIncrement` | no: a real scheduler thread and a JDK atomic |
| `c.a.c.nacos.discovery.ServiceCache` | cache | static `ConcurrentHashMap` + plain static unmodifiable list | no: static state; documented as not real-time; the list is published whole |
| `c.a.c.nacos.loadbalancer.NacosLoadBalancer` | other | `volatile` `lastWarnLogTime` check-then-set; static `ipv6` string set at initialisation | no: only the throttling of a warning depends on the race |
| `c.a.c.sentinel.feign.SentinelContractHolder` | registry | static plain `HashMap` `METADATA_MAP`; put while Feign clients are built, read on every call (`SentinelInvocationHandler.java:102` at the pinned commit) | no: static state, Sentinel module not fetched; a read during a put happens only if Feign clients are built lazily |
| `c.a.c.sentinel.custom.BlockClassRegistry` | registry | static `ConcurrentHashMap`s | no: delegates to `ConcurrentHashMap` |
| `c.a.c.sentinel.custom.SentinelBeanPostProcessor` | cache | `ConcurrentHashMap` cache at startup | no: startup only |
| `c.a.c.circuitbreaker.sentinel.feign.CircuitBreakerRuleChangeListener` | listeners | plain fields (`properties`, `propertiesBackup`) written by the `RefreshScopeRefreshedEvent` handler | no: module not fetched; needs Spring Cloud's refresh machinery and a circuit-breaker factory |
| `c.a.c.stream.binder.rocketmq.integration.inbound.pull.RocketMQMessageSource` | queue | `synchronized` methods | no: needs RocketMQ; fully synchronised |
| `c.a.c.stream.binder.rocketmq.integration.inbound.pull.RocketMQAckCallback` | state machine | plain `acknowledged` checked outside `synchronized(messageQueue)` | no: needs RocketMQ; one thread handles each message |
| `c.a.c.stream.binder.rocketmq.metrics.InstrumentationManager` | registry | static `HashMap` filled at start | no: startup only |
| `c.a.c.sidecar.SidecarHealthChecker` | scheduler | periodic task on Reactor's `Schedulers.single()` | no: one scheduler thread |
| `c.a.c.scheduling.schedulerx.service.JobSyncService` | other | `synchronized` sync | no: needs the Alibaba Cloud SDK; synchronised |

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `NacosRefreshHistoryTest` (v1, `out/logs/v1-missing-slf4j/`) | `com.alibaba.cloud.nacos.refresh.NacosRefreshHistory` | add/records/size | CRASH | CRASH | CRASH | WRONG-TEST (`NoClassDefFoundError: org/slf4j/LoggerFactory`; SLF4J fetched, then re-run) |
| `NacosRefreshHistoryTest` | `com.alibaba.cloud.nacos.refresh.NacosRefreshHistory` | add(2..3)/records/size; 8 random scenarios × 1000, 2 threads × 2 ops, 1 before, 1 after | FAIL (29 s: `add(2)` ‖ `records(): ConcurrentModificationException`) | FAIL (83 s: "Expected to replay event … Write(Date::fastTime …)", tool gap 1) | FAIL (87 s, same) | BUG-SC (F1); sc/jmm TOOL-GAP |
| `FindingRefreshHistoryReadDuringAddTest` | `com.alibaba.cloud.nacos.refresh.NacosRefreshHistory` | `add2` / `add3` ‖ `records` / `size` | FAIL (11 s) | FAIL (23 s: `add2`/`add3` throw NPE in `Locale.initDefault`, tool gap 2) | FAIL (31 s, same) | BUG-SC (F1); sc/jmm TOOL-GAP |
| `FindingRefreshHistoryLostRecordTest` (v1, `out/logs/v1-format-ignored/`) | `com.alibaba.cloud.nacos.refresh.NacosRefreshHistory` | `add2` ‖ `add3` / `records`, `size` | PASS (97 s, 10 000 invocations, not exhausted; tool gap 3) | FAIL (44 s, NPE in `Locale.initDefault`, tool gap 2) | FAIL (38 s, same) | TOOL-GAP (superseded by v2) |
| `FindingRefreshHistoryLostRecordTest` (v2) | `com.alibaba.cloud.nacos.refresh.NacosRefreshHistory` | `add2` ‖ `add3` / `records`, `size` | FAIL (20 s) | not run (tool gap 1 with this guarantee set) | not run | BUG-SC (F1) |
| `NacosServiceManagerTest` | `com.alibaba.cloud.nacos.NacosServiceManager` | get/shutdown; 8 random scenarios × 1000, 2 threads × 2 ops, 1 before, 1 after | FAIL (17 s) | FAIL (21 s) | FAIL (18 s: minimized to `get(): null` ‖ `shutdown()`) | BUG-SC (F2) |
| `FindingServiceManagerGetDuringShutdownTest` | `com.alibaba.cloud.nacos.NacosServiceManager` | `get` / `get` ‖ `shutdown` / `get` | FAIL (12 s) | FAIL (16 s) | FAIL (26 s) | BUG-SC (F2) |
| `ToolGapIgnoredSectionClockTest` (`sc`, `scThreadLocal`) | reductions of tool gap 1 | `stampAndCount` ‖ `stampAndCount` | not run | PASS (8 s, 2 executions, exhausted) / PASS (12 s, 3 executions, exhausted) | not run | not a reproducer (tool gap 1 has none) |

No log contains `VerifyError` or `Failed to retransform`. Every run except the v1 crash, the first
`NacosRefreshHistoryTest` run and `ToolGapIgnoredSectionClockTest` used
`HUNT_JVM_ARGS=-Dsun.reflect.inflationThreshold=2147483647` (nacos-api's `NamingFactory` and Spring use reflection).

## Findings
### F1. NacosRefreshHistory shares a plain LinkedList between the config listener and the actuator endpoint: a read during an add throws ConcurrentModificationException, and two adds can leave an uncounted record — BUG-SC
- Tests: `tests/FindingRefreshHistoryReadDuringAddTest.kt`, `tests/FindingRefreshHistoryLostRecordTest.kt` (and
  `tests/NacosRefreshHistoryTest.kt`). Logs:
  `out/logs/com.alibaba.cloud.nacos.refresh.FindingRefreshHistoryReadDuringAddTest.classic.log`,
  `out/logs/com.alibaba.cloud.nacos.refresh.FindingRefreshHistoryLostRecordTest.classic.log`.
- Scenario and observed results (classic):
  ```
  | add2(): void |                                               |
  | add3(): void | records(): ConcurrentModificationException #1 |
  | size(): 2    |                                               |
  ```
  ```
  | add2(): void   | add3(): void |
  | records(): [3] |              |
  | size(): 1      |              |
  ```
  Sequentially, the reader sees `[2]` or `[3, 2]`, and two adds leave `[3, 2]` or `[2, 3]` with size 2.
- Explanation: `addRefreshRecord` (`NacosRefreshHistory.java:71-77`) calls `records.addFirst` and `size()`/`removeLast`
  on `private final LinkedList<Record> records` (line 40) without a lock. `getRecords()` (lines 79-81) returns the
  live list. `NacosContextRefresher.java:125` writes from the Nacos notification thread.
  `NacosConfigEndpoint.java:70` hands the list to the JSON writer on a web thread.
  JDK 17 `LinkedList.linkFirst` (lines 130-138) writes `first`, `size++` and `modCount++` as plain
  read-modify-writes. The iterator checks `modCount` against its saved copy (lines 879, 892, 968-970), so an add
  between two `next()` calls throws. Two `size++` that read the same value lose one increment: both nodes stay
  linked, but `size` is 1. These are plain interleavings, not a weak-memory effect.
- Contract: no documentation says that the class is thread-safe. But the maintainers treat it as shared between threads.
  Issue #652 and PR #668 ("fix thread-unsafe in NacosRefreshHistory", merged 2019-05-27: "Fixed thread-unsafe may
  happen … Specific in NacosRefreshHistory class") moved the `DateFormat` into a `ThreadLocal` and left the list
  unguarded. The endpoint and the listener run on different threads by construction.
- Hardware: not applicable (an interleaving bug; `herd` not run).
- Upstream: not found. Related: #652 and #668 (only the `DateFormat`), and #3853 (md5 length). The same code is on
  the default branch at the pinned commit (lines 41, 72-78, 80-82).
- Confidence: medium-high for the read during an add: one config change during one endpoint request.
  Lower for two concurrent adds: the Nacos 3.1.1 client runs the listeners of one sync task (3000 configs by default)
  on one thread at a time. Only `classic` is evidence: sc/jmm fail on the `SimpleDateFormat` constructor (tool gaps 1 and 2).
  sc/jmm evidence would raise it; both gaps block it.

### F2. NacosServiceManager.getNamingService() returns null while nacosServiceShutDown() runs — BUG-SC
- Tests: `tests/FindingServiceManagerGetDuringShutdownTest.kt` (and `tests/NacosServiceManagerTest.kt`). Logs:
  `out/logs/FindingServiceManagerGetDuringShutdownTest.{classic,sc,jmm}.log`.
- Scenario and observed results (identical under classic, sc and jmm):
  ```
  | get(): service |                  |
  | get(): null    | shutdown(): void |
  | get(): service |                  |
  ```
  Sequentially, every `get` returns a service: S1 before the shutdown, a newly built one after it.
- Explanation: `getNamingService()` (`NacosServiceManager.java:44-49`) reads the `volatile` field `namingService`
  (line 40) for its null check (line 45) and again for its return (line 48), outside the class lock that
  `buildNamingService` (lines 86-95) holds. `nacosServiceShutDown()` (lines 115-124) checks the field (116), calls
  `shutDown()` (117) and sets it to `null` (118) without the lock. A clear between the two reads makes the getter return `null`.
  The callers dereference the result at once: `NacosServiceDiscovery.java:58` (`namingService().selectInstances`),
  `NacosDiscoveryHealthIndicator.java:62`, `NacosServiceRegistry` and `NacosWatch`. The shutdown runs in
  `NacosServiceRegistry.close()` (lines 118-125), which `AbstractAutoServiceRegistration.stop()` calls
  (spring-cloud-commons 5.0.0, line 310). Two paths reach it while requests are served:
  `NacosGracefulShutdownDelegate` stops the registration and then waits for requests in flight (lines 69-72), and
  `NacosAutoServiceRegistration.restart()` does stop + start on a change of the discovery properties (lines 110-117).
- Contract: none written. `getNamingService()` has no documented null result, and the default branch now
  rejects one (`throw new IllegalStateException("NamingService is not initialized")`). The callers assume a service.
- Hardware: not applicable (an interleaving bug).
- Upstream: not found for the concurrent case. #1981, #2185 and #2283 are sequential double-shutdown NPEs, fixed by
  the null checks. PR #4286 (unmerged) handles exceptions during the shutdown. On the default branch (pinned
  `9bb0335d`, lines 45-57) the same interleaving makes the getter throw `IllegalStateException` (line 54), or return
  `null` when the clear falls between the second and third reads. This is by reading the code, not by running it.
- Confidence: medium. The window is the shutdown at context close or restart, while request threads still call
  the discovery client. The graceful-shutdown wait widens it.

## Tool gaps and limitations met
1. **Replay divergence with an ignored `ThreadLocal.get`** (sc/jmm, false failure, "You've caught a bug in
   Lincheck"): with `ignore()` on `java.lang.ThreadLocal.get`, the supplier's `new SimpleDateFormat(...)` stores
   `Calendar.getTime()`'s `Date` (`SimpleDateFormat.initializeDefaultCentury`: the real clock minus 80 years). The
   checker records that write and fails on replay: `Expected to replay event … Write(Date@39::fastTime,
   -727516190514) but got Write(Date@39::fastTime, -727516189027)`. The minimizer reduced it to a single `add(2)`.
   Two reductions in `tests/ToolGapIgnoredSectionClockTest.kt` passed (an ignored user method that stores
   `System.nanoTime()`, and an ignored `ThreadLocal.get` with a supplier that allocates a stamp), so there is no
   reproducer. The gap needs more of the JDK path under the `SimpleDateFormat` constructor.
2. **`Locale.getDefault()` reads a static as null** (sc/jmm, false failure; easyexcel G2 family): when the
   `SimpleDateFormat` constructor is analysed, `Locale.initDefault` throws `NullPointerException: Cannot invoke
   "java.util.Locale.getLanguage()" because "<local13>" is null` (`Locale.java:1012`). Every add of the finding tests
   with the narrow guarantee set fails this way.
3. **`classic` misses the lost update when the `SimpleDateFormat` constructor is analysed** (classic, missed
   interleaving): v1 of `FindingRefreshHistoryLostRecordTest` passed 10 000 invocations without exhausting the
   exploration. With the constructor inside an ignored section (v2), it fails in 20 s. The constructor's long loops
   before the racing `addFirst` look like the L24 (b) family.

Also: the `DateFormat.format` guarantee of `ignoreFormatAndDigest()` did not take effect under classic. The trace
shows `SimpleDateFormat.format` analysed. This cost only time and is documented in the test's KDoc.

## Notes
- Fakes, all in `tests/`: `com.alibaba.nacos.client.naming.NacosNamingService` (`FakeNacosNamingService.kt`), a stateless
  implementation of the nacos-api 3.1.1 `NamingService` interface. `NamingFactory` (`NamingFactory.java:57-59`)
  loads it by name. Its `shutDown()` does nothing, and the other methods throw. `FixedDiscoveryProperties` overrides only
  `getNacosProperties()` to return empty `Properties`. Neither touches the manager's state. Reflection in
  `NamingFactory` runs as ignored sections.
- The history tests live in package `com.alibaba.cloud.nacos.refresh`, because `NacosRefreshHistory.Record` is
  package-private.
- `explanations/F1.md` mentions a second outcome of two concurrent adds that no run showed: a lost node with both
  increments, after which loops throw `NullPointerException`. It is derived from `LinkedList.linkFirst` and is
  labelled as derived.
- Observation, not tested: after `nacosServiceShutDown()`, any later `getNamingService()` builds a new service, so
  calls during the graceful-shutdown wait re-create a `NamingService` (sequential behaviour, read from the code).
- Budget: 15 `hunt-*` calls (2 fetch, 4 compile, 6 `hunt-run-class`, 3 `hunt-run`), no herd, no jcstress. Two
  structures.
