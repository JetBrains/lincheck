# apache/skywalking — org.apache.skywalking:library-datacarrier-queue:10.1.0 (+ agent-side twin org.apache.skywalking:apm-datacarrier:8.8.1)

## Scope
`library-datacarrier-queue` is the OAP server's in-process producer/consumer queue ("DataCarrier").
Two artifacts were tested, both built from apache/skywalking:

- **`library-datacarrier-queue:10.1.0`** (package `org.apache.skywalking.oap.server.library.datacarrier`), the artifact of the brief.
  The class the brief names first, `buffer.Buffer` (plain `Object[]` slots + `AtomicRangeInteger`), **does not exist in 10.1.0**:
  the OAP removed it in 9.7.0 (PR #11554, "Change the DataCarrier IF_POSSIBLE strategy to use ArrayBlockingQueue implementation").
  What is left is lock-based: `DataCarrier.produce` → `Channels.save` → `ArrayBlockingQueueBuffer` (`offer` / `drainTo`),
  plus `common.AtomicRangeInteger` (CAS only), `consumer.ConsumerPoolFactory` (a `HashMap` read without the lock that guards its writes)
  and the consumer-thread life cycle (`ConsumeDriver`, `ConsumerThread`).
  All of these were tested.
- **`apm-datacarrier:8.8.1`** (package `org.apache.skywalking.apm.commons.datacarrier`), the twin named in the brief,
  built from `apm-commons/apm-datacarrier` of apache/skywalking v8.8.1.
  It still contains `buffer.Buffer`, the only queue of the project that hands elements over without a lock or a volatile access
  (slots written and read with plain array accesses).
  The same `Buffer.java` (identical modulo the package name, checked with `diff`) shipped in the OAP's own
  `library-datacarrier-queue` 8.9.0 – 9.6.0, and is still the file in `apache/skywalking-java` `main` (the Java agent).

Sources: Maven Central has no sources jar for `library-datacarrier-queue:10.1.0`;
the 19 files were fetched from the GitHub tag `v10.1.0` into `sources/oap-10.1.0/` (reading only, the tests run the published jar).
`sources/org/...` is the unpacked sources jar of `apm-datacarrier:8.8.1`; `sources/oap-9.6.0/` holds `Buffer.java`/`Channels.java` of v9.6.0 for the diff.

Threading contract used by the tests: any thread may produce (`DataCarrier.produce`, `QueueBuffer.save`);
each buffer is drained by exactly one consumer thread
(`ConsumeDriver.allocateBuffer2Thread`: "if consumerThreads.length == channelSize each consumer will process one channel",
otherwise one consumer owns several channels) — `obtain` is bound to a non-parallel group.

Left out:
`SimpleRollingPartitioner` on its own (`volatile int i; i++`, marked `@SuppressWarnings("NonAtomicVolatileUpdate")`: racy by design, it only picks a channel);
multi-channel carriers in linearizability tests (the consumer drains channel after channel, so a drain is not atomic by construction; every test uses one channel);
`Channels.setStrategy` / `setPartitioner` (configuration setters without any thread-safety statement);
the spinning consumer threads (`ConsumerThread`, `MultipleChannelsConsumer`, `BulkConsumePool`) except for the one life-cycle probe of F4;
`BufferStrategy.BLOCKING` (`ArrayBlockingQueue.put`, a known tool gap).

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after; budgets are given per row because the experimental checker
needed much smaller ones than planned (see "Tool gaps and limitations").
"not run" means not run; nothing below is inferred.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| AgentBufferSpscTest | org.apache.skywalking.apm.commons.datacarrier.buffer.Buffer (1 slot, 8.8.1) | save (one producer), obtain (one consumer); 30 × 3000 | not run | PASS | FAIL | BUG-JMM-WEAK (F2) |
| AgentBufferMpscTest | same, 1 slot | save (any thread), obtain (one consumer); 30 × 3000 | FAIL | FAIL | FAIL | BUG-SC (F1); the jmm run reports an F2 outcome first |
| FindingBufferLostElementTest | same, 2 slots | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingBufferUnsafeHandoffTest | same, 1 slot | custom scenario | PASS | PASS | FAIL | BUG-JMM-WEAK (F2) |
| AgentBufferHandoffLitmusTest | same, 1 slot | litmus: save ‖ obtain, then obtain; exhaustive | not run (litmus has no classic mode) | PASS (2 outcomes) | FAIL (10 outcomes) | BUG-JMM-WEAK (F2) |
| HandoffArrayBlockingQueueTwinTest | org.apache.skywalking.oap.server.library.datacarrier.buffer.ArrayBlockingQueueBuffer (10.1.0) | the F2 scenario plus a final obtain | PASS | PASS | PASS | NO-FINDING |
| OapDataCarrierTest | org.apache.skywalking.oap.server.library.datacarrier.DataCarrier → Channels → ArrayBlockingQueueBuffer (10.1.0, IF_POSSIBLE, 1 channel × 2) | produce (any thread), obtain (one consumer); 6 × 200 | PASS | PASS | PASS | NO-FINDING (30 × 3000 and 10 × 1000: sc TIMEOUT) |
| AtomicRangeIntegerTest | org.apache.skywalking.oap.server.library.datacarrier.common.AtomicRangeInteger (10.1.0, range [0, 2)) | getAndIncrement | PASS (3 threads × 2, 30 × 3000) | TIMEOUT (3 × 2, 30 × 3000, 420 s; 2 × 3, 20 × 2000, 250 s) | TIMEOUT (same two configurations) | NO-FINDING, tool limitation; the budget now in the file (2 × 2, 10 × 500) was not run |
| AtomicRangeIntegerLitmusTest | same | litmus: two getAndIncrement racing at the wrap-around; exhaustive | not run (litmus) | PASS | PASS | NO-FINDING |
| AtomicRangeIntegerGetTest | same | getAndIncrement, get | not run | not run | not run | candidate, not verified (see Notes) |
| FindingPoolFactoryGetTest | org.apache.skywalking.oap.server.library.datacarrier.consumer.ConsumerPoolFactory (10.1.0) | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingLostShutdownTest | org.apache.skywalking.oap.server.library.datacarrier.consumer.ConsumeDriver + ConsumerThread (10.1.0) | litmus: begin(); close() | not run (litmus has no classic mode); real-thread stress run: FAIL, shutdown lost in 196 of 200 runs | FAIL | not run | BUG-SC (F4) |

## Findings

### F1. `Buffer.save` reports success for more elements than the ring holds, one of them is never obtained — BUG-SC
- Tested on `apm-datacarrier:8.8.1`. The same source file is in the OAP's `library-datacarrier-queue` 8.9.0 – 9.6.0
  and, byte for byte, in `apache/skywalking-java` `main` (not run there).
  **Not** in `library-datacarrier-queue:10.1.0` (class removed in 9.7.0).
- Test: `tests/FindingBufferLostElementTest.kt`, logs: `out/logs/FindingBufferLostElementTest.{classic,sc,jmm}.log`;
  smallest form: `tests/AgentBufferTest.kt` (`AgentBufferMpscTest`), `out/logs/AgentBufferMpscTest.{classic,sc}.log`.
- Scenario and results (ring of 2 slots, `IF_POSSIBLE`; classic run; `obtain()` is sorted by the test):

  | Thread 1 | Thread 2 |
  |---|---|
  | save(1): true | save(2): true |
  | | save(3): true |
  | obtain(): [1, 2] | |

  Three successful saves into two slots; `3` is gone (`sc` and `jmm` report the mirror image, `obtain(): [2, 3]`, `1` is gone).
  With one slot: `save(4): true ‖ save(3): true` (`AgentBufferMpscTest`, classic and sc).
- Explanation (`sources/org/apache/skywalking/apm/commons/datacarrier/buffer/Buffer.java`):
  ```java
  45  int i = index.getAndIncrement();
  46  if (buffer[i] != null) {          // plain array read
  48      case IF_POSSIBLE:
  49          return false;
  53  buffer[i] = data;                 // plain array write
  54  return true;
  ```
  "Slot is free" (line 46) and "take the slot" (line 53) are two steps, and `AtomicRangeInteger` hands the same index out again
  after `bufferSize` increments.
  Classic trace: thread 1 gets index 0 and reads `buffer[0] == null`; thread 2 saves `2` into slot 1, wraps, gets index 0,
  reads `null`, stores `3`; thread 1 stores `1` over it. All three calls return `true`.
  No relaxed memory involved: plain interleaving.
- Contract: `QueueBuffer.save`: "@return true if saved"; `DataCarrier.produce`: "@return false means produce data failure.
  The data will not be consumed." — so a `true` is the only signal a producer has that the element will reach the consumer.
  The project's own `DataCarrierTest.testIfPossibleProduce` expects exactly 200 `true`, then 200 `false`, then 200 obtained elements from 2 × 100 slots.
- Hardware: not a relaxed-memory pattern, no jcstress; the `classic` checker (real memory) reproduces it.
- Upstream: no issue found (searched issues and PRs of apache/skywalking and apache/skywalking-java for "DataCarrier Buffer";
  #3005 "One trace segment has been abandoned, cause by buffer is full" is the expected drop on a full buffer).
  The OAP stopped using the class in 9.7.0 (PR #11554) without mentioning a defect; the agent repository still has it,
  and `TraceSegmentServiceClient` uses it (`new DataCarrier<>(CHANNEL_SIZE, BUFFER_SIZE, BufferStrategy.IF_POSSIBLE)`, defaults 5 × 300).
- Confidence: high that the behaviour is real (three checkers agree, trace above).
  Medium that the maintainers call it a bug: the index must travel once around the ring between lines 46 and 53 of one producer
  (300 `save` calls on one channel with the agent defaults; failed saves count too, and `Channels.save` retries three times),
  and `IF_POSSIBLE` is a lossy strategy anyway — but here the loss is silent, the producer is told `true`.

### F2. `Buffer` hands elements to the consumer through unsynchronized plain array slots — BUG-JMM-WEAK
- Same code and versions as F1 (tested on `apm-datacarrier:8.8.1`); not in 10.1.0, whose `ArrayBlockingQueueBuffer`
  passes the same scenario (`HandoffArrayBlockingQueueTwinTest`: classic, sc, jmm PASS).
- Test: `tests/FindingBufferUnsafeHandoffTest.kt`, log: `out/logs/FindingBufferUnsafeHandoffTest.jmm.log` (classic PASS, sc PASS, jmm FAIL);
  full outcome sets: `tests/AgentBufferHandoffLitmusTest.kt`, `out/logs/AgentBufferHandoffLitmusTest.{sc,jmm,jmmDefaultField}.log`;
  random test: `AgentBufferSpscTest` (sc PASS, jmm FAIL).
- Scenario and results (1 slot; the element is an object with a non-final field `v`, set to 1 before `save`;
  `obtain()` returns the `v` of what the consumer got):

  | Thread 1 | Thread 2 |
  |---|---|
  | save(1): true | obtain(): [0] |

  The consumer obtains the element but reads the default value of its field.
- Explanation: there is no lock, volatile or atomic access between producer and consumer; the only shared accesses are
  ```java
  53  buffer[i] = data;                          // Buffer.save, plain array write
  69  if (buffer[i] != null) {                   // Buffer.obtain, plain array read
  70      consumeList.add((T) buffer[i]);        // second plain read of the same slot
  71      buffer[i] = null;                      // plain array write
  ```
  In the graph the producer writes `Payload#2.v = 1` (T0:6, plain) and then `Object[]#6[0] = Payload#2` (T0:33, plain, `Buffer.java:53`);
  the consumer reads the slot at `Buffer.java:69` and `:70` (T1:15, T1:19, both `rf: T0:33`)
  and then reads `Payload#2.v` (T1:82) with `rf: T0:5` — the allocation, i.e. the default value.
  This is unsafe publication (message passing through a racy slot): a plain write creates no happens-before edge,
  so seeing the reference does not imply seeing what was written before it.
- Further outcomes of the same race.
  `AgentBufferHandoffLitmusTest` explores the scenario "save ‖ obtain, join both, obtain again" exhaustively:
  under SC 2 executions with the 2 legal outcomes (`consumer=[1] rest=[]`, `consumer=[] rest=[1]`);
  under JMM 10 executions with 10 outcomes — every combination of `consumer` ∈ {`[1]`, `[0]`, `[null]`} and
  `rest` ∈ {`[]`, `[1]`, `[null]`}, plus `consumer=[] rest=[1]` — 8 of them illegal.
  They fall into three groups of very different practical weight:
  1. `consumer=[0] rest=[]` — the outcome above. Needs the producer's two stores to become visible out of order:
     possible on ARM/POWER and after JIT reordering, impossible on x86.
  2. `consumer=[null] rest=[]` — a `null` element is delivered and the saved element is lost
     (also the failure of `AgentBufferSpscTest.jmm`: `save(3): true ‖ obtain(): [null]`):
     the read at line 69 sees the element (`rf: T0:31`), the read at line 70 sees the initial `null` (`rf: T-1:0`),
     line 71 then clears the slot. Read-read incoherence of two plain reads of one location: legal under the JMM,
     but it needs a compiler that separates the two loads and lets the second one observe an older value;
     hardware keeps one thread's reads of one location coherent, and I know of no JIT that does this here.
  3. the six outcomes with `rest=[1]` or `rest=[null]` after the consumer already took the slot (duplicate delivery):
     the final read happens after both threads were joined and still takes the producer's racing write instead of the consumer's `null`.
     Allowed by happens-before consistency only; no real execution produces it. Listed for completeness, not claimed.
- Contract: nothing in the Javadoc speaks about memory visibility; the contract is the purpose of the class.
  `DataCarrier`: "DataCarrier main class. use this instance to set Producer/Consumer Model.";
  `QueueBuffer.save`: "Save data into the queue ... @return true if saved"; `QueueBuffer.obtain`: "Obtain the existing data from the queue".
  A consumer that receives `null` or an element in a state the producer never saved does not obtain "the existing data".
  The agent relies on the hand-off (read in `apache/skywalking-java` `main`): `TraceSegmentServiceClient` passes `TraceSegment`
  objects, whose fields `traceSegmentId`, `ref`, `spans`, … are not final, from application threads to the DataCarrier thread.
- Hardware: none of the three groups can reproduce on x86 (TSO keeps store order and same-thread read order); no jcstress run.
- Upstream: not found. The OAP's replacement (`ArrayBlockingQueue`, 9.7.0) removes the race as a side effect; the agent still has it.
- Confidence: high that the JMM allows group 1 and 2 (explained from the graph, SC passes, the lock-based twin passes).
  Medium to low that group 1 is ever seen in production (the consumer must read the slot within the few nanoseconds in which
  the stores are reordered; it polls every 20 ms), low for group 2.
  A run on an ARM machine with a tight consumer loop would raise it.

### F3. `ConsumerPoolFactory.get` returns `null` for a registered pool while another pool is being created — BUG-SC
- Applies to `library-datacarrier-queue:10.1.0` (and the identical class in `apm-datacarrier:8.8.1`).
- Test: `tests/FindingPoolFactoryGetTest.kt`, logs: `out/logs/FindingPoolFactoryGetTest.{classic,sc,jmm}.log` (all three FAIL with the same results).
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | createIfAbsent(0): true … createIfAbsent(11): true (twelve pools) | |
  | createIfAbsent(12): true | isRegistered(0): false |

  `isRegistered(n)` is `ConsumerPoolFactory.get(name) != null`. Pool 0 is registered before both threads start and is never removed.
- Explanation (`sources/oap-10.1.0/.../consumer/ConsumerPoolFactory.java`):
  ```java
  31  private final Map<String, ConsumerPool> pools;      // 34: pools = new HashMap<>();
  37  public synchronized boolean createIfAbsent(String poolName, Callable<ConsumerPool> creator) throws Exception {
  41          pools.put(poolName, creator.call());
  46  public ConsumerPool get(String poolName) {
  47      return pools.get(poolName);                     // no lock
  ```
  The thirteenth `put` exceeds the default threshold (12) and calls `HashMap.resize()`, which publishes the new, still empty table
  (`table = newTab`, `HashMap.java:703`) before it moves the entries.
  Thread 2 reads that table (`HashMap.getNode`, `HashMap.java:567`), finds bucket 16 empty (`:568`) and returns `null`.
  Plain interleaving; under the JMM the unlocked `HashMap` read is a data race on top of it.
- Contract: weak, stated honestly — the class Javadoc only says "Consumer Pool Factory provides global management for all Consumer Pool."
  It is a global enum singleton and `createIfAbsent` is `synchronized`, so concurrent use is evidently intended,
  but no sentence promises that `get` is safe against a concurrent `createIfAbsent`.
- Hardware: not a relaxed-memory pattern; the `classic` checker (real memory) reproduces it.
- Upstream: not found. The module directory is no longer on `master`
  (PR #13703 "Replace DataCarrier with BatchQueue for metrics pipeline" was merged 2026-02-24; `library-batch-queue` is there instead).
- Confidence: high that the behaviour is real; low to medium that it matters: it needs a thirteenth (25th, 49th, …) pool to be created
  while another thread looks one up, and I did not check how many pools the OAP registers or from which threads.
  The test creates the factory with `Unsafe.allocateInstance` plus a fresh `HashMap`, because the enum singleton would carry
  its map from one invocation to the next; `createIfAbsent` and `get` are the library's unmodified methods.

### F4. A `close()` that follows `begin()` quickly is lost and the consumer thread never stops — BUG-SC
- Applies to `library-datacarrier-queue:10.1.0` (tested). `ConsumerThread.run()` is the same in `apm-datacarrier:8.8.1`
  and in `apache/skywalking-java` `main` (the files differ in one comment word; not run there).
  `MultipleChannelsConsumer.run()` (the `BulkConsumePool` thread) starts with the same statement
  (`MultipleChannelsConsumer.java:45`); not tested.
- Test: `tests/FindingLostShutdownTest.kt`; logs: `out/logs/FindingLostShutdownTest.stress.log` (real threads, no model checker)
  and `out/logs/FindingLostShutdownTest.sc.log` (model checker, SC); `jmm` not run (all accesses involved are volatile).
- Scenario: `driver.begin(channels); driver.close(channels);` on a `ConsumeDriver` with one consumer thread —
  the calls `DataCarrier.consume(consumer, 1)` and `DataCarrier.shutdownConsumers()` make.
  Observed: the consumer thread is still in its polling loop after `close()` has returned.
  The probe counts the polls that start after `close()` returned: a thread that honours the shutdown makes at most two
  (the iteration in progress and the final drain), the third proves that the loop condition was read as `true` after the shutdown;
  the probe then closes the driver a second time so that the run ends.
  Results: real threads — 196 of 200 runs; model checker under SC — the first explored execution.
- Explanation (`sources/oap-10.1.0/.../consumer/ConsumerThread.java`, `ConsumeDriver.java`):
  ```java
  26  private volatile boolean running;          // ConsumerThread
  47  public void run() {
  48      running = true;
  51      while (running) {
  86  void shutdown() {
  87      running = false;
  93  consumerThread.start();                    // ConsumeDriver.begin
  131 consumerThread.shutdown();                 // ConsumeDriver.close
  ```
  The flag is raised by the new thread itself. When `shutdown()` runs before the thread has reached line 48,
  its `false` is overwritten and nothing writes `false` again.
  Graph: T0:163 writes `running = false` (`ConsumerThread.java:87`), then T1:2 writes `true` (`:48`),
  and T1:8, T1:100, T1:192 read `true` at the loop head (`:51`).
  Plain interleaving on a volatile field, not a memory-model issue.
- Contract: `DataCarrier.shutdownConsumers`: "shutdown all consumer threads, if consumer threads are running."
  After `consume()` has returned the driver reports itself as running (`ConsumeDriver.begin` sets `running = true`),
  so the caller cannot know that the request is too early.
- Hardware: reproduced with real threads on this machine, 196 of 200 runs (starting a thread takes far longer than
  the caller needs to reach `close()`).
- Upstream: not found (issue search for "shutdownConsumers"). `apache/skywalking-java` #748 (2025-01, "Fix ConsumeDriver running
  status") made `ConsumeDriver.running` volatile and re-checks it under the lock, but left `ConsumerThread.run()` as it is.
  In apache/skywalking the module directory is no longer on `master` (see F3).
- Confidence: high that the behaviour is real (real threads and model checker agree).
  Medium on relevance: the threads are daemons and SkyWalking itself shuts consumers down long after starting them.
  The case that could matter is `DataCarrier.consume()` called twice in a row, which closes the first driver and starts a second:
  by the code the first consumer thread would then keep draining the same channels. That scenario was **not** tested.

## Tool gaps and limitations met
- No sources jar on Maven Central for `library-datacarrier-queue:10.1.0`: `hunt-fetch` unpacked 0 files; sources read from the GitHub tag.
- Experimental checker on `ReentrantLock`-based code (`ArrayBlockingQueue.offer/drainTo`): `OapDataCarrierTest` sc did not finish
  30 × 3000 in 400 s nor 10 × 1000 in 300 s; 6 × 200 took 58 s (sc) and 87 s (jmm); classic 15 s.
- Experimental checker on a CAS retry loop (`AtomicRangeInteger.getAndIncrement`): two racing increments at the wrap-around
  already take 502 invocations with executions of up to 1585 events before the exploration is exhausted
  (the two threads can make each other's CAS fail repeatedly; where the checker cuts this off I did not look up);
  random scenarios timed out under sc and jmm (420 s, 250 s) where classic passes in 17 s.
- The JMM mode gives plain accesses no per-location coherence at all, not even for reads ordered after both racing writes by `join`
  (F2, group 3). Such outcomes are legal by happens-before consistency but unreachable on real JVMs,
  so every jmm failure on plain fields has to be sorted by hand into "weak hardware / JIT" and "model only".
- Litmus runs print `[WARN] Failed to get object field offset for field arg$1 / arg$2` (captured variables of Kotlin's invokedynamic lambdas);
  the outcome sets look unaffected.
- Enum singletons (`ConsumerPoolFactory.INSTANCE`) keep state across invocations; worked around with `Unsafe.allocateInstance`.
- Machine contention: two `hunt-run` chains outlived the 600 s limit of the calling tool and were continued by it in the background;
  their results are the logs listed above.

## Notes
- WRONG-TEST, fixed: the first `FindingBufferLostElementTest` compared `obtain()` in slot order; classic then reported
  `save(1): false ‖ save(2): true, save(3): true; obtain(): [3, 2]`, which loses nothing and only shows that the slot order
  is not the save order (`out/logs/FindingBufferLostElementTest.unsorted.*.log`). `obtain()` is sorted now.
- WRONG-TEST, fixed: the first litmus read the element's field in the main thread after `join` and therefore could not see the
  default value (`out/logs/AgentBufferHandoffLitmusTest.v1.*.log`, 7 JMM outcomes instead of 10).
  The first `FindingBufferUnsafeHandoffTest` had a final `obtain` and reported a group-3 outcome first
  (`obtain(): [1]`, then `obtain(): [null]`, `out/logs/FindingBufferUnsafeHandoffTest.v1.jmm.log`);
  the final version has no final `obtain` and skips `null` elements, so that its only possible failure is group 1.
- `Buffer` with more than one slot is not linearizable even for one producer and one consumer under SC, by construction:
  `obtain` scans the slots one by one, so it can return a later element without an earlier one and `save` can find "its" slot
  still occupied although the scan has already freed others. I treat this as by-design (nothing promises an atomic drain or FIFO)
  and therefore test one slot, or drain only after the producers have finished. Not run as a separate test.
- Candidates from reading the code, **not verified** (no run):
  - `AtomicRangeInteger.get()` (and `intValue()` …) reads the raw cell and can return `maxValue`, outside `[start, max)`,
    between `incrementAndGet` and the wrap-around `compareAndSet` of another thread. `AtomicRangeIntegerGetTest` is written, never run;
    the class has no documentation and the library itself only calls `getAndIncrement`.
  - `ConsumeDriver.begin()` checks `running` before taking the lock and not again inside it; two concurrent `begin()` calls would
    start every `ConsumerThread` twice (`IllegalThreadStateException`). `BulkConsumePool.begin()` has the same check-then-act on `isStarted`.
  - `ConsumeDriver.running` is a plain field read without the lock by `isRunning()` (called from `DataCarrier.produce`),
    and `DataCarrier.driver` is plain too: a stale-read candidate under the JMM that cannot be tested without the consumer threads.
  - Upstream status of the two `ConsumeDriver` items: the agent repository changed exactly these lines in
    `apache/skywalking-java` #748 (2025-01-19, "Fix ConsumeDriver running status": `volatile`, re-check under the lock);
    the OAP copy in 10.1.0 still has the old code.
- `AtomicRangeIntegerTest`: the budget in the file (2 × 2, 10 × 500) is the next thing to try; it has not been run.
  The logs of the two configurations that timed out are `out/logs/AtomicRangeIntegerTest.3threads.*.log` and `…2x3-20x2000.*.log`.
- JDK 17 throughout.
