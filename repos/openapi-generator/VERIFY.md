# Verification — OpenAPITools/openapi-generator (org.openapitools:openapi-generator 7.28.0, core 7.28.0)

Verifier's re-check of the testing agent's candidates and tool gaps.
Library sources: `sources/` (7.28.0 sources jars); unpublished modules (online service, CLI, Maven and Gradle plugins)
read at the pinned upstream commit `62ebc57910195cb0e4c63a02aeba2146c40e6c7b` with GET requests to
`raw.githubusercontent.com`; Tomcat 9.0.83, Spring Boot 2.7.18 and maven-core 3.9.9 sources jars from Maven Central
were read to check thread creation.
`GlobalSettings.java` and `StringUtils.java` are identical at that commit, and today's `master` still has the
`InheritableThreadLocal` without `childValue` (line 41).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `GlobalSettings`: threads started by a thread that used it share one `Properties` (BUG-SC) | **REAL-BUG**, BUG-SC, high | Source and JDK semantics; `classic` re-run (FAIL); new real-thread test without Lincheck (FAIL, controls clean); the precondition on every shipped path: met by the online service, not by `GenerateBatch`, Maven `-T` or the Gradle plugin; upstream (#1597, #7601, #7733). |
| F2 `ValidationResult.getErrors()` CME while `addResult()` runs (BUG-SC, low confidence) | **BY-DESIGN** | Source; `classic` re-run (FAIL, the race is real); no thread-safety contract; every caller builds and fills its own instance on one thread. |
| Notes: `StringUtils.escape` cache key (sequential) | **REAL-BUG**, BUG-SINGLE-THREAD, high (added as S1) | Source; `NameCacheKeyTest` re-run (FAIL); real Python/Dart call sites; #23321 does not cover it. |
| Notes: `DefaultCodegen.sanitizeName` cache key (sequential) | **REAL-BUG**, BUG-SINGLE-THREAD, high (added as S2) | Source; `NameCacheKeyTest` re-run (FAIL); #23321 does not cover it. |
| Tool gap G2: a pre-run `HashMap` node's final `key` reads as null under `sc`/`jmm` | genuine, new; same defect as easyexcel's G2 | Agent's reproducer re-run under `sc` (FAIL, identical); the execution graph read; two reductions without jmustache (both PASS); Lincheck sources. |
| Tool gap G1 (L32 remainder), G3 (slowness, L26) | catalogued | Logs read; not re-run (not required by step 4a). |

## F1. GlobalSettings: threads started by a thread that has used GlobalSettings share its `Properties` object, so one code generation reads another's settings

**Source.** `GlobalSettings.properties` is an `InheritableThreadLocal<Properties>` (`GlobalSettings.java:41`) that
overrides `initialValue` (lines 43-48, a copy of the system properties) and not `childValue`.
The JDK's `InheritableThreadLocal.childValue` returns the parent's value itself, and `Thread`'s constructor copies the
parent's inheritable map through it, so a thread created by a thread that already holds its `Properties` gets the same
object; `initialValue` never runs for it.
`getProperty` (lines 52-58), `setProperty` (60-62) and `clearProperty` (64-66) all go to that object; `reset()`
(68-70) only removes the calling thread's entry.
`Properties` is thread-safe, so nothing is torn: the settings are simply shared.
The agent's explanation is correct.

**What is stored there.** Per-run options: the APIs, models and supporting files to generate
(`DefaultGenerator.java:202-205`), `skipFormModel` (line 467), `generateAliasAsModel` and
`disallowAdditionalPropertiesIfNotPresent` (`ModelUtils.java:99-113`, written by `DefaultCodegen.java:449` and
`DefaultCodegen.java:1069`), `skipFormModel=false` written by `N4jsClientCodegen.processOpts()`
(`N4jsClientCodegen.java:162`), and the user's global properties (`CodegenConfigurator.java:701-714`).
`DefaultGenerator.generate()` resets only at its successful end (line 1369).

**Contract.** "This provides a set of properties specific to the executing thread, such that the generator may not
modify system properties consumed by other threads." (`GlobalSettings.java:31-32`).
The issue that introduced the class (#1597, closed 2019) states the aim: "This would also guarantee right behaviour, if
you want to run two parallel executions of generator-plugin."

**Checker artefacts.** None. The failure needs no relaxed memory and no Lincheck model: the `classic` trace shows
both threads' `properties.get()` returning `Properties#1`, and the outcome is reproduced on real threads.
The static field and the per-invocation leftovers of addendum B3 do not apply: the scenario resets first, and every
invocation creates new threads.

**Evidence.**
- `classic`, re-run: FAIL, `"run1,run2,parent" = Store,Store,Store` (run 1 set `Pet`, run 2 set `Store` before run 1's
  read). The agent's `sc`/`jmm` runs (exhausted, 4 executions each) show `Store,Store,Store`, `Pet,Store,Store`,
  `Pet,Pet,Pet`, `Pet,Store,Pet`: a run reads the other run's value in two, the parent a child's value in all four.
- Real threads, no Lincheck (`tests/FindingGlobalSettingsRealThreadsTest.kt`, deterministic with latches), FAIL:
  - *apis*: two threads started by a parent that has read a setting; run 1 sets `Pet`, run 2 then sets `Store`, run 1
    reads back `Store`.
  - *online* (the online service's shape): the parent runs `DefaultCodegen`'s static initializer, then prestarts two
    one-thread pools. Request 1 runs `N4jsClientCodegen.processOpts()` and `DefaultCodegen.processOpts()` with
    `generateAliasAsModel=true`, then `GlobalSettings.reset()` as `DefaultGenerator` does. Request 2 on the other
    worker reads `skipFormModel=false` and `generateAliasAsModel=true` (expected `null` and `false`); the parent reads
    the same afterwards.
  - Controls, clean: the same requests when the parent has no settings when it creates the workers; and when every
    request starts with `GlobalSettings.reset()` (as `GenerateBatch` does).

**Where the precondition holds** (the thread that creates the generation threads has used `GlobalSettings`):

- **Online service: yes.** `GenApiService`'s static initializer calls `CodegenConfigLoader.getAll()`
  (`GenApiService.java:67-80`), which instantiates every generator on Spring's main thread, so `DefaultCodegen`'s static
  initializer reads a setting there (`DefaultCodegen.java:165`). The service is an eager singleton (constructor
  injection into `GenApiController`; no lazy initialisation in `application.properties`). Spring Boot 2.7.18
  (`modules/openapi-generator-online/pom.xml:15`) starts the Tomcat connector in `WebServerStartStopLifecycle.start()`
  during `finishRefresh`, after all singletons exist (`TomcatWebServer` removes the connectors during `initialize()` and
  adds them back in `start()`). Tomcat 9.0.83's endpoint creates its executor in `startInternal()`
  (`NioEndpoint.java:307`), and `org.apache.tomcat.util.threads.ThreadPoolExecutor`'s constructor calls
  `prestartAllCoreThreads()` (`ThreadPoolExecutor.java:1370`), so the ten core request threads are created by the main
  thread; threads added under load are created by the poller, which the main thread created. `TaskThread` uses
  `Thread(ThreadGroup, Runnable, String)`, which inherits. `Generator.java:151` calls `generate()` without resetting
  first. So every request thread's first generation (and every generation of a thread whose earlier ones all failed)
  shares the main thread's object, and that object keeps whatever those generations wrote: an `n4js` request makes
  later requests on fresh threads generate form-only models, a request with `generateAliasAsModel` makes them generate
  alias models.
- **`GenerateBatch`: no.** Each runner starts with `GlobalSettings.reset()` (`GenerateBatch.java:208`) and resets again
  in `finally` (line 243).
- **Maven plugin with `-T`: no.** `MultiThreadedBuilder` (maven-core 3.9.9) creates the pool
  (`MultiThreadedBuilder.java:89`) and submits every project build from the calling main thread (lines 134, 159),
  which runs no mojo in that mode. `CodeGenMojo` sets and clears `apis`/`models`/`supportingFiles` on every execution
  (`CodeGenMojo.java:887-908`). mvnd's builder was not checked.
- **Gradle plugin: no.** Generation runs in a worker with class-loader (default) or process isolation
  (`GenerateTask.kt:1175-1206`, "to protect GlobalSettings", line 124) and resets in `finally` (line 267).

**Upstream.** Not reported as such. #7733 (open, Gradle 6.6 multi-module, one module generating APIs it should not)
has one comment blaming "the static GlobalSettings object"; #7601 (closed) reported the same Gradle 6.6 symptom and was
traced to gradle/gradle#17344 (`System.getProperties().clone()` linked to the shared system properties), which is the
reason for the comment at `GlobalSettings.java:44`. Neither names the inheritance, and the current Gradle plugin is not
affected (above). Nothing about the online service. Unchanged on `master`.

**Severity: high.** A generation runs with another generation's settings, so it generates the wrong set of files
(the Lincheck scenario: the wrong APIs; the online shape: form models and alias models nobody asked for).
A fix: override `childValue` to return a copy, or use a plain `ThreadLocal`.

`explanations/F1.md` was corrected (brief) and extended with the real-thread evidence and the online-service path;
`stories/F1.json` checked (7 steps, 0 problems).

## F2. ValidationResult.getErrors() throws ConcurrentModificationException while addResult() adds a result

**Source.** Confirmed: the list is `Collections.synchronizedList(new ArrayList<>())` (`ValidationResult.java:36`);
`addResult` (95-102) and `consume` (104-109) synchronize on it; `getValid` (60-62), `getErrors` (69-75) and
`getWarnings` (82-88) call `validations.stream()` without the lock, and `SynchronizedCollection.stream()` streams the
inner `ArrayList`, whose spliterator throws when `modCount` changed during the traversal.
`classic`, re-run: FAIL, `addError(); errors(): ConcurrentModificationException ‖ addError(); errors(): 2`.

**Contract.** None. The class comment is "Encapsulates details about the result of a validation test."
(`ValidationResult.java:24-26`); no method mentions threads.
No caller shares an instance: `GenericValidator.validate` (`GenericValidator.java:45-57`) and `OpenApiEvaluator.validate`
(`OpenApiEvaluator.java:37-147`) create one per call and fill it in sequential loops; the generator has no parallel
stream or executor at all (`grep parallelStream|.parallel()|ExecutorService|ForkJoin` over `sources/org`: only
strings in `SpringCodegen`).
The half-done synchronisation shows intent, not a promise. **BY-DESIGN.** The by-inspection lock-order deadlock of
`a.consume(b) ‖ b.consume(a)` falls under the same verdict. `explanations/F2.md` and `stories/F2.json` are not for
publication.

## S1, S2. The two sequential cache-key bugs (agent's Notes)

Both are real single-thread bugs (BUG-SINGLE-THREAD), new, and give clearly wrong names, so they are added to
`verdicts.json` as S1 and S2 (outside the concurrency scope; the lead decides whether to publish them).
`NameCacheKeyTest`, re-run: FAIL, 4 of 8 results wrong, the same as the agent's log.

- **S1, `StringUtils.escape`.** The key is `(name, replacementMap.keySet(), charactersToAllow, appendToReplacement)`
  (`StringUtils.java:264`; `EscapedNameOptions.equals`/`hashCode`, 235-248), the replacement words are used only on a
  miss (line 271), and the static cache keeps entries 5 s after the last access (lines 39, 46-50).
  `PythonClientCodegen` changes only the word for `.` (`PythonClientCodegen.java:286-287`; the default is `Period`,
  `DefaultCodegen.java:2258`), so its map has the default key set; `AbstractPythonCodegen.java:1288`
  (`toEnumVariableName`) and `AbstractDartCodegen.java:442` (`toVarName`) call `escape` with the same allowed characters
  and suffix. Observed: `escape("x.y", Dot map)` after the `Period` map returns `xPeriod_y`; the reverse gives `uDot_v`.
- **S2, `DefaultCodegen.sanitizeName`.** The key is `(name, removeCharRegEx, exceptions)` (`DefaultCodegen.java:6984`,
  `SanitizeNameOptions` 9057-9089), but the computation reads the instance's `allowUnicodeIdentifiers` (line 7022 vs.
  7028); the static cache keeps entries 10 s (lines 166-171). Observed: `café` for a generator without Unicode
  identifiers after one with them; `nave` instead of `naïve` the other way round.

**#23321** (open, cross-module contamination in warm mvnd parallel builds) lists these caches among the suspects but
attributes the root cause to swagger-parser 2.1.24 and does not name the missing key parts. So it does not cover
S1/S2.
Severity high (a naming operation returns another generator's result); the trigger needs two generations in one JVM
within the expiry time (CLI `batch`, the online service, several executions of the Maven plugin in one build).
Explanations and stories written: `explanations/S1.md`, `S2.md`, `stories/S1.json`, `S2.json` (4 steps each,
0 problems).

## Tool gaps

### G2 — under `sc`/`jmm` the final `key` of a pre-run `HashMap` node resolves to an object number that names no object of the exploration (genuine, new; the same defect as easyexcel's G2)

`tests/ToolGapMustacheHashMapTemplatesTest.kt` (the agent's), `sc` re-run: FAIL, identical to the agent's log
(`out/verify-logs/ToolGapMustacheHashMapTemplatesTest.sc.log`): every `renderB()` throws
`TemplateNotFoundException: p`, in both threads and in the post part; `classic` passed (agent's run).
The execution graph is unambiguous: `T0:733: Read^rsp Plain Node#20.HashMap$Node.key final read=Object#72`, `rf: T0:21`
(`T0:21: Alloc Node#20` is thread 0's discovery of the pre-run node), and the same at `T0:885` and `T1:621`; the
run-time keys built in this exploration are `String#71`, `#82`, `#107` (`"p.mustache"`), and no object `#72` exists in
it, so the read returns null and `key.equals(null)` is false. The `b.mustache` node, whose key the test also passes as a
literal argument, reads `String#41("b.mustache")` correctly. A JVM cannot read null from a final field of a fully built
node, so the failure is Lincheck's.

What Lincheck does wrong: the allocation label of a discovered (pre-run) object caches the initial value of each field
as an object number for all later explorations (`ObjectAllocationLabel.getInitialValue`, `EventLabel.kt:273-275`,
filled through `getOrRegisterInitialValueID`, `EventStructure.kt:1419-1421`), and in this exploration the cached number
is bound to no object. This is the mechanism of the easyexcel verifier's G2
(`repos/easyexcel/tests/ToolGapStaticPreRunObjectTest.kt`): there, the initialization label's cached number for the
static `Locale.defaultLocale` (`EventLabel.kt:240-241`) named a newly allocated object, or nothing before it was
allocated. Same cache of object numbers, same wrong resolution in a later exploration; here the location is an instance
field of a pre-run object instead of a static field. I count it as the same defect, with a second trigger.
A likely reason for the stale number (not confirmed): the object tracker identifies Strings by value
(`ObjectTracker.kt:530-538`, `613-617`), so the pre-run key may have received the number of an equal `"p.mustache"`
allocated in the exploration that filled the cache.

Reductions without jmustache, both PASS: `tests/ToolGapPreRunMapKeyTest.kt` (the adapter's
`computeIfAbsent`/`get`/`put` shape with a run-time key, directly, through a capturing lambda and under a
`ReentrantLock`; `sc` and `classic`, 200 invocations each, not exhausted) and `tests/ToolGapPreRunStringKeyTest.kt`
(a flag-dependent allocation shift before the run-time key; `sc` exhausted after 2 executions; `classic` 44).
So the smallest reproducer stays the agent's. Not in `data/lincheck-issues.json` (L15/L16 family).

### G1, G3

G1 (the L32 remainder inside `explore()`, worked around by shrinking `System.getProperties()` for `sc`/`jmm`) and G3
(`sc`/`jmm` too slow for jmustache, L26) are catalogued defects; their logs were read, not re-run. The kept G1 logs
(`out/logs/attempt-exploreWith/`) are of the second attempt (loop bound 500, "Concurrent test has hung", 0 completed
executions); the iteration-51 logs were overwritten by the agent.

## Runs

Budget: 9 `hunt-*` calls, no jcstress. Logs in `out/verify-logs/` (the agent's `out/logs/` untouched).

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile` | 10 files compiled | — |
| 2 | `hunt-run FindingGlobalSettingsRealThreadsTest realThreads 120` | FAIL (1.3 s): online request 2 reads `skipFormModel=false,aliasAsModel=true`, apis read-back `Store`; controls clean | `verify-logs/FindingGlobalSettingsRealThreadsTest.realThreads.log` |
| 3 | `hunt-run FindingGlobalSettingsSharedTest classic 120` | FAIL (9.6 s): `Store,Store,Store` | `verify-logs/FindingGlobalSettingsSharedTest.classic.log` |
| 4 | `hunt-run FindingValidationResultStreamTest classic 120` | FAIL (10.8 s): `ConcurrentModificationException` | `verify-logs/FindingValidationResultStreamTest.classic.log` |
| 5 | `hunt-run ToolGapPreRunMapKeyTest all 500` | PASS (138 s): 3 variants × `sc`/`classic`, 200 invocations each | `verify-logs/ToolGapPreRunMapKeyTest.all.log` |
| 6 | `hunt-compile` (second reduction added) | 11 files compiled | — |
| 7 | `hunt-run ToolGapPreRunStringKeyTest all 400` | PASS (9 s) | `verify-logs/ToolGapPreRunStringKeyTest.all.log` |
| 8 | `hunt-run ToolGapMustacheHashMapTemplatesTest sc 150` | FAIL (37 s), G2 reproduced | `verify-logs/ToolGapMustacheHashMapTemplatesTest.sc.log` |
| 9 | `hunt-run NameCacheKeyTest crossGeneratorPollution 120` | FAIL (1.4 s), 4 of 8 wrong | `verify-logs/NameCacheKeyTest.crossGeneratorPollution.log` |

New files: `tests/FindingGlobalSettingsRealThreadsTest.kt`, `tests/ToolGapPreRunMapKeyTest.kt`,
`tests/ToolGapPreRunStringKeyTest.kt`, `explanations/S1.md`, `explanations/S2.md`, `stories/S1.json`, `stories/S2.json`,
`VERIFY.md`, `verdicts.json`. Edited: `explanations/F1.md`. Upstream files and the Tomcat, Spring Boot and maven-core
sources were read in a temporary directory outside the repository and deleted; no `upstream/` clone was made.
