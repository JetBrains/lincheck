# google/gson — com.google.code.gson:gson:2.15.0

JDK 17 (the jar is built for Java 8, with a `module-info` under `META-INF/versions/9`). 2.15.0 is the newest release
on Maven Central (`maven-metadata.xml`, lastUpdated 2026-10-24). Line numbers are from the 2.15.0 sources jar
(`sources/`). The concurrency code was compared with the pinned commit `b222bd63834fe33649c621ecf25b8b1d1f9b0640`
through `raw.githubusercontent.com`. `ReflectiveTypeAdapterFactory`, `ConstructorConstructor`,
`JsonAdapterAnnotationTypeAdapterFactory`, `Excluder` and `TypeAdapterRuntimeTypeWrapper` are identical. `Gson.java`
differs only in Javadoc and in two `toJson` methods (`JsonElement.newJsonStringBuilder()` instead of
`new StringBuilder()`). `TreeTypeAdapter.read` now unwraps a `JsonIOException` around `Streams.parse`. No upstream
clone was made.

Every run used `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"`. Gson calls constructors and methods
through core reflection, and inflation would change the code under replay (`GUIDE-RUN3.md` §6).
Budget: all 18 `hunt-*` calls were used: 1 fetch, 7 compiles (3 of them for one diagnostic file each) and 10 runs.
No herd and no jcstress (there is no relaxed-memory candidate).

## Scope

Gson is a serialization library, not a collection of concurrent structures. Its promise is
"`Gson` instances are thread-safe so you can reuse them freely across multiple threads" (`Gson.java:51-52`), and type
adapters "should be stateless and thread-safe" (`TypeAdapter.java:84`). All of its own coordination serves that
promise, and it sits in the adapter caches:

- **`Gson.getAdapter`** (`Gson.java:340-399`) has three parts. One is a per-instance `typeTokenCache`
  (`ConcurrentHashMap`, line 175). Another is a `ThreadLocal` map of the requests in progress on this thread (line 172).
  The third is the `FutureTypeAdapter` proxy for recursive types (lines 1239-1276). Its `delegate` is a **plain
  field** (line 1240), set once at line 372. The adapters, including those that hold futures, reach other threads
  only through `typeTokenCache.putAll` (line 396), and only for the initial request (the fix of gson issue 625).
  This is the only plain field in gson that one thread writes and another reads.
  Tested with a user factory that asks for its own type or for the other type of a cycle while it is being created,
  so no reflection is involved (`GsonGetAdapterCycleTest`, `GsonGetAdapterSelfRefTest`). It was also tested through the
  real `ReflectiveTypeAdapterFactory` and `ConstructorConstructor`, on a self-referencing class and on two mutually
  referencing classes (`GsonReflectiveCycleTest`, the case of the brief).
- **`JsonAdapterAnnotationTypeAdapterFactory`**: a `ConcurrentHashMap` from a class to the factory of its class-level
  `@JsonAdapter` (line 62). Two paths fill it with `putIfAbsent` (lines 99-103, 121, 204-206). `getDelegateAdapter`
  uses it to recognise "the class's own factory" (lines 174-209, `Gson.java:476-478`). This is a check-then-act on
  a concurrent map (`JsonAdapterFactoryMapTest`).
- **`TreeTypeAdapter`**: a racy lazy initialisation of the delegate in a `volatile` field (lines 56-60, 112-119)
  (`TreeTypeAdapterLazyDelegateTest`).

The tests serialize into `SumWriter` (`tests/GsonSupport.kt`), a `JsonWriter` subclass that only folds the tokens it
receives into an `Int`. They call the public `Gson.toJson(Object, Type, JsonWriter)` (`Gson.java:670`), so Gson's
adapter code runs unchanged. The real `JsonWriter`'s per-character work made one execution of the experimental
checker take seconds. `fromJson` reads a `JsonElement` tree that the test constructor builds (outside the explored
code) instead of parsing text. A warm-up in `GsonSupport` runs every tested call once before the checkers start, so the
JDK's per-class reflection and annotation caches are already filled.

Left out (details in the inventory): `Excluder`'s lazy delegate (same code as `TreeTypeAdapter.delegate()`); the
`synchronized` date adapters (`DefaultDateTypeAdapter`, `SqlDateTypeAdapter`, `SqlTimeTypeAdapter`: a single monitor
around a `DateFormat`, and `java.text` under the checker writes the real clock); `JsonStreamParser` ("conditionally
thread-safe ... you will need to add some external synchronization", `JsonStreamParser.java:33-35`); the
`ReflectiveTypeAdapterFactory` `knownAccessible` flag (lines 229-234: a plain boolean that is benign by construction,
because it is set to `true` only after an idempotent check succeeds, and it is used only with a `BLOCK_INACCESSIBLE`
`ReflectionAccessFilter`); static singletons; and the JSON tree, reader and writer classes, which promise no thread
safety (`JsonReader.java:207`, `JsonWriter.java:156`: "not thread safe").

## Inventory

Survey: the grep of `GUIDE-RUN3.md` §2 (plus `ThreadLocal`) over the 87 files of the 2.15.0 sources jar. The files with
the most hits are `TypeAdapters` 34 (adapters *for* `Atomic*` values, with no coordination of their own),
`ConstructorConstructor` 20 (the word "Unsafe" and one `ConcurrentHashMap::new` for deserializing a `ConcurrentMap`),
`GsonBuilder` 15 (the "Unsafe" option), `UnsafeAllocator` 13, `Gson` 8, `JsonAdapterAnnotationTypeAdapterFactory` 5,
`JsonWriter` 4, `DefaultDateTypeAdapter` 4, `MapTypeAdapterFactory` 3, `CollectionTypeAdapterFactory` 3, `Excluder` 3,
`SqlTimeTypeAdapter`/`SqlDateTypeAdapter` 2, `TreeTypeAdapter` 2 and `JsonStreamParser` 2. Non-final fields were then
listed by a grep for `private <type> <name>;`.

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.google.gson.Gson` (`getAdapter`, `typeTokenCache`, `threadLocalAdapterResults`) | cache | `ConcurrentHashMap` cache + `ThreadLocal<HashMap>` of in-progress requests; `putAll` only for the initial request | `tests/GsonGetAdapterCycleTest.kt`, `tests/GsonGetAdapterSelfRefTest.kt`, `tests/GsonReflectiveCycleTest.kt` |
| `com.google.gson.Gson.FutureTypeAdapter` | lazy init | plain `delegate` set once by the creating thread, published to others only through `typeTokenCache` | same tests (every recursive adapter in them holds one) |
| `com.google.gson.internal.bind.ReflectiveTypeAdapterFactory` (+ `BoundField`, `FieldReflectionAdapter`) | other | stateless factory; per-field `knownAccessible` plain boolean (benign race, comment at lines 229-233) | `tests/GsonReflectiveCycleTest.kt` (the `knownAccessible` path needs a `BLOCK_INACCESSIBLE` filter: not exercised) |
| `com.google.gson.internal.ConstructorConstructor` | other | stateless; immutable `instanceCreators` map, per-call lambdas around `Constructor.newInstance` | through `tests/GsonReflectiveCycleTest.kt` (`nodeFromTree`) and `tests/JsonAdapterFactoryMapTest.kt` |
| `com.google.gson.internal.bind.JsonAdapterAnnotationTypeAdapterFactory` | registry | `ConcurrentHashMap.putIfAbsent` from two paths; reference comparison with the winner | `tests/JsonAdapterFactoryMapTest.kt` (no result: tool gap G1) |
| `com.google.gson.internal.bind.TreeTypeAdapter` | lazy init | racy lazy `volatile` delegate ("the last assignment will stick") | `tests/TreeTypeAdapterLazyDelegateTest.kt` |
| `com.google.gson.internal.Excluder` (anonymous adapter of `create`) | lazy init | racy lazy `volatile` delegate (lines 126, 146-153) | no: same code as `TreeTypeAdapter.delegate()` |
| `com.google.gson.internal.bind.TypeAdapterRuntimeTypeWrapper` | other | stateless; calls `getAdapter` for the runtime type on every write | through `tests/GsonReflectiveCycleTest.kt` |
| `com.google.gson.GsonBuilder` static defaults (`DEFAULT_CONSTRUCTOR_CONSTRUCTOR`, `DEFAULT_JSON_ADAPTER_ANNOTATION_TYPE_ADAPTER_FACTORY`, `DEFAULT_TYPE_ADAPTER_FACTORIES`) | registry | static final factory list shared by every `new Gson()`, including one annotation factory map for all of them (`GsonBuilder.java:110-127`, `Gson.java:268-272`) | no: static state survives between executions (addendum B3); the map code is the one of `JsonAdapterAnnotationTypeAdapterFactory` |
| `com.google.gson.internal.bind.DefaultDateTypeAdapter` | other | `synchronized (dateFormats)` around `DateFormat` format/parse (lines 148-149, 167-168) | no: one monitor; `java.text` under the checker (clock pitfall, `GUIDE-RUN3.md` §6) |
| `com.google.gson.internal.sql.SqlDateTypeAdapter`, `SqlTimeTypeAdapter` | other | `synchronized (this)` around a `DateFormat` | no: one monitor; same `java.text` issue |
| `com.google.gson.JsonStreamParser` | other | `synchronized (lock)` in `hasNext` only; `next` unsynchronized | no: documented as needing external synchronization (lines 33-35) |
| `com.google.gson.internal.JsonReaderInternalAccess` | lazy init | `public static volatile INSTANCE`, set by `JsonReader`'s static initializer | no: static singleton |
| `com.google.gson.internal.reflect.ReflectionHelper`, `internal.ReflectionAccessFilterHelper`, `internal.UnsafeAllocator` | lazy init | static final helpers chosen in static initializers | no: static, immutable after class initialization |
| `com.google.gson.internal.LinkedTreeMap` (behind `JsonObject`) | map | lazily cached `entrySet`/`keySet` in plain fields (lines 438-439) | no: no thread-safety promise for the JSON tree |

## Results

The checker timeout was 120 s on the first two runs of `GsonGetAdapterCycleTest`, 180 s on the third and 170 s for
`GsonGetAdapterSelfRefTest`. `hunt-run` single-method calls (`classic`) had 240 s. Each class gives the three checkers
the same custom scenarios, with a smaller execution budget for `sc`/`jmm` (the number after the slash below). The
experimental checker needs about 2.5 s per execution of the smallest `getAdapter` scenario (see G2), so 30-50
executions did not finish in 170-180 s. The reflective classes do strictly more work per execution, so with the budget
spent they were not run under `sc`/`jmm`. None of the classic passes explored its scenarios exhaustively. On the
classic checker's loop heuristic, see G3.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| GsonGetAdapterCycleTest | com.google.gson.Gson (getAdapter, FutureTypeAdapter) | FNode/FA/FB through a recursive user factory: a ‖ b, post a; node ‖ node, post node (300/30 per scenario) | PASS (600 invocations) | TIMEOUT | TIMEOUT | NO-FINDING |
| GsonGetAdapterSelfRefTest | com.google.gson.Gson (getAdapter, FutureTypeAdapter) | node ‖ node (300/50) | PASS (300 invocations) | TIMEOUT | TIMEOUT | NO-FINDING |
| ProbeTest (diagnostic) | com.google.gson.Gson (getAdapter, FutureTypeAdapter) | node ‖ node, real JsonWriter output (20 per checker) | PASS (20) | PASS (20 executions, not exhausted) | PASS (20 executions, not exhausted) | diagnostic for G2 |
| GsonReflectiveCycleTest | com.google.gson.internal.bind.ReflectiveTypeAdapterFactory (+ ConstructorConstructor) via Gson.getAdapter | RNode toJson ‖ fromJson(tree), post toJson; RLeft ‖ RRight, post RLeft (200/4) | PASS (400 invocations) | not run | not run | NO-FINDING |
| JsonAdapterFactoryMapTest | com.google.gson.internal.bind.JsonAdapterAnnotationTypeAdapterFactory | toJson ‖ foreignDelegate, post fromJson(tree); toJson ‖ fromJson(tree), post foreignDelegate (200/10) | FAIL (tool) | not run | not run | TOOL-GAP (G1) |
| DiagJsonAdapterSeqTest (diagnostic) | same | the actors above in one thread, both orders; plain run and classic | FAIL (both orders, tool) | — | — | TOOL-GAP (G1) |
| ToolGapClassAnnotationTest | java.lang.Class.getAnnotation (Marked, Tagged) | marked(), tagged() in one thread + post | PASS (3 invocations, exhausted) | not run | not run | G1 not reproduced |
| TreeTypeAdapterLazyDelegateTest | com.google.gson.internal.bind.TreeTypeAdapter | toJson ‖ (toJson, fromJson(tree)), post toJson (300/25) | PASS (300 invocations) | not run | not run | NO-FINDING |

History of `GsonGetAdapterCycleTest` (logs overwritten by the later runs):

1. Real JSON strings, 6 random scenarios plus 2 custom ones, 1000 invocations each: TIMEOUT under all three checkers
   (120 s) in the first scenario.
2. `SumWriter`, 300 invocations for all three checkers: `classic` PASS (38 s), `sc` and `jmm` TIMEOUT (120 s).
3. The current version: `classic` PASS (73 s), `sc` and `jmm` TIMEOUT (180 s) with 30 executions per scenario.

Why the structures hold (code reading, which backs the passes):

- `FutureTypeAdapter.delegate` is written at `Gson.java:372` by the thread that owns the future. That happens before
  `typeTokenCache.putAll` (line 396), and futures of unfinished types never reach the cache: `putAll` runs only for
  the initial request, after every nested request has replaced its future (line 374). Another thread reaches a future
  only through an adapter it took from the cache (line 342). The `ConcurrentHashMap` put/get pair orders the
  `delegate` write before that thread's read at line 1250, under the JMM as well.
- In `JsonAdapterAnnotationTypeAdapterFactory`, both insertion paths keep the `putIfAbsent` winner and use only it
  (lines 99-103, 121, 204-208), so every caller compares against the one factory in the map.
- `TreeTypeAdapter.delegate` is volatile. Two racing creators publish two equivalent adapters, and both are complete
  when published.

## Findings

No bug candidate. The only Lincheck failure with a trace was caused by the checker (G1, listed in `findings.json` as
`F1`, `LINCHECK-FALSE-POSITIVE`).

## Tool gaps and limitations met

### G1. Gson ignores a class-level `@JsonAdapter` in some executions under the classic checker; plain runs never do (false failure, mechanism not isolated)
- Tests: `tests/JsonAdapterFactoryMapTest.kt` (log `out/logs/JsonAdapterFactoryMapTest.classic.log`) and
  `tests/DiagJsonAdapterSeqTest.kt` (log `out/logs/DiagJsonAdapterSeqTest.diag.log`).
- `Tagged` is annotated `@JsonAdapter(WrappingFactory::class)`, and the factory wraps the reflective adapter. With
  `SumWriter`, the wrapped forms give `toJson(Tagged(2))` = 2125 and `foreignDelegate` (`Tagged(4)`) = 4125.
  `fromJson` of `["w",{"v":3}]`, written again, gives 3125. The unwrapped reflective adapter gives 2017 and 4017, and
  cannot read `["w",…]`.
- `DiagJsonAdapterSeqTest` runs the same actors in **one thread**: first directly on the JVM, then under the classic
  checker. Plain JVM, both orders: `[4125, 2125, 3125]` and `[2125, 4125, 3125]`. Under the classic checker, with
  `foreignDelegate` first, the actual results are `foreignDelegate(): 4017`, `toJson(): 2017`,
  `fromTree(): JsonSyntaxException` ("Expected BEGIN_OBJECT but was BEGIN_ARRAY"). Gson behaved there as if `Tagged` had
  no annotation, and cached the plain reflective adapter. With `toJson` first, the actual results are the correct
  `2125, 4125, 3125`, yet the checker reports "Invalid execution results". So the sequential specification it computed
  in its LTS must have taken the unwrapped path. The two-thread `JsonAdapterFactoryMapTest` failed the same way: the
  actual results were correct and declared invalid.
- A single thread cannot race, and the plain JVM gives the expected results in both orders. So this is the checker,
  not gson.
- Not isolated: `ToolGapClassAnnotationTest` makes the same `Class.getAnnotation` calls right after creating an instance
  of the annotated class, for `Tagged` and for a gson-free `@Marker(7) class Marked`. It passed (3 invocations,
  exhausted). The annotation was found before, during and after the run. Two hypotheses, neither checked:
  - Lincheck's restore of static state between executions (L20, partly fixed) rewinds a JDK per-class cache, such as
    the map inside `Class.annotationData`, or the annotation factory map.
  - The lazy retransformation of `Tagged` during a run raises `Class.classRedefinedCount`. That invalidates the cached
    `annotationData`, which is then rebuilt inside the checker's context.
- Effect: `JsonAdapterFactoryMapTest` gives no evidence either way. Code reading finds no race (see Results).

### G2. The experimental checker cannot explore `Gson.getAdapter` in time (timeout)
- `ProbeTest` runs one `node()` per thread, a first request for a self-referencing type plus a 10-character JSON write.
  It took 50.7 s under `sc` and 48.1 s under `jmm` for 20 executions, against 9.7 s for `classic`
  (`out/logs/ProbeTest.probe.log`).
- Its thread dumps show the time going into the consistency check on every new execution:
  `EventStructure.resetExploration` → `SequentialConsistencyChecker.check` → `CoherenceOrder.checkSequentialConsistency`
  → `ExecutionOrder.compute`.
- With `SumWriter` instead of the real writer, `GsonGetAdapterSelfRefTest` still did not finish 50 executions in 170 s.
  The cycle scenarios did not finish 30 in 180 s.
- The code is neither lock-heavy nor loop-heavy. A first `getAdapter` runs a few hundred memory accesses: the
  `ConcurrentHashMap` and `ThreadLocalMap` operations, a `HashMap` and the 41-44-iteration factory loop.
- Related to L26 (partly fixed), but not the lock-heavy case it describes.

### G3. The classic checker's loop switching weakens the classic passes (known, open part of L24 (b))
- `getAdapter` and `getDelegateAdapter` iterate over the 41-44 factories of the list. The classic traces show a forced
  "switch (reason: active lock detected)" on every 10th iteration (`out/logs/JsonAdapterFactoryMapTest.classic.log`).
- So the checker never runs one thread's whole first request while the other thread waits just before a cache read.
  The cross-thread reuse of a freshly published adapter halfway through a resolution was therefore probably not
  explored by `classic`.
- A re-run with `loopIterationsBeforeThreadSwitch` raised (`GUIDE-RUN3.md` §6) was not possible within the budget.
  The `sc`/`jmm` probe has no such heuristic, but it ran only 20 executions.

### Other
- Every log starts with `[WARN] Failed to get object field offset for field arg$1` (and `arg$2`): the captured fields
  of lambda classes in gson's static factory lists. They did not affect any run.

## Notes
- No stubs, no upstream sources compiled: only the published jar (plus `error_prone_annotations` from its POM).
- `ProbeTest` and `DiagJsonAdapterSeqTest` are diagnostics, not results. They are kept because the RESULT cites their
  logs.
- The first versions of the tests wrote real JSON strings; they were rewritten to `SumWriter` and JSON trees (see G2).
- Not a gson defect, recorded for users: the adapter returned by `getAdapter` for a recursive type holds a
  `FutureTypeAdapter` whose `delegate` is not final and is set after the enclosing adapter's constructor. User code
  that hands such an adapter to another thread **through a data race** (a plain field) gets no final-field guarantee
  for it, and the other thread may see `delegate == null` (IllegalStateException, `Gson.java:1250-1257`). Gson
  publishes it safely. Racy publication is the client's data race, so this is not a candidate.
- `new Gson()` now shares one static `JsonAdapterAnnotationTypeAdapterFactory`, so one class-annotation factory map,
  across all default instances (`GsonBuilder.java:114-116`, `Gson.java:268-270`). That is thread-safe (a
  `ConcurrentHashMap`), and factories receive the `Gson` as a parameter. The test therefore used `GsonBuilder().create()`
  to get a fresh map per execution.
- Upstream issue search: not done (the GitHub API was rate-limited, and the `gh` wrapper refused to run outside a
  repository). There is no candidate to check.
- First-run copies: gson vendors no JCTools, Agrona or ConcurrentLinkedHashMap code.
