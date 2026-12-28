# Verification — apache/skywalking-java (`org.apache.skywalking:apm-agent-core:9.6.0`)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. Switching sampling on at runtime makes a concurrent `trySampling` throw `NullPointerException` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `SamplingService`/`SamplingRateWatcher` and the call path from the configuration thread; classic re-run FAIL; the three agent logs; jar line tables; what the NPE does in the interceptors and in the Undertow plugin; upstream |
| F2. One CAS attempt, no retry: under-sampling (BY-DESIGN) | **BY-DESIGN** | Source line 94; classic re-run FAIL; #6836 quote and #8227 / skywalking-java #80 read |
| F3. `Buffer.save` (IF_POSSIBLE) returns `true` for more elements than the ring holds (first-run F41) | **REAL-BUG** (BUG-SC, critical) | Source of `Buffer`, `AtomicRangeInteger`, `Channels`; classic re-run FAIL with the same trace; jar line tables; upstream main |
| F4. A `close()` right after `begin()` is lost; the consumer thread never stops (first-run F40) | **REAL-BUG** (BUG-SC, high) | Source of `ConsumeDriver` (#748 version) and `ConsumerThread`; probe logic; real-thread re-run 194 of 200; jar line tables; upstream main |

The jar has no sources on Maven Central; the agent took them from the GitHub tag `v9.6.0`.
I checked that the tested classes match these files by parsing the `LineNumberTable` and the field and method
references of the classes in `lib/apm-agent-core-9.6.0.jar` (Python, no JVM).
`SamplingService.trySampling` reads `on` at 91 and `samplingFactorHolder` at 92, `resetSamplingFactor` writes it at
113, `handleSamplingRateChanged` writes `on` at 122 and calls the reset at 123.
`Buffer.save` has lines 45/46/53, and `AtomicRangeInteger.getAndIncrement` has 43–50.
In `ConsumerThread`, `run` writes `running` at 49 and reads it at 52, and `shutdown` writes it at 88.
In `ConsumeDriver`, `begin` calls `start` at 96 and writes `running` at 98; `close` reads `running` at 130 and 135,
writes it at 138 and calls `shutdown` at 140.
All of these match `sources/v9.6.0/`.
The stack traces in the logs agree.

## F1. Switching sampling on at runtime makes a concurrent `SamplingService.trySampling` throw `NullPointerException`

**Source** (`sources/v9.6.0/agent-core/sampling/SamplingService.java`).
`private volatile boolean on = false;` (49) and `private volatile AtomicInteger samplingFactorHolder;` (50), null until
the first reset.
`trySampling`: `if (on) { int factor = samplingFactorHolder.get(); …` (91–92).
`forceSampled`: `if (on) { samplingFactorHolder.incrementAndGet(); }` (107–108).
`handleSamplingRateChanged`: `if (rate > 0) { if (!on) { on = true; this.resetSamplingFactor(); …` (120–123), with
`resetSamplingFactor() { samplingFactorHolder = new AtomicInteger(0); }` (113).
The flag is published before the counter. Every access is volatile, so this is an ordinary interleaving: a thread
switch between 122 and 113 is enough.
Switching off (136) does not null the counter, so the gap opens only at the first off→on switch of a JVM.
With the default `SAMPLE_N_PER_3_SECS = -1` (`Config.java:87`) `boot()` (68) leaves the counter null.

**Who switches it at runtime.** `ConfigurationDiscoveryService.boot()` schedules `getAgentDynamicConfig` on its own
thread (`ConfigurationDiscoveryService.java:92–102`). That method fetches the commands and passes them to
`CommandService.receiveCommand` (237). The single `CommandService` thread (`CommandService.java:43, 66`) runs
`ConfigurationDiscoveryCommandExecutor.execute` → `handleConfigurationDiscoveryCommand`
(`ConfigurationDiscoveryCommandExecutor.java:39–40`). That calls `watcher.notify(… MODIFY)`
(`ConfigurationDiscoveryService.java:168–171`), and `SamplingRateWatcher.activeSetting` runs
`samplingRate.set(…)` and then `samplingService.handleSamplingRateChanged()` (`SamplingRateWatcher.java:45, 50`).
The test's `setRate` is exactly `SamplingRateWatcher.notify(new ConfigChangeEvent(n, MODIFY))`, in a non-parallel
group (one configuration thread). That is the right contract.
`trySampling` is called by every application thread that creates a trace context
(`ContextManagerExtendService.java:95`). `forceSampled` is called for every entry span with a valid carrier
(`ContextManager.java:111–112`).

**Effect on the application thread.** The NPE leaves `trySampling` → `createTraceContext` →
`ContextManager.getOrCreate` (62, before `CONTEXT.set` at 65) → `createEntrySpan`/`createLocalSpan`/`createExitSpan`.
- In the usual plugin shape, the call sits in an interceptor's `beforeMethod`. Every interceptor catches `Throwable`
  and logs: `InstMethodsInter.java:82–87`, `StaticMethodsInter.java:79–81`, the `WithOverrideArgs` and V2 variants,
  `ConstructorInter` and the bootstrap templates (`InstanceMethodInterTemplate.java:86`). The application call
  proceeds untraced. `afterMethod`'s `stopSpan` then also throws on the missing context, and that is caught too
  (`InstMethodsInter.java:109–114`).
- It is not always caught. The Undertow 2.x plugin is a default plugin: it is in `apm-sniffer/apm-sdk-plugin`, module
  `undertow-plugins`, and listed in `Plugin-list.md`. `RootHandlerInterceptor.beforeMethod`, on
  `Undertow$Builder.setHandler(HttpHandler)`, wraps the application's root handler:
  `allArguments[handlerIndex] = new TracingHandler(...)` (`RootHandlerInterceptor.java:38`).
  `TracingHandler.handleRequest` calls `ContextManager.createEntrySpan(...)` at line 62, outside any `try`, and the
  application's `next.handleRequest(exchange)` only at line 84 (tag v9.6.0, fetched by GET).
  So the NPE leaves the root handler before the application has seen the request.
  Undertow's `Connectors.executeRootHandler` catches it, sets 500 and ends the exchange
  (`Connectors.java` 2.2.24.Final, 422–433). That one application request fails.

**Contract.** `SamplingService.java:88`: "@return true if should sample this trace segment. When sampling mechanism is on,
return true if sample limited is not reached." An exception is no answer, and either order of the two calls
returns `true`. The setting is documented as dynamic: `docs/en/setup/service-agent/java-agent/configuration-discovery.md`
(v9.6.0), line 23 "Java agent supports the following dynamic configurations.", line 27
"| agent.sample_n_per_3_secs | The number of sampled traces per 3 seconds | -1 | - |".

**Checker artefacts.** None. The `classic` failure is a real interleaving on real memory: the trace shows
`on = true` (122), the `AtomicInteger.<init>` (113), the switch, `on ➜ true` (91), `samplingFactorHolder ➜ null` (92),
NPE, and then the store at 113.
The harness sets the two fields that `boot()` would set (`samplingRateWatcher`, `service`) with `Unsafe.putObject`
in the test-instance constructor, and sets the static log resolver once. Neither is touched by the racing lines.
`jmm` graph: `T1:8` reads `on = true` rf `T0:36` (line 122), `T1:10` reads `samplingFactorHolder = null` rf `T-1:0`.

**Evidence.** Agent: classic/sc/jmm FAIL (`out/logs/FindingSamplingEnableNpeTest.*.log`).
Verifier: classic FAIL in 7 s, same result `setRate(2): void ‖ trySampling(): NullPointerException`, NPE at
`SamplingService.java:92` (`out/verify-logs/FindingSamplingEnableNpeTest.classic.log`).

**Upstream.** Not found. apache/skywalking-java has issues disabled (`has_issues: false`); its issues live in
apache/skywalking. I searched both repositories for `samplingFactorHolder`, `trySampling`,
`SamplingService NullPointerException`, `handleSamplingRateChanged` and `sample_n_per_3_secs NPE`.
The hits are #6836, #8227 (sampling questions and the comment fix), #6232 (the PR that made the rate dynamic, 2021)
and an unrelated 2017 start-up issue (#694).
`SamplingService.java` on `main` is byte-identical to v9.6.0. Its last change is #487 (2023-03), so 9.7.0 and 9.8.0
have the same code.

**Severity: high.** The core operation `trySampling` (and `forceSampled`) throws.
Behind the default Undertow plugin the application's HTTP request fails with 500. Behind the interceptor-based
plugins the request runs untraced with error log lines.
The window is two statements wide, once per JVM, at the first runtime switch from off to on. That makes it rare, but
the rubric judges the effect.

## F2. Two concurrent `trySampling` calls: the CAS loser is not sampled although the limit is not reached

**Source.** `return samplingFactorHolder.compareAndSet(factor, factor + 1);` (`SamplingService.java:94`), one attempt
with no retry. Both threads read 0 (92), and both pass `0 < 2` (93). One CAS fails and that thread returns `false`.
Verifier classic re-run: FAIL, `setRate(2)` then `trySampling(): true ‖ trySampling(): false`, the loser's
`samplingFactorHolder.compareAndSet(0, 1): false`
(`out/verify-logs/FindingSamplingCasRaceTest.classic.log`).

**Contract.** The Javadoc of line 88 reads like a promise, but the setting promises an upper bound only:
"{@code #SAMPLE_N_PER_3_SECS} means sampling N {@link TraceSegment} in 3 seconds tops" (`Config.java:84–85`).
apache/skywalking #6836 (2021-04-26) asks this exact question: "The `trySampling` method use CAS, In extreme situation,
It may result in some requests be ignored but sum of the sampled requests even less than the threshold".
wu-sheng answered: "And you should know, we never declared `SAMPLE_N_PER_3_SECS` that N is an accurate number and
must be kept." Quote confirmed through the GitHub API.
The current Javadoc sentence came later, as a comment-only fix (apache/skywalking #8227 → skywalking-java #80,
2021-12). It replaced "@return true, if sampling mechanism is on, and getDefault the sampling factor successfully",
which described the CAS result. **BY-DESIGN.**

## F3. DataCarrier `Buffer.save` (IF_POSSIBLE) returns `true` for more elements than the ring holds; one is never obtained

**Same as first-run F41**, present in the agent's own copy (`java-agent-datacarrier` 9.6.0, package
`org.apache.skywalking.apm.commons.datacarrier`).

**Source** (`sources/v9.6.0/datacarrier/`). `Buffer.save`: `int i = index.getAndIncrement();` (45),
`if (buffer[i] != null) { … IF_POSSIBLE: return false; }` (46–49), `buffer[i] = data; return true;` (53–54), on the
plain `private final Object[] buffer` (28).
`AtomicRangeInteger(0, bufferSize)` (`Buffer.java:35`) has `endValue = maxValue - 1` (`AtomicRangeInteger.java:37`), and
`getAndIncrement` (40–51) returns 0, 1, 0, 1, … for two slots.
Nothing reserves the slot between 46 and 53. These are the same lines as the first run's 8.8.1 file: `Buffer.java`
and `AtomicRangeInteger.java` are unchanged.
The one difference in this copy is in `Channels`, and it narrows where the bug applies: `Channels` builds a `Buffer`
only for non-`BLOCKING` strategies; `BLOCKING` now gets `ArrayBlockingQueueBuffer` (`Channels.java:38–42`). The
strategies are only `BLOCKING` and `IF_POSSIBLE` (`BufferStrategy.java:22`).
The agent uses `IF_POSSIBLE` for its segment and log carriers (`TraceSegmentServiceClient.java:68`,
`LogReportServiceClient.java:59–63`). `Channels.save` retries `Buffer.save` up to 3 times (`Channels.java:49–62`,
`SimpleRollingPartitioner.java:35`), but only after a `false`, so the retries do not touch the race.

**Contract.** `DataCarrier.produce`: "@return false means produce data failure. The data will not be consumed."
(`DataCarrier.java:77`); it returns `channels.save(data)` (86). `QueueBuffer.save`: "@return true if saved"
(`QueueBuffer.java:31`). Three `true` for a ring of two slots, one element never obtained: the drop is silent.

**Evidence.** Verifier classic re-run: FAIL, `produce(2): true ‖ produce(3): true, produce(4): true`, then
`obtain(): [2, 3]` (`out/verify-logs/FindingBufferLostElementTest.classic.log`). The trace:
- T1 gets index 0 and reads `[0] ➜ null` (45–46).
- T2 gets index 1 through `compareAndSet(2, 0)` (`AtomicRangeInteger.java:44`) and stores 3 (53).
- T2 gets index 0, reads `[0] ➜ null` and stores 4.
- T1 stores `[0] = 2` (53) over the 4.

A plain interleaving: no B1/B3 shape (the channels are created in the test instance, and the consumer drains after
both producers end).

**Upstream.** Not found (searched apache/skywalking for `AtomicRangeInteger`, `DataCarrier Buffer lost`; nothing about
this race). `Buffer.java`, `Channels.java`, `AtomicRangeInteger.java` and `DataCarrier.java` on apache/skywalking-java
`main` are byte-identical to v9.6.0. The last code change of `apm-datacarrier` is #748 (2025-01); later commits are
release version bumps.

**Severity: critical** (data lost: an element reported saved is overwritten and never consumed), as for F41.
The practical window is narrow: with 5 × 300 slots (`Config.java:323, 325`) one producer must stay paused between 46
and 53 while 300 saves go to its channel.

## F4. DataCarrier: a `close()` right after `begin()` is lost and the consumer thread never stops

**Same as first-run F40**, present in the agent's copy, and in this copy it cannot be repaired.

**Source.** `ConsumerThread`: `private volatile boolean running;` (27); `run() { running = true; … while (running) {`
(48–52); final drain and `consumer.onExit()` (63, 65); `void shutdown() { running = false; }` (87–89).
`ConsumeDriver` (with #748): `private volatile boolean running;` (30). `begin` checks `running` before and under the
lock (86, 91), starts the threads (95–96) and sets `running = true` (98). `close` checks `!running` before and under
the lock (130, 135), sets `running = false` (138) and calls `consumerThread.shutdown()` (140).
`Thread.start()` returns before the new thread runs `run()`, so `shutdown()`'s `false` (88) can precede `run()`'s
`true` (49) and be overwritten. The lock does not help, because `run()` writes without it.
This is the same race as the first run's 10.1.0 `ConsumerThread` (there lines 48/51/87).

**Difference confirmed.** After the first `close()` the driver's own flag is `false`, so a second `close()` returns
at 130 without reaching the thread. `begin()` again would `start()` an already started thread. So no `ConsumeDriver`
call can stop the lost thread.
`DataCarrier.consume()` called again closes the old driver first (`DataCarrier.java:126–128`), which is then a no-op,
and starts a second thread on the same channels (by reading; not tested).
The first run's probe repaired the run with a second `close()`; this probe calls the package-private
`ConsumerThread.shutdown()` from the consumer thread itself. That is valid: it is only the way to end the run.

**Probe logic checked** (`tests/FindingLostShutdownTest.kt`).
- Every `nothingToConsume()` waits for `closeReturned`, which is counted down only after `close()` returned.
- If `run()` set `true` before the shutdown, at most two polls follow `close()`: the iteration blocked in the latch,
  and the final drain at 63. After the latch, the volatile `running` read at 52 must see `false`.
- A third poll therefore proves that `while (running)` read `true` after `close()` had returned.
- `lost` is read after `exited.await()`. Real threads, no checker, 200 fresh drivers per run.

**Contract.** `DataCarrier.shutdownConsumers`: "shutdown all consumer threads, if consumer threads are running."
(`DataCarrier.java:157`; the method is `driver.close(channels)`, 161–165).

**Evidence.** Agent: "shutdown lost in 187 of 200 runs"
(`out/logs/org.apache.skywalking.apm.commons.datacarrier.consumer.FindingLostShutdownTest.stress.log`).
Verifier re-run: "shutdown lost in 194 of 200 runs" (`out/verify-logs/…FindingLostShutdownTest.stress.log`).
The model-checker methods `sc`/`jmm` of the class were not run (by me or by the agent); the real-thread run does not
depend on Lincheck.

**Upstream.** Not found (searched apache/skywalking and apache/skywalking-java for `ConsumerThread running`,
`ConsumerThread shutdown`, `ConsumeDriver close`, `DataCarrier shutdownConsumers`; #4496 is about non-daemon
threads, which is something else). #748 ("Fix ConsumeDriver running status", merged 2025-01-19) changed only
`ConsumeDriver`. `ConsumerThread.java` and `ConsumeDriver.java` on `main` are byte-identical to v9.6.0.

**Severity: high** (a stop request is lost; the consumer thread leaks and keeps polling forever), as for F40.
The agent itself starts its consumers at boot and stops them at JVM exit (`TraceSegmentServiceClient.java:69, 80`),
and the threads are daemons (`ConsumeDriver.java:56`). So the agent's own use rarely meets it.

## Other notes
- First run's F42 (`ConsumerPoolFactory`) and withdrawn F14: the agent says they are present by source identity and
  unused, and did not run them. I did not re-check them; they are not candidates of this repository.
- `RESULT.md` understates F1's effect ("the interceptor catches it"): behind the Undertow 2.x plugin it reaches the
  request. `explanations/F1.md` is corrected for this.

## Runs made by the verifier
All from `.` with `HUNT_LOG_DIR=repos/skywalking-java/out/verify-logs`, JDK 17, 4 `hunt-*` calls, no jcstress,
no herd (no relaxed-memory candidate):

| Call | Result |
|---|---|
| `bin/hunt-run repos/skywalking-java FindingSamplingEnableNpeTest classic 120` | FAIL, 7005 ms, `trySampling(): NullPointerException` |
| `bin/hunt-run repos/skywalking-java FindingBufferLostElementTest classic 120` | FAIL, 31366 ms, three `true`, `obtain(): [2, 3]` |
| `bin/hunt-run repos/skywalking-java org.apache.skywalking.apm.commons.datacarrier.consumer.FindingLostShutdownTest stress 120` | FAIL, 2453 ms, lost in 194 of 200 runs |
| `bin/hunt-run repos/skywalking-java FindingSamplingCasRaceTest classic 120` | FAIL, 8232 ms, `trySampling(): true ‖ trySampling(): false` |

Files edited: `explanations/F1.md` (effect section with the Undertow path, doc line number, last paragraph),
`explanations/F4.md` (verifier count). `stories/F1.json`, `F3.json` and `F4.json` were checked with `--check-story`:
0 problems each, and their values match the logs.
