# conductor-oss/conductor — org.conductoross:conductor-core:3.33.3, conductor-common:3.33.3, conductor-ai:3.33.3, conductor-agentspan:3.33.3

## Scope
JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` on every script call): the 3.33.3 class files are
version 65. The newest release by number, 3.34.12, is compiled for Java 25 (class version 69) and loads on neither
JDK 17 nor JDK 21, so the tests use 3.33.3, a maintenance release published the same day (tag `v3.33.3`, commit
`ced7a993946ca618f7d8a0fd97455c7e06c6a4ec`). Fetched without transitive dependencies (`HUNT_INTRANSITIVE=1`), plus
the jars class loading asked for: Caffeine 3.2.3, Jackson 2.18.8, Spring Web/WebMVC/Core/JCL 6.2.18, SLF4J API
2.0.17 (`coordinates.txt`, `fetch-commands.txt`). No stubs, no compiled upstream code.

The survey read the sources of the pinned commit `1b1cce2c6ddf6ffbc19de732c3c29870762a3818` (sparse clone, 1,769
Java/Kotlin files listed in `upstream-files.txt`; the clone is deleted). The three tested classes are byte-identical
in the 3.33.3 sources jar, at the pinned commit and in 3.34.12, except `AgentSSEEvent` (Jackson 2 instead of
Jackson 3 imports). Line numbers below are those of the 3.33.3 sources jar (`sources/`); for
`WorkflowExecutorOps` the pinned commit has other line numbers (release and delete at 812–813, the terminate
`finally` at 1003–1004).

Conductor is a server: almost all of its concurrency is a `ConcurrentHashMap`, a `volatile` flag, a thread pool or
a broker/database client. No relaxed access mode (`lazySet`, `setRelease`, `VarHandle`, `Unsafe`) appears in the
production code. Three classes have their own coordination logic and run without a server:

- `com.netflix.conductor.core.sync.local.LocalOnlyLock` (conductor-core): the `local_only` workflow execution lock,
  the default of the server's `application.properties` (`conductor.workflow-execution-lock.type=local_only`, line
  20). One fair `ReentrantLock` per workflow id in a static Caffeine cache. The brief's starting point. Tested with
  the lease-less `acquireLock(id, timeToTry, unit)`: the lease overload schedules a job on the class's static thread
  pool. The static cache is emptied at the start of every invocation through the package-private `cache()`
  (`@VisibleForTesting`).
- `org.conductoross.conductor.ai.agentspan.runtime.service.AgentStreamRegistry` (conductor-agentspan): the
  per-execution event buffer behind the agent SSE stream and the in-process `openStream` of embedded clients.
- `com.netflix.conductor.core.dao.InMemoryWorkflowMessageQueueDAO` (conductor-core): the workflow message queue used
  when no Redis-backed one is configured.

Left out (details in the inventory): `SemaphoreUtil` (the brief's second hint) delegates every call to a JDK
`Semaphore`; the system task workers are thread pools and pollers; `InMemoryJedisCommands` is documented as a test
double; the Redis, Postgres, SQLite, Cassandra, Elasticsearch/OpenSearch and broker classes need their servers;
`ScriptEvaluator` and `Monitors` keep static state.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `c.n.c.core.sync.local.LocalOnlyLock` | lock | static Caffeine `LoadingCache` of fair `ReentrantLock` per id; `releaseLock` `synchronized` on the cache; `deleteLock` = `invalidate`; lease job on a static `ScheduledExecutorService` | `tests/LocalOnlyLockTest.kt`, `tests/FindingLocalOnlyLockDeleteTest.kt`, `tests/FindingLocalOnlyLockHolderDeleteTest.kt` |
| `o.c.c.ai.agentspan.runtime.service.AgentStreamRegistry` (+ `BoundedEventBuffer`, `LocalEventStream`) | event bus | `ConcurrentHashMap`s of buffers, subscribers and `AtomicLong` id sequences; `synchronized` on the per-execution buffer; `LinkedBlockingQueue` per stream with `volatile` flags; SSE broadcast outside the monitor | `tests/FindingAgentStreamResumeTest.kt`, `tests/AgentStreamRegistryTest.kt` |
| `c.n.c.core.dao.InMemoryWorkflowMessageQueueDAO` | queue | `synchronized` methods around a `HashMap` of bounded `LinkedList`s | `tests/InMemoryWorkflowMessageQueueDAOTest.kt` |
| `c.n.c.service.ExecutionLockService` | lock | facade over the configured `Lock` (enabled flag, time to try, lease) | no: thin facade; its call sites in `WorkflowExecutorOps` were read for F1 |
| `c.n.c.core.utils.SemaphoreUtil` | rate limiter | `java.util.concurrent.Semaphore` | no: delegates every call to a JDK `Semaphore` |
| `c.n.c.core.execution.tasks.SystemTaskWorker` | pool | `ReentrantReadWriteLock` + `ConcurrentHashMap` of `ExecutionConfig` per queue, `volatile` flag, polling threads | no: real thread pools and pollers started by the class |
| `c.n.c.core.execution.tasks.ExecutionConfig` | pool | fixed thread pool + `SemaphoreUtil` | no: a thread pool and a JDK `Semaphore` |
| `c.n.c.redis.jedis.InMemoryJedisCommands` | map | `ConcurrentHashMap`s with check-then-act compound commands; `evalsha` is a no-op | no: documented "for testing without a real Redis instance" (line 29) |
| `c.n.c.core.events.ScriptEvaluator` | cache | static `volatile` host access, static `synchronized` configuration, static executor; source caches | no: static state shared by all instances, GraalJS contexts, a thread pool |
| `c.n.c.metrics.Monitors` | registry | static `ConcurrentHashMap`s of meters | no: static maps delegating to `ConcurrentHashMap` and Micrometer |
| `c.n.c.postgres.dao.PostgresPollDataDAO` | cache | `ConcurrentHashMap` poll-data cache (check-then-put) + single-thread flush scheduler | no: needs a `DataSource`, starts a flush thread |
| `c.n.c.es7.dao.index.ElasticSearchRestDAOV7` (and the os2/os3 `OpenSearchRestDAO` copies) | buffer | `ConcurrentHashMap` of bulk requests per type, check-then-put, flushed by a scheduler | no: needs an Elasticsearch client; the constructor starts scheduler threads |
| `o.c.c.es8.dao.index.Es8BulkIngestionSupport` | buffer | `ConcurrentHashMap` + `ThreadPoolExecutor` + single-thread scheduler | no: needs an Elasticsearch client, starts threads |
| `c.n.c.es7.dao.index.BulkRequestBuilderWrapper` / `BulkRequestWrapper` (and os2 copies) | other | `synchronized` wrapper of a bulk request | no: every method `synchronized` on one object |
| `o.c.c.ai.agent.credentials.OAuthTokenProvider` | lazy init | `synchronized` refresh + `volatile` token and expiry | no: HTTP token endpoint and wall clock |
| `o.c.c.ai.agentspan.runtime.service.PlannerContextFetchTask` | cache | `Collections.synchronizedMap` over an LRU `LinkedHashMap` | no: HTTP fetches and wall clock |
| `c.n.c.core.events.DefaultEventQueueManager` | registry | `ConcurrentHashMap` of event queues refreshed by `@Scheduled` | no: needs queue providers and event handler metadata |
| `c.n.c.core.LifecycleAwareComponent` (and `ConductorObservableQueue`) | state machine | `volatile` running flag | no: a single `volatile` flag |
| `c.n.c.contribs.queue.amqp.AMQPObservableQueue` (and the NATS, JetStream, Kafka, SQS observable queues) | queue | broker client callbacks | no: needs a running broker |
| `c.n.c.contribs.queue.amqp.AMQPDeliveryChannelRegistry` | registry | `synchronized` + `ConcurrentHashMap` of channels | no: needs an AMQP broker |
| `c.n.c.redislock.lock.RedisLock` | lock | Redisson `RLock` | no: needs Redis |
| `c.n.c.redis.limit.RedisConcurrentExecutionLimitDAO` | rate limiter | Redis sets through `StringRedisTemplate` | no: needs Redis |
| `io.orkes.conductor.mq.dao.BaseRedisQueueDAO` | queue | `ConcurrentHashMap` key set of known queues; queue operations on Redis sorted sets | no: needs Redis |
| `c.n.c.postgres.dao.PostgresLockDAO` | lock | rows in a Postgres table | no: needs Postgres (open upstream issue #1938) |
| `c.n.c.sqlite.dao.SqliteQueueDAO` | queue | JDBC + `ConcurrentHashMap` + single-thread scheduler | no: needs a SQLite database, starts a thread |
| `o.c.c.ai.agentspan.runtime.service.SkillRegistryService` | registry | `synchronized` methods around `LinkedHashMap`s | no: every access under one monitor; reads skill files |
| `c.n.c.cassandra.config.cache.CacheableMetadataDAO` | cache | `ConcurrentHashMap` caches refreshed by a single-thread scheduler | no: needs Cassandra |
| `c.n.c.contribs.tasks.kafka.KafkaProducerManager` | cache | Guava cache of Kafka producers | no: delegates to a Guava cache; creates Kafka producers |
| `c.n.c.model.TaskModel` | other | `ConcurrentHashMap` of workflow notifications | no: data holder; the map is a JDK `ConcurrentHashMap` |

(`c.n.c` = `com.netflix.conductor`, `o.c.c` = `org.conductoross.conductor`.)

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingLocalOnlyLockHolderDeleteTest` | `com.netflix.conductor.core.sync.local.LocalOnlyLock` | litmus: T1 acquire, release, delete, acquire ‖ T2 acquire (5000 / 3000 invocations) | FAIL | FAIL (false hang, tool gap G1; 1 execution) | FAIL (same) | BUG-SC (F1) |
| `FindingLocalOnlyLockDeleteTest` | `…LocalOnlyLock` | custom scenario: acquire(1), release(1), delete(1), acquire(1) ‖ acquire(2) (5000 invocations) | FAIL | FAIL (false hang, G1) | FAIL (false hang, G1) | BUG-SC (F1) |
| `LocalOnlyLockTest` | `…LocalOnlyLock` | acquire(t)/release(t), 6 random scenarios × 500, 2 threads × 3 operations, no delete | PASS (3000 invocations, 0 of 6 exhausted) | FAIL (minimized into one Java thread; not evidence) | FAIL (same) | NO-FINDING (classic only) |
| `ToolGapTryLockBlocksTest` | `java.util.concurrent.locks.ReentrantLock` | tryLock(0 ms) ‖ tryLock(0 ms), nobody unlocks | PASS (54 invocations, exhausted) | FAIL (hung) | FAIL (hung) | TOOL-GAP (G1) |
| `FindingAgentStreamResumeTest` | `org.conductoross.conductor.ai.agentspan.runtime.service.AgentStreamRegistry` | open; send ‖ send; resume from getLastEventId (5000 invocations) | FAIL | FAIL | FAIL | BUG-SC (F2) |
| `AgentStreamRegistryTest` | `…AgentStreamRegistry` | send; send ‖ open; drain (500 invocations) | not run | not run | PASS (5 executions, exhausted) | NO-FINDING (weak) |
| `AgentStreamRegistryTest`, first version (`out/logs-first/`) | `…AgentStreamRegistry` | send, send ‖ open; drain, and a second scenario (5000 invocations) | TIMEOUT | TIMEOUT | TIMEOUT | — |
| `InMemoryWorkflowMessageQueueDAOTest` | `com.netflix.conductor.core.dao.InMemoryWorkflowMessageQueueDAO` | push (max 2)/pop(n)/size/delete over two workflow ids, 6 random scenarios × 500, 1 before, 1 after | not run | not run | PASS (126 invocations, 6 of 6 exhausted) | NO-FINDING |

The runner stops at the first passing checker (jmm, then sc, then classic), so "not run" after a jmm PASS is by
design.

## Findings
### F1. `LocalOnlyLock.deleteLock` removes a lock that another thread holds, so two threads hold the lock of one workflow — BUG-SC
- Test: `tests/FindingLocalOnlyLockHolderDeleteTest.kt` (holder path) and `tests/FindingLocalOnlyLockDeleteTest.kt`
  (non-holder path); logs: `out/logs/com.netflix.conductor.core.sync.local.FindingLocalOnlyLockHolderDeleteTest.classic.log`,
  `out/logs/com.netflix.conductor.core.sync.local.FindingLocalOnlyLockDeleteTest.classic.log`.
- Scenario and observed results. Holder path, litmus (T1: if acquire then release, delete, acquire again; T2:
  acquire): classic reports `IllegalStateException: two threads hold the lock on one id: T1=again T2=holds`. In the
  trace, T1's `deleteLock` is inside Caffeine's removal (`ConcurrentHashMap.computeIfPresent`) when T2's lookup
  still finds lock #1 and takes it; after the removal T1's `acquireLock` creates lock #2 and takes it.
  Non-holder path:
  ```
  | acquire(1): false [0,1] | acquire(2): true |
  | release(1): void [1,1]  |                  |
  | delete(1): void [2,1]   |                  |
  | acquire(1): true [3,1]  |                  |
  ```
  (interleaving: T2's acquire, then all of T1). Sequential specification: a re-entrant lock per client; release by a
  non-holder is ignored; delete does not change the holder (RedisLock's `deleteLock` is a no-op).
- Explanation: `deleteLock` is `LOCKIDTOSEMAPHOREMAP.invalidate(lockId)` (`LocalOnlyLock.java:113`) and does not
  check whether the cached `ReentrantLock` is held. The next `acquireLock` (line 58) gets a new lock from the loader
  (line 37) and succeeds while the old holder keeps the removed one. Conductor calls release then delete at the end
  of `completeWorkflow` (`WorkflowExecutorOps.java:764–765`), which runs inside a decide holding the lock (lines
  1279, 1357, 685); a decide waiting in `tryLock` (500 ms by default, fair lock) takes the lock between the two
  calls. `terminateWorkflow` ignores the result of its `acquireLock(id, 60000)` (line 798) and always releases and
  deletes in `finally` (lines 928–930): this is the non-holder path. Plain interleavings of cache and lock calls; no
  weak-memory behaviour involved.
- Contract: `Lock.java:41` "Acquires a re-entrant lock on lockId"; `Lock.java:70` (`deleteLock`) "Explicitly cleanup
  lock resources, if releasing it wouldn't do so." `ExecutionLockService.java:44–47`: decides use the lock because
  "the workflow decide can be triggered through multiple entry points, and periodically through the sweeper
  service". `local_only` is the default lock type (`server/src/main/resources/application.properties:20`) and is
  documented "Single-instance development only. **Not safe for multi-instance.**"
  (`docs/devguide/running/deploy.md:327`), i.e. safe for one instance. `docs/devguide/faq.md:138–151` names two
  decides of one workflow at the same time on a single instance as a cause of a task scheduled twice, and locking as
  the cure.
- Hardware: not applicable (interleaving).
- Upstream: this path not found. Related open issues: #1869 (a re-entrant acquire leaves an orphan lease job that
  later deletes a held lock; its fix PR #1898 says "The public deleteLock is unchanged") and #1938
  (`PostgresLockDAO`: a non-holder's release deletes a held lock; mentions that `completeWorkflow` and
  `terminateWorkflow` end with release and delete).
- Confidence: medium. The double hold is certain; its effect is two decides of a workflow that has just completed or
  been terminated, which a retry, rerun or restart of that workflow makes active again. A run of the sc/jmm checkers
  needs the tool gap G1 fixed.

### F2. `AgentStreamRegistry` can buffer two concurrent events out of id order, and a client that resumes from its last event id loses the smaller one — BUG-SC
- Test: `tests/FindingAgentStreamResumeTest.kt`, logs: `out/logs/FindingAgentStreamResumeTest.{classic,sc,jmm}.log`.
- Scenario and observed results (the same in all three checkers):
  ```
  | open(): void                |           |
  | send(): 1                   | send(): 2 |
  | resume(): first=2 replay=[] |           |
  ```
  `resume()` reads one event from the first stream, takes `getLastEventId()`, closes the stream, completes the
  execution, reopens with that id (as the upstream test `inProcessStreamReplaysAndThenCompletes` does) and reads to
  the end. Every sequential order gives `first=1 replay=[2;]`.
- Explanation: `send` takes the id from the execution's `AtomicLong` (`AgentStreamRegistry.java:151–152`) before it
  enters the buffer monitor (line 157), where it adds the event to the buffer (line 158) and offers it to the
  in-process streams (lines 159–164). In the classic trace T1 takes id 1 and is paused in
  `buffers.computeIfAbsent` (lines 155–156); T2 sends event 2 completely; T1 then adds event 1 after it. Buffer and
  stream hold 2, 1. The stream returns event 2 and records "2" (line 398); the replay keeps ids above 2
  (`eventsSince`, lines 351–359, called at line 120), so event 1 never reaches the client. The SSE path has the same
  filter on reconnection (`register`, lines 93–100) and broadcasts outside the monitor (lines 167–173): by reading
  only, not run. Events of one execution come from `AgentEventListener` (a task status listener, emit at
  `AgentEventListener.java:400`) and `AgentService.java:1386`, on the threads that change task state.
- Contract: `docs/documentation/api/agents.md:61` "Open an SSE stream of agent events. Supports `Last-Event-ID`
  reconnection."; class Javadoc (lines 34–35) "Events are buffered for reconnection replay via `Last-Event-ID`";
  line 59 "Per-execution monotonic event ID sequence"; `AgentEventStream.java:32` "Last event ID delivered to the
  caller". Upstream tests `sendAssignsMonotonicIds` (line 57) and `inProcessStreamReplaysAndThenCompletes`
  (lines 99–104) of `AgentStreamRegistryTest.java` at the pinned commit.
- Hardware: not applicable (interleaving).
- Upstream: not found (the only open registry issues are #2021/#2022, aliases that are never removed).
- Confidence: medium. Needs two events of one execution sent at the same moment (e.g. two tasks that change state
  at once) and a client that reconnects between them.

## Tool gaps and limitations met
- **G1. A contended `ReentrantLock.tryLock` can block under `sc`/`jmm`** (`tests/ToolGapTryLockBlocksTest.kt`):
  two threads each `tryLock(0, MILLISECONDS)` one lock and never unlock. `classic` passes (54 invocations,
  exhausted); `sc` and `jmm` report `tryLock(1): true | tryLock(2): <hung>`. The real `tryLock` never waits. In the
  integration build's API-level lock model (`LockApi.kt`; the `TRY_LOCK`/`TRY_LOCK_TIMED` branch of
  `ManagedStrategy.processLockApiCall`) a `tryLock` reads the state and, when it read "free", waits for the lock's
  modelled monitor; when both threads read "free" first, the second one waits forever instead of returning `false`.
  Effect: false failure ("The execution has hung") in every test where two threads contend for a `ReentrantLock`
  with `tryLock`. It blocked the `sc`/`jmm` runs of both F1 tests (`acquire(2): <hung>`; the litmus runs stopped
  with `exhausted=false completed=1`). The shallow history of the integration branch does not show which change
  added the model.
- The minimizer moves actors into the init and post parts, which run in one Java thread. For `LocalOnlyLockTest`
  (thread identity matters: `ThreadIdGen` clients, a lock owned by a Java thread) the `sc`/`jmm` failure reported
  after minimization is `acquire(1): true / acquire(2): true` in one thread, a legal re-entrant acquire. The
  original failing scenario (scenario 1 of 6: release, acquire, release ‖ acquire, release, acquire) was not printed;
  it is most likely G1. A re-run with minimization off was not possible within the budget.
- `AgentStreamRegistryTest`'s first version (two scenarios × 5000 invocations, `LinkedBlockingQueue`, CHM and
  monitor code) hit the 120 s timeout in all three checkers. The reduced version passed under `jmm` with only 5
  executions; per `GUIDE-RUN3.md` §6 this is weak evidence.

## Notes
- `FindingLocalOnlyLockReleaseDeleteTest` (deleted; logs in `out/logs-first/`) was a WRONG-TEST: it modelled
  `completeWorkflow` as one operation (acquire, release, delete), and the sequential specification cannot express
  that thread 2's acquire fails while thread 1 holds the lock in the middle of that operation
  (`completeWorkflow(1): true | acquire(2): false; acquire(1): true`). Replaced by the litmus
  `FindingLocalOnlyLockHolderDeleteTest`.
- `FindingLocalOnlyLockDeleteTest` was written for the holder path; classic found the shorter non-holder path in the
  same scenario. Its header says so.
- The first run of `FindingLocalOnlyLockDeleteTest` failed with `NoClassDefFoundError: org/slf4j/LoggerFactory`
  (the kit does not put SLF4J on the classpath); `slf4j-api` was fetched and the test re-run. That log was
  overwritten.
- The 3.34.x jars (class version 69) were tried first; `lib/`, `sources/` and the coordinates were reset before the
  3.33.3 fetch.
- `SystemTaskWorker`, `ExecutionConfig` and the persistence modules were not tested (inventory). No herd or
  jcstress: both findings are plain interleavings.
- Budget: 18 of 18 `hunt-*` calls (4 fetch, 4 compile, 10 runs), 0 jcstress runs. `upstream/` deleted.
