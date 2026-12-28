# prometheus/client_java 1.10.0 — verification (run 2)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `Histogram`: a replayed observation creates a native bucket but never triggers the scale-down (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | Source of the hand-off and of both observation paths re-derived; `classic` re-run of the current test: FAIL with the same result; `sc` re-run of the current test: TIMEOUT (L26); contract quoted from the user guide and the Javadoc; upstream searched, `main` identical to 1.10.0 |
| F2 `StatefulMetric.getNoLabels` racing `clear()`: NPE or a detached data point (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source re-derived; both `classic` tests re-run: FAIL with the same results; upstream #2751 and PR #2752 checked (both open, PR not merged; `main` identical to 1.10.0) |
| Tool gap: `Check failed` in `EventStructure.addObjectAllocationEvent` at `Arrays.asList` (sc, jmm) | catalogued: **L20** (its guava `FuturesLitmusTest` case) | Read `EventStructure.kt:1353-1365`; re-ran `sc` with eager instrumentation: the same check fails one allocation later |
| Tool gap: `IllegalAccessError` for `StatefulMetric.Builder.withoutExemplars()` | **not catalogued**: new section below | Root cause found in `MethodCallTransformer.kt`; reproduced (`sc` FAIL, `classic` PASS) |

All runs: JDK 17, Lincheck 64b0c39d, logs in `out/verify-logs/` (the agent's `out/logs/` are untouched).
Budget: 9 of 10 `hunt-*` calls (2 compiles of the new tool-gap test, 7 runs); no jcstress (no relaxed-memory candidate).

## F1. Histogram: an observation replayed after a buffered phase creates a native bucket but never triggers the scale-down, so the bucket limit is exceeded

**Verdict: REAL-BUG, BUG-SC, severity medium.**

### Source (re-derived from `sources/io/prometheus/metrics/core/metrics/`)
- Direct path, `Histogram.java:245-247`: `if (!buffer.append(value)) { boolean nativeBucketCreated = buffer.observeDirect(() -> doObserve(value)); maybeResetOrScaleDown(value, nativeBucketCreated); }`.
  `observeWithExemplar` is the same (lines 260-262).
- `doObserve` returns whether `addToNativeBucket` created a bucket (lines 278-292; `putIfAbsent` at 349, `newBucketCreated = true` at 351).
- `maybeResetOrScaleDown` scales down only when that flag is set (lines 442-446), so observations into existing buckets never check the count.
  `maybeScaleDown` counts all buckets (lines 463-466) and runs `buffer.run(..., this::doObserve, false)` (lines 468-490), whose `createResult` halves the resolution once (`doubleBucketWidth`, line 486; `nativeSchema--` at 602).
- Buffered path, `Buffer.java`: `append` increments the stripe with `incrementAndGet` (line 104); if the active bit is set, `appendToActiveGeneration` stores the value under `appendLock` (lines 123-156: generation check at 125-128, ticket check at 129, store at 155) and `append` returns `true`, so `observe` skips `doObserve` and the check.
- Hand-off, `Buffer.run` (lines 194-268): under `appendLock` it publishes the generation (volatile `activeGeneration`, line 209) and sets the active bit on every stripe (`getAndAdd`, line 212); spins until `complete` (lines 221-227); runs `createResult` under `observationLock` (lines 228-230); deactivates the generation and takes the buffer (lines 233-249); replays every buffered value with `observeFunction.accept(buffer[i])` (lines 251-253).
  `observeFunction` is a `Consumer<Double>` (line 197); all three callers pass `this::doObserve` (`Histogram.java:335` for a scrape, 440 for a reset, 489 for a scale-down), so the `boolean` of `doObserve` is dropped and the replay never reaches `maybeResetOrScaleDown`.
- The failing run of the log (`verify-logs/FindingHistogramReplaySkipsScaleDownTest.classic.log`) is exactly this:
  T2's `observe(2^-10)` creates bucket −10 directly (`putIfAbsent(-10, …)`), finds 3 > 2 buckets and enters `buffer.run`;
  T1's `observe(2^-8)` is buffered (`appendToActiveGeneration(0.00390625, 0, -9223372036854775805): true`, i.e. stripe 0 = 3 with the active bit, above the start count 2);
  T2's `doubleBucketWidth` maps −4, −5 → −2 and −10 → −5 and sets `nativeSchema = -1` (line 602);
  the replay `observeFunction.accept(0.00390625)` (Buffer.java:252) creates bucket −4 (`putIfAbsent(-4, …): null`) at schema −1, and nothing checks again.
  I recomputed the indexes from `findBucketIndex` (lines 373-395) and `doubleBucketWidth` (line 616): 2^-k is bucket −k at schema 0 and `(1-k) >> 1` at schema −1 (−2, −2, −4, −5 for k = 4, 5, 8, 10).
- Every shared access involved is volatile, atomic, or under `appendLock`/`observationLock`/`runLock`: a plain interleaving, no relaxed-memory shape.

### Is the limit exceeded for good?
Not repaired by "the next observation": only by the next **direct** observation that **creates** a bucket.
Observations into existing buckets pass `nativeBucketCreated = false` and never call `maybeScaleDown` (lines 442-446).
When a later direct observation creates a bucket, `maybeScaleDown` re-counts all buckets (lines 463-466) and halves once.
If the value range stays within the existing buckets, the histogram keeps the extra buckets (and the finer schema) for good.
The excess is bounded by the buckets that replayed observations create; it is not a leak.
The same skip happens on every scrape (`collect` replays with `this::doObserve`, line 335), which is the frequent case in production; the test exercises the scale-down replay (line 489).

Nuance for the lead (code reading, not run): even single-threaded, one scale-down halves the resolution only once (line 486), so it can leave the count above the limit
(buckets 1, 5, 9 at schema 0, from 2.0, 32.0 and 512.0 with the default zero threshold, become 1, 3, 5 at schema −1).
The limit is therefore soft even sequentially; what the replay breaks is the documented reaction itself (a bucket is created above the limit and the resolution is not reduced),
and the final state of the test (schema −1, three buckets) is reached by no sequential order (both end at schema −2 with `[-2:2, -1:2]`, the `PROM_PROBE` lines).

### Contract
- User guide, client_java `docs/content/getting-started/metric-types.md:119-121` (same text on `main`, fetched 2026-12-08; copy in `upstream/metric-types.md`):
  "`nativeMaxNumberOfBuckets()`: Upper limit for the number of native histogram buckets. Default is 160. When the maximum is reached, the native histogram automatically reduces resolution to stay below the limit."
- `Histogram.Builder.nativeMaxNumberOfBuckets` Javadoc, `Histogram.java:959-961`: "If the number of native buckets exceeds the maximum, the {@link #nativeInitialSchema(int)} is decreased, i.e. the resolution of the histogram is decreased to reduce the number of buckets."
- Intent, private `maybeResetOrScaleDown`, `Histogram.java:418`: "Makes sure that the number of native buckets does not exceed nativeMaxBuckets."
- Thread safety: "Client libraries MUST be thread safe." (prometheus/docs `docs/instrumenting/writing_clientlibs.md:69`).

### Checker artefacts
None. `classic` checker, real classes, objects created in the test's constructor (`newNativeHistogram()`, `PromSupport.kt`),
exemplars off, no reset duration (so `maybeScheduleNextReset`, line 636, schedules nothing and no `Scheduler` thread runs),
bucket keys −2…−10 and the label key `["a"]` (never the hash code 1, L31), `frexp` loop ≤ 9 iterations with `loopIterationsBeforeThreadSwitch = 40` (L24b avoided).
`System.nanoTime()` is constant under the checker (1337), so the spin-wait deadline never fires; on a real JVM it only matters after 5 s.

### Evidence
`classic` FAIL, re-run: `collect(): s=-1 z=0 b=[-5:1,-4:1,-2:2] n=4 sum=0.0986328125`; sequential orders (warm-up, plain JVM) `s=-2 z=0 b=[-2:2,-1:2] n=4 sum=0.0986328125`.
`sc` on the current test: TIMEOUT at 120 s (as the agent's first-version logs; L26). `jmm` not run: it explores a superset of `sc`'s executions and cannot finish where `sc` does not.

### Upstream
Not found. Searched issues and PRs (GET) for `nativeMaxNumberOfBuckets`, `maybeScaleDown`, `doubleBucketWidth`, "native histogram bucket limit", "native buckets exceed", "scale down buffer";
the hits are unrelated (#2270 wrong merge index on scale-down, fixed; #2297/#2336 the new `Buffer`).
`Histogram.java` and `Buffer.java` on `main` (2026-12-08) are byte-identical to 1.10.0, the latest release.

### Severity: medium
The configured bucket limit is exceeded, and the histogram is exported at a finer schema than any sequential order gives, until a later direct observation creates a bucket.
Count, sum and bucket counts stay correct; the excess is bounded, not a growing leak (contrast: a size bound broken without bound would be high).

### Deliverables reviewed
`explanations/F1.md`: lines and values checked against `sources/` and the log; corrected the contract paragraph (added the user-guide quote, dropped the private-method quote from the text) and added the "existing buckets never check" sentence (lines 442-446).
`stories/F1.json`: checked, no change needed; `--check-story`: 11 steps, 0 problems.

## F2. `StatefulMetric.getNoLabels` racing `clear()`: `inc()` throws `NullPointerException`, or caches a removed data point so that later increments are never collected

**Verdict: REAL-BUG, BUG-SC, severity high.**

### Source (re-derived)
- `StatefulMetric.java:40` `ConcurrentHashMap<List<String>, T> data`; line 43 `@Nullable private volatile T noLabels`.
- `clear()` (lines 149-152): `data.clear(); noLabels = null;`.
- `getNoLabels()` (lines 157-163): reads `noLabels` (158), stores `labelValues()` into it (160), reads it again for the return (162).
  `labelValues()` builds the key with `Arrays.asList` (119), `data.get` (122), `data.computeIfAbsent(key, l -> newDataPoint())` (132).
- `Counter.inc(long)` is `getNoLabels().inc(amount)` (`Counter.java:59`).
- NPE: `clear()`'s `noLabels = null` (151) between T1's 160 and 162 → `getNoLabels` returns `null` → NPE at `Counter.java:59`.
  The re-run log shows exactly this: T2 `data.clear()`, switch, T1 `noLabels ➜ null`, `labelValues`, `noLabels = DataPoint#1`, switch, T2 `noLabels = null`, T1 `noLabels ➜ null`, NPE
  (`Cannot invoke "io.prometheus.metrics.core.metrics.Counter$DataPoint.inc(long)" because "<local12>" is null`).
- Detached point: T1's `computeIfAbsent` puts DataPoint#1 into `data` (132); T2's `data.clear()` removes it and `noLabels = null` runs (150-151); T1 then stores DataPoint#1 into `noLabels` (160).
  Every later `inc()` finds `noLabels` set and never looks at the map; `collect()` finds `data` empty, creates a fresh point with 0 (lines 56-58) and reports it, until the next `clear()`.
  The re-run log shows `noLabels = null` (T2) before `noLabels = DataPoint#1` (T1), then `collect(): [0.0]`.
- Volatile and `ConcurrentHashMap` accesses only: a plain interleaving.

### Contract
"Client libraries MUST be thread safe." (prometheus/docs `docs/instrumenting/writing_clientlibs.md:69`, fetched from `main` 2026-12-08).
`StatefulMetric.clear` Javadoc, line 148: "Reset the metric (remove all data points)."; nothing restricts it to quiet moments.
The maintainers' own history treats `clear()` + `inc()` on an unlabelled metric as supported (#971/#972, cited in #2751).

### Checker artefacts
None. `classic` checker, fresh `Counter` per invocation built from a configuration created in the test (no `PrometheusProperties.get()` singleton).
The key `Arrays.asList()` has hash code 1, which the checker turns into 0 (L31); every lookup computes the same 0, so the map behaves the same.

### Evidence
Both `classic` tests re-run and FAIL with the agent's results:
`FindingCounterClearRaceTest`: `inc(): NullPointerException #1 | clear(): void`, then `inc(): void`, `collect(): [1.0]`;
`FindingCounterClearOrphanTest`: `incIgnoringNpe(): void | clear(): void`, then `inc(): void`, `collect(): [0.0]` (sequentially 1.0 or 2.0, `PROM_PROBE counter inc, clear, inc: [1.0]`).
Independent of Lincheck: the reproducer of #2751 (real threads, async-test-lib) and the plain-thread test of PR #2752 ("Without the fix it failed with the NPE in 3 of 3 runs").

### Upstream
**Known, not fixed.** prometheus/client_java#2751 "inc() racing clear() throws NullPointerException or leaves the metric counting into a detached data point", opened 2026-12-07 by PIsberg, **open**.
Fix PR #2752 "fix: make clear() safe against concurrent inc() on unlabeled metrics" (TejasLamba2006, opened 2026-12-07), **open, not merged**.
`StatefulMetric.java` on `main` (2026-12-08) is identical to 1.10.0; latest release v1.10.0.

### Severity: high
`inc()`, the core operation, throws `NullPointerException`; or every later increment goes into the detached point and is never collected until the next `clear()` (lost updates, lasting).
The lead may consider critical for the second symptom (all later increments of the metric are lost if `clear()` is not called again).

### Deliverables reviewed
`explanations/F2.md`: lines and values checked; added the state of #2752 and the plain-thread reproduction.
`stories/F2.json`: checked against the orphan log, no change needed; `--check-story`: 7 steps, 0 problems.

## Tool gap (a): `Check failed` in `EventStructure.addObjectAllocationEvent` at `Arrays.asList` — catalogued as L20 (its guava case)

Symptom (agent's `out/logs/FindingCounterClearRaceTest.sc.log` and `.jmm.log`):
`[ERROR] Check failed.` at `EventStructure.addObjectAllocationEvent(EventStructure.kt:1355)` ← `EventStructureObjectTracker.createObjectEntry(:110)` ← `BaseObjectTracker.registerNewObject(ObjectTracker.kt:514)` ← `ManagedStrategy.afterObjectConstructor(:1516)` ← `AbstractCollection.<init>(AbstractCollection.java:68)` ← `Arrays$ArrayList.<init>` ← `Arrays.asList` ← `StatefulMetric.labelValues(StatefulMetric.java:119)`,
then `Expected to replay event … but got ActorLabel(spanKind=End, …)` and `… but got ThreadFinish`, "Wow! You've caught a bug in Lincheck".

Line 1355 of `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructure.kt` is `check(event.label is ObjectAllocationLabel)`:
the replay of an execution prefix meets an allocation where the recorded execution has another event.
This is the case `LINCHECK-OPEN-DEFECTS.md` files under **L20** ("The re-run summary attributes two more `Check failed` logs to L20 …":
guava `FuturesLitmusTest.jmm`, the same check, the same `Arrays$ArrayList` allocation reported from `AbstractCollection.<init>`; the catalogue cites line 1356, the stack traces at 64b0c39d say 1355).
Not L15 (there the allocation is invisible to the checker and the write-label check at `EventStructure.kt:1050-1051` fails; here the allocation is seen),
not L25 (JDK 21 and exceptions built by the JDK; here JDK 17 and a plain list, although L25 names the same check),
not L29 (trace collection after a failure was found; here the exploration fails first, with no "Non-determinism found").

New data point for L20: the catalogue suggests eager instrumentation to test its lazy-instrumentation hypothesis.
I ran `HUNT_JVM_ARGS=-Dlincheck.instrumentAllClasses=true … FindingCounterClearRaceTest sc` (`verify-logs/FindingCounterClearRaceTest.sc.log`, FAIL after 98 s):
the `Arrays.asList` allocation now replays, but the same check fails at the next allocation,
the capturing lambda `l -> newDataPoint()` of `StatefulMetric.java:132`, reported through `ManagedStrategy.afterInvokeDynamicObjectCreation(ManagedStrategy.kt:1530)`,
followed by `Expected to replay event with label [0, 30] Read^rsp(ConcurrentHashMap@11::table, 12) but got ActorLabel(spanKind=End, threadId=0, actor=inc())`.
So lazy instrumentation does not explain the divergence alone; the root cause stays open (the recorded execution and its replay disagree on the allocations of the same thread).
ehcache's `Check failed` in the same function while allocating an exception (`HeapStoreTest` jmm) fails the same check for another kind of object.

## Tool gap (b): `IllegalAccessError` when a called method's descriptor returns a class the caller cannot access (sc and jmm) — not catalogued

**Symptom.**
- prometheus (agent, log overwritten; reproduced by the verifier): `Counter.builder(cfg).name("c").withoutExemplars().build()` in instrumented default-package test code:
  `Caused by: java.lang.IllegalAccessError: failed to access class io.prometheus.metrics.core.metrics.StatefulMetric$Builder from class ToolGapPackagePrivateReturnTypeTest (io.prometheus.metrics.core.metrics.StatefulMetric$Builder and ToolGapPackagePrivateReturnTypeTest are in unnamed module of loader 'app')`
  `at ToolGapPackagePrivateReturnTypeTest.<init>(Unknown Source)` (`verify-logs/ToolGapPackagePrivateReturnTypeTest.sc.log`).
  The agent saw the same message with `from class PromSupportKt`.
- ehcache (`repos/ehcache/out/logs/HeapCacheTest.sc.log:63`, also `HeapCacheTest.jmm.log`, `CacheLifecycleTest.sc.log:60`, `CacheLifecycleTest.jmm.log:60`):
  `Caused by: java.lang.IllegalAccessError: failed to access class org.ehcache.shadow.org.terracotta.statistics.StatisticBuilder$AbstractStatisticBuilder from class org.ehcache.core.EhcacheBase (… are in unnamed module of loader 'app')`
  `at org.ehcache.core.EhcacheBase.<init>(Unknown Source)`, raised while `createTestInstance` builds the cache.
  The `classic` logs of the same ehcache tests do not contain it.

**What the original bytecode does** (constant pools read with a Python class-file parser; no JVM):
- `StatefulMetric$Builder` has access flags 0x0420 (not public); `Counter$Builder` 0x0021 (public).
  The compiled test calls `Methodref Counter$Builder.withoutExemplars()Lio/prometheus/metrics/core/metrics/StatefulMetric$Builder;`
  (the method is declared in the package-private class and returns `B`, erased to `StatefulMetric$Builder`), and has no class constant naming `StatefulMetric$Builder`: it runs on a plain JVM.
- ehcache: `StatisticBuilder$AbstractStatisticBuilder` has flags 0x0020 (not public), `OperationStatisticBuilder` 0x0021;
  `EhcacheBase` calls `Methodref StatisticBuilder$OperationStatisticBuilder.named(Ljava/lang/String;)Lorg/ehcache/shadow/org/terracotta/statistics/StatisticBuilder$AbstractStatisticBuilder;` (`EhcacheBase.java:79-87`).
- So the trigger is not the declaring class but the **descriptor's return type**: a public method of a package-private class that returns a self type (`B extends Builder<B, M>`, erased to the package-private class), called through a public subclass.
  A method of a package-private class that returns a public type would not be affected (derived from the code below, not run).

**Root cause** (`./lincheck-src`, 64b0c39d):
- `jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/MethodCallTransformer.kt:92`: `val returnType = if (isConstructorCall) receiverType else getReturnType(desc)` — the erased return type of the descriptor.
- `MethodCallTransformer.kt:297-303`: when `shouldInterceptResultAfterMethodCall` (line 421-422) holds, the result is passed through `Injections::afterMethodCallReturnOrIntercepted` (returns `Object`) and then `unbox(returnType)`.
  ASM 9.9.1's `GeneratorAdapter.unbox` calls `checkCast(type)` for a reference type, which emits `CHECKCAST type` unless it is `Object` (checked in `lincheck-libs/asm-commons-9.9.1.jar`).
  The injected `CHECKCAST StatefulMetric$Builder` sits in the caller's class; resolving it (at the first non-null result) checks access and throws `IllegalAccessError`, and the JVM rethrows the same error at every later execution of that instruction.
- `jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:593-596`: `interceptMethodCallResultsAfterInvocation = true` is set only by `ExperimentalModelCheckingTransformationProfile` (line 466), for reflective field reads — hence `sc`/`jmm` only.
  The classic profile (`ModelCheckingDefaultTransformationProfile`, line 352) sets only `interceptMethodCallResults` (line 447): there the same cast (`TransformationUtils.kt:362`, from `MethodCallTransformer.kt:244-254`) is on the intercepted-result branch, which does not run for these calls, and `classic` passes.

**Shortest reproduction** (`tests/ToolGapPackagePrivateReturnTypeTest.kt`, default package, against the library):
```kotlin
class ToolGapPackagePrivateReturnTypeTest {
    private val counter: Counter = Counter.builder(freshConfig()).name("c").withoutExemplars().build()
    @Operation fun name(): String? = counter.prometheusName
    // custom scenario: name() || name(); classic / sc / jmm as usual
}
```
`bin/hunt-run repos/prometheus ToolGapPackagePrivateReturnTypeTest sc` → FAIL in 12 s with the `IllegalAccessError` above; `… classic` → PASS (13 s).
Self-contained shape (not run): Java `package p; abstract class Base<B extends Base<B>> { public B self() { return (B) this; } }` and `public class Pub extends Base<Pub> {}`; a default-package test calls `new p.Pub().self()`.

**What a fix needs.** Never emit a cast to a type the caller class cannot access:
cast to the nearest accessible supertype (or keep `Object` when the next original instruction accepts it),
or keep the original result in its local and take the `Object` from the injection only on the branch where the result was actually substituted, as the classic profile does.
Regression test: the two-class shape above under the experimental strategy.

## Runs made by the verifier

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile repos/prometheus tests/ToolGapPackagePrivateReturnTypeTest.kt` | compile error (`String` vs `String?`), fixed | — |
| 2 | same | compiled 1 file | — |
| 3 | `hunt-run FindingHistogramReplaySkipsScaleDownTest classic 120` | FAIL, 31 s | `out/verify-logs/FindingHistogramReplaySkipsScaleDownTest.classic.log` |
| 4 | `hunt-run FindingCounterClearRaceTest classic 120` | FAIL, 30 s | `out/verify-logs/FindingCounterClearRaceTest.classic.log` |
| 5 | `hunt-run FindingCounterClearOrphanTest classic 120` | FAIL, 35 s | `out/verify-logs/FindingCounterClearOrphanTest.classic.log` |
| 6 | `hunt-run ToolGapPackagePrivateReturnTypeTest sc 120` | FAIL (`IllegalAccessError`), 12 s | `out/verify-logs/ToolGapPackagePrivateReturnTypeTest.sc.log` |
| 7 | `hunt-run ToolGapPackagePrivateReturnTypeTest classic 120` | PASS, 13 s | `out/verify-logs/ToolGapPackagePrivateReturnTypeTest.classic.log` |
| 8 | `HUNT_JVM_ARGS=-Dlincheck.instrumentAllClasses=true hunt-run FindingCounterClearRaceTest sc 240` | FAIL (`Check failed` at the lambda of line 132), 98 s | `out/verify-logs/FindingCounterClearRaceTest.sc.log` |
| 9 | `hunt-run FindingHistogramReplaySkipsScaleDownTest sc 120` | TIMEOUT (L26) | `out/verify-logs/FindingHistogramReplaySkipsScaleDownTest.sc.log` |
