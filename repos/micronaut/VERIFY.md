# Verification — micronaut-projects/micronaut-core (io.micronaut:micronaut-core:4.10.37, JDK 17)

The agent tested micronaut-core **4.10.37 on JDK 17**: the brief's 5.3.0 is compiled for Java 25 (class file
version 69), which neither JDK 17 nor JDK 21 loads.
The class of F1 on the default branch `5.3.x` (fetched to `out/upstream/verify/CLHM-default.java`) differs from the
tested sources only by `import org.jspecify.annotations.NullUnmarked;` and `@NullUnmarked` on the class (line numbers
there are +3 after line 100).
All line numbers below are those of `sources/io/micronaut/core/util/clhm/ConcurrentLinkedHashMap.java` (4.10.37).
I did not read or touch `./repos/clhm/`; the CLHM 1.4.2 comparison uses the upstream tag fetched from GitHub.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 (BUG-SC): `remove(key, value)` retires before it unlinks, so `replace` returns `null` and a later `get` returns 2 | **REAL-BUG** (BUG-SC, high) | source lines 481–487, 600–608, 774–840, 1149–1184, 1235–1237; every linearization of the scenario; JDK 17 `ConcurrentMap` contract; `classic` re-run (FAIL); diff against CLHM 1.4.2 (tag `concurrentlinkedhashmap-lru-1.4.2`) and against `5.3.x`; Micronaut's own call sites (GitHub code search, 18 files); upstream issues |
| F2 (JMM-SPEC-ONLY): drainer's `PROCESSING` overwrites a writer's `REQUIRED`, task stranded | **SPEC-ONLY** (consequence BY-DESIGN) | `jmm` execution graph (coherence order of `drainStatus`, the read of the queue's `next`); herd re-run of all litmus files (JAM21, x86-TSO, Arm); capacity contract |
| `DelayedExecutionFlowTest`, first version (WRONG-TEST) | WRONG-TEST, confirmed; no candidate uses its logs | `out/logs/wrong-test-v1/*` contain the removed `peek` operation; F1 and F2 cite only `FindingClhmRetiredEntryTest.*` and `ClhmDrainStatusTest.*` logs |
| `sc`/`jmm` TIMEOUTs on `ConcurrentLinkedHashMap` (T1) | TOOL limitation **L26** | the timeout logs; L26 in `LINCHECK-OPEN-DEFECTS.md` |

## F1. ConcurrentLinkedHashMap: while `remove(key, value)` runs, `replace(key, v)` reports the key as unmapped and a later `get(key)` returns the old value

**Verdict: REAL-BUG, BUG-SC, severity high.**

### Source (re-derived)

- `remove(Object key, Object value)`, lines 787–812: `data.get(key)` (788), `node.get()` (793), value matches (795),
  then `tryToRetire(node, weightedValue)` (796) and only after that `data.remove(key, node)` (797), then
  `afterWrite(new RemovalTask(node))` (798) and `return true` (799).
- `tryToRetire`, lines 481–487: `new WeightedValue<>(expect.value, -expect.weight)` (483) and
  `node.compareAndSet(expect, retired)` (484). `Node` extends `AtomicReference<WeightedValue<V>>` (1194), so this is a
  volatile CAS. The retired value keeps the value (483); `isAlive()` is `weight > 0` (1165–1167).
- `replace(K key, V value)`, lines 815–840: `data.get(key)` (819); in the loop `node.get()` (826) and
  `if (!oldWeightedValue.isAlive()) return null;` (827–828). No store.
- `get(Object key)`, lines 601–608: `data.get(key)` (602), `afterRead(node)` (606), `node.getValue()` (607), which is
  `super.get().value` (1236) and ignores the weight.
- The class comment defines the states (130–137): "Retired: The entry is not in the hash-table and is pending removal
  from the page replacement policy. This is represented by a negative weight." (133–134).
  `remove(key)` (775–784), `evict()` (323, 327) and `clear()` (562–563) unlink before they retire/kill;
  only `remove(key, value)` does it the other way round, so between the CAS at 796 and the end of `data.remove` at 797
  a retired node is reachable from the table.
- All accesses involved are `AtomicReference` volatile reads/CAS and `ConcurrentHashMap` operations: no
  relaxed-memory reasoning is needed. The agent's explanation is correct; one detail corrected (below).

### Linearizations

Initial state after `put(2, 2)`: `{2 → 2}`. Thread 1: `remove(2, 2)` → `true`. Thread 2: `replace(2, 3)` → `null`, then
`get(2)` → `2` (program order). No other operation writes key 2. The three positions of `remove` relative to thread 2:

1. `remove, replace, get`: `remove` → `true`, state `{}`; `replace` → `null` (matches); `get` → `null`, **observed 2**.
2. `replace, remove, get`: `replace` on `{2 → 2}` → **2** (observed `null`), state `{2 → 3}`; `remove(2, 2)` → `false`
   (observed `true`).
3. `replace, get, remove`: `replace` → **2** (observed `null`).

`get(2) = 2` needs the mapping `2 → 2` at `get`'s point, so `remove(2, 2)` comes after `get`, hence after `replace`;
but then `replace` met the mapping `2 → 2` and had to store 3 and return 2. `replace → null` needs `remove` before
`replace`. Both cannot hold: no linearization exists. The violation needs only program order, not real time.

### Contract

- The class `implements ConcurrentMap<K, V>` (lines 102–103) and nothing in its Javadoc (lines 50–100) weakens the
  atomicity of the map operations; "eventually consistent" (110–111) is said of the page replacement policy only.
- JDK 17 `java/util/concurrent/ConcurrentMap.java` (fetched from `openjdk/jdk17u`, `out/upstream/verify/jdk17-ConcurrentMap.java`):
  line 45 "A {@link Map} providing thread safety and atomicity guarantees.";
  `remove(key, value)`, lines 160–171: "Removes the entry for a key only if currently mapped to a given value. …
  except that the action is performed atomically.";
  `replace(key, value)`, lines 223–231: "Replaces the entry for a key only if currently mapped to some value. …
  except that the action is performed atomically.", `@return` lines 238–239: "the previous value associated with the
  specified key, or {@code null} if there was no mapping for the key."
  `replace` returned `null` ("no mapping") while the mapping was still observable by the same thread's next `get`.

### Evidence without Lincheck's memory model

`classic` re-run (real memory, plain interleavings):
`HUNT_LOG_DIR=repos/micronaut/out/verify-logs bin/hunt-run repos/micronaut FindingClhmRetiredEntryTest classic 120` →
`status=FAIL millis=16894`, log `out/verify-logs/FindingClhmRetiredEntryTest.classic.log`, the same results as the agent's:

| Thread 1 | Thread 2 |
|---|---|
| put(2, 2): null | |
| removeIfEquals(2, 2): true | replace(2, 3): null |
| | get(2): 2 |

The trace: `Node#1.compareAndSet(WeightedValue#1, WeightedValue#2): true` at line 484 (via 796); then
`data.remove(2, Node#1)` enters `ConcurrentHashMap.replaceNode`, takes the bin monitor and switches before
`setTabAt(…, null)`; thread 2's `replace` reads `WeightedValue#2`, `isAlive(): false`, returns `null`; its `get`
finds `Node#1` and `getValue()` returns 2; thread 1 then unlinks the node and returns `true`.
`ConcurrentHashMap.get` does not take the bin monitor, so the switch point is a real one.
The agent's `sc` and `jmm` logs fail the same scenario.

Checker artefacts (§B1/§B3): none. The map is created per invocation, keys are 2 (not the hash-code-1 pitfall), no
static state is involved in the racing code, no fences, no reflection or lambdas in the racing path, and `classic`
runs the real JDK classes.

### Copy vs. ConcurrentLinkedHashMap 1.4.2

Fetched `ben-manes/concurrentlinkedhashmap` tag `concurrentlinkedhashmap-lru-1.4.2`
(`out/upstream/clhm-1.4.2/ConcurrentLinkedHashMap.java`). After normalising whitespace and diamonds,
`remove(Object, Object)` (1.4.2 lines 765–790 vs. 787–811), `tryToRetire` (492–498 vs. 481–487) and `get` (671–678 vs.
601–608) are identical; 1.4.2's `replace(K, V)` (793–819) only builds the new `WeightedValue` before `data.get`
instead of after it, which does not matter. The copy came in through Groovy: micronaut-core commit `519e26e63f`
(2019-01-08) "Use the version of ConcurrentLinkedHashMap from Groovy". So the bug is inherited from upstream 1.4.2.

### Does Micronaut itself hit it?

GitHub code search (GET) for `util.clhm` in `org:micronaut-projects` lists 19 files: the `clhm` package itself, six
users in micronaut-core (`AbstractMessageBodyHandlerRegistry`, `ResourceBundleMessageSource`,
`DefaultRequestBinderRegistry`, `DefaultClassPathResourceLoader`, `TimeConverterRegistrar`,
`DefaultHtmlErrorResponseBodyProvider`), five in other repos (micronaut-jaxrs `MediaTypeHeaderDelegate`,
micronaut-serialization `MicronautJsonbProvider`, micronaut-mcp `MicronautJsonSchemaValidator`, micronaut-json-schema
`DefaultJsonSchemaValidator` and `NetworkNtJsonSchemaValidator`) and a fuzzing build file. I read all eleven users
(`out/upstream/verify/use-*.java`, `org-*.java`): they call only `get`, `put`, `computeIfAbsent` and `clear`.
None calls `remove(key, value)`, `replace`, `entrySet().remove` (which calls `remove(key, value)`, line 1396), or the
`ConcurrentMap` defaults `compute`/`computeIfPresent`/`merge`/`replaceAll` (the class overrides only
`computeIfAbsent`, so these would go through `remove(k, v)`/`replace(k, o, n)`). The retired-but-linked state is
created only by `remove(key, value)`, so Micronaut's own code does not reach the window. The class is public API
(`public final class`, package `io.micronaut.core.util.clhm`), and users of it can.

### Severity

High: `replace(key, value)`, a core `ConcurrentMap` operation, returns a wrong result ("no mapping") and drops its
update while the mapping is still visible, i.e. `remove(key, value)` is not atomic. Not critical: no entry is lost,
duplicated or corrupted beyond the wrong answer (the key ends up removed in every order).
The likelihood inside Micronaut is nil (see above), which the severity rule does not weigh.

### Upstream

Not found. micronaut-core issues/PRs mentioning `ConcurrentLinkedHashMap` (16 issues, 6 PRs) or `clhm` (15 issues,
1 PR): none about `remove`/`replace` atomicity. `ben-manes/concurrentlinkedhashmap` issues matching `remove` (25),
`replace` (9), `race` (6): unrelated (#9 `appendToTail`, #20 weight update during eviction). CLHM 1.4.2 is the last
release; the code is unchanged on micronaut-core `5.3.x`.

### Corrections to the agent's files

- `explanations/F1.md`, `stories/F1.json`: thread 1 is paused *inside* `data.remove` (in `ConcurrentHashMap.replaceNode`,
  before the bin is cleared), not before the call; the window is "after the CAS at 796, until `data.remove` at 797 has
  unlinked the node". The 1.4.2 sentence now names the identical methods and the harmless `replace` difference.
  Story checked with `publish/build_findings_report.py --check-story`: 6 steps, 0 problems.
- All other line numbers and values in both files match the sources and the log.

## F2. ConcurrentLinkedHashMap: a writer's `REQUIRED` drain status overwritten by the drainer's `PROCESSING`

**Verdict: SPEC-ONLY** (the execution is forbidden on x86-TSO and Arm for HotSpot's code; its effect would be
BY-DESIGN anyway).

- Execution graph of `out/logs/ClhmDrainStatusTest.jmm.log`: coherence of `drainStatus` (`AtomicReference#17.value`)
  is `T-1:0 → T0:97 (REQUIRED, line 394) → T1:86 (REQUIRED, line 394) → T0:116 (PROCESSING, Release, line 406) →
  T0:405 (IDLE, CAS, line 409)`. Between `T0:116` and the CAS, thread 0 polls its own `AddTask` with `casItem`
  (`T0:331–333`) and the head CAS (`T0:338–340`) inside `ConcurrentLinkedQueue.poll` (called at line 465), then reads
  `Node#13.next = null` (`T0:335`, `T0:396`), although thread 1 appended with a CAS on that field (`T1:76`) before its
  `REQUIRED` write. The two later reads see `IDLE` (`T0:470`, `T0:522`, line 381) with few pending reads
  (`IDLE.shouldDrainBuffers` = `!delayable`, lines 1114–1116; threshold 32, line 157), so they do not drain and
  `size()` is 2 with capacity 1. The agent's description is correct.
- herd re-run (`bin/hunt-herd`, and `herd7 -model x86tso-mixed.cat` for the x86 files as in addendum §B1):
  `ClhmDrainLostRequired.java.litmus` JAM21 **Sometimes**; `ClhmDrainLostRequired.x86-litmus` x86-TSO **Never**;
  `ClhmDrainLostRequired.litmus` Arm **Never**; `ClhmDrainLostRequiredControl.litmus` (no CASAL) Arm Sometimes.
  The litmus files match the graph (release store, CAS of another location, volatile load ‖ CAS, release store).
  If C2 emits `STLR` instead of `DMB ISH; STR` for the `lazySet`, Arm still forbids it (`STLR` before `LDAR` is
  ordered; the `CASAL` is in between anyway). JAM21 allows, the hardware models forbid: SPEC-ONLY, not a checker
  false positive (the checker agrees with JAM21).
- Contract: none violated. `Builder.maximumWeightedCapacity`: "Specifies the maximum weighted capacity to coerce the
  map to and may exceed it temporarily." (lines 1694–1695); "best-effort bounding" (line 106). A stranded task is
  drained by the next write or once 32 reads are pending in one read buffer (lines 378–385).
- The agent's reader-drainer variant (`ClhmDrainLostRequiredReader.*`: JAM21 Sometimes, x86-TSO Sometimes, Arm Never;
  re-run, same results) is store buffering on x86, but the test does not produce it and its effect is the same
  documented temporary overshoot: BY-DESIGN, not a candidate.
- `sc` never finished (TIMEOUT at 120 s and 300 s, L26); `classic` PASS in 41 s. The SC side rests on `classic`.

## DelayedExecutionFlowTest, first version (WRONG-TEST)

`out/logs/wrong-test-v1/DelayedExecutionFlowTest.{classic,sc,jmm}.log` contain the removed `peek` operation (21–26
mentions each); the current `out/logs/DelayedExecutionFlowTest.jmm.log` (PASS, 70.5 s) has none.
`findings.json` and `RESULT.md` cite `wrong-test-v1/` only for the WRONG-TEST row and note; F1 and F2 use only
`FindingClhmRetiredEntryTest.*` and `ClhmDrainStatusTest.*` logs. The agent's reason fits the source: `work` publishes
a step's output (`atomicSetOutput`, line 59) after `step.apply` ran the `OnComplete` callback (lines 408–412).

## sc/jmm timeouts on ConcurrentLinkedHashMap: L26

`ClhmMapTest` `sc` and `jmm` TIMEOUT at 120 s in random scenario 1/8 (`classic` PASS in 34.7 s); `ClhmDrainStatusTest`
`sc` TIMEOUT at 120 s and 300 s on a two-`put` custom scenario. This is **L26 — "Lock-based code and CAS retry loops
are slow under the experimental strategy"** (`LINCHECK-OPEN-DEFECTS.md`): every write runs
`ReentrantLock.tryLock`/`unlock` (lines 404, 410), whose AQS internals the event structure explores as memory events,
plus `ConcurrentLinkedQueue` and `ConcurrentHashMap` CASes, and every drain walks
`NUMBER_OF_READ_BUFFERS = ceilingNextPowerOfTwo(NCPU)` = 8 read buffers on this 8-CPU machine (lines 145, 151,
424–430). Not L32: no loop runs 50 iterations (8 buffers; each buffer stops at its first empty slot, line 439).

## Runs made by the verifier

- `HUNT_LOG_DIR=repos/micronaut/out/verify-logs bin/hunt-run repos/micronaut FindingClhmRetiredEntryTest classic 120`
  → FAIL, 16 894 ms (`out/verify-logs/FindingClhmRetiredEntryTest.classic.log`). One `hunt-*` JVM call in total.
- `bin/hunt-herd` on the five `.java.litmus`/`.litmus` files of `herd/`, and `herd7 -model x86tso-mixed.cat` on the two
  `.x86-litmus` files: results as listed under F2 (identical to the agent's).
- GitHub GET requests only: CLHM 1.4.2 source, micronaut-core `5.3.x` source and commits, code search, issue search,
  JDK 17 `ConcurrentMap.java`. Downloads are in `out/upstream/clhm-1.4.2/` and `out/upstream/verify/`.
