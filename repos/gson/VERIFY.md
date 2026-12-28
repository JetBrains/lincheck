# google/gson — verification (third run)

Verifier of `com.google.code.gson:gson:2.15.0` (JDK 17).
The scout reported no `BUG-*` candidate;
this pass covers the false positive F1 (= tool gap G1), the tool gaps G2 and G3,
and one coverage re-run of the `Gson.getAdapter` NO-FINDING.
Every run used `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"`, as the scout's did;
the `ToolGapAnnotationCacheTest` runs added `--add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.util=ALL-UNNAMED`,
used only by its printout of the JDK's cache.
New logs are in `out/verify-logs/`; the scout's logs in `out/logs/` are untouched.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 / G1: `JsonAdapterFactoryMapTest` classic "Invalid execution results"; gson ignores `Tagged`'s `@JsonAdapter` in some executions | **LINCHECK-FALSE-POSITIVE** (tool) | Cause found and reduced to `tests/ToolGapAnnotationCacheTest.kt` (no gson code): FAIL under `classic`, `sc` and `jmm` in a one-thread scenario. Cause confirmed on gson itself: the scout's scenarios with the annotation lookups run as ignored sections pass (`tests/JsonAdapterFactoryMapAnnotationsIgnoredTest.kt`, classic, 240 invocations). Every observation of the scout is explained, including the pass of `ToolGapClassAnnotationTest`. Not in `data/lincheck-issues.json`; the same defect as easyexcel G1 and penpot G3. |
| G2: `sc`/`jmm` take about 2.5 s per execution of `Gson.getAdapter` | genuine, **L26** | Confirmed from `out/logs/ProbeTest.probe.log`, not re-run. |
| G3: classic forces a switch every 10 iterations of the 41-44-factory loop | genuine, **L24 (b)**; the NO-FINDING stands | Re-run of `GsonGetAdapterCycleTest`'s scenarios with `loopIterationsBeforeThreadSwitch = 100`, `loopBound = 300` (`tests/GsonGetAdapterCycleLongLoopTest.kt`): classic PASS, 600 invocations. |

## F1. Gson ignores `Tagged`'s class-level `@JsonAdapter` under the checker (G1)

**Verdict: LINCHECK-FALSE-POSITIVE (tool).**
The plain JVM gives the expected results in both orders
(`out/logs/DiagJsonAdapterSeqTest.diag.log`: `DIAG manual ftr -> [4125, 2125, 3125]`, `tfr -> [2125, 4125, 3125]`),
and the one-thread classic runs of the same actors do not (`foreignDelegate(): 4017`, `toJson(): 2017`,
`fromTree(): JsonSyntaxException`; and with `toJson` first, the correct `2125, 4125, 3125` declared invalid).
One thread cannot race, so this is the checker.
The scout's conclusion is right; the mechanism below is new.

### What Lincheck does wrong

1. **The hash replacement.** In instrumented code, every `hashCode()` call runs under `invokeIfInAnalyzedCode`
   and goes to `Injections.hashCodeDeterministic`
   (`lincheck-src/jvm-agent/.../transformers/ConstantHashCodeTransformer.kt:42-46`).
   For an object whose `hashCode()` equals its identity hash, such as a `Class`, that returns
   `identityHashCodeDeterministic(obj)`, which is 0
   (`lincheck-src/bootstrap/src/sun/nio/ch/lincheck/Injections.java:1058-1075`, `:1110-1114`).
   Code outside the analysis (ignored sections, the verifier, the plain JVM) gets the real identity hash.
2. **The JDK cache it corrupts.** `Class.getAnnotation` is `annotationData().annotations.get(annotationClass)`
   (JDK 17 `java/lang/Class.java:3940-3943`): a per-class `LinkedHashMap` keyed by the annotation's `Class`,
   filled by `AnnotationParser.parseAnnotations2` (`AnnotationParser.java:116-125`).
   It is built once and rebuilt only when it is missing or `classRedefinedCount` changed (`Class.java:4051-4067`).
   It is JVM-global, so it is shared by the analysed code, the verifier and the plain JVM.
   A cache built in one context and probed in the other misses: `getAnnotation` returns `null`.
3. **When the replacement applies: lazy instrumentation.**
   The `hashCode()` call is in `HashMap.hash`, so the replacement applies only once Lincheck has instrumented
   `java.util.HashMap`.
   Under the lazy strategy (`LincheckInstrumentation.kt:357`) that happens when analysed code first creates a
   `HashMap` (`beforeNewObjectCreation` -> `ensureClassHierarchyIsTransformed`, `ManagedStrategy.kt:1543-1547`).
   Gson does that on every first `getAdapter` (`threadCalls = new HashMap<>()`, `Gson.java:352`).
   The same lazy strategy retransforms an annotated class at its first `new` inside the run, which raises its
   `classRedefinedCount`, so a cache built before the run is rebuilt inside it.
4. **Where the outside code runs.** Results are checked after each invocation by `verify(result, verifier)`
   in the thread that drives the strategy (`lincheck-src/.../strategy/Strategy.kt:149-157`).
   The sequential specification that the verifier computes runs the operations there, outside the analysis,
   with real hash codes.

### How this produces every observation of the scout

Gson reads the annotation at `JsonAdapterAnnotationTypeAdapterFactory.java:70-72`.
`create` returns `null` when it is missing (lines 79-82), so the reflective adapter is used without the wrapper
(4017 = `{"v":4}` unwrapped), and `isClassJsonAdapterFactory` answers `false` (lines 194-197).
`Tagged`'s cache is first built with real hashes by the warm-up (`GsonSupport.kt`).

- *Diag, `foreignDelegate` first* (actual results wrong): `getDelegateAdapter` queries the annotation before any
  `new Tagged` in the run. The probe uses hash 0 against the warm-up's real-hash cache, misses, and the unwrapped
  adapter is cached in `typeTokenCache`. The rest follows: 4017, 2017, `JsonSyntaxException`.
  `.write(it, Tagged(4))` then retransforms `Tagged`; no later analysed lookup rebuilds the cache.
  So the verifier rebuilds it outside with real hashes and expects 4125/2125/3125.
- *Diag, `toJson` first, and the two-thread `JsonAdapterFactoryMapTest`* (correct results declared invalid):
  `new Tagged(2)` retransforms `Tagged`; the next analysed `getAnnotation` rebuilds the cache with `JsonAdapter`
  stored under hash 0. That is what the scout's trace shows: `HashMap.hash(JsonAdapter.class): 0`,
  `Array<Node>#1[0] ➜ Entry#1` (`out/logs/JsonAdapterFactoryMapTest.classic.log:644-649`).
  The run finds the annotation (2125, 4125, 3125). The verifier probes with the real hash, misses, and expects
  the unwrapped results.
- *The scout's `ToolGapClassAnnotationTest` passed* because nothing in it creates a `HashMap` in analysed code.
  `java.util.HashMap` stays uninstrumented, and every probe and every rebuild uses the real hash.
  `out/verify-logs/ToolGapAnnotationCacheTest.diag.log` shows this for the same two shapes, without `useHashMap`.
  Both runs pass. The cache that the run builds for `ReadInside` and the one it rebuilds for `NewThenRead`
  (`classRedefinedCount=2 cache.redefinedCount=1`, i.e. rebuilt between the retransformation in the run and the
  one at uninstall) both store `storedHash=realHash`.

### Minimal reproducer

`tests/ToolGapAnnotationCacheTest.kt` uses no gson code.
One thread runs `useHashMap()` (creates a `HashMap`, as gson does), then reads `@CacheTag` of three classes:
`ReadBefore` (cache built before the run), `ReadInside` (first queried in the run), and `NewThenRead`
(cache built before the run, instantiated in the run before the query, like `Tagged`).
Plain JVM and sequential specification: `0, 1, 2, 3`.

- `classic`: **FAIL**, `Invalid execution results`: `useHashMap(): 0, readBefore(): -1, readInside(): 2, newThenRead(): 3`
  (`out/verify-logs/ToolGapAnnotationCacheTest.classic.log`).
  The trace for `readBefore`: `HashMap.hash(CacheTag.class): 0`, `Array<Node>#1[0] ➜ null`.
  After the run, `ReadInside`'s cache holds `CacheTag storedHash=0 realHash=2093164925`.
  The **plain JVM after the test** answers `readInside=-1`. The corrupted cache outlives the Lincheck run,
  because `ReadInside` was never retransformed, so nothing makes the cache stale.
  `NewThenRead` recovers (`readInside=-1 newThenRead=3`) only because the uninstall retransformation makes its
  cache stale again.
- `sc`: **FAIL**, `readBefore(): -1, readInside(): -1, newThenRead(): -1`; `jmm`: **FAIL**, the same results
  (`…sc.log`, `…jmm.log`). After either run the caches and the plain JVM answers are the same as after `classic`.
  The experimental checker adds a second wrong read on top of the hash. The cache nodes that an earlier execution
  built under hash 0 are found in bucket 0, but their final `key` field is read as another object
  (`Entry#8.HashMap$Node.key final read=Object#9`; the trace prints `first.key ➜ null`).
  So in later executions even a cache built inside the run misses. Objects that one explored execution creates
  and the next one reads are the L16/L20 family. This second wrong read was not reduced further.
  The sc trace also shows that the in-run cache has a second node chained in bucket 0, with hash 0:
  `kotlin.Metadata`. The test's printout lists only the head node of each bucket.

### Confirmation on gson

`tests/JsonAdapterFactoryMapAnnotationsIgnoredTest.kt` is `JsonAdapterFactoryMapTest` (same operations, same two
custom scenarios) with one change. `getAnnotation` and the other annotation lookups of `java.lang.Class` and
`java.lang.reflect.Field` run as ignored sections, where `hashCode()` is not replaced.
`classic`: **PASS**, 2 scenarios, 240 invocations (120 per scenario), 44.6 s
(`out/verify-logs/JsonAdapterFactoryMapAnnotationsIgnoredTest.classic.log`).
The scout's unmodified test failed in scenario 1 (`out/logs/JsonAdapterFactoryMapTest.classic.log`).
So nothing else in gson or in the test produced F1. The pass also gives `JsonAdapterAnnotationTypeAdapterFactory`
a classic result. It is not exhaustive, and it keeps the default loop switching of G3.

### Candidates ruled out

- *Reflection inflation* (androidutilcode G1): every run had the inflation threshold raised, and the reproducer
  calls no `Method.invoke`.
- *Annotation parsing through uninstrumented JDK code* (`sun.reflect.annotation`): the parse runs inside the run,
  but the wrong value comes from `HashMap.hash`. A parse with an uninstrumented `HashMap` stores the right hash
  (diag run).
- *L20 (static state between executions)*: the corrupted state is not a static field. It is the JDK's per-class
  cache, and it survives even the end of the test.
- *Lazy instrumentation* (metabase gap 5, logseq): contributes but is not the cause. It decides when the hash
  replacement starts (`java.util.HashMap`) and forces the rebuild of `Tagged`'s cache inside the run
  (`classRedefinedCount`).
- *The identity-hash-code gap* (easyexcel G1, penpot G3): **this is the cause.** The JDK cache is one more map
  keyed by an identity-hashed `Class`, and here it is filled in both contexts.

**Catalogue.** Not in `data/lincheck-issues.json` → `new`. It is the defect that easyexcel's and penpot's verifiers
recorded as new: an identity-based `hashCode()` is 0 in analysed code and real outside it. The function is the one
of L31 (fixed), with a different trigger. Gson adds three effects:

- the JDK's own annotation cache is such a map, so any library that reads class annotations (gson, Jackson,
  injectors) can see annotations vanish;
- the sequential specification, computed outside the analysis, disagrees with correct results;
- the corruption outlives the test.

**Upstream (Lincheck).** Searching JetBrains/lincheck issue titles for `hashCode` found only the closed design
PR #430 "Identity hash code substitution" and the closed #581/#444. Nothing mentions annotations. The issue bodies
could not be read (GitHub API rate limit).
**Gson:** not applicable (no gson defect).

## G2. The experimental checker is too slow on `Gson.getAdapter`: L26

Confirmed from the logs, without a re-run, as requested.
`out/logs/ProbeTest.probe.log` gives, for 20 executions of `node() ‖ node()`: `PROBE classic ms=9694`,
`PROBE sc ms=50741`, `PROBE jmm ms=48113`, i.e. about 2.5 s per execution under `sc`/`jmm`.
All three thread dumps (30, 60 and 90 s) show the main thread in the consistency check of a new execution:
`EventStructure.resetExploration` → `ExtendedExecutionImpl.checkConsistency` → `SequentialConsistencyChecker.check`
→ `CoherenceChecker.check` → `CoherenceOrder.checkSequentialConsistency` → `ExecutionOrder.compute`.
`GsonGetAdapterSelfRefTest.{sc,jmm}` (50 executions) and `GsonGetAdapterCycleTest.{sc,jmm}` (30) hit their 170/180 s
timeouts.
L26's root cause (`LINCHECK-OPEN-DEFECTS.md`, L26: cost = executions × their length, every read a backtracking point)
covers this. The trigger is long executions (`ConcurrentHashMap`, `ThreadLocalMap`, `HashMap`, the 44-iteration factory
loop) rather than locks, so it adds a lock-free case to L26's "seen in", not a new defect.

## G3 and coverage: `Gson.getAdapter` / `FutureTypeAdapter` NO-FINDING

`tests/GsonGetAdapterCycleLongLoopTest.kt` has `GsonGetAdapterCycleTest`'s operations and its two custom scenarios
(`a() ‖ b()`, post `a()`; `node() ‖ node()`, post `node()`, 300 invocations each).
It runs under `classic` with `loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }`, so a
thread may run the 41-44 iterations of `Gson.java:369-377` in one go.
Result: **PASS**, `2 scenarios, 600 invocations (fewest in one scenario: 300); exploration exhausted in 0 of 2`,
25.3 s, no retransformation or verification errors in the log
(`out/verify-logs/GsonGetAdapterCycleLongLoopTest.classic.log`).
So the scout's NO-FINDING holds with the loop heuristic relaxed; it is still not exhaustive.
These operations never reach `JsonAdapterAnnotationTypeAdapterFactory`: the user `CycleFactory` comes earlier in the
factory list. So F1's annotation-cache defect cannot affect them. In the scout's reflective and `TreeTypeAdapter`
tests the queried classes carry no gson annotations, so every context gets `null` for them.

## Runs made (8 of 10 `hunt-*` calls)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/gson` | 12 files |
| 2 | `hunt-run … ToolGapAnnotationCacheTest diag` (+ `--add-opens`) | PASS (diagnostic; both runs pass, real hashes everywhere) |
| 3 | `hunt-compile repos/gson` (reproducer gets `useHashMap` and `newThenRead`) | 12 files |
| 4 | `hunt-run … ToolGapAnnotationCacheTest classic` (+ `--add-opens`) | FAIL (expected) |
| 5 | `hunt-run … ToolGapAnnotationCacheTest sc` (+ `--add-opens`) | FAIL (expected) |
| 6 | `hunt-run … ToolGapAnnotationCacheTest jmm` (+ `--add-opens`) | FAIL (expected) |
| 7 | `hunt-run … GsonGetAdapterCycleLongLoopTest classic 450` | PASS, 600 invocations |
| 8 | `hunt-run … JsonAdapterFactoryMapAnnotationsIgnoredTest classic 480` | PASS, 240 invocations |

All with `HUNT_LOG_DIR=repos/gson/out/verify-logs` and `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647 …"`.
Run 2 is the method `diag` of the current file; its scenario (`optionsWithoutHashMap`) is kept as it ran.
JDK sources were read from `openjdk/jdk17u` (`raw.githubusercontent.com`, master); no upstream clone was made.
