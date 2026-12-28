# OpenAPITools/openapi-generator — org.openapitools:openapi-generator:7.28.0 (with openapi-generator-core:7.28.0)

The newest release on Maven Central (`maven-metadata.xml`: `<release>7.28.0</release>`, updated 2026-11-26), fetched
with `bin/hunt-fetch repos/openapi-generator org.openapitools:openapi-generator:7.28.0`. `openapi-generator-core`
comes with it (in `lib/`); its sources jar was downloaded from Maven Central and unpacked into `sources/` by hand.
JDK 17. The unpublished modules (CLI, online service, Gradle, Maven and Mill plugins) were read in a sparse clone of
upstream `master` at `62ebc57910195cb0e4c63a02aeba2146c40e6c7b`, the commit pinned in the brief and still the head
when cloned. `GlobalSettings.java` and `ValidationResult.java` at that commit are identical to the release sources.
No stubs, no copied library code.

Budget: **17 `hunt-*` calls** (1 fetch, 5 compiles of which one failed, 10 `hunt-run-class`, 1 `hunt-run`). No
jcstress, no herd (both findings are plain interleavings).

## Scope
openapi-generator turns an OpenAPI document into client, server and documentation code. A generation runs on one
thread, but several can share one JVM: `GenerateBatch` (CLI `batch`) runs one generator per configuration on a fixed
thread pool (`GenerateBatch.java:149-155`); the online service serves concurrent HTTP requests; Gradle runs
`openApiGenerate` workers in parallel in the daemon (classloader isolation, `GenerateTask.kt:1201`); Maven
reactors (`-T`, mvnd) run plugin executions in parallel. So the candidates are the state that generations share:
per-thread settings, static caches and memoizers, and the few classes with their own locking.

Survey: the grep of `GUIDE-RUN3.md` §2 over `sources/org` (the 386 classes of the generator, without the generated
ANTLR parser in `org/openapitools/codegen/antlr4/`) and over the unpublished modules, then a grep for static
non-final fields and for `cache`/`memo`. Most hits are false (`volatile`, `synchronized` as reserved words of target
languages, `Condition` in strings). What is left is in the inventory. Three structures were tested:

1. **`org.openapitools.codegen.config.GlobalSettings`** — per-thread settings of a generation in an
   `InheritableThreadLocal<Properties>`, documented as "a set of properties specific to the executing thread, such
   that the generator may not modify system properties consumed by other threads" (`GlobalSettings.java:31-32`).
   Category (d). Found F1.
2. **`org.openapitools.codegen.validation.ValidationResult`** (core) — the only class with its own lock-based
   coordination: a `Collections.synchronizedList` whose writers synchronize on it and whose readers stream over it.
   Category (b). Found F2 (no documented contract, see there).
3. **`org.openapitools.codegen.templating.MustacheEngineAdapter`** — per-executor template cache whose comments promise
   safety "even under concurrent access" (`MustacheEngineAdapter.java:55-67, 80-87`). Category (d). No finding.

Left out: the static Caffeine caches of `StringUtils` and `DefaultCodegen` and the `OnceLogger` cache (static state
across invocations, Caffeine's maintenance runs on `ForkJoinPool.commonPool()`; their atomicity is Caffeine's, which
the first run tested). Their keys were checked sequentially instead (Notes: two cache-key bugs). The other classes are
listed in the inventory with the reason.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.openapitools.codegen.config.GlobalSettings` | registry (per-thread settings) | `InheritableThreadLocal<Properties>` without `childValue`; `Properties` is backed by a `ConcurrentHashMap` | `tests/FindingGlobalSettingsSharedTest.kt` (F1) |
| `org.openapitools.codegen.validation.ValidationResult` (core) | other (result collector) | `Collections.synchronizedList`; `addResult`/`consume` synchronize on it; `getValid`/`getErrors`/`getWarnings` stream without the lock | `tests/ValidationResultTest.kt`, `tests/FindingValidationResultStreamTest.kt` (F2) |
| `org.openapitools.codegen.templating.MustacheEngineAdapter` | cache | `ConcurrentHashMap<TemplatingExecutor, ConcurrentHashMap<String, Template>>`, `computeIfAbsent`, then get → compile → put; jmustache's partial loader (volatile field + `ReentrantLock`) | `tests/MustacheEngineAdapterTest.kt`, `tests/MustacheEngineAdapterSameTemplateTest.kt` |
| `org.openapitools.codegen.templating.HandlebarsEngineAdapter` | cache | two `ConcurrentHashMap.computeIfAbsent` (engine and template cache per executor), get → compile → put | no: the same pattern as `MustacheEngineAdapter`; Handlebars' ANTLR-based compiler is far heavier than jmustache, which already timed out under sc/jmm |
| `org.openapitools.codegen.TemplateManager` | cache (memoizer) | `ConcurrentHashMap.computeIfAbsent(path, readTemplate)` | no: one `computeIfAbsent` of a JDK map; reads class-path resources and files |
| `org.openapitools.codegen.templating.GeneratorTemplateContentLocator` | cache (memoizer) | `ConcurrentHashMap.computeIfAbsent` of the resolved path | no: one `computeIfAbsent`; probes the file system and the class path |
| `org.openapitools.codegen.utils.StringUtils` (`camelizedWordsCache`, `underscoreWordsCache`, `escapedWordsCache`) | cache | static Caffeine caches (`maximumSize`, `expireAfterAccess` 5 s, system ticker, default executor) | no Lincheck test: static, Caffeine maintenance on the common pool; the `escape` key was checked sequentially: `tests/NameCacheKeyTest.kt` (Notes) |
| `org.openapitools.codegen.DefaultCodegen` (`sanitizedNameCache`, `REMOVE_CHAR_UNICODE_PATTERN_CACHE`) | cache | static Caffeine cache (10 s) and static `ConcurrentHashMap.computeIfAbsent` | no Lincheck test: as above; the `sanitizeName` key was checked sequentially: `tests/NameCacheKeyTest.kt` (Notes) |
| `org.openapitools.codegen.utils.OnceLogger` | rate limiter (log once) | static Caffeine cache of `AtomicInteger`, `get(msg, new)` then `incrementAndGet() <= 1` | no: atomic by Caffeine and `AtomicInteger`; static, uncontrolled maintenance executor |
| `org.openapitools.codegen.CodegenConfigLoader` | registry | `synchronized` `WeakHashMap` of initialization failures, `ThreadLocal<ClassLoader>` | no: every access synchronized; class and service loading are not modelled |
| `org.openapitools.codegen.utils.JsonCacheImpl.FactoryImpl` | registry | `synchronized` get-or-create in a `HashMap` | no: one synchronized block; the caches themselves "are not guaranteed threadsafe" (`JsonCache.java:44-45`) |
| `org.openapitools.codegen.languages.JavaHelidonCommonCodegen.VersionUtil` | lazy init | static `ReentrantLock` around the `null` check and the construction | no: the constructor reads helidon.io and `java.util.prefs`; the lock covers check and write |
| `RubyClientCodegen`, `CrystalClientCodegen`, `BashClientCodegen`, `CLibcurlClientCodegen` (`emptyMethodNameCounter`), `PerlClientCodegen` (`emptyFunctionNameCounter`) | counter | plain `static int`, `counter++` | no: static; reached only for an operation id that is empty after `DefaultCodegen` generated one. Two concurrent runs of one generator in `GenerateBatch` could lose updates and give one client duplicate names (not tested) |
| `org.openapitools.codegen.utils.ModelUtils.looseNullDefinitions` | other (global flag) | plain static `boolean`, set by `OpenAPINormalizer` (line 392), never reset | no: a set-once flag that leaks between runs, not a concurrency structure |
| `org.openapitools.codegen.cmd.GenerateBatch` (cli, upstream) | scheduler | fixed thread pool, static `AtomicInteger` counters, `GlobalSettings.reset()` before and after each run (lines 208, 243) | no: a CLI command with a real thread pool; its reset avoids F1 |
| `org.openapitools.codegen.online.service.GenApiService` (online, upstream) | registry | static `ConcurrentHashMap` of generated files, `@Scheduled` `removeIf` clean-up; `downloadFile` deletes the directory but keeps the entry | no: needs Spring and the file system; not published |
| `org.openapitools.generator.gradle.plugin.tasks.GenerateTask` / `OpenApiWorkAction` (gradle plugin, upstream) | other | Gradle Worker API (classloader or process isolation), `GlobalSettings.reset()` in `finally` | no: needs Gradle |
| `org.openapitools.codegen.plugin.CodeGenMojo` (maven plugin, upstream) | other | sets the run's options in `GlobalSettings` (lines 887-908) | no: needs Maven; its pattern is what F1's runs model |
| `DefaultCodegen` per-instance caches (`modelNameToSchemaCache`, `schemaKeyToModelNameCache`, `schemaCodegenPropertyCache`) | cache | lazy field and plain `HashMap`s per generator | no: confined to one generation (one thread) |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm`, then `sc` if `jmm` does not pass, then `classic` if `sc` does not
pass.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingGlobalSettingsSharedTest | org.openapitools.codegen.config.GlobalSettings | litmus: the parent reads a setting; run 1 `setProperty("apis","Pet")`, `getProperty` ‖ run 2 the same with `"Store"`; the parent's `getProperty` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| ValidationResultTest | org.openapitools.codegen.validation.ValidationResult | addError, addWarning, consumeError, errors, warnings; 1 custom + 8 random scenarios × 1000 | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingValidationResultStreamTest | org.openapitools.codegen.validation.ValidationResult | addError; errors() ‖ addError(); errors() | FAIL | FAIL | FAIL | BUG-SC (F2) |
| MustacheEngineAdapterTest | org.openapitools.codegen.templating.MustacheEngineAdapter | renderA, renderB (with a partial); 1 custom (renderB ‖ renderB) + 3 random scenarios × 300 | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| MustacheEngineAdapterSameTemplateTest | org.openapitools.codegen.templating.MustacheEngineAdapter | renderB ‖ renderB; renderB; 40 invocations | not run | PASS | TIMEOUT | NO-FINDING |
| ToolGapMustacheHashMapTemplatesTest | MustacheEngineAdapter over a `HashMap` template source | renderB ‖ renderB; renderB; 20 invocations | PASS | FAIL | FAIL | TOOL-GAP (G2) |
| ToolGapConstructorMapLookupTest | `java.util.HashMap` built in the constructor (probe for G2) | fresh-key, literal-key and locked fresh-key lookups | not run | not run | PASS | probe: G2 not reproduced without jmustache |
| NameCacheKeyTest (plain JUnit, no Lincheck) | `StringUtils.escape`, `DefaultCodegen.sanitizeName` | sequential calls from two generator configurations | — | — | — | FAIL: two cache-key bugs (Notes) |

Execution counts of the passes: `MustacheEngineAdapterTest.classic` 4 scenarios, 1,200 invocations (none
exhausted); `MustacheEngineAdapterSameTemplateTest.sc` 40 invocations, not exhausted; `ToolGapConstructorMapLookupTest.jmm`
2 scenarios, 4 invocations, both exhausted (only reads in the parallel part). `FindingGlobalSettingsSharedTest` under
`sc` and `jmm`: exhausted, 4 executions each. No log contains `VerifyError` or `Failed to retransform`.

## Findings
### F1. GlobalSettings: threads started by a thread that has used it share one settings object — BUG-SC
- Test: `tests/FindingGlobalSettingsSharedTest.kt`; logs: `out/logs/FindingGlobalSettingsSharedTest.{classic,sc,jmm}.log`.
- Scenario: a parent thread clears its settings and reads one (as the static initializers of `DefaultCodegen`,
  `StringUtils` and `OnceLogger` do: `DefaultCodegen.java:165`, `StringUtils.java:38`, `OnceLogger.java:60`), then
  starts two generator runs. Each run sets `apis` (as `CodeGenMojo.java:887` does) and reads it back (as
  `DefaultGenerator.java:202` does). Outcome `"run1,run2,parent"`; expected `Pet,Store,null`.
  - `classic`: `Store,Store,Store`. Run 1 set `Pet`, run 2 set `Store` before run 1's read, run 1 read `Store`; both
    threads' `properties.get()` return the same `Properties#1` in the trace.
  - `sc` and `jmm` (exhausted, 4 executions each): `{Store,Store,Store; Pet,Store,Store; Pet,Pet,Pet; Pet,Store,Pet}`.
    In two executions a run reads the other run's value; in all four the parent reads a child's value.
- Explanation: `GlobalSettings.properties` is an `InheritableThreadLocal<Properties>` (`GlobalSettings.java:41`)
  that overrides `initialValue` (lines 43-49, a copy of the system properties) but not `childValue`. The JDK's
  `childValue` "merely returns its input argument, and should be overridden if a different behavior is desired"
  (`InheritableThreadLocal.java:65-66` in openjdk/jdk17u). So a thread created by a thread that already has its `Properties`
  gets that same object; `setProperty` (line 61) and `getProperty` (lines 53, 57) of parent and children all go to
  it. `Properties` is thread-safe, so nothing is torn; the settings are simply shared. Plain interleavings; the
  parent's leak needs no interleaving at all.
- What is stored there: the run's selection of APIs, models and supporting files (`DefaultGenerator.java:202-205`),
  `generateAliasAsModel` and `disallowAdditionalPropertiesIfNotPresent` (`ModelUtils.java:99-113`, set per run by
  `CodegenConfigurator.java:717` and `DefaultCodegen.java:449, 452, 1069`), `verbose`, `quiet` and the user's global
  properties (`CodegenConfigurator.java:701-714`). `DefaultGenerator.generate()` resets only at its end
  (`DefaultGenerator.java:1368-1369`), and `GenerateBatch` resets before each run (`GenerateBatch.java:208`), which
  avoids the problem there. Where else the precondition holds (the creating thread used `GlobalSettings` first) is not
  verified: plausibly the online service (the `GenApiService` static initializer instantiates every generator on the
  thread that builds the Spring context, `GenApiService.java:67-80`, before the embedded server starts its worker
  threads) and long-lived build daemons.
- Contract: "This provides a set of properties specific to the executing thread, such that the generator may not
  modify system properties consumed by other threads." (`GlobalSettings.java:31-32`). The Gradle plugin's comment
  "Executes the actual code generation in an isolated ClassLoader to protect GlobalSettings" (`GenerateTask.kt:124`)
  shows that sharing them between runs is unwanted.
- Hardware: not applicable (interleaving; no relaxed memory involved).
- Upstream: not reported as such. Issue #7733 (open since 2020, "Gradle plugin in multi-module project seems to be
  ignoring configurations") has a comment "This seems to be a thread safety issue with global properties since
  properties are set on the static GlobalSettings object. If two openApiGenerate tasks run at the same time
  (multimodule builds) and they specify global properties, things don't work." — a possible symptom; the inheritance
  is not named there. Unchanged on `master` (the pinned commit). Issue search: `GlobalSettings InheritableThreadLocal`,
  `GlobalSettings thread`, `GlobalSettings parallel`.
- Confidence: high for the behaviour and the contract (JDK semantics, all three checkers); medium for the impact in
  practice, which depends on the thread that creates the generation threads having used `GlobalSettings` first.
  A fix is a `childValue` override that returns a copy (or a plain `ThreadLocal`).

### F2. ValidationResult.getErrors() throws ConcurrentModificationException while addResult() runs — BUG-SC
- Test: `tests/FindingValidationResultStreamTest.kt`; logs: `out/logs/FindingValidationResultStreamTest.{classic,sc,jmm}.log`
  (and the same scenario as scenario 1 of `ValidationResultTest`).
- Scenario and results (all three checkers):
  ```
  | addError(): void                             |                  |
  | errors(): ConcurrentModificationException #1 | addError(): void |
  | errors(): 2                                  |                  |
  ```
  Sequentially `errors()` returns 1 or 2.
- Explanation: the constructor wraps the list in `Collections.synchronizedList` (`ValidationResult.java:36`);
  `addResult` (lines 95-102) and `consume` (lines 104-109) synchronize on it. `getErrors` (lines 69-75), `getWarnings`
  (82-88) and `getValid` (60-62) call `validations.stream()` without the lock, and `SynchronizedCollection.stream()`
  returns the inner `ArrayList`'s stream ("Must be manually synched by user!", `Collections.java:2144` in openjdk/jdk17u). The
  `ArrayList` spliterator records `modCount` when the traversal starts and throws when it differs at the end
  (`ArrayList.java:1631` in the trace). The classic trace: the stream records size 1 and `modCount` 1; the other
  thread's `addResult` takes the lock and adds (`modCount` 2); the stream reads slot 0 and throws. Plain
  interleaving. By inspection (not tested): `a.consume(b)` locks `a` and then `b` (through `b`'s synchronized
  `toArray`), so `a.consume(b)` ‖ `b.consume(a)` can deadlock.
- Contract: none documented — the class comment is "Encapsulates details about the result of a validation test."
  The class is written to be shared (the synchronized wrapper and blocks), and the JDK's contract for that wrapper is
  violated: "It is imperative that the user manually synchronize on the returned list when traversing it via
  Iterator, Spliterator or Stream ... Failure to follow this advice may result in non-deterministic behavior."
  (`Collections.synchronizedList` Javadoc, `Collections.java:2435-2447` in openjdk/jdk17u). No caller in openapi-generator
  shares an instance between threads (`GenericValidator.validate` and `OpenApiEvaluator` build and fill one per call).
- Hardware: not applicable (interleaving).
- Upstream: not found (issue search `ValidationResult ConcurrentModificationException`: 0 results); unchanged on
  `master`.
- Confidence: high that the race exists; low as a bug report: no documented thread-safety contract and no
  concurrent caller. A verifier may well call it BY-DESIGN or WRONG-TEST; the half-done synchronization is the reason
  it is reported.

## Tool gaps and limitations met
- **G1. Long loop inside `explore()` (the remainder of L32), then the invocation timeout.** The first version of
  `FindingGlobalSettingsSharedTest` used the harness's `explore()`. `GlobalSettings.initialValue` copies the ~60
  system properties (`GlobalSettings.java:46-47`); `sc` and `jmm` reported "Concurrent test has hung — livelock" at
  `<iteration 51>` of the `ConcurrentHashMap.transfer` resize loop (`ConcurrentHashMap.java:2446`) in the main thread,
  before any other thread existed. the experimental change lifts the loop bound for the experimental checker only outside the parallel
  part, and an `explore()` block is all parallel part. A copy of `explore()` with `loopBound = 500` (compiled with
  `-Xfriend-paths` and the harness's compile-only `bootstrap.jar` put into `lib-first/` for that compile and removed
  before any run) got one execution of 4,045 events and then "Concurrent test has hung" without a trace
  (`out/logs/attempt-exploreWith/`; the logs of the first version were overwritten). The final test shrinks
  `System.getProperties()` to nine entries during the `sc`/`jmm` explorations (the copy then has no resize);
  `classic` keeps all properties.
- **G2. New: a `HashMap` lookup inside jmustache's partial loader reads a node's final `key` as null under `sc`/`jmm`.**
  `tests/ToolGapMustacheHashMapTemplatesTest.kt` (the first `MustacheEngineAdapterTest`, whose template source was a
  `java.util.HashMap` filled in the constructor): every `renderB()` throws `TemplateNotFoundException: p` under `sc`
  and `jmm`, also in the post part; `classic` passes. The trace shows `getNode("p.mustache")` with
  `first.hash ➜ -1219192142` (matching) and `first.key ➜ null` (`HashMap.java:569`), inside the loader lambda
  (`MustacheEngineAdapter.java:91`) under jmustache's `ReentrantLock` (`Mustache.java:1130`), while the same map
  answered `b.mustache` correctly at the start of the operation. The logs warn
  `Failed to get object field offset for field arg$1` / `arg$2` (the loader lambda's captured fields).
  `tests/ToolGapConstructorMapLookupTest.kt` (the same lookups, with and without a lock, without jmustache) passes,
  so the reproducer is not reduced further. `MustacheEngineAdapterTest` now uses a `when` instead of the map.
- **G3. `sc`/`jmm` too slow for jmustache.** `MustacheEngineAdapterTest` (300 invocations per scenario) timed out in
  its first scenario under both; the custom scenario alone with 40 invocations passed `sc` in 116 s and timed out
  under `jmm`.

## Notes
- **Two cache-key bugs in static name caches (sequential, outside the Lincheck method).** `tests/NameCacheKeyTest.kt`,
  log `out/logs/NameCacheKeyTest.crossGeneratorPollution.log` (plain JUnit; 4 of 8 results wrong):
  - `StringUtils.escape` caches by `(name, replacementMap.keySet(), charactersToAllow, appendToReplacement)`
    (`StringUtils.java:264`, `EscapedNameOptions` 213-249), not by the replacement values. `PythonClientCodegen` maps
    `.` to `Dot` (`PythonClientCodegen.java:287`), every other generator to `Period` (`DefaultCodegen.java:2258`), and
    `AbstractPythonCodegen.java:1288` and `AbstractDartCodegen.java:442` make the same call. Observed:
    `escape("x.y", Dot map)` after `escape("x.y", Period map)` returns `xPeriod_y`, and the reverse returns `uDot_v`.
  - `DefaultCodegen.sanitizeName` caches by `(name, removeCharRegEx, exceptions)` in a static cache
    (`DefaultCodegen.java:6984-6986`), but the result depends on the instance's `allowUnicodeIdentifiers`
    (line 7022). Observed: `sanitizeName("café")` returns `café` for a generator without Unicode identifiers after a
    generator with them, and `sanitizeName("naïve")` returns `nave` for a generator with Unicode identifiers after one
    without.
  The entries live 5 s (`StringUtils`) and 10 s (`DefaultCodegen`) after the last access, so two generations in one
  JVM — `GenerateBatch`, the online service, a Gradle or Maven daemon — get each other's names, concurrently or one
  after the other. Issue #23321 (open) reports cross-module contamination in parallel mvnd builds and lists these
  caches among the suspects, without naming the keys. Not a concurrency bug, so not a candidate; reported for the lead.
- The final `ExploreSupport.kt` copy of `explore()` (G1) was deleted again; `out/logs/attempt-exploreWith/` keeps its
  two logs.
- `ToolGapConstructorMapLookupTest` ran under `jmm` only (it passed, so `hunt-run-class` stopped).
- `MustacheEngineAdapterSameTemplateTest`'s `classic` was not run (`sc` passed); `MustacheEngineAdapterTest.classic`
  covers its scenario.
