# apache/skywalking-java — org.apache.skywalking:apm-agent-core:9.6.0

## Scope
`apm-agent-core` 9.6.0 is a shaded jar (8,535 entries).
It bundles the agent's own DataCarrier (`META-INF/maven/org.apache.skywalking/java-agent-datacarrier`, version 9.6.0,
package `org.apache.skywalking.apm.commons.datacarrier`), so no second artifact was fetched.
Maven Central has no sources jar for it (`hunt-fetch`: "sources: 0 file(s)").
The sources were fetched from the GitHub tag `v9.6.0` into `sources/v9.6.0/datacarrier/` (20 files) and
`sources/v9.6.0/agent-core/` (279 files; only `plugin/NullClassLoader` is not at the expected path).
The line numbers in the Lincheck traces (`Buffer.java:45/46/53`, `AtomicRangeInteger.java:43–48`,
`SamplingService.java:91/92/113/120–128`) match these files.

Chosen, in this order:

1. **DataCarrier, the twin the first run tested** (apache/skywalking, F40 lost close, F41 `Buffer.save`
   over-acceptance, F42 `ConsumerPoolFactory`, withdrawn F14 plain-slot hand-off).
   The agent's copy differs from the first run's 8.8.1 copy in two places.
   `Channels` now uses `ArrayBlockingQueueBuffer` for `BLOCKING` and `Buffer` only for `IF_POSSIBLE`
   (`Channels.java:38–42`).
   `ConsumeDriver` has the fix of apache/skywalking-java #748 (volatile `running`, checked again under the lock,
   `ConsumeDriver.java:30, 86–93, 130–137`).
   `Buffer`, `AtomicRangeInteger`, `ConsumerThread`, `MultipleChannelsConsumer` and `ConsumerPoolFactory` are
   unchanged.
   The agent uses `IF_POSSIBLE` for its trace and log carriers (`TraceSegmentServiceClient.java:68`,
   `LogReportServiceClient.java:59–63`).
   Tested: `Channels.save` → `Buffer.save` (F41), and `ConsumeDriver.begin/close` with `ConsumerThread` (F40).
2. **`sampling.SamplingService`** (named in the brief): `trySampling` / `forceSampled` against the switch of the
   dynamic setting `agent.sample_n_per_3_secs` and the periodic reset.
   All its shared fields are volatile or atomic (`SamplingService.java:49–51`), so `sc` and `jmm` cannot differ.
   The candidates are interleavings.

Threading contracts used:
any thread produces into a DataCarrier, one consumer thread drains each buffer
(`ConsumeDriver.allocateBuffer2Thread`, `ConsumeDriver.java:111–120`);
`trySampling` is called by every application thread that creates a tracing context
(`ContextManagerExtendService.java:95`);
the sampling rate is changed by the single `CommandService` thread
(`ConfigurationDiscoveryCommandExecutor.java:40` → `ConfigurationDiscoveryService.handleConfigurationDiscoveryCommand`
→ `SamplingRateWatcher.notify`), so `setRate` is in a non-parallel group.

Left out:
- `TracingContext` async finish (`asyncSpanCounter`, `asyncFinishLock`, `TracingContext.java:97–103, 393–478`), the
  profiling slots (`ProfileTaskExecutionContext`, `ThreadProfiler`) and `GRPCChannelManager`.
  They need a booted agent: `TracingContext`'s constructor fetches `ProfileTaskExecutionService` from the
  `ServiceManager` enum singleton (`TracingContext.java:130–134`), and finishing a segment notifies static listener
  registries.
  Static state that lives across invocations is a known checker gap (addendum B3).
  By reading, the async finish protocol does both checks under `asyncFinishLock`, which looks sound.
- Meters (`Counter` over `DoubleAdder`, `Histogram` over `AtomicLong`): statistics, and `Striped64` is a JDK class
  the checker mis-models (addendum B1.4).
- `ConsumerPoolFactory` (first-run F42): the source is identical, so the finding is present.
  It was not run, because `apm-agent-core` never uses it (no reference in the 279 sources).
- The plain-slot hand-off of `Buffer` (first run's withdrawn F14, SPEC-ONLY): the code is identical, so the same
  verdict applies. Not run again.
- `MultipleChannelsConsumer` / `BulkConsumePool`: not used by `apm-agent-core`.
  `MultipleChannelsConsumer.run()` starts with the same `running = true` as `ConsumerThread.run()`
  (`MultipleChannelsConsumer.java:45`). Not tested.

## Results
Custom scenarios, 10,000 invocations each; `hunt-run-class` with a 120 s timeout per checker.
"not run" means not run.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingSamplingEnableNpeTest | org.apache.skywalking.apm.agent.core.sampling.SamplingService | custom: `setRate(2) ‖ trySampling()` (sampling off before) | FAIL (7 s) | FAIL (9 s) | FAIL (11 s) | BUG-SC (F1) |
| FindingSamplingCasRaceTest | org.apache.skywalking.apm.agent.core.sampling.SamplingService | custom: `setRate(2)`; `trySampling() ‖ trySampling()` | FAIL (10 s) | FAIL (11 s) | FAIL (13 s) | BY-DESIGN (F2) |
| FindingBufferLostElementTest | org.apache.skywalking.apm.commons.datacarrier.buffer.Channels → buffer.Buffer (IF_POSSIBLE, 1 channel × 2 slots) | custom: `produce(2) ‖ produce(3), produce(4)`; then `obtain()` | FAIL (21 s) | FAIL (25 s) | FAIL (33 s) | BUG-SC (F3 = first-run F41, present) |
| org.apache.skywalking.apm.commons.datacarrier.consumer.FindingLostShutdownTest | org.apache.skywalking.apm.commons.datacarrier.consumer.ConsumeDriver + ConsumerThread | `begin(); close()`; real threads, 200 runs (`stress`) | not run (threads started inside the test: no linearizability form); `stress`: FAIL, lost in 187 of 200 runs | not run | not run | BUG-SC (F4 = first-run F40, present) |

## Findings

### F1. Switching sampling on at runtime makes a concurrent `trySampling` throw `NullPointerException` — BUG-SC
- Test: `tests/FindingSamplingEnableNpeTest.kt` (harness `tests/SamplingHarness.kt`);
  logs: `out/logs/FindingSamplingEnableNpeTest.{classic,sc,jmm}.log`, all three FAIL with the same result.
- Scenario and results (classic report):

  | Thread 1 | Thread 2 |
  |---|---|
  | setRate(2): void | trySampling(): NullPointerException |

  `setRate(n)` is `SamplingRateWatcher.notify(new ConfigChangeEvent("n", MODIFY))`, the call
  `ConfigurationDiscoveryService` makes for a new `agent.sample_n_per_3_secs`.
  Before the scenario, sampling is off: the default rate is -1 (`Config.java:87`).
  The harness gives the service the two fields `boot()` sets (`samplingRateWatcher`, a manual `service` scheduler) with
  `Unsafe.putObject` in the constructor, because `boot()` needs the `ServiceManager` singleton and starts a thread.
  The static loggers are set to `NoopLogger` (`LogManager.setLogResolver(null)` before class initialisation).
- Explanation (`sources/v9.6.0/agent-core/sampling/SamplingService.java`):
  ```java
  49  private volatile boolean on = false;
  50  private volatile AtomicInteger samplingFactorHolder;        // null until sampling starts
  91  if (on) {                                                   // trySampling
  92      int factor = samplingFactorHolder.get();
  113 samplingFactorHolder = new AtomicInteger(0);                // resetSamplingFactor
  121 if (!on) {                                                  // handleSamplingRateChanged
  122     on = true;
  123     this.resetSamplingFactor();
  ```
  The switch publishes the flag before the counter. Classic trace: thread 1 writes `on = true` (line 122), enters
  `resetSamplingFactor`, allocates the counter and is switched out before line 113. Thread 2 reads `on → true`
  (line 91) and `samplingFactorHolder → null` (line 92). NPE: "Cannot invoke AtomicInteger.get() because <local11>
  is null at SamplingService.trySampling(SamplingService.java:92)".
  `jmm` graph: `T1:8` reads `on = true` with `rf: T0:36` (the write at line 122), and `T1:10` reads
  `samplingFactorHolder = null` with `rf: T-1:0`.
  All the accesses are volatile, so this is a plain interleaving.
  By reading, `forceSampled()` (lines 106–108) has the same gap. `ContextManager.createEntrySpan` calls it for every
  incoming request that carries a trace context (`ContextManager.java:112`).
- Contract: `trySampling`: "@return true if should sample this trace segment. When sampling mechanism is on, return
  true if sample limited is not reached." (`SamplingService.java:88`).
  `agent.sample_n_per_3_secs` is documented as a dynamic setting
  (`docs/en/setup/service-agent/java-agent/configuration-discovery.md` of v9.6.0: "Java agent supports the following
  dynamic configurations. … agent.sample_n_per_3_secs | The number of sampled traces per 3 seconds | -1").
  Either order of the two calls gives `true`. An exception is not an answer.
- Effect in the agent: the NPE leaves `ContextManagerExtendService.createTraceContext` (line 95).
  The plugin interceptor catches it and logs "before method intercept failure" (`InstMethodsInter.java:83–85`),
  and that request is not traced.
- Hardware: not a relaxed-memory pattern. The `classic` checker (real memory) reproduces it.
- Upstream: not found. Searched issues and PRs of apache/skywalking and apache/skywalking-java for "trySampling",
  "SamplingService", "sample_n_per_3_secs" and "sampling NullPointerException".
  The order `on = true; resetSamplingFactor()` was safe while it ran only in `boot()`.
  apache/skywalking #6232 (2021-01, "Support dynamic change SAMPLE_N_PER_3_SECS on java agent") moved it into
  `handleSamplingRateChanged()`, which now also runs from the configuration thread at runtime.
  `SamplingService.java` and `SamplingRateWatcher.java` are identical on `main` (checked 2026-12-08).
- Confidence: high that it happens (three checkers, trace explained line by line).
  The impact is small: the gap is two statements wide, it opens only at the first switch from off to on, and the cost
  is one untraced request plus an error log line.

### F2. Two concurrent `trySampling` calls in a fresh window: the loser of the CAS is not sampled although the limit is not reached — BY-DESIGN
- Test: `tests/FindingSamplingCasRaceTest.kt`; logs: `out/logs/FindingSamplingCasRaceTest.{classic,sc,jmm}.log`,
  all three FAIL.
- Scenario and results (classic): `setRate(2)`, then `trySampling(): true ‖ trySampling(): false`.
  Both threads read factor 0 (line 92), and both pass the check `0 < 2` (line 93).
  Thread 1's `compareAndSet(0, 1)` wins, and thread 2's `compareAndSet(0, 1)` fails and is returned as is (line 94).
  There is no retry.
  By reading, the periodic reset (line 113, every 3 s) between lines 92 and 94 has the same effect.
- Contract: the Javadoc of line 88 says "return true if sample limited is not reached", which this violates.
  The user-facing setting promises only an upper bound: "SAMPLE_N_PER_3_SECS means sampling N TraceSegment in 3
  seconds tops" (`Config.java:84–85`).
  The maintainers answered exactly this question in apache/skywalking #6836 (2021-04, "The `trySampling` method use
  CAS, In extreme situation, It may result in some requests be ignored but sum of the sampled requests even less than
  the threshold"): "we never declared `SAMPLE_N_PER_3_SECS` that N is an accurate number and must be kept."
  The Javadoc sentence came later (apache/skywalking #8227 → skywalking-java #80, a comment fix).
  Hence BY-DESIGN.
- Upstream: known (#6836), not considered a bug.

### F3. `Buffer.save` (IF_POSSIBLE) reports success for more elements than the ring holds; one is never obtained — BUG-SC (first-run F41, present in the agent 9.6.0)
- Test: `tests/FindingBufferLostElementTest.kt`; logs: `out/logs/FindingBufferLostElementTest.{classic,sc,jmm}.log`,
  all three FAIL.
  Explanation: `explanations/F3.md`; story: `stories/F3.json`.
- Scenario and results (ring of 2 slots, one channel; `obtain()` sorted by the test). Classic:

  | Thread 1 | Thread 2 |
  |---|---|
  | produce(2): true | produce(3): true |
  | | produce(4): true |
  | obtain(): [2, 3] | |

  `sc` and `jmm` report the mirror image, `obtain(): [3, 4]`.
  `produce(x)` is `Channels.save(x)`, i.e. `DataCarrier.produce` without a driver (`DataCarrier.java:79–86`),
  with the three `IF_POSSIBLE` retries of `Channels.save` (`Channels.java:49–62`, `SimpleRollingPartitioner.java:35`).
- Explanation (`sources/v9.6.0/datacarrier/buffer/Buffer.java`): `int i = index.getAndIncrement();` (45),
  `if (buffer[i] != null) … return false;` (46–49), `buffer[i] = data; return true;` (53–54), on a plain `Object[]`
  (28).
  `AtomicRangeInteger` (lines 40–51) hands index 0 out again after `bufferSize` calls.
  Classic trace: T1 gets index 0, reads `buffer[0] → null` (46), switch. T2 `produce(3)` gets index 1 (the CAS at
  `AtomicRangeInteger.java:44` wraps the counter) and stores 3. T2 `produce(4)` gets index 0, reads `null` and
  stores 4. T1 stores 2 over 4 (53). Three `true`, element 4 lost.
  This is a plain interleaving, the same as the first run's F41 on `apm-datacarrier` 8.8.1.
- Contract: `DataCarrier.produce`: "@return false means produce data failure. The data will not be consumed."
  (`DataCarrier.java:77`); `QueueBuffer.save`: "@return true if saved" (`QueueBuffer.java:31`).
- Hardware: not a relaxed-memory pattern. Classic reproduces it.
- Upstream: not found (first run's search; "DataCarrier Buffer" repeated for both repositories, nothing related).
  `Buffer.java`, `Channels.java` and `AtomicRangeInteger.java` are identical on apache/skywalking-java `main`.
- Confidence: high that it happens.
  Medium-low on impact: with the defaults of 5 × 300 slots (`Config.java:323, 325`), one producer must stay paused
  between lines 46 and 53 while 300 saves go to its channel. `IF_POSSIBLE` is lossy anyway, but here the loss is
  silent.

### F4. A `close()` right after `begin()` is lost, and the consumer thread never stops — BUG-SC (first-run F40, present in the agent 9.6.0)
- Test: `tests/FindingLostShutdownTest.kt` (package `org.apache.skywalking.apm.commons.datacarrier.consumer`);
  log: `out/logs/org.apache.skywalking.apm.commons.datacarrier.consumer.FindingLostShutdownTest.stress.log`
  ("shutdown lost in 187 of 200 runs").
  Explanation: `explanations/F4.md`; story: `stories/F4.json`.
  The model-checker methods `sc`/`jmm` of the class (litmus with threads started inside) were not run.
- Scenario: `driver.begin(channels); driver.close(channels);` on a `ConsumeDriver` with one `ConsumerThread`, the calls
  behind `DataCarrier.consume(consumer, 1)` and `DataCarrier.shutdownConsumers()`.
  The probe counts the polls that start after `close()` returned. A thread that obeys the shutdown makes at most two.
  The third one marks the run as lost, and the probe then calls `ConsumerThread.shutdown()` on its own thread so that
  the run ends.
- Explanation (`sources/v9.6.0/datacarrier/consumer/ConsumerThread.java`, `ConsumeDriver.java`):
  `private volatile boolean running;` (27), `run() { running = true; … while (running)` (48–52),
  `shutdown() { running = false; }` (87–89); `consumerThread.start()` (`ConsumeDriver.java:96`),
  `consumerThread.shutdown()` (140).
  When `shutdown()` runs before the new thread reaches line 49, its `false` is overwritten.
  The #748 fix makes it worse in this copy: after the first `close()`, the driver's own flag is `false`, so a second
  `close()` returns at line 130 and can no longer reach the thread.
  That is why the probe stops the thread itself; the first run's probe called `close()` a second time.
- Contract: `DataCarrier.shutdownConsumers`: "shutdown all consumer threads, if consumer threads are running."
  (`DataCarrier.java:157`).
- Hardware: real threads on this machine, 187 of 200 runs.
- Upstream: not found. apache/skywalking-java #748 fixed `ConsumeDriver` but not `ConsumerThread.run()`.
  `ConsumerThread.java` and `ConsumeDriver.java` are identical on `main`.
- Confidence: high that it happens.
  Low on impact for the agent itself: it starts its consumers at boot and shuts them down at JVM exit
  (`TraceSegmentServiceClient.java:69, 80`), and the threads are daemons.
  `DataCarrier.consume()` called twice in a row (`DataCarrier.java:126–130`) would leave two threads draining one
  channel. That case was not tested.

## Tool gaps and limitations met
- None that changed a result.
  The classic reports print `[WARN] Failed to get object field offset for field arg$1` for the method-reference lambda
  `this::resetSamplingFactor` (seen in the first run too). The results are unaffected.
- `SamplingService` and `TracingContext` depend on the `ServiceManager` enum singleton and static registries.
  `SamplingService` was tested by setting its two `boot()` fields with `Unsafe.putObject`, and `TracingContext` was
  left out.

## Notes
- JDK 17 throughout. 6 `hunt-*` calls: 1 fetch, 1 compile, 3 `hunt-run-class`, 1 `hunt-run` (`stress`).
  No jcstress and no herd: no candidate is relaxed-memory only.
- First run's DataCarrier findings in the agent's copy: F41 present (re-run, F3); F40 present (re-run, F4, now not
  repairable by a second `close()`); F42 present by source identity (not run, unused by the agent);
  withdrawn F14 (SPEC-ONLY) present by source identity (not run).
- `FindingSamplingCasRaceTest` stays as the evidence for the BY-DESIGN verdict of F2. It is not a bug report.
