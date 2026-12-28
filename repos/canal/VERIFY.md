# alibaba/canal — verification

Verifier of the third run. Sources read: `sources/` (1.1.8 sources jars; `TimelineBarrier`, `GroupEventSink`,
`TimelineTransactionBarrier`, `CanalServerWithEmbedded`, `MemoryEventStoreWithBuffer`, `MemoryMetaManager`,
`CanalEventUtils`, `EntryEventSink`, `EntryPosition`), plus upstream files at the pinned commit `89ce385d` fetched with
GET into `/tmp` (`CanalConnector`, `SimpleCanalConnector`, `CanalServerWithNetty`, `SessionHandler`, `CanalMQStarter`,
`CanalKafkaProducer`, `CanalRocketMQProducer`, `GroupEventParser`, `CanalInstanceWithManager`, the four spring
instance files), the canal wiki (`ClientAPI`), and the Lincheck sources in `./lincheck-src` (the tree as found;
the kit runs `lincheck-libs` built from `experimental build`). `TimelineBarrier.java` and `CanalServerWithEmbedded.java` are
identical on upstream `master` (last change to `TimelineBarrier` 2020-09-17).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `TimelineBarrier` lets a parser pass while another parser has no timestamp in the barrier (BUG-SC) | **REAL-BUG**, BUG-SC, high | Source lines and access order; contract (class Javadoc lines 17–18); `classic` re-run FAIL with the same trace; 52,466 real-thread runs (no hit: narrow window); how canal wires the barrier (manager mode only, through `TimelineTransactionBarrier`); upstream issues; explanation and story corrected |
| F2 `CanalServerWithEmbedded`: ack overlapping a rollback of the next batch re-delivers acknowledged events (BUG-SC) | **WRONG-TEST** | Source lines; the fake's pause (orders real steps only, no new state); `classic` re-run FAIL; the client protocol: ack/rollback must be submitted in batch order by the client, one client per instance, and every canal caller serializes them |
| Tool gap G1 `super.hashCode()` → `StackOverflowError` | genuine, glide's defect (new, uncatalogued) | Agent's log: `Injections.hashCodeDeterministic` ↔ `EntryPosition.hashCode` (`EntryPosition.java:88`) |
| Tool gap G2 `classic` hangs in `removePositionRange` (presented as new; CLDR `<clinit>` suspected) | genuine, **new**; the `<clinit>` is incidental | Agent's workaround run: still hangs; reduced to canal's `MemoryMetaManager` alone (3 lines); a plain object of the same shape passes |
| Tool gap G3 `sc`/`jmm` cannot run the embedded server | not re-checked (probably L26) | — |
| Tool gap G4 `jmm` livelock for a `Condition.await` loop whose waker signalled (presented as new) | genuine, **new**; distinct from apktool's interrupt stubs | Reduced to a 10-line ping-pong (`Condition` and `synchronized` variants, plus a control); cause read in the execution graph and the event-structure code |
| Tool gap G5 `sc` exhausted with 0 consistent executions | genuine, **the same defect as G4** | Same reduction: `sc` completes 0 executions of the ping-pong; termux's `ToolGapLooperTest` B5 has the same shape (compared, not run) |

## F1. TimelineBarrier lets a parser's event pass while another parser has no timestamp in the barrier

**Source.** `await` takes the barrier's `ReentrantLock` and calls `single` (`TimelineBarrier.java:50–51`); `single` adds
the caller's timestamp to the `PriorityBlockingQueue lastTimestamps` (line 115), checks `lastTimestamps.size() >=
groupSize` (line 129) and then reads `lastTimestamps.peek()` as the new `threshold` (lines 131–133); `isPermit` lets the
caller pass when its timestamp is `<= threshold` (line 98). `clear` removes a timestamp with no lock (line 83), and
`GroupEventSink.doSink` calls it in a `finally` after every event (line 63); `EntryEventSink` takes no lock around
`doSink`, so the parser threads call `await` and `clear` concurrently. Each queue call is atomic, but the size check and
the peek are two calls, and the barrier's lock does not exclude `clear`. A `clear` between them leaves the caller's own
timestamp as the minimum: it becomes the threshold and the caller passes. The agent's explanation is correct. The
preset (`BarrierAfterFirstEvents` puts A's 1005 into the protected queue) is a reachable state (both 1005 events passed,
B cleared its own); its only difference from a real run, `threshold = Long.MIN_VALUE` instead of 1005, is overwritten by
every `single` before any `isPermit`, so it does not affect the outcome.

**Contract.** `TimelineBarrier.java:17–18`: "1. 多个队列都提交一个timestamp，判断出最小的一个timestamp做为通过的条件，然后唤醒<=该最小时间的线程通过
2. 只有当多个队列都提交了一个timestamp，缺少任何一个提交，都会阻塞其他队列通过。" (every queue submits a timestamp and the smallest
one passes; only when every queue has submitted one may anyone pass — if any is missing, the others are blocked).
`GroupEventSink.java:15` repeats point 2 for the merge of several databases. The documented exceptions (lines 20–22:
time going backwards inside big transactions or after a failover) concern the input; the test's timestamps increase.

**Evidence.** `classic` re-run: FAIL in 12.9 s, "B's event 1007 passed when 0 of A's events after 1005 had passed"
(`out/verify-logs/FindingTimelineBarrierTest.classic.log`). Trace: B `lastTimestamps.add(1007)`, `size(): 2`, switch;
A `clear(1005)`, then blocks on the lock in `await(1006)`; B `peek(): 1007`, `threshold = 1007`, passes, reads
`aPassed = 0`. The agent's `sc` log shows the outcome 0 in 1 of 6 consistent executions. No §B1/§B3 shape: a plain
interleaving of lock-protected and `PriorityBlockingQueue` calls, every object created inside the run. Real threads
(`tests/VerifyTimelineBarrierThreadsTest.kt`, no Lincheck): 40,563 runs of the natural program from an empty barrier
and 11,903 of the preset program, all with the correct outcome — the window is a few instructions between two queue
calls, so this is no evidence against the interleaving.

**Effect and reach.** B's newer event reaches the store before A's older one: the merged stream leaves timestamp order.
Upstream issue #1479 (open) explains why the order matters in the group mode: the restart position is the last consumed
event's time, so an event delivered too early can make other databases skip data after a restart (not shown here).
Canal creates `GroupEventSink` only in `CanalInstanceWithManager.initEventSink` for a group of more than one database,
which sets `filterTransactionEntry = false` and so gets `TimelineTransactionBarrier` (`GroupEventSink.java:43`); the
four shipped spring instance files use a plain `EntryEventSink` (no barrier). `TimelineBarrier` itself is used only with
`filterTransactionEntry = true`. `TimelineTransactionBarrier` (read only) inherits `single`, calls `super.clear(event)`
first (lines 57–58) and then resets `txState` (lines 63–64 or 68–70); its `isPermit` passes on `txState == 0`
(lines 80–92). So the same window applies, with one more condition: A's whole `clear` must run between B's size check and
B's peek. Not run.

**Severity: high** — the barrier's core operation lets an event through that its contract says must block; no data is
lost or duplicated in the reproducer itself.

**Upstream.** Not found: issues #1479 (long transactions in `TimelineTransactionBarrier`), #1478 (a `return` in `doSink`),
#395 (an idle database blocks the group) are other problems; no PR touches `TimelineBarrier` since 2020.

**Explanation and story.** `explanations/F1.md`: every line number checked against `sources/`; the last section
rewritten (where canal uses the barrier: manager mode only, through `TimelineTransactionBarrier`, with its extra
`txState` condition and lines; the spring files use no barrier; the real-thread result). `stories/F1.json` unchanged
(`--check-story`: 8 steps, 0 problems).

The agent's `jmm` result for this test is tool gap G4, not a property of canal.

## F2. An ack overlapping a rollback of the next batch makes the server hand out acknowledged events again

**Source.** Confirmed as described. `ack` (`CanalServerWithEmbedded.java:395–438`) holds no lock: `removeBatch` (401),
`updateCursor` (427), store `ack` (437). `rollback(clientIdentity, batchId)` holds `synchronized (canalInstance)`
(475–494): `removeBatch` (477), store `rollback` (488), which sets `getSequence = ackSequence`
(`MemoryEventStoreWithBuffer.java:488`). The late store ack bounds its scan by the batch's end sequence (`seqId`,
lines 438–440), not by `getSequence`, and moves `ackSequence` to 1 (466), past `getSequence = -1`. The next
`getWithoutAck` has no batch and reads from `getSequence` (273): `[e0,e1]` again; a following `ack(3)` would find no
event between `ackSequence + 1 = 2` and `seqId = 1` and throw "no match ack position" (476–477) — read, not run.

**The fake's pause.** `FakeCanalInstance.getEventStore()` blocks the ack thread on a latch the first time it calls it,
which is line 437 (nothing earlier in `ack` calls it). At that point the ack thread holds no monitor and no lock
(`updateCursor` is a plain `ConcurrentHashMap` put and has returned); the rollback then runs entirely. This is the
schedule an OS gives when it deschedules the ack thread there; the pause adds no state. `classic` re-run: FAIL in 27.2 s,
"ok ok 3:[e0,e1]" (`out/verify-logs/FindingServerAckRollbackScheduleTest.classic.log`).

**Contract — why it is a wrong test.** The race needs one client to have an `ack` and a `rollback` in flight at the same
time. Canal's protocol makes the client submit them in batch order, one after the other:
- `CanalServerWithEmbedded.java:391` (Javadoc of `ack`): "注意：进行反馈时必须按照batchId的顺序进行ack(需有客户端保证)" — feedback
  must follow the batch ids' order, and the client must guarantee it;
- `MemoryMetaManager.java:151`: "检查一下提交的ack/rollback，必须按batchId分出去的顺序提交，否则容易出现丢数据" — ack/rollback must be
  submitted in the order the batch ids were handed out; the min-batch check there is a sanity check of that order, not a
  serialization;
- wiki ClientAPI (https://github.com/alibaba/canal/wiki/ClientAPI): "允许get/ack异步处理，比如可以连续调用get多次，后续异步按顺序提交ack/rollback"
  — `get` and `ack` may be asynchronous to each other, but ack/rollback are submitted *in order*; and "目前canal server上的一个instance只能有一个client消费"
  (one client per instance).

Two overlapping calls from two threads have no order; that the meta manager happened to see `ack(1)` first is not the
client's guarantee. Every caller in canal serializes them: `SimpleCanalConnector.ack`/`rollback` write fire-and-forget
packets on one socket (under `writeDataLock`), and `CanalServerWithNetty`'s pipeline has no execution handler, so a
channel's packets are handled one at a time by `SessionHandler.messageReceived`; `CanalMQStarter` calls
`getWithoutAck`, `ack` and `rollback` from one worker thread per destination, and the Kafka and RocketMQ producers call
`commit()`/`rollback()` synchronously at the end of `send`. Addendum §B4: a race that needs the client to break the
documented usage protocol is a wrong test. (`get`/`getWithoutAck`/`rollback` are synchronized because `get` may run
asynchronously to `ack`, which the protocol does allow.)

**Residual risk (for the lead).** Two connections with the same client id can overlap on the server — a client that
reconnects (`rollbackOnConnect`) while its previous connection's ack is still being processed on another Netty worker.
That needs the new rollback to land in the microseconds between `removeBatch` and the store ack; and since the client's
ack is fire-and-forget, a reconnect can already re-deliver a batch the client acknowledged. Not shown, not a documented
guarantee either way.

**Upstream.** Not found (#368 "no match ack position" comes from a single-threaded client; the experimental change is the batch-order check, #660 a
batch that does not exist). `explanations/F2.md` and `stories/F2.json` describe the withdrawn candidate; left as written.

## Tool gaps

### G4 and G5. A wait completes with a notify that its own thread issued before waiting (new)

**Reproducer.** `tests/ToolGapConditionSelfSignalTest.kt`, method `all` (classic, then `sc`, then `jmm`, in one JVM;
log `out/verify-logs/ToolGapConditionSelfSignalTest.all.log`). Thread A locks, waits while `state != 1`, sets 2 and
signals; thread B locks, sets 1, signals, then waits while `state != 2`. All accesses under the lock. JVM: always 2
(200 real-thread runs of each program in the class initialiser).

| Program | `classic` | `sc` | `jmm` |
|---|---|---|---|
| `condPingPong` (`ReentrantLock` + `Condition`) | PASS, 300 invocations | exhausted, **0 completed** (4 executions, all inconsistent: "SeqCst violations, coher. phase") | **"Concurrent test has hung"**, livelock, first execution |
| `monitorPingPong` (`synchronized` + `wait`/`notifyAll`) | PASS, 300 | exhausted, **0 completed** (4, all inconsistent) | **livelock**, first execution |
| `condNoWaitAfter` (control: B signals and returns) | PASS, 300 | exhausted, 2 completed, value 2 | exhausted, 2 completed, value 2 |

**What Lincheck does wrong.** The `jmm` execution graph shows it directly: `T2:16: Notify` (B's `signalAll`), then
`T2:29: Wait^req` and `T2:30: Wait^rsp … senders: T2:16`, and the same sender for every later iteration (the monitor
variant: `senders: T2:11`, B's `notifyAll`). B's wait is completed by the notify that B itself issued before waiting,
so B never blocks; A's `Wait^req` (`T1:19`) stays without a response and A is never scheduled; after 101 iterations the
loop detector reports a livelock. In a JVM a notify wakes only threads already waiting. In the event-structure code a
wait request synchronizes with any notify of the same monitor (`eventstructure/EventSynchronization.kt:380–385`,
`WaitLabel.getResponse`), every notify is handled as a broadcast that may complete any number of waits ("multiple
wake-ups due to single notify can be interpreted as spurious", `EventStructure.kt:1546–1556`), and broadcast notifies
are exempt from the one-wait-per-notify checks (`EventStructure.kt:679–689`, `consistency/LockConsistencyChecker.kt:55–56`).
Under `sc` the executions where the wait reads its own earlier notify are rejected at the coherence phase, and the
execution where B's wait stays blocked until A's notify is never produced, so a program in which every execution goes
through such a wait completes nothing and is reported exhausted (G5). Spurious wakeups are allowed by the JLS, but a
run in which every wakeup is spurious while the notified thread is never scheduled is not a livelock of the program.

**Relation to apktool's finding.** Distinct: apktool's gap is `Thread.interrupt()` not waking a blocked thread
(`EventStructureMonitorTracker.interruptWait` and `EventStructureParkingTracker.interruptPark` are
`TODO("Not yet implemented")`); no interrupt is involved here, and the control (a notify by another thread to a thread
already waiting) works. Same tracker family, different defect.

**G5 against termux's `ToolGapLooperTest`.** Compared, not run: termux's `ByteQueue.write` can notify
(`ByteQueue.java:103`) and then wait on the same monitor in the next pass of its loop (line 72). Its B5, which completes
0 executions, has that shape, and so does C1 (a writer that waits on a full queue), which completes only 5 ("also looks
low" in termux's `RESULT.md`): the executions that go through such a wait are lost. The canal barrier programs also have
a thread waiting after its own `signalAll` (B's `await(1007)` after `single`'s `notify`). Very likely the same defect.
Not in `data/lincheck-issues.json` (L14, blocking queue `take`/`put`, is listed as fixed and does not describe this).

### G2. `classic` hangs on `MemoryMetaManager.removeBatch(1) || removeBatch(2)` (new; the class initialiser is incidental)

- Agent's workaround (`tests/ToolGapClinitWarmupServerTest.kt`, the agent's unforced server test with
  `String.format("%d", 1)` before the run, 200 invocations): CLDR initialised before the run
  (`Unsafe.shouldBeInitialized` → false), and the run **still hangs** ("The execution has hung", 112 s): the ack thread
  at the first line of the synchronized `removePositionRange` (`MemoryMetaManager.java:148`, no Lincheck frame, i.e.
  blocked in the JVM), the rollback thread parked by the scheduler in `Injections.beforeMethodCall` at line 149
  (`Collections.min` over the `ConcurrentHashMap`) — the agent's first variant. So `CLDRLocaleProviderAdapter.<clinit>`
  was only where the holder happened to be suspended.
- Reduction (`tests/ToolGapSyncMethodHangTest.kt`, log `out/verify-logs/ToolGapSyncMethodHangTest.classic.log`):
  `plainObject` (a synchronized method with `removePositionRange`'s shape: `containsKey`, `Collections.min` of a
  `ConcurrentHashMap`'s keys, `remove`) PASS 200 invocations; `guavaComputingMap` (the same object created through
  canal's `MigrateMap.makeComputingMap`, as `MemoryMetaManager.java:22` creates its batches) PASS 200;
  `memoryMetaManager` (canal's `MemoryMetaManager`: `start`, two `addBatch`, then `removeBatch(1) || removeBatch(2)`)
  **"Concurrent test has hung"**. In a JVM neither call can block.
- What Lincheck does wrong: the waiter blocks on the real monitor (the instrumented monitor handling of the synchronized
  method is bypassed; `SynchronizedMethodTransformer` in `jvm-agent/.../transformers/MonitorTransformers.kt` releases the
  JVM monitor at the method's entry only through `invokeIfInAnalyzedCode`) while the holder is suspended by the scheduler, so the invocation times out. The trigger is
  narrower than "a synchronized method" and was not isolated within the budget; what the canal program has and the
  passing ones lack is the per-call Guava `LocalCache` lookup before the method (`MemoryMetaManager.java:93`) and the
  exception built with `String.format` and thrown out of it (lines 151–154).
- Family: not L24 (missed interleavings) and not L32 (a loop-bound livelock report): this is a real timeout with a
  thread blocked outside Lincheck's control. Same symptom as nacos's verified `ToolGapOutsideLockTest` (an instrumented
  `park` bypassed, the open remainder of L16), but here nothing is allocated before the run. Recorded as new.

### G1, G3

G1 is glide's verified `ConstantHashCodeTransformer` defect (`super.hashCode()` rewritten to a virtual call); the
agent's log shows the same `StackOverflowError` between `Injections.hashCodeDeterministic` and
`EntryPosition.hashCode` (`EntryPosition.java:88`, `int result = super.hashCode();`). G3 was not re-checked (budget):
one execution of ~4,300 events of lock-heavy code that neither checker finishes, `#blocked = 0`, no dump; probably L26.

## Runs (10 `hunt-*` calls, no jcstress)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/canal` (adds `VerifyTimelineBarrierThreadsTest`, `ToolGapConditionSelfSignalTest`, `ToolGapClinitHangTest`, `ToolGapClinitWarmupServerTest`) | 13 files compiled |
| 2 | `FindingTimelineBarrierTest classic 120` | FAIL, 12.9 s, outcome 0 (F1) |
| 3 | `VerifyTimelineBarrierThreadsTest threads 240` | PASS, 140.7 s: natural 40,563 runs `{2=40563}`, preset 11,903 runs `{1=11903}` |
| 4 | `FindingServerAckRollbackScheduleTest classic 120` | FAIL, 27.2 s, "ok ok 3:[e0,e1]" (F2) |
| 5 | `ToolGapConditionSelfSignalTest all 240` | CRASH: my control's expected value was wrong (1 instead of 2; A always sets 2) |
| 6 | `hunt-compile repos/canal` (control fixed) | 13 files compiled |
| 7 | `ToolGapConditionSelfSignalTest all 300` | FAIL, 75 s: table above (G4, G5) |
| 8 | `ToolGapClinitWarmupServerTest classic 240` | FAIL, 112 s, "The execution has hung" with CLDR initialised before the run (G2) |
| 9 | `hunt-compile repos/canal` (adds `ToolGapSyncMethodHangTest`) | 14 files compiled |
| 10 | `ToolGapSyncMethodHangTest classic 240` | FAIL, 76.6 s: `plainObject` pass, `guavaComputingMap` pass, `memoryMetaManager` hung (G2) |

All logs are in `out/verify-logs/`. `tests/ToolGapClinitHangTest.kt` (a `String.format` inside a synchronized method,
cold and warm) was compiled but not run: the warm-up run made its question moot.
