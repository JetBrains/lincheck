# alibaba/Sentinel — com.alibaba.csp:sentinel-core:1.8.10

## Scope
JDK 17. Scout pass: 12 `hunt-*` calls, four structures, custom scenarios only, no jcstress.
Everything below under "Findings" is a *candidate*; each entry says what is verified and what is not.

Chosen — shared plain (non-volatile, non-final) state that is read without the lock under which it is written:

- `com.alibaba.csp.sentinel.node.ClusterNode.getOrCreateOriginNode`: double-checked locking over the plain field
  `originCountMap`, a copy-on-write `HashMap`; the `StatisticNode` it publishes has plain fields as well (C1).
- `com.alibaba.csp.sentinel.slots.block.RuleManager` (new in 1.8.7; the rule store behind `FlowRuleManager`,
  `DegradeRuleManager`, `AuthorityRuleManager`): four plain `HashMap` fields written under `synchronized(this)`
  and read without it, one of them a cache that is mutated in place (C2, C3).
- `com.alibaba.csp.sentinel.property.DynamicSentinelProperty`: a plain `value` next to a `CopyOnWriteArraySet`
  of listeners (C4).
- `com.alibaba.csp.sentinel.slots.statistic.base.LeapArray`, through `UnaryLeapArray`: the sliding window behind
  all statistics — `AtomicReferenceArray` slots, plain `WindowWrap.windowStart`, `tryLock` for the bucket reset (C5).

Left out:

- Everything that reads the clock through `TimeUtil.currentTimeMillis()` — a static singleton with a daemon thread
  and `System.currentTimeMillis()`, no way to inject a clock: `ArrayMetric`, the metrics of `StatisticNode`,
  `ThrottlingController`, `WarmUpController`, `DefaultTokenBucket`/`StrictTokenBucket`, the circuit breakers.
  Of `LeapArray` only the methods with an explicit time argument were used.
- `BucketLeapArray`, `OccupiableBucketLeapArray`, `FutureBucketLeapArray`: their `MetricBucket` iterates over
  `MetricEvent.values()` (an array clone, reported as unreadable for the event-structure checker by the
  resilience4j run of this hunt; not re-checked here) and needs `SentinelConfig`.
  `UnaryLeapArray` runs the same `LeapArray.currentWindow` and has the same two-step `resetWindowTo`.
- From the brief's starting points: `ConcurrentLinkedHashMapWrapper`/`CacheMap` (module
  sentinel-parameter-flow-control, not fetched); the `LongAdder`/`Striped64` copies (1.8.10 uses
  `java.util.concurrent.atomic.LongAdder`); `NamedThreadFactory`, `util.function` (no shared state worth a test).
- The slot chain (`CtSph`, `ContextUtil`, `NodeSelectorSlot`, `ClusterBuilderSlot`): copy-on-write maps behind
  volatile fields; needs the static initialisation of the whole framework.
- Documented as inexact, not tested: `MetricBucket.addRT` ("Not thread-safe, but it's okay"),
  `ThrottlingController` ("Contention may exist here, but it's okay"), `StatisticNode.tryOccupyNext`
  ("in high concurrency, the following code may lead more tokens be borrowed").

Threading contracts. No class Javadoc of the four structures states one.
The roles in the tests follow the callers in sentinel-core:
`RuleManager.updateRules` is called from the rule managers' property listeners, whose methods are `synchronized`
(`FlowRuleManager.FlowPropertyListener.configUpdate`), hence one non-parallel group "updater";
`RuleManager.getRules(String)` is called by every request thread (`FlowSlot` → `FlowRuleManager.getFlowRules`);
`getOrCreateOriginNode` is called by every request that has an origin (`ClusterBuilderSlot.java:100`);
the time arguments of the `LeapArray` test never decrease.

## Results
One custom scenario per class (`iterations(0)`), 2 threads, up to 10 000 executions
(20 000 for `RuleManagerRegexCacheResizeTest`). ∥ separates the two threads of the parallel part.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ClusterNodeOriginTest | com.alibaba.csp.sentinel.node.ClusterNode (+ StatisticNode) | enter ∥ enter; then threads | not run | PASS | FAIL | BUG-JMM-WEAK, candidate (C1) |
| RuleManagerPublicationTest | com.alibaba.csp.sentinel.slots.block.RuleManager, simple rules | load(1); then load(2) ∥ thresholds | not run | PASS | FAIL | BUG-JMM-WEAK, candidate (C2) |
| FindingRuleManagerRegexCacheNpeTest | com.alibaba.csp.sentinel.slots.block.RuleManager, regex rule cached in the constructor | ruleCount ∥ removeAllRules | FAIL | FAIL | FAIL | BUG-SC, candidate (C3) |
| RuleManagerRegexCacheTest | the same, state built in the initial part | loadRegexRule, ruleCount; then ruleCount ∥ removeAllRules | PASS, twice (1 invocation in the logged re-run: tool gap T1) | FAIL | FAIL | BUG-SC, candidate (C3) |
| RuleManagerRegexCacheResizeTest | com.alibaba.csp.sentinel.slots.block.RuleManager, two regex rules | loadRegexRules, ruleCountA; then ruleCountA ∥ ruleCountB | PASS (not conclusive: T1) | FAIL | FAIL | BUG-SC, candidate (C3) |
| PropertyListenerStaleLoadTest | com.alibaba.csp.sentinel.property.DynamicSentinelProperty | update ∥ register; then installed | FAIL | FAIL | FAIL | BUG-SC, candidate (C4a) |
| PropertyListenerMissedUpdateTest | com.alibaba.csp.sentinel.property.DynamicSentinelProperty | update ∥ register; then everGotOne | not run | PASS | FAIL | BUG-JMM-SB, candidate, jcstress not run (C4b) |
| LeapArrayRollOverTest | com.alibaba.csp.sentinel.slots.statistic.base.LeapArray (UnaryLeapArray, 1 bucket of 1000 ms) | add(0); then add(1000) ∥ add(1000); then sum(1000) | FAIL | FAIL | FAIL | BUG-SC, candidate, known upstream (C5) |

herd7 (no JVM), `herd/*.litmus`, results in `out/logs/herd.log`:

| Litmus test | Model | Result |
|---|---|---|
| OriginNodePublish.java.litmus, OriginNodePublishVolatileRead.java.litmus (C1) | JAM21 | Sometimes, Sometimes |
| RuleManagerPublish.java.litmus (C2) | JAM21 | Sometimes |
| PropertyListenerSB.java.litmus (C4b) | JAM21 | Sometimes |
| OriginNodePublish-arm-plain.litmus (C1, two plain stores) | AArch64 | Sometimes |
| OriginNodePublish-arm-ctorbarrier.litmus (C1, `DMB` between the stores) | AArch64 | Never |
| RuleManagerPublish-arm-casal.litmus (C2, monitorenter as `CASAL` between the stores) | AArch64 | Never |
| RuleManagerPublish-arm-llsc.litmus (C2, monitorenter as `LDAXR`/`STLXR`) | AArch64 | Sometimes |

## Findings

### C1. `ClusterNode.getOrCreateOriginNode` publishes the origin node through a plain field: a request can hit a `NullPointerException` — BUG-JMM-WEAK (candidate)
- Test: `tests/ClusterNodeOriginTest.kt` (already a single custom scenario),
  logs: `out/logs/ClusterNodeOriginTest.{jmm,sc}.log`; litmus: `herd/OriginNodePublish*.litmus`.
- Scenario and results under `jmm` (`enter()` is `cluster.getOrCreateOriginNode("app").increaseThreadNum()`,
  what `ClusterBuilderSlot.entry`, `ClusterBuilderSlot.java:100`, and `StatisticSlot.entry`, `StatisticSlot.java:67`,
  do for a request with an origin; `threads()` runs after both):

  | Thread 1 | Thread 2 |
  |---|---|
  | enter(): void | enter(): NullPointerException |
  | threads(): 1 | |

  `NullPointerException at StatisticNode.increaseThreadNum`.
- Explanation. `ClusterNode.java`:
  ```java
  68   private Map<String, StatisticNode> originCountMap = new HashMap<>();   // plain
  102  StatisticNode statisticNode = originCountMap.get(origin);              // first check, no lock
  103  if (statisticNode == null) {
  104      lock.lock();
           ...
  109              statisticNode = new StatisticNode();
  110              HashMap<String, StatisticNode> newMap = new HashMap<>(originCountMap.size() + 1);
  111              newMap.putAll(originCountMap);
  112              newMap.put(origin, statisticNode);
  113              originCountMap = newMap;                                    // plain write
  ```
  and `StatisticNode.java:108`: `private LongAdder curThreadNum = new LongAdder();` (plain; so is
  `rollingCounterInMinute`, line 103).
  In the graph, thread 1 writes `curThreadNum` (`T0:88`, `StatisticNode.java:108`), builds the map and publishes
  it (`T0:147`, `ClusterNode.java:113`), all plain.
  Thread 2 reads `originCountMap` from that write (`T1:6`, `ClusterNode.java:102`), walks `HashMap.table`, the
  bucket and `Node.value` (`T1:8`–`T1:16`, each reading thread 1's write) and then reads
  `StatisticNode#8.curThreadNum = null` at `StatisticNode.java:274` (`T1:18`, `rf: T0:27` = `Alloc StatisticNode#8`).
  Thread 2 never takes the lock, so its happens-before frontier is only the thread fork (`hb: T-1:0, T0:3`).
  Pattern: unsafe publication (message passing) through a hand-rolled double-checked lock without `volatile`.
- Contract. The field comment (`ClusterNode.java:60`–`67`): "So we didn't use concurrent map here, but a lock,
  as this lock only happens at the very beginning while concurrent map will hold the lock all the time."
  The method Javadoc: "If the origin node for given origin is absent, then a new StatisticNode for the origin
  will be created and returned."
  Upstream issue #166 (2018, "Not thread-safe in the double-check locking", about the then non-volatile
  `ClusterBuilderSlot.clusterNode`) was closed by a maintainer with "Thanks, it has been resolved."; that field
  (`ClusterBuilderSlot.java:74`) and the sibling copy-on-write collections are volatile today
  (`ClusterBuilderSlot.java:70`, `NodeSelectorSlot.java:133`, `ContextUtil.java:55`, `CtSph.java:51`,
  `DefaultNode.java:51`) — this one is not.
- Hardware: not a store-buffering pattern; jcstress not run. JAM21 allows it (`Sometimes`, also when the reader
  first reads the volatile `rollingCounterInSecond`).
  On ARMv8 two plain stores and a dependent load allow it (`OriginNodePublish-arm-plain`: `Sometimes`), but between
  the store of `curThreadNum` and the publishing store run the constructors of `HashMap` (final `loadFactor`) and
  `HashMap.Node` (final `hash`, `key`), at whose end C2 plants a barrier (`herd/hotspot/aarch64.ad:1571`–`1575`,
  `membar_release`); with a `DMB` there the Arm model says `Never` (`OriginNodePublish-arm-ctorbarrier`).
  So the outcome is legal under the JMM, cannot occur on x86, and is probably masked on ARM by barriers that
  HotSpot emits for unrelated reasons. The instruction sequence is my reading of the sources, not generated code.
- Upstream: not found (searches: `originCountMap`, `getOrCreateOriginNode volatile`, `ClusterNode volatile`);
  `ClusterNode.java` is identical on the `1.8` branch and on `master` (copies in `upstream/`).
- Verified: `sc` PASS and `jmm` FAIL for the same class; the execution explained from the library's lines;
  JAM21 agrees. Not verified: any hardware; `classic` (not run, `sc` passed); whether `sc` exhausted the scenario
  (no statistics in that log).
- Confidence: high that the JMM allows the exception and that the missing `volatile` is the cause;
  low that a current HotSpot can show it. An ARM64 jcstress run (two threads, fresh `ClusterNode`) would settle it.

### C2. `RuleManager.getRules` can return no rules while a rule push replaces one rule by another — BUG-JMM-WEAK (candidate)
- Test: `tests/RuleManagerTests.kt`, class `RuleManagerPublicationTest`,
  logs: `out/logs/RuleManagerPublicationTest.{jmm,sc}.log`; litmus: `herd/RuleManagerPublish*.litmus`.
- Scenario and results under `jmm` (`load(n)` is `manager.updateRules(map with one rule of threshold n for "res")`,
  `thresholds()` lists the thresholds of `manager.getRules("res")`; the rules and maps handed in are built in the
  test constructor, so only `RuleManager`'s own publication is racy):

  | Thread 1 | Thread 2 |
  |---|---|
  | load(1): void | |
  | load(2): void | thresholds(): [] |

  Sequentially `thresholds()` is `[1]` or `[2]`.
- Explanation. `RuleManager.java`:
  ```java
  32   private Map<String, List<R>> originalRules = new HashMap<>();   // 32-35: four plain fields
  35   private Map<String, List<R>> simpleRules = new HashMap<>();
  63   List<R> rulesOfSimple = new ArrayList<>();                      // updateRules builds new maps and lists
  69   rulesOfSimple.add(rule);
  76   simpleRules.put(resource, rulesOfSimple);
  80   setRules(regexRules, simpleRules);
  89   List<R> result = new ArrayList<>(simpleRules.getOrDefault(resource, Collections.emptyList()));  // no lock
  90   if (regexRules.isEmpty() || ...) { return result; }
  173  private synchronized void setRules(...) {
  174      this.regexRules = regexRules;
  175      this.simpleRules = simpleRules;                             // plain writes under the monitor
  ```
  The reader takes `simpleRules` from the push's write (`T1:11`, line 89, `rf: T0:597`, line 175), finds the
  bucket and the rule list `ArrayList#32` (`T1:15`–`T1:23`), and reads `ArrayList#32.size = 0`
  (`T1:29`, `ArrayList.toArray`, `rf: T0:489` = `Alloc ArrayList#32`) although the push stored `size = 1`
  (`T0:555`, the `add` of line 69) before publishing. The monitor of `setRules` gives no happens-before edge
  to a reader that does not take it.
  Pattern: unsafe publication of a mutable object graph. `FlowRuleManager` keeps one `RuleManager`
  (`FlowRuleManager.java:52`) and its listener updates it in place (`flowRules.updateRules(rules)`), so the
  volatile read of the static field `flowRules` orders nothing either.
  Up to 1.8.6 the rule map itself was `private static volatile Map<String, List<FlowRule>> flowRules`
  (`upstream/1.8.6-FlowRuleManager.java:51`, replaced as a whole at lines 156 and 165).
- Contract. `FlowRuleManager.loadRules`: "Load FlowRules, former rules will be replaced."
  Wiki, Dynamic Rule Configuration: "Various rules can be dynamically added and updated as soon as the resource
  is defined." A request that sees neither the former nor the new rule is not flow-controlled.
- Hardware: unsafe publication, not x86; jcstress not run. JAM21: `Sometimes`.
  On ARM the read the checker chose (`ArrayList.size`) is separated from the publication by the barrier at the
  end of `HashMap.Node.<init>` (as in C1). The same result `[]` also follows from a stale bucket slot
  (`tab[i] = newNode(..)`, `HashMap.java:629`, stored after that barrier): then only the monitorenter of
  `setRules` lies between the two stores, and the Arm model says `Never` when it is a `CASAL` and `Sometimes`
  when it is an `LDAXR`/`STLXR` pair (cores without LSE, or `-XX:-UseLSE`). This second variant is my reading
  of the sources and of `herd/README.md`; it was not produced by a test.
- Upstream: not found (searches: `RuleManager thread`, `RuleManager concurrent`, `regexCacheRules`,
  `RuleManager getRules`); the file is the same on the `1.8` branch.
- Verified: `sc` PASS, `jmm` FAIL; execution explained from the library's lines; JAM21 agrees.
  Not verified: hardware; `classic`; exhaustiveness of the `sc` run.
- Confidence: high that the JMM allows it; medium-low that it is observable (ARM without LSE only, by the model).

### C3. `RuleManager.getRules` throws `NullPointerException` / `UnsupportedOperationException`: the regex cache is read without the lock under which it is filled and replaced — BUG-SC (candidate)
- Tests: `tests/RuleManagerTests.kt`, classes `FindingRuleManagerRegexCacheNpeTest` (minimized),
  `RuleManagerRegexCacheTest`, `RuleManagerRegexCacheResizeTest`;
  logs: `out/logs/FindingRuleManagerRegexCacheNpeTest.{classic,sc,jmm}.log`,
  `out/logs/RuleManagerRegexCacheTest.{sc,jmm,classic,classic.debug}.log`,
  `out/logs/RuleManagerRegexCacheResizeTest.{sc,jmm,classic}.log`.
- Scenario (a), a rule push against a request (`FindingRuleManagerRegexCacheNpeTest`): one regex rule with the
  pattern "res" is loaded and its match for the resource "res" is cached; then

  | Thread 1 | Thread 2 |
  |---|---|
  | ruleCount(): NullPointerException (`sc`, `jmm`) / UnsupportedOperationException (`classic`) | removeAllRules(): void |

  `ruleCount()` is `manager.getRules("res").size`, sequentially 1 or 0; `removeAllRules()` is
  `manager.updateRules(emptyMap)`.
- Scenario (b), two requests, no rule push (`RuleManagerRegexCacheResizeTest`, `sc` and `jmm`):

  | Thread 1 | Thread 2 |
  |---|---|
  | loadRegexRules(): void | |
  | ruleCountA(): 1 | |
  | ruleCountA(): NullPointerException | ruleCountB(): 1 |

  Two regex rules with the patterns "ra" and "rb"; "ra" is already cached, "rb" is resolved for the first time.
- Explanation. `RuleManager.java`:
  ```java
  34   private Map<String, List<R>> regexCacheRules = new HashMap<>();   // plain field, plain HashMap
  93   if (regexCacheRules.containsKey(resource)) {                     // no lock
  94       result.addAll(regexCacheRules.get(resource));                // field and map read again
  95       return result;
  96   }
  97   synchronized (this) {
  98       if (regexCacheRules.containsKey(resource)) { ... }
  102      List<R> compilers = matcherFromRegexRules(resource);
  103      regexCacheRules.put(resource, compilers);                    // in-place put under the lock
  176  if (regexRules.isEmpty()) {
  177      this.regexCacheRules = Collections.emptyMap();               // setRules, under the lock
  ```
  (a), `sc`: the request reads the cache at line 93 (`T0:43`, `HashMap#15`, key present), the push replaces it
  (`T1:37`, line 177), the request reads the field again at line 94 (`T0:53`, `EmptyMap#19`), `get` returns
  `null` and `ArrayList.addAll(null)` throws.
  (a), `classic`: the request is past `regexRules.isEmpty()` (line 90, old map) when the push runs; it then finds
  the immutable `Collections.emptyMap()` at lines 93 and 98 and calls `put` on it at line 103:
  `UnsupportedOperationException at java.util.AbstractMap.put(AbstractMap.java:209)`.
  (b), `sc`: the first request finds "ra" at line 93 (`T0:1887`–`T0:1889`: table `Node[]#87`, slot 1 = `Node#86`);
  the second request's `put` at line 103 grows the map, and `HashMap.resize` clears the old table
  (`T1:881`, `Node[]#87[1] = null`, `HashMap.java:708`); the first request's `get` at line 94 still uses the old
  table (`T0:1897`) and reads the cleared slot (`T0:1899`): `null`, `addAll(null)` throws.
  All three are plain interleavings; (a) needs one preemption between two adjacent lines.
- Contract. `getRules(String)`: "Get rules by resource name, save the rule list after regular matching to improve
  performance … @return matching rule list"; no exception is documented, and the `synchronized` blocks show that
  concurrent use is intended. Wiki as in C2.
  From reading the callers (not tested): the exception leaves `FlowSlot` and is caught in `CtSph.java:152`–`155`
  ("This should not happen, unless there are errors existing in Sentinel internal."), so the request passes
  unchecked; `StatisticSlot.java:117`–`121` records it as the entry's error.
- Hardware: plain interleavings, no memory-model argument needed; jcstress not run (scout mode).
  Note for a reproducer: a JIT may merge the two loads of `regexCacheRules` of lines 93 and 94.
- Upstream: not found (searches: `RuleManager NullPointerException`, `UnsupportedOperationException getRules`,
  `regex rule NullPointerException`, `regexCacheRules`). `RuleManager` came with PR #3251 (merged 2023-12-27,
  released in 1.8.7); the code of lines 93–103 and 176–177 is the same in 1.8.7
  (`upstream/1.8.7-RuleManager.java`, one line earlier), on the `1.8` branch and on `master`.
- Verified: (a) fails under all three checkers in the minimized class (`classic`: 10 invocations, `sc`: 2,
  `jmm`: 2) and is explained line by line. (b) fails under `sc` and `jmm` and is explained from the graph;
  its `classic` PASS is not conclusive (tool gap T1, same initial part as `RuleManagerRegexCacheTest`,
  not re-run with logging), so (b) has no confirmation by the mature checker.
- Confidence: high for (a); medium-high for (b) (one checker family only, but the execution is an ordinary
  interleaving of `HashMap.resize` against `HashMap.get`).

### C4. `DynamicSentinelProperty`: a listener added while `updateValue` runs is left with the old value — BUG-SC (candidate, C4a) and BUG-JMM-SB (candidate, C4b)
- Tests: `tests/PropertyListenerTests.kt`, classes `PropertyListenerStaleLoadTest` (C4a) and
  `PropertyListenerMissedUpdateTest` (C4b); logs: `out/logs/PropertyListenerStaleLoadTest.{classic,sc,jmm}.log`,
  `out/logs/PropertyListenerMissedUpdateTest.{jmm,sc}.log`; litmus: `herd/PropertyListenerSB.java.litmus`.
- Scenario: `update()` is `property.updateValue(1)`, `register()` is `property.addListener(listener)`; the
  listener, like the rule managers' listeners, has synchronized callbacks that install the value they are given.
  C4a, all three checkers (`installed()` is the value the listener holds at the end, 0 for `null`;
  sequentially 1):

  | Thread 1 | Thread 2 |
  |---|---|
  | update(): true | register(): void |
  | installed(): 0 | |

  C4b, `jmm` only (`everGotOne()` tells whether either callback ever delivered 1; sequentially true):

  | Thread 1 | Thread 2 |
  |---|---|
  | update(): true | register(): void |
  | everGotOne(): false | |
- Explanation. `DynamicSentinelProperty.java`:
  ```java
  25   protected Set<PropertyListener<T>> listeners = new CopyOnWriteArraySet<>();
  26   private T value = null;                                   // plain
  38   listeners.add(listener);                                  // addListener
  39   listener.configLoad(value);
  54   value = newValue;                                         // updateValue
  55   for (PropertyListener<T> listener : listeners) {
  56       listener.configUpdate(newValue);
  ```
  C4a (`classic` trace): `addListener` adds the listener and reads `value = null` (line 39); `updateValue` then
  runs completely — writes 1, finds the listener, `configUpdate(1)`; `addListener` finally calls
  `configLoad(null)`. The stale load arrives last. Plain interleaving.
  C4b (`jmm` graph): `updateValue` writes `value` (`T0:13`, plain, line 54) and then reads the listener array
  (`T0:19`, volatile, the old empty array); `addListener` writes the array (`T1:21`, volatile) and then reads
  `value = null` (`T1:24`, plain, line 39, `rf: T-1:0`). Each thread misses the other's write: store buffering
  with one plain write. Neither `configUpdate(1)` nor `configLoad(1)` is ever called. Under `sc` this cannot
  happen (one of the two reads must see the other thread's write), and `sc` passes.
- Contract. `SentinelProperty`: "This class holds current value of the config, and is responsible for informing
  all PropertyListeners added on this when the config is updated."; `addListener`: "After the listener is added,
  updateValue(Object) will inform the listener if needed."; `PropertyListener.configLoad`: "The first time of
  the value's load."
  Thread safety is not promised in so many words. Evidence that concurrent `addListener`/`updateValue` is
  supported: issue #2497 ("DynamicSentinelProperty listener set iterator race-condition") was accepted and fixed
  by PR #2519 (`CopyOnWriteArraySet`, merged 2022-01-01). If that is not taken as a contract, C4 is out of scope.
- Hardware: C4a needs none. C4b is a store-buffering shape, possible on x86; jcstress was not run (scout mode).
  JAM21: `Sometimes`.
- Upstream: not found for `value` (searches: `DynamicSentinelProperty volatile`, `DynamicSentinelProperty
  addListener`, `updateValue configLoad`); the file is identical on the `1.8` branch and on `master`.
- Verified: C4a fails under all three checkers (`classic`: 7 invocations); C4b: `sc` PASS, `jmm` FAIL, explained
  from the graph, JAM21 agrees. Not verified: C4b on hardware; exhaustiveness of its `sc` run.
- Confidence: high that both behaviours exist; medium that the maintainers count them as bugs (window: a
  listener registration racing with a push, e.g. `FlowRuleManager.register2Property` at start-up).

### C5. `LeapArray.currentWindow` loses a count when the window rolls over — BUG-SC (candidate), known upstream and unresolved
- Test: `tests/LeapArrayRollOverTest.kt`, logs: `out/logs/LeapArrayRollOverTest.{classic,sc,jmm}.log`.
- Scenario and results, the same under all three checkers (`add(t)` is `currentWindow(t).value().add(1)`,
  `sum(t)` is `currentWindow(t)` and the sum over `values(t)`: `ArrayMetric.addPass`/`pass` with an explicit clock):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(0): void | |
  | add(1000): void | add(1000): void |
  | sum(1000): 1 | |

- Explanation. `LeapArray.java`: the fast path `else if (windowStart == old.windowStart()) { return old; }`
  (lines 155–167) takes no lock; the reset path (lines 168–196) runs `resetWindowTo(old, windowStart)` under
  `updateLock.tryLock()`, and `UnaryLeapArray.java:36`–`37` (like `BucketLeapArray`) does it in two steps:
  `windowWrap.resetTo(startTime); windowWrap.value().reset();`.
  `classic` trace: one thread sets `windowStart = 1000` (`WindowWrap.java:76`) and is preempted; the other sees
  the new start, takes the fast path and counts; the first thread then resets the adder and counts itself.
  `sc` graph: `LongAdder#4.base`: 1 → 2 (`T1:27`) → 0 (`T0:78`, `LongAdder.reset`) → 1.
  `WindowWrap.windowStart` is plain (`WindowWrap.java:35`), but the failure is the same plain interleaving under
  `sc` and `jmm`: no relaxed-memory-only behaviour was separated here.
- Contract. The comment at `LeapArray.java:180`–`181`: "Note that the reset and clean-up operations are hard to
  be atomic, so we need a update lock to guarantee the correctness of bucket update."
  No documentation calls the counts approximate at this point (other places do, see Scope).
- Hardware: plain interleaving.
- Upstream: known and open. Issue #2949 (2022, "currentWindow concurrency problem") describes exactly this
  interleaving; issue #2230 (2021) asks for a re-check after `tryLock` (the double reset, which this test did
  not need); PRs #2945 and #2960 are unmerged; on #2945 a maintainer answered that later threads do not enter
  the reset branch once the reset is complete.
- Verified: all three checkers fail with the same result (`classic`: 9 invocations); explained from the trace.
- Confidence: high that the behaviour is real; whether it counts as a bug is the maintainers' open question
  (the effect is one lost count per race at a window boundary).

## Tool gaps and limitations met
- **T1 (classic checker, new as far as I can see): a loop of ten or more iterations in the initial part makes
  the checker stop after one invocation and report PASS.**
  `RuleManagerRegexCacheTest`: `sc` and `jmm` fail on a one-preemption interleaving, `classic` passes.
  Run again with `-Dlincheck.logLevel=DEBUG` (`out/logs/RuleManagerRegexCacheTest.classic.debug.log`):
  six "No threads are available to switch", all before the first class that only the parallel part uses is
  transformed, then "Iteration finished: 1 invocations run".
  The same two parallel operations without an initial part (`FindingRuleManagerRegexCacheNpeTest`, state built
  in the test constructor) fail under `classic` after 10 invocations.
  Cause, from reading `lincheck-patched` (no reproducer written, scout mode):
  `LoopDetector.computeLoopDecision` (`LoopDetector.kt:259`–`268`) returns `SWITCH_THREAD` at every 10th
  iteration of a loop (`DEFAULT_LOOP_ITERATIONS_BEFORE_THREAD_SWITCH = 10`), in the initial part too;
  `ManagedStrategy.processLoopDetectorDecision` (`ManagedStrategy.kt:2232`–`2236`) then calls
  `switchCurrentThread`, which reaches `ModelCheckingStrategy.Interleaving.chooseThread`; with no predefined
  choice it sets `shouldAddNewSwitchPoints = false` (`ModelCheckingStrategy.kt:419`), so `onSwitchPoint`
  (`:444`) records no switch point in the parallel part, the interleaving tree stays empty and
  `nextInvocation()` returns false.
  Judging by where the messages stand in the log, the loops are `HashMap$HashIterator` scanning a 16-slot
  table and `java.util.regex.Matcher.reset`.
  `RuleManagerRegexCacheResizeTest` has the same initial part; its `classic` PASS was not re-run with logging.
  A `classic` PASS of any scenario whose initial part iterates a collection may be empty in the same way;
  `-Dlincheck.logLevel=INFO` prints the number of invocations.
- A PASS log carries no statistics by default (also reported by other repositories): for the three `sc` PASS
  runs (C1, C2, C4b) it is unknown whether the scenario was exhausted. With `-Dlincheck.logLevel=INFO`
  (calls 10–12) the logs show the invocation counts and the event-structure statistics.
- No error of the event-structure checker was met. These ran inside checked code without one:
  `HashMap` (get, put, resize, iteration), `ArrayList` (copy constructor, `addAll`, i.e. `Arrays.copyOf`),
  `java.util.regex` (compile and match of a literal pattern), `ConcurrentHashMap.get`, `CopyOnWriteArraySet`
  (add, iterate), `ReentrantLock` (`lock`, `tryLock`), `synchronized`, `LongAdder` (add, reset, sum).
- Not testable with these tools as published: everything behind `TimeUtil` (see Scope).
- The machine was not contended during this run: calls took between 8 seconds and 3 minutes.

## Notes
- The 12 calls: (1) `hunt-fetch`; (2) `hunt-compile`, all five files; (3) `ClusterNodeOriginTest`;
  (4) `RuleManagerPublicationTest`; (5) `PropertyListenerMissedUpdateTest`; (6) `RuleManagerRegexCacheResizeTest`;
  (7) `RuleManagerRegexCacheTest`; (8) `hunt-run RuleManagerRegexCacheTest classic` with
  `-Dlincheck.logLevel=DEBUG`, to find out why `classic` passed; (9) `hunt-compile` of `RuleManagerTests.kt`
  with the added class `FindingRuleManagerRegexCacheNpeTest`; (10) that class; (11) `LeapArrayRollOverTest`;
  (12) `PropertyListenerStaleLoadTest`. (3)–(7) and (10)–(12) are `hunt-run-class`; nothing was run twice
  except `classic` of (7) in (8).
- Log names: `RuleManagerRegexCacheTest.classic.log` is the run of call 7, `….classic.debug.log` the run of
  call 8 (renamed by hand; the script would have overwritten the first). `out/logs/herd.log`: herd7 results.
- JVM flags on every run: `-Dcsp.sentinel.log.dir=<repo>/out/sentinel-logs -Dcsp.sentinel.log.output.type=console`
  (a safety net so that Sentinel's logging cannot create `~/logs/csp`; the directory was never created);
  calls 10–12 also `-Dlincheck.logLevel=INFO`.
- Sentinel's `RecordLog` (called by `DynamicSentinelProperty.updateValue` and by `SentinelConfig`) is given a
  no-op back end through Sentinel's own logger SPI: `tests/SentinelSupport.kt` (`NoopSentinelLogger`) and
  `out/classes/META-INF/services/com.alibaba.csp.sentinel.log.Logger`, copied by hand from
  `tests/resources/META-INF/services/` — `hunt-compile` does not copy resources.
  Every log of a class that touches `RecordLog` starts with "Sentinel Logger SPI loaded for
  <sentinelRecordLogger>: NoopSentinelLogger".
- Every test method first runs its operations once on JUnit's own instance (`warmUp()`), so that class
  initialisers (`LongAdder`'s VarHandles, `java.util.regex`, `SentinelConfig`) run before the checker starts;
  `FindingRuleManagerRegexCacheNpeTest` does the same in its constructor.
- Only `FindingRuleManagerRegexCacheNpeTest` carries the `Finding` prefix. The other classes are single custom
  scenarios already and were not renamed: renaming needs a compile and a run each, and no calls were left.
  The finding tests do not assert their failure; FAIL is the expected result.
- `upstream/`: unmodified copies of `ClusterNode`, `RuleManager`, `DynamicSentinelProperty`, `LeapArray`
  (branches `master` and `1.8`), `WindowWrap`, `StatisticNode` (`master`), `FlowRuleManager` (tag 1.8.6),
  `RuleManager` (tag 1.8.7) and three wiki pages, fetched for the upstream checks and the quotes.
- `herd/*-arm-*.litmus` use the instruction mapping of `herd/README.md` plus one assumption of mine: the barrier
  at the end of constructors that write final fields, taken from the comment in `herd/hotspot/aarch64.ad`.
- Seen while reading, not tested:
  `RuleManager.getRules` reads `simpleRules` (line 89) and `regexRules` (line 90) separately, so a request can
  combine the simple rules of one rule set with the regex rules of the next;
  `StrictTokenBucket` updates `currentTokenNum` under `consumeLock` in `tryConsume` and under `refreshLock` in
  `refreshCurrentTokenNum` — two different locks for one read-modify-write;
  `AbstractCircuitBreaker.fromCloseToOpen` sets the state to OPEN (CAS) before it writes `nextRetryTimestamp`,
  and `tryPass` reads both;
  `TimeUtil`'s private `LeapArray` resets the counters before `resetTo`, the reverse of the order in C5.
