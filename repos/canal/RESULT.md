# alibaba/canal — com.alibaba.otter:canal.store, canal.sink, canal.server, canal.meta, canal.common (and deps) 1.1.8

JDK 17. 1.1.8 is the newest release on Maven Central. The survey read a sparse clone of the pinned commit
`89ce385dd94a8d48bf5916ed914b8be67da2e172` (head of `master`, 2026-12-10); the tests ran against the 1.1.8 jars.
The sources of every class tested or cited (`MemoryEventStoreWithBuffer`, `TimelineBarrier`,
`TimelineTransactionBarrier`, `GroupEventSink`, `CanalServerWithEmbedded`, `MemoryMetaManager`, `BooleanMutex`)
are identical in the 1.1.8 sources jars (`sources/`) and at the pinned commit (`diff`), so every line number below
holds for both.

Artifacts (`coordinates.txt`, fetched with `HUNT_INTRANSITIVE=1`): canal.server, canal.instance.core, canal.store,
canal.sink, canal.meta, canal.common, canal.protocol, canal.parse, canal.filter 1.1.8; guava 22.0, protobuf-java
3.6.1, commons-lang 2.6, commons-lang3 3.7, spring-core/spring-jcl 5.3.26, and slf4j-api 1.7.12 (fetched in a second
call after the first server run failed with `NoClassDefFoundError: org/slf4j/LoggerFactory`). No stubs.
Budget: 18 of 18 `hunt-*` calls (2 `hunt-fetch`, 4 `hunt-compile`, 12 `hunt-run-class`); no herd, no jcstress
(both candidates are plain interleavings).

## Scope

Canal reads MySQL binlogs as a replica and hands the events to clients. Its own concurrency sits on the path
parser → sink → store → server: the parser threads write through the sink into an in-memory ring buffer, and
clients read it through the embedded server's streaming get/ack/rollback API. Four structures were tested:

- **`store.memory.MemoryEventStoreWithBuffer`** (from the brief): the ring buffer with put/get/ack sequences.
  Every public operation runs under one `ReentrantLock`; random scenarios for linearizability.
- **`sink.entry.group.TimelineBarrier`** (found by the survey): the timestamp merge of `GroupEventSink`, which
  merges the streams of several databases. `ReentrantLock` + `Condition` + `PriorityBlockingQueue`, and a `clear`
  outside the lock. Contract: its Javadoc (lines 17-18). → **F1**.
- **`server.embedded.CanalServerWithEmbedded`** with a real `MemoryMetaManager` and `MemoryEventStoreWithBuffer`
  (found by the survey): the get/ack/rollback protocol. `getWithoutAck` and `rollback` hold the instance's
  monitor, `ack` does not. The `CanalInstance` is a small fake (`tests/CanalSupport.kt`) that returns the real meta
  manager and store. → **F2**.
- **`common.utils.BooleanMutex`** (from the brief): the AQS gate behind `ServerRunningMonitor` and
  `ClientRunningMonitor`; litmus programs for lost wakeups.

Left out (details in the inventory): `MemoryLogPositionManager` from the brief (it only delegates to a
`ConcurrentHashMap`: not a row), the ZooKeeper-backed monitors and meta managers, the MQ and adapter code (brokers,
databases), the parser's Disruptor pipeline and the network driver.

## Inventory

Survey: the grep of `GUIDE-RUN3.md` §2 over the `src/main` sources of the pinned clone (`upstream-files.txt` lists
all 714 JVM files of the commit, tests included): 130 production files match. Most hits: `MemoryEventStoreWithBuffer` 43, adapter `SyncSwitch` 32,
`CanalPacket` 18 (generated protobuf), `PhoenixEtlService` 17, `EtlLock` 17, `MemoryMetaManager` 15,
`StoreCollector` 13, `AbstractEventParser` 13, `ClickHouseBatchSyncService` 12, the two `ExtensionLoader`s 11,
`TimelineBarrier` 10, `CanalMQStarter` 10, `RocketMQCanalConnector` 10, `EntryEventSink` 9, `BinLogFileQueue` 9.
The rest are lifecycle `volatile` flags, counters for metrics and single `synchronized` methods.

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `store.memory.MemoryEventStoreWithBuffer` | buffer | one `ReentrantLock` + `notFull`/`notEmpty` conditions; put/get/ack sequences in `AtomicLong`s; plain `Event[]` slots | `tests/MemoryEventStoreTest.kt` |
| `sink.entry.group.TimelineBarrier` | other (merge barrier) | `ReentrantLock` + `Condition`; `PriorityBlockingQueue` of timestamps; `volatile threshold`; `clear` outside the lock | `tests/FindingTimelineBarrierTest.kt`, `tests/TimelineBarrierMergeTest.kt` |
| `sink.entry.group.TimelineTransactionBarrier` | state machine | `TimelineBarrier` + `AtomicInteger txState` + `ThreadLocal` in-transaction flag; `clear` resets the state without signalling | no: structure budget; inherits F1's `single`/`clear` (read from the code) |
| `sink.entry.group.GroupEventSink` | other | one barrier `await`/`clear` per event around the store put | through `TimelineBarrier` (its `doSink` calls replayed in the tests) |
| `sink.entry.EntryEventSink` | other | `volatile`/`AtomicLong` heartbeat and blocking statistics; `parkNanos` back-off on a full store | no: statistics, back-off loop |
| `server.embedded.CanalServerWithEmbedded` | registry | `synchronized (canalInstance)` in `get`, `getWithoutAck` and both `rollback`s, none in `ack`; meta manager and store underneath | `tests/FindingServerAckRollbackScheduleTest.kt`, `tests/FindingServerAckRollbackTest.kt`, `tests/ServerGetAckTest.kt` |
| `meta.MemoryMetaManager` (+ `MemoryClientIdentityBatch`) | registry | Guava computing maps (`MigrateMap`); `synchronized` batch methods; `AtomicLong` batch ids | through `CanalServerWithEmbedded` (real instance) |
| `meta.PeriodMixedMetaManager`, `FileMixedMetaManager`, `ZooKeeperMetaManager` | registry | `MemoryMetaManager` + scheduled flush to a file or ZooKeeper | no: ZooKeeper, files, timer thread |
| `common.utils.BooleanMutex` | lock | AQS shared mode: state TRUE/FALSE, `releaseShared` on set(true) | `tests/BooleanMutexLitmusTest.kt` |
| `common.zookeeper.running.ServerRunningMonitor` | state machine | `BooleanMutex` + ZooKeeper ephemeral node + `volatile` active data | no: ZooKeeper |
| `client.impl.running.ClientRunningMonitor` | state machine | `BooleanMutex` + ZooKeeper | no: ZooKeeper |
| `common.AbstractCanalLifeCycle` | state machine | `volatile boolean running` | no: a flag |
| `parse.inbound.mysql.MysqlMultiStageCoprocessor` | queue | LMAX Disruptor ring buffer and worker pools | no: delegation to Disruptor; table meta resolved in its single `SimpleParserStage` |
| `parse.inbound.AbstractEventParser` | state machine | `volatile` running info and timer, `AtomicBoolean`/`AtomicLong` flags and counters, parse thread | no: needs a MySQL connection |
| `parse.inbound.EventTransactionBuffer` | buffer | plain ring buffer with `AtomicLong` sequences, flushed by the one parser thread | no: confined to the parser thread |
| `parse.inbound.mysql.tsdb.MemoryTableMeta` | cache | concurrent map of table metas with a double-checked `synchronized (this)` fill; `apply` clears the map before taking the monitor; DDL replay with druid | no: written by the single parser stage only |
| `parse.inbound.mysql.tsdb.DatabaseTableMeta` | cache | `AtomicBoolean initialized`, `volatile` connection, scheduled snapshot | no: database |
| `parse.inbound.mysql.local.BinLogFileQueue` | queue | `ReentrantLock` + `Condition` (`if`, not `while`, around `await`), `Timer`, file system scan | no: file system and timer thread |
| `parse.inbound.mysql.rds.BinlogDownloadQueue` | queue | `LinkedBlockingQueue`s, download thread, `parkNanos` retries | no: HTTP downloads from RDS |
| `parse.driver.mysql.socket.NettySocketChannel` | buffer | Netty direct `ByteBuf` filled by the event loop under a lock monitor, reads with timed `wait`s | no: network; timed waits (`GUIDE-RUN3.md` §6) |
| `server.CanalMQStarter` | scheduler | `synchronized` start/stop, `ConcurrentHashMap` of workers, `AtomicBoolean` + `CountDownLatch` per worker | no: needs an MQ broker |
| `connector.*` MQ consumers (`CanalRocketMQConsumer`, `CanalRabbitMQConsumer`, …) | queue | `BlockingQueue` of messages, `AtomicBoolean` flags, `ConsumerBatchMessage` with a `CountDownLatch` | no: brokers |
| `connector.core.spi.ExtensionLoader`, `client.adapter.support.ExtensionLoader` | lazy init | `ConcurrentHashMap` caches + `volatile` `Holder` double-checked locking | no: correct DCL with a `volatile` holder |
| `adapter.launcher.common.SyncSwitch` | registry | static maps of `BooleanMutex` + ZooKeeper node cache | no: static state, ZooKeeper |
| `adapter.launcher.common.EtlLock` | lock | static `ConcurrentHashMap` of `ReentrantLock`s (created under `synchronized (EtlLock.class)`) or Curator `InterProcessMutex` | no: static state, ZooKeeper |
| `deployer.monitor.SpringInstanceConfigMonitor`, `ManagerInstanceConfigMonitor` | scheduler | scheduled scan, `volatile` first-run flag | no: file system, scheduler thread |
| `client.impl.SimpleCanalConnector` | other | `readDataLock`/`writeDataLock` monitors over one socket | no: network client |

(All names are under `com.alibaba.otter.canal`.)

## Results

`hunt-run-class` runs `jmm` first, then `sc` if `jmm` does not pass, then `classic` if `sc` does not pass either.
Checker timeout 120 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingTimelineBarrierTest | com.alibaba.otter.canal.sink.entry.group.TimelineBarrier | litmus from the state after the first events: A clear(1005), await(1006), clear, await(1007) ‖ B await(1007); classic 2000, sc/jmm 3000 invocations | FAIL | FAIL | FAIL (false livelock, G4) | BUG-SC (F1) |
| TimelineBarrierMergeTest | same | the same race from the start (A 1005, 1006, 1007; B 1005, 1007); run under the name FindingTimelineBarrierTest | PASS (2000, race not reached) | FAIL (0 consistent executions, G5) | TIMEOUT | TOOL-GAP (G5); superseded by FindingTimelineBarrierTest |
| FindingServerAckRollbackScheduleTest | com.alibaba.otter.canal.server.embedded.CanalServerWithEmbedded | init get, get; ack(1) ‖ rollback(2) with the ack held before its store ack; post get; 100 invocations | FAIL | FAIL (hung, G3) | FAIL (hung, G3) | BUG-SC (F2) |
| FindingServerAckRollbackTest | same | init get, get; ack(1) ‖ rollback(2); post get; 1000 invocations | FAIL (hung, G2) | TIMEOUT | TIMEOUT | TOOL-GAP (G2, G3) |
| ServerGetAckTest | same | init get; get ‖ ack(1); post ack(2), get; 1000 invocations | TIMEOUT | TIMEOUT | TIMEOUT | TOOL-GAP (G3); no result |
| MemoryEventStoreTest | com.alibaba.otter.canal.store.memory.MemoryEventStoreWithBuffer | put/get/ack/rollback/first/latest, 6 random scenarios × 800, 2 threads × 2 ops, 4 slots, MEMSIZE mode | not run | not run | PASS (exhausted in 6/6 scenarios, 38 executions) | NO-FINDING |
| BooleanMutexLitmusTest | com.alibaba.otter.canal.common.utils.BooleanMutex | waiter ‖ set(true); waiter ‖ set(true, false, true); 2 waiters ‖ set(true) | not run | PASS (exhausted 17 and 703 executions; 1839 of 2000 for two waiters) | TIMEOUT (first two passed: exhausted 19; 2582 of 3000) | NO-FINDING |

`MemoryEventStoreTest`: every operation runs entirely under the store's lock, so a scenario of 2 × 2 operations has
only 6 orders; 6 per scenario is the full set, not an early stop.

## Findings

### F1. TimelineBarrier lets a parser pass while another parser has no timestamp in the barrier — BUG-SC

- Test: `tests/FindingTimelineBarrierTest.kt`; logs `out/logs/FindingTimelineBarrierTest.{classic,sc,jmm}.log`.
  Explanation `explanations/F1.md`, story `stories/F1.json`.
- Scenario: a group of two; both events at 1005 have passed and B has cleared its own, so the barrier holds A's
  1005 (`BarrierAfterFirstEvents` fills the protected queue with that state; everything else is the library's).
  A: `clear(1005)`, `await(1006)`, count, `clear(1006)`, `await(1007)`. B: `await(1007)`, then record how many of
  A's events after 1005 have passed. Expected 1 (B's 1007 needs A's 1007 in the barrier, so A's 1006 passed first).
- Observed: `classic` FAIL, "B's event 1007 passed when 0 of A's events after 1005 had passed". The trace: B in
  `single(1007)` adds 1007 and reads `lastTimestamps.size(): 2`; switch; A runs `clear(1005)` and blocks on the
  lock in `await(1006)`; B reads `lastTimestamps.peek(): 1007`, sets `threshold = 1007`, passes and records 0.
  `sc` FAIL: `values={1=5, 0=1}`, exhausted, 6 consistent and 8 inconsistent executions. `jmm`: false livelock (G4).
  The first run of the same program, under the name `TimelineBarrierPresetTest`, gave the same three results
  (`out/logs/superseded/FindingTimelineBarrierTest-first-run-as-TimelineBarrierPresetTest/`).
- Explanation: `await` runs `single(timestamp)` under the barrier's lock (`TimelineBarrier.java:50-51`). `single`
  checks `lastTimestamps.size() >= groupSize` (line 129) and then takes `lastTimestamps.peek()` as the threshold
  (lines 131-133). `clear(event)` removes a timestamp without the lock (line 83); `GroupEventSink.doSink` calls it
  after every event (line 63). A `clear` between the check and the peek leaves the caller's own timestamp as the
  minimum, and `isPermit` (line 98) lets it pass. Line 132 (`if (minTimestamp != null)`) already guards against an
  empty queue there, which only such a concurrent `clear` can produce. Plain interleaving.
- Contract: `TimelineBarrier.java:18` "只有当多个队列都提交了一个timestamp，缺少任何一个提交，都会阻塞其他队列通过"
  (only when every queue has submitted a timestamp may one pass; if any is missing, the others are blocked), and
  line 17 (the smallest timestamp is the condition to pass); `GroupEventSink.java:15` repeats it for the merge.
- Reach: `GroupEventSink` uses `TimelineBarrier` when `filterTransactionEntry` is on (line 41). Otherwise it uses
  `TimelineTransactionBarrier` (line 43), which inherits `single` and begins its `clear` with `super.clear(event)`
  (`TimelineTransactionBarrier.java:57-58`); `CanalInstanceWithManager` (upstream `initEventSink`) creates
  `GroupEventSink` for a group size above 1 and forces `filterTransactionEntry` off. So the manager mode with
  several databases has the same window, with one more condition: A's `clear` must also have reset `txState` to 0
  before B's `isPermit`. Not run; read from the code.
- Hardware: not needed (interleaving).
- Upstream: not found. Searched the issues for `TimelineBarrier`, `GroupEventSink`: #1479 (open, long transactions
  in `TimelineTransactionBarrier`), #1478 (fixed, a `return` in `doSink`), #395 (a group blocks when one database is
  idle): none is this race. The code is unchanged at the pinned commit.
- Confidence: high for the race and the contract; medium for its impact (out-of-order merge across databases,
  only in the group mode).

### F2. An ack that overlaps a rollback of the next batch makes the server hand out the acknowledged events again — BUG-SC

- Test: `tests/FindingServerAckRollbackScheduleTest.kt`; logs
  `out/logs/FindingServerAckRollbackScheduleTest.{classic,sc,jmm}.log`. Explanation `explanations/F2.md`, story
  `stories/F2.json`.
- Scenario: one client; the store holds e0..e3; `getWithoutAck(2)` twice gives batch 1 = [e0,e1] and
  batch 2 = [e2,e3]. Then `ack(1)` ‖ `rollback(2)`, then `getWithoutAck(2)`. Sequential outcomes:
  `ok ok 3:[e2,e3]` (ack first) and `ok CanalMetaManagerException -1:[]` (rollback first).
- Schedule: the unforced test (`FindingServerAckRollbackTest`) hangs or times out under every checker (G2, G3).
  The schedule test forces the one interleaving that matters: the fake `CanalInstance.getEventStore()` holds the
  ack thread at its call right before the store ack (`CanalServerWithEmbedded.java:437`) until the rollback has
  finished. In canal's instances this method is a plain getter, so the pause only picks a schedule the JVM may
  always pick; every step of `ack`, `rollback`, the meta manager and the store is canal's.
- Observed: `classic` FAIL, "ack(1) || rollback(2), then getWithoutAck: ok ok 3:[e0,e1]". The trace shows
  `removeBatch(1)` (line 401), `updateCursor` (line 427), then the rollback's `removeBatch(2)` (line 477) and the
  store's `getSequence.set(-1)` (`MemoryEventStoreWithBuffer.java:488`), then the ack's `cleanUntil(…, 1)` moving
  the ack cursor to 1. `sc`/`jmm`: "Concurrent test has hung" on the first execution (G3).
- Explanation: `rollback(clientIdentity, batchId)` holds `synchronized (canalInstance)` (lines 475-488), `ack` holds
  nothing (lines 395-438): it removes the batch (line 401), moves the cursor (line 427) and acknowledges the store
  last (line 437). A rollback in between resets the store's read cursor to the old ack cursor (line 488 of the
  store); the late store ack scans up to the batch's end sequence, not the read cursor (lines 438-440), and moves
  the ack cursor past the read cursor (line 466). The next `getWithoutAck` has no open batch and reads from the read
  cursor (line 273): the acknowledged events again. A later `ack(3)` would then throw
  `CanalStoreException("no match ack position…")` (line 477): read from the code, not run.
- Contract: `CanalServerWithEmbedded.java:388` "确认之后，小于等于此 batchId 的 Message 都会被确认" (after the ack,
  every message up to this batch id is confirmed); line 463 (`rollback(batchId)`) "下次fetch的时候，可以从最后一个没有
  ack 的地方开始拿" (the next fetch starts from the last place not acknowledged); the wiki's streaming API
  (https://github.com/alibaba/canal/wiki/ClientAPI): "允许get/ack异步处理，比如可以连续调用get多次，后续异步按顺序提交ack/rollback".
  The calls respect the order check of `MemoryMetaManager.java:146-158` (ack 1 before rollback 2), which is why both
  succeed.
- Reach: over one TCP connection the Netty server handles a channel's requests one at a time, so the two calls must
  come from two threads of an embedded user (`CanalServerWithEmbedded.instance()` is a process-wide singleton) or
  from two connections with the same client identity: `SimpleCanalConnector` uses client id 1001 by default and
  calls `rollback()` on connect (`rollbackOnConnect = true`), so a reconnecting or second consumer can roll back
  while the old session's ack is in flight. `rollback()` without a batch id (lines 444-461) resets the store the same
  way. The window is the time between `removeBatch` and the store ack, including `updateCursor` (in-memory for the
  memory and mixed meta managers).
- Hardware: not needed (interleaving).
- Upstream: not found. Searched the issues for "ack rollback", "no match ack position" (#368: out-of-order acks,
  closed), "rollback batchId", "多线程 ack"; none describes this.
- Confidence: medium. The race and the post-state are shown with canal's code; a reviewer may argue that a client
  must not overlap ack and rollback at all (B4), although the server checks only their order and synchronizes
  `rollback`/`getWithoutAck` for concurrent callers.

## Tool gaps and limitations met

- **G1 (known, glide G1): `super.hashCode()` recursion.** `MemoryEventStoreTest` v1 crashed under all three
  checkers ("Wow! You've caught a bug in Lincheck", `StackOverflowError` between `Injections.hashCodeDeterministic`
  and `EntryPosition.hashCode`, which calls `super.hashCode()` at `EntryPosition.java:88`). The path: an ack of an
  unknown position throws `CanalStoreException("no match ack position" + position.toString())`
  (`MemoryEventStoreWithBuffer.java:477`), and `Position.toString()` is `ToStringBuilder.reflectionToString`
  (`Position.java:16-18`), which hashes the `EntryPosition`. Logs:
  `out/logs/superseded/MemoryEventStoreTest-v1-super-hashCode/`. Worked around with a `LogPosition` subclass whose
  `toString()` is plain (`ClientPosition`, `tests/CanalSupport.kt`). Reproducer: `repos/glide/tests/ToolGapSuperHashCodeTest.kt`.
- **G2 (new?): `classic` hangs when a thread is suspended inside a `synchronized` method and the other thread calls
  a synchronized method of the same object.** `FindingServerAckRollbackTest`: "The execution has hung", thread 1
  at the entry of the synchronized `MemoryClientIdentityBatch.removePositionRange` (`MemoryMetaManager.java:148`).
  Thread 2 is inside it: in the warm-up version parked in `Injections.beforeMethodCall` at line 149
  (`ConcurrentHashMap` iteration of `Collections.min`); in the final version parked by `Injections.onAwaitLoopPath`
  inside `CLDRLocaleProviderAdapter.<clinit>`, reached from the `String.format` of line 152. Logs:
  `out/logs/FindingServerAckRollbackTest.classic.log` and
  `out/logs/superseded/FindingServerAckRollbackTest-v1-hung/`. The server is built inside the run in the final
  version, so this is not the "lock created before the run" pitfall of nacos. Not reduced (budget). An untried
  workaround: call `String.format("%d", 1)` before the run so that the CLDR provider is not initialised inside it.
- **G3 (new?, maybe L26): `sc`/`jmm` cannot run the embedded server.** `FindingServerAckRollbackScheduleTest`:
  "Concurrent test has hung" on the first execution under both (4459 and 4328 events, `#blocked = 0`, no thread
  dump), although `classic` ran the same program to its end. `FindingServerAckRollbackTest` and `ServerGetAckTest`:
  TIMEOUT under both. Cause not found. It leaves F2 without an `sc` result. (`ServerGetAckTest` also timed out
  under `classic` at 1000 invocations: each execution builds the server; not called a gap.)
- **G4 (new?): `jmm` reports a livelock for a `Condition.await` loop whose waker was signalled.**
  `FindingTimelineBarrierTest.jmm`: A waits in `condition.await()` (`TimelineBarrier.java:53`); B's `single`
  calls `signalAll` (line 106), finds itself not permitted and loops on `condition.await()` 101 times while A is
  never scheduled again: "All unfinished threads are in livelock due to non-terminating loops". A could proceed
  (it is signalled and the lock is free whenever B waits). `explore()` has no `loopBound` setting to try more.
  `sc` and `classic` run the same program normally.
- **G5 (known pitfall): `sc` "exhausted" with 0 consistent executions** on the barrier programs that start from an
  empty barrier (`TimelineBarrierMergeTest`, run under the name `FindingTimelineBarrierTest`, and its first version
  with lambdas): 12 executions, all inconsistent ("SeqCst violations, coher. phase"), `exhausted=true completed=0`
  (`GUIDE-RUN3.md` §6). The program starting from a later state (`FindingTimelineBarrierTest`) is not affected.
- `[WARN] Failed to get object field offset for field arg$N` (lambda fields) in some logs: not analysed; no effect
  seen.

## Notes

- **Test versions and renamed logs** (all old logs under `out/logs/superseded/`, one folder per run):
  - `FindingTimelineBarrierTest-v1-lambdas/`: the first barrier test (lambdas, small timestamps): `sc` 0 consistent
    executions, `classic` and `jmm` TIMEOUT.
  - `TimelineBarrierMergeTest-ran-as-FindingTimelineBarrierTest/`: the natural program, then named
    `FindingTimelineBarrierTest`; renamed `TimelineBarrierMergeTest` (code unchanged) when the preset program took
    the finding's name.
  - `FindingTimelineBarrierTest-first-run-as-TimelineBarrierPresetTest/`: the preset program's first run under its
    old class name; the program was renamed and run again (call 18), and those logs are the evidence above.
  - `FindingServerAckRollbackTest-v1-hung/`: the version that built a server before the run to load the classes
    (G2 at line 149). The current `FindingServerAckRollbackTest` logs are from the version that builds the server in
    the first operation. The very first run (`NoClassDefFoundError` for slf4j) was overwritten.
  - `MemoryEventStoreTest-v1-super-hashCode/`: G1.
- Test fakes: `FakeCanalInstance` (`tests/CanalSupport.kt`: returns the real store and meta manager; its
  `pauseBeforeStore` hook is used only by the schedule test) and `BarrierAfterFirstEvents`
  (`tests/FindingTimelineBarrierTest.kt`: a `TimelineBarrier` subclass whose constructor adds A's 1005 to the
  protected `lastTimestamps`).
- `EmbeddedServer` (`tests/ServerSupport.kt`) is created inside the run: with the canal classes loaded or a server
  built before the run, every checker reported a hang (G2's first variant).
- `BooleanMutexLitmusTest.classic` and `MemoryEventStoreTest.sc`/`classic` were not run, by the rule of
  `hunt-run-class` (an earlier checker passed).
- Upstream checks used `gh search issues` and `gh issue view` (GET) and raw GitHub files.
- `upstream/` was deleted at the end; `upstream-files.txt` lists the files of the pinned commit.
