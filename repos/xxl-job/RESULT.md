# xuxueli/xxl-job — github:xuxueli/xxl-job@693d276 (xxl-job-admin) + com.xuxueli:xxl-job-core:3.5.0

JDK 17. The executor library `xxl-job-core` is published: 3.5.0 is the newest release (release notes dated 2026-10-01, Maven Central metadata
2026-10-09), and its sources jar is identical, file for file, to `xxl-job-core/src/main/java` at the pinned commit (`diff -r`). The
scheduling center `xxl-job-admin` is not published: its sources at the pinned commit `693d27640be76d02ed7214ede57ce75f7f9ebb71`
(the head of `master` on 2026-12-12; one documentation commit after `3bebfc1609`, which updates the 3.5.0 release
notes) were compiled with `hunt-javac`. The 46 files in `java-src/` are the transitive closure of the three tested classes inside
`xxl-job-admin`, copied unmodified. They compile against the versions the root `pom.xml` selects: xxl-job-core 3.5.0,
xxl-tool 2.5.2, Spring 7.0.9 (context, context-support, tx), MyBatis 3.5.19, FreeMarker 2.3.34,
jakarta.annotation-api 3.0.0, jakarta.mail-api 2.1.5 (`coordinates.txt`). No stubs.

Budget: 7 of the 18 `hunt-*` calls: 1 fetch, 1 `hunt-javac`, 1 compile, 4 `hunt-run-class`. No jcstress run (all
three findings are plain interleavings).

## Scope
XXL-JOB is a distributed scheduler: a Spring Boot scheduling center (`xxl-job-admin`, MySQL, MyBatis) triggers jobs
over HTTP on executors that embed `xxl-job-core` (Netty server, job threads). The survey grep of `GUIDE-RUN3.md` §2
over `xxl-job-core/src/main` and `xxl-job-admin/src/main` (the samples are out of scope) matched 19 files; the files
with their own coordination are in the inventory below. Most concurrency of the project is threads and thread pools
around database work. The in-memory structures with their own logic are few, and three of them are reachable without
a database or a running server:

- `JobScheduleHelper`'s time ring (`ringData`): a `ConcurrentHashMap` of plain `ArrayList`s. The schedule thread gets
  a second's list (`computeIfAbsent`) and adds a job to it afterwards (`pushTimeRing`, lines 302-311); the ring
  thread removes and copies the lists once per second (lines 214-231). Category (c): check-then-act on shared state.
- `ExecutorRouteLRU` and `ExecutorRouteLFU`: route strategies whose per-job `LinkedHashMap` (access order) and
  `HashMap` are shared, without a lock, by all trigger-pool threads through a static `ConcurrentHashMap`.
  Category (c).

How the tests drive them (`tests/XxlJobSupport.kt`), at the class level as `GUIDE-RUN3.md` §2.4 asks:

- Time ring: `push(job)` calls the private `pushTimeRing(10, job)` through a `MethodHandle`; `beat(second)` runs the
  ring thread's loop body of lines 214-231 with the `catch` of line 245, copied statement by statement (only the log
  call of line 226 is left out) into `ringBeat`, on the real `ringData` map of the same `JobScheduleHelper`. The body
  is copied because it exists only inside the anonymous `Runnable` that `start()` gives a real thread with wall-clock
  sleeps (lines 199-253). One schedule thread and one ring thread, as `start()` creates them: the operations are in
  the non-parallel groups `schedule` and `ring`.
- Routers: `route()` calls the public `route(int jobId, List<String> addressList)` that `route(TriggerRequest,
  XxlJobGroup)` delegates to (ExecutorRouteLRU.java:76-78, ExecutorRouteLFU.java:74-76) and returns `ok` when it gets an
  online executor, otherwise the address or the exception's class name. The routers keep their state in static fields;
  every test instance first puts that state where the router's own daily clear leaves it at Lincheck's clock (an
  empty job map, `CACHE_VALID_TIME` = 1337 + one day, set through `VarHandle`s), so no invocation sees another's
  leftovers. Sequentially `route()` always returns `ok`, whatever the static state.
- `warmUp()` runs the `invokedynamic` string concatenation of `pushTimeRing`, the method-handle adaptation, the
  stream classes and the routers' class initialisation once outside Lincheck.

Left out (details in the inventory): everything in `xxl-job-core` — `JobThread` and the job-thread registry start real
threads and need the static `XxlJobExecutor` singleton, which only `start()` sets up together with the Netty server and
the callback threads; the callback queue is `com.xxl.tool.concurrent.MessageQueue` from the separate repository
xuxueli/xxl-tool. In `xxl-job-admin`: the helpers that loop over database queries in their own threads
(`JobRegistryHelper`, `JobCompleteHelper`, `JobFailAlarmMonitorHelper`, `JobLogReportHelper`), the trigger pools'
timeout statistics, and the round-robin counter (a heuristic with a random start, no promised result).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.xxl.job.admin.business.scheduler.thread.JobScheduleHelper` (time ring `ringData`) | scheduler | `ConcurrentHashMap<Integer, ArrayList>`: `computeIfAbsent` then plain `add` (schedule thread) against `remove` then stream copy (ring thread) | `tests/TimeRingTest.kt`, `tests/FindingTimeRingLostTriggerTest.kt` |
| `com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLRU` | cache | static `ConcurrentHashMap` of per-job `LinkedHashMap`s in access order, read and changed without a lock; static plain `CACHE_VALID_TIME` | `tests/FindingRouteLruTest.kt` |
| `com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLFU` | cache | static `ConcurrentHashMap` of per-job `HashMap`s of use counts, read and changed without a lock; static plain `CACHE_VALID_TIME` | `tests/FindingRouteLfuTest.kt` |
| `com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteRound` | counter | static `ConcurrentHashMap<Integer, AtomicInteger>`: `get`, `addAndGet`, `put`; random start (line 32) | no: a load-balancing heuristic with a random start; concurrent calls may pick the same executor, but no order is promised |
| `com.xxl.job.admin.business.scheduler.thread.JobTriggerPoolHelper` | counter | `volatile` minute stamp + `volatile ConcurrentHashMap<Integer, AtomicInteger>` timeout counts, cleared when the minute changes; two `ThreadPoolExecutor`s | no: statistics for choosing the fast or slow pool (approximate by nature), wall clock and thread pools |
| `com.xxl.job.admin.business.scheduler.thread.JobRegistryHelper` | cache | two `volatile` maps (`appname2GroupCache`, `id2GroupCache`) replaced one after the other (lines 134-135) by a `CyclicThread`; registrations on a thread pool | no: every step is a MyBatis query through the static `XxlJobAdminBootstrap`; a reader can pair the new appname map with the old id map for an instant (noted, not tested) |
| `com.xxl.job.admin.business.scheduler.thread.JobCompleteHelper` | scheduler | `ThreadPoolExecutor` for callbacks + `CyclicThread` lost-job monitor | no: database work only |
| `com.xxl.job.admin.business.scheduler.thread.JobFailAlarmMonitorHelper` | scheduler | `CyclicThread`; claims a log row with a compare-and-set in SQL (`updateAlarmStatus`) | no: the coordination is in the database |
| `com.xxl.job.admin.business.scheduler.thread.JobLogReportHelper` | scheduler | `CyclicThread` + `AtomicLong` used by that one thread | no: one thread, database work |
| `com.xxl.job.admin.business.scheduler.config.XxlJobAdminBootstrap` (`getExecutorBiz`) | cache | static `ConcurrentHashMap`: `get`, create, `put`, `clear()` above 1000 entries | no: a duplicate client is harmless (stateless HTTP proxies) |
| `com.xxl.job.admin.framework.util.I18nUtil` | lazy init | plain static `prop` loaded on first use, plain static singleton | no: racy but idempotent load of a `Properties` (internally a `ConcurrentHashMap`) at start-up |
| `com.xxl.job.core.thread.JobThread` | other (job worker) | `LinkedBlockingQueue` + `ConcurrentHashMap.newKeySet()` dedup; `volatile toStop`; plain `running`, `stopReason`, `idleTimes` | no: a `Thread` subclass whose `run()` needs the static `XxlJobExecutor` singleton (callbacks, idle removal) and polls with 3-s timeouts; observed in the source only: `toStop()` writes `stopReason` after the volatile flag (lines 77-78), so a killed job's callback can read `null` as the reason |
| `com.xxl.job.core.executor.XxlJobExecutor` (job-thread and job-handler registries) | registry | `ConcurrentHashMap` `put`/`remove`/`get`; `registJobThread` starts a thread; static plain singleton set in `start()` | no: `registJobThread` starts a real `JobThread`; the registry operations themselves are single map calls |
| `com.xxl.job.core.openapi.executor.impl.ExecutorBizImpl` (`trigger`) | other | check-then-act on the job-thread registry: `loadJobThread`, then `registJobThread` (lines 52, 155) | no: needs the static executor singleton and starts threads; two concurrent first triggers of one job start two threads and the second kills the first — known upstream as #2375, closed by the maintainer as not a production case |
| `com.xxl.job.core.thread.TriggerCallbackThreadHelper` | queue | `volatile` `com.xxl.tool.concurrent.MessageQueue` + `CyclicThread` retry thread + callback files | no: the queue is xxl-tool's (separate repository), plus HTTP and file I/O |
| `com.xxl.job.core.server.EmbedServer` | other | Netty event loops + `ThreadPoolExecutor` (0..200 threads) for requests | no: a network server; its pool is why `ExecutorBizImpl.trigger` runs concurrently |
| `com.xxl.job.core.glue.GlueFactory` | cache | plain static singleton (replaced at start-up) + `ConcurrentHashMap` class cache, `get` then `putIfAbsent` | no: a duplicate Groovy compile is harmless; class loading is out of scope |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` does not pass, then `classic` if `sc` does
not pass. Loop detection raised in every test (`loopBound = 300`, `loopIterationsBeforeThreadSwitch = 100`) for the
16-bucket walks of the hash maps. `TimeRingTest`: 8 random scenarios × 1000 invocations, 2 threads × 2 operations,
1 before, 1 after, with minimization. Finding tests: one custom scenario, 5000 invocations (10000 for LFU), no
minimization.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| TimeRingTest | com.xxl.job.admin.business.scheduler.thread.JobScheduleHelper | push(job) (schedule thread), beat(second) (ring thread), random | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingTimeRingLostTriggerTest | com.xxl.job.admin.business.scheduler.thread.JobScheduleHelper | init push(3); push(2) ‖ beat(10); post beat(11) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingRouteLruTest | com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLRU | init route(); route() ‖ route(); post route() | FAIL | FAIL | TIMEOUT | BUG-SC (F2) |
| FindingRouteLfuTest | com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLFU | route() ‖ route(); post route() | FAIL | TIMEOUT | FAIL | BUG-SC (F3) |

Reported outcomes (logs in `out/logs/<Class>.<method>.log`):
- `TimeRingTest`, minimized, all three checkers: `push(2)` before; `beat(11): error: ConcurrentModificationException ‖
  push(2)` (`jmm` minimized further, without the `push(2)` before).
- `FindingTimeRingLostTriggerTest`: `classic` and `sc`: `beat(10): [3]`, `beat(11): []` — job 2 lost; `jmm`:
  `beat(10): error: ConcurrentModificationException`, `beat(11): []` — jobs 3 and 2 lost.
- `FindingRouteLruTest`: `classic` and `sc`: one parallel `route(): ConcurrentModificationException`; `jmm` did not
  finish its exploration in 120 s.
- `FindingRouteLfuTest`: `classic`: one parallel `route(): IndexOutOfBoundsException`; `jmm`: `route():
  NullPointerException` (see F3: a read-read incoherent execution, not evidence by itself); `sc` did not finish in
  120 s.

## Findings

### F1. A job pushed into the time ring while the ring thread takes out the same second is never triggered — BUG-SC
- Tests: `tests/FindingTimeRingLostTriggerTest.kt` (lost job), `tests/TimeRingTest.kt` (the
  `ConcurrentModificationException` variant); logs `out/logs/FindingTimeRingLostTriggerTest.{jmm,sc,classic}.log`,
  `out/logs/TimeRingTest.{jmm,sc,classic}.log`. Plain-language write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (`classic` and `sc`):

  | Thread 1 (schedule thread) | Thread 2 (ring thread) |
  |---|---|
  | *before:* push(3): void | |
  | push(2): void | beat(10): [3] |
  | *after:* beat(11): [] | |

  Sequentially job 2 is triggered exactly once: `beat(10) = [3, 2]` and `beat(11) = []`, or `beat(10) = [3]` and
  `beat(11) = [2]`. `jmm` reported `beat(10): error: ConcurrentModificationException`, `beat(11): []`; the random test
  shows the same exception under `classic` (`push(2)` before; `beat(11) ‖ push(2)`).
- Explanation: `pushTimeRing` (schedule thread, created at JobScheduleHelper.java:52, calls at lines 119 and 134) gets
  the second's list with `ringData.computeIfAbsent(ringSecond, k -> new ArrayList<>())` (lines 304-306) and then calls
  the plain `ringItemList.add(jobId)` (line 309). The ring thread (line 199) runs `ringData.remove(...)` (line 221),
  `CollectionTool.isNotEmpty` (line 222) and `ringItemList.stream().distinct().toList()` (line 224) on the same
  `ArrayList`. Classic trace: the schedule thread is inside `add` (after `modCount++`, before the element store); the
  ring thread removes the list, copies `[3]` and finishes; the schedule thread stores 2 into a list that is no longer
  in the map; the next beat's look-back at second 10 (line 220) finds nothing, because the list itself was removed.
  Random-test trace: the add runs between the stream spliterator's `getFence()` (which records `modCount`) and its
  final `modCount` check, so the copy throws; the `catch` at line 245 only logs, and every job of the removed lists
  is dropped. The job's next trigger time was already moved forward in the database (lines 138, 148-153), so the lost
  run is not retried or treated as a misfire. Both threads wake up at full seconds (lines 181 and 207). Under `jmm`
  the ring thread can also see the list's `size` without the `modCount` or elements written before it (no
  happens-before from the plain `add` to the ring thread), which gives the same outcomes.
- Contract: the v3.3.0 release notes on the time ring: "调度时间轮组件强化，保障不重不漏 … 时间轮转动时校验临近刻度，避免极端情况下遗漏刻度"
  ("time ring strengthened, guaranteeing neither repeats nor misses … checks the adjacent ticks to avoid missing
  ticks in extreme cases"; `doc/XXL-JOB官方文档.md`, line 2947 at the pinned commit). The comment at line 220 states the
  same goal ("避免调度遗漏", "avoid missing a schedule").
- Hardware: not needed; a plain interleaving.
- Upstream: known and disputed. Issue #2877 (2022, "时间轮有并发问题，极端情况下丢失调度") and #3527 (2024, the same
  get / remove / add interleaving) and pull requests #2892 and #3528 report it. The maintainer closed #2877 on
  2025-11-19 ("新版本代码有针对性优化，另外问题无法复线", "newer code has a targeted optimisation; cannot reproduce") and
  #3528 on 2025-08-23 ("ringThread 单线程运行，针对 ringData 操作时全局串行逻辑，并不存在并发 remove和get。理论上该问题不存在",
  "the ring thread runs alone, ringData operations are serial, there is no concurrent remove and get; in theory the
  problem does not exist"). The "optimisation" is `computeIfAbsent`, which fixes the get-then-put race of #3388 but not
  this one; `pushTimeRing` runs on the schedule thread, not on the ring thread. Unchanged on master.
- Confidence: high that the interleaving is real and breaks the documented promise. The window is short (a push into
  the very second the ring thread is removing), which is why it shows up only under load (#3527 reports losses above
  10,000 second-level jobs).

### F2. Two triggers of one job routed at the same time make `ExecutorRouteLRU.route` throw `ConcurrentModificationException` — BUG-SC
- Test: `tests/FindingRouteLruTest.kt`; logs `out/logs/FindingRouteLruTest.{jmm,sc,classic}.log`. Plain-language
  write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (`classic` and `sc`):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* route(): ok | |
  | route(): ok | route(): ConcurrentModificationException |
  | *after:* route(): ok | |

  `route()` is `route(2, [e1, e2])`; sequentially it always returns an online executor (`ok`).
- Explanation: the router is the single instance in `ExecutorRouteStrategyEnum.LEAST_RECENTLY_USED`
  (ExecutorRouteStrategyEnum.java:17), called for every trigger at JobTrigger.java:181 on the trigger pools (10 core
  threads each, JobTriggerPoolHelper.java:30-31, 49-50). The per-job map is a plain `LinkedHashMap` with
  `accessOrder = true` (ExecutorRouteLRU.java:47), shared through the static `ConcurrentHashMap` (line 28) without a
  lock. Classic trace: thread 2 walks `lruItem.keySet()` (line 59; the iterator remembered `modCount` 3); thread 1
  runs a whole `route`, whose `lruItem.get(eldestKey)` (line 72) moves the oldest entry to the end and increments
  `modCount`; thread 2's next `next()` throws. With other timings the same unsynchronised `put`/`get` pairs can also
  make line 72 return `null` ("Address Router Fail.").
- Consequence: the exception leaves `processTrigger` (JobTrigger.java:181) and is only logged
  (JobTriggerPoolHelper.java:124-125). The log row saved at JobTrigger.java:152 keeps `trigger_code = 0`,
  `handle_code = 0`, which neither `findFailJobLogIds` (retry and alarm) nor `findLostJobIds` (lost-job monitor) selects
  (`XxlJobLogMapper.xml`, lines 233-259 at the pinned commit): no retry, no alarm, a log entry that never ends.
- Contract: no Javadoc beyond the algorithm ("单个JOB对应的每个执行器，最久为使用的优先被选举", ExecutorRouteLRU.java:15). The
  concurrent use is evident: one router for all trigger threads, "调度采用线程池方式实现" (triggering runs on a thread
  pool, `doc/XXL-JOB官方文档.md`, line 1588), and the outer map is a `ConcurrentHashMap` filled with `putIfAbsent`
  (line 48), which only matters for two calls with the same job. The documented strategy is "最久未使用的机器优先被选举"
  (the machine unused longest is chosen, doc line 1168); an exception is no choice at all.
- Hardware: not needed; a plain interleaving.
- Upstream: not found (issues and pull requests searched for LRU, LinkedHashMap, ExecutorRouteLRU, jobLRUMap,
  concurrency; #435 and the experimental change are about other LRU behaviour). Unchanged on master.
- Confidence: high that the behaviour is real. Medium-high that it matters: it needs two triggers of the same job in
  the router at once (a job that fires faster than its triggers are processed, or a manual, API, retry or child-job
  trigger that meets a scheduled one).

### F3. The first two triggers of a job routed at the same time make `ExecutorRouteLFU.route` throw `IndexOutOfBoundsException` — BUG-SC
- Test: `tests/FindingRouteLfuTest.kt`; logs `out/logs/FindingRouteLfuTest.{jmm,sc,classic}.log`. Plain-language
  write-up: `explanations/F3.md`, `stories/F3.json`.
- Scenario and results (`classic`):

  | Thread 1 | Thread 2 |
  |---|---|
  | route(): ok | route(): IndexOutOfBoundsException |
  | *after:* route(): ok | |

  `route()` is `route(2, [e1])` with no use counts for job 2 yet; sequentially it always returns `e1`. With one
  executor the random start count of line 47 is always 0, so the test is deterministic.
- Explanation: the per-job map is a plain `HashMap` (ExecutorRouteLFU.java:40), shared through the static
  `ConcurrentHashMap` (line 26) after `putIfAbsent` (line 41, commented "避免重复覆盖", "avoid overwriting each other").
  Classic trace: thread 1's `put("e1", 0)` (line 47) has linked the entry into its bucket but not yet incremented
  `size`; thread 2 finds the entry with `containsKey`/`get` (line 46) and puts nothing, its key walk (line 52) returns
  nothing because the iterator starts only when `size > 0`, `new ArrayList<>(lfuItemMap.entrySet())` (line 64) is sized
  by `size()` = 0, and `lfuItemList.get(0)` (line 67) throws. The `jmm` run failed with a `NullPointerException` at
  line 68 in an execution where thread 2 reads the entry's value as 1 (line 46) and later as `null` (line 68): a
  backwards pair of plain reads of one field that JAM21 allows but no hardware produces (`JMM-SPEC-ONLY` shape), so
  that run is not evidence by itself; the classic interleaving is.
- Consequence and contract: as in F2 (same caller, same lost trigger and stuck log row); documented strategy
  "使用频率最低的机器优先被选举" (the least used machine is chosen, doc line 1167).
- Hardware: not needed; a plain interleaving.
- Upstream: not found (searched for LFU, ExecutorRouteLFU, jobLfuMap, IndexOutOfBoundsException, concurrency).
  Unchanged on master.
- Confidence: high that the behaviour is real. Medium that it matters: it needs the first two routings of a job (a new
  job, or right after the router's daily clear, ExecutorRouteLFU.java:32-35) to overlap. Concurrent calls on an
  existing map lose count increments (line 68) in the same way, which skews the choice but throws nothing.

## Tool gaps and limitations met
- `FindingRouteLruTest.jmm` and `FindingRouteLfuTest.sc` did not finish in 120 s, while the other experimental run
  of the same test failed within 65 s. The two routes walk a `ConcurrentHashMap`, a `HashMap`/`LinkedHashMap`, list
  iterators and (LFU) `Random` and a comparator lambda; the event-structure exploration of these executions is large.
  Recorded as TIMEOUT, not re-run with a longer timeout.
- No regression of the fixed defects was seen: the method-handle call of the private `pushTimeRing`, `VarHandle`
  writes of the routers' static fields in the test constructor, the JDK stream pipeline inside an operation and
  `java.util.Random` inside the code under test all ran under the three checkers.

## Notes
- The ring thread's loop body is copied into the test (`ringBeat`, `tests/XxlJobSupport.kt`), statement by statement;
  the push side is the library's own private method. The copy is needed because the body exists only inside the
  anonymous `Runnable` of `start()`, which needs a real thread, wall-clock sleeps and `Calendar` (lines 199-219).
- `findings.json` lists the three findings as `BUG-SC`; none is a relaxed-memory finding, so no herd7 or jcstress
  test was written.
- `upstream/` (the sparse clone) was deleted after the run; `upstream-files.txt` lists the repository's source files.
