# square/retrofit (now lysine-dev/retrofit) — verification

Verifier of the third run. Tested artifact: `com.squareup.retrofit2:retrofit:3.0.0` (newest release; tag `3.0.0`),
read in `sources/`. JDK 17, no extra JVM flags.
The `loadServiceMethod` body of trunk head `4ae48f58fbb8656860615ba6aaeb1ef2fde6f017` (GitHub API, commit of
2026-12-10) is identical to 3.0.0's: one line lower, 215–264 instead of 214–263 (diff of
`raw.githubusercontent.com/lysine-dev/retrofit/trunk/.../Retrofit.java` against `sources/retrofit2/Retrofit.java`).
No upstream clone was made.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. A caller waiting on another caller's parsing lock gets a `ClassCastException` instead of the parsing error (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 66–78, 177, 214–263; contract (CHANGELOG 2.11.0, comment at line 237); re-ran `classic` (FAIL, 19 s) and `sc` (FAIL, 35 s); new real-thread test without Lincheck: `ClassCastException` in 485/500 and 496/500 rounds; new Lincheck test with a parse that fails only once: `classic` FAIL, the waiting caller gets `ClassCastException` for a valid method; upstream: open PR #4126 |
| G1. `RequestFactory$Builder` is not instrumented under `sc`/`jmm` (`MethodTooLargeException`) | **genuine, new** (not in `data/lincheck-issues.json`); no effect on any result here | reduced to `tests/ToolGapMethodTooLargeTest.kt`: warning under `sc`, none under `classic`; bytecode size measured from the class file |
| G2. Experimental checker too slow on annotation parsing (L26) | genuine, L26 (catalogued, partly fixed); weak | logs read, timings compared; not reduced |

## F1. A caller that waited for a failed parse casts a newer caller's lock to `ServiceMethod` and throws `ClassCastException`

**Source** (`sources/retrofit2/Retrofit.java`). `serviceMethodCache` is a `ConcurrentHashMap<Method, Object>`
(line 78) whose value is a lock `Object` while one caller parses and the `ServiceMethod` afterwards. The proxy of
`Retrofit.create` calls `loadServiceMethod(service, method)` on every service method call (line 177).
`loadServiceMethod` (lines 214–263):

- line 217: `lookup = serviceMethodCache.get(method)`; line 219: a `ServiceMethod` is returned;
- lines 224–229: on `null`, a new lock is created, locked (`synchronized (lock)`, line 228) and put with
  `putIfAbsent` (line 229); the winner parses (line 235); on failure it removes the entry (line 238) and rethrows
  (line 239), releasing the lock when the exception leaves the block; on success it puts the model (line 241);
- line 254: a caller that found someone else's lock waits with `synchronized (lookup)`, then reads the map again
  (line 255), retries on `null` (lines 256–258) and otherwise returns `(ServiceMethod<?>) result` (line 260).

The comment at line 250 assumes "Once we can take the lock, the map is guaranteed to contain the model or null".
The remove-on-failure path (line 238, added in 2.11.0; release 2.10.0 has no such path, checked on the `2.10.0` tag)
breaks it: once the lock is removed, any caller can put a new lock before the waiter wakes up, and the waiter then
casts that lock. The agent's explanation is correct in every line number and step; the `classic` trace
(`out/logs/retrofit2.FindingServiceMethodCacheCastTest.classic.log`, re-run identical in
`out/verify-logs/`) shows exactly: T1 `get` → `null` (217), `putIfAbsent(Object#1)` (229); T2 `get` → `Object#1`
(217), blocks at 254; T1's parse throws, `remove` → `Object#1` (238), `MONITOREXIT` (244); T1's second call `get` →
`null`, `putIfAbsent(Object#2)` (229), parse throws; T2 `get` → `Object#2` (255) → `ClassCastException`; T1
`remove` → `Object#2`. All accesses are `ConcurrentHashMap` operations and monitors.

**Contract.** `CHANGELOG.md`, `## [2.11.0] - 2024-03-28`, **Fixed** (line 60 at tag `3.0.0`, line 64 at trunk
`4ae48f58`): "Ensure that exceptions thrown from failure to parse method annotations can be observed by multiple
threads/callers. Previously only the first caller would see the actual parsing exception and other callers would get
a cryptic `ClassCastException`." The code states the intended behaviour at line 237: "Remove the lock on failure.
Any other locked threads will retry as a result." The field's Javadoc (lines 66–74): the states "may only progress
forward", and for the lock state "Once the lock is available the map will have been updated with the parsed model."
Factories are expected to throw: `HttpServiceMethod.java:128` catches `RuntimeException` "because factories are user
code" and wraps it into the parsing error (`IllegalArgumentException`).

**Checker artefacts.** None of addendum §B1/§B3: no relaxed accesses, the failure is reproduced by `classic`, and
without Lincheck at all. The shared fixtures (`Fixture.base`, the `Method` objects) are created outside the
scenario, but the real-thread test below does not depend on that.

**Evidence that does not depend on Lincheck's memory model.**

- `classic`, re-run: FAIL in 19.2 s, the same results (`T1: IllegalArgumentException, IllegalArgumentException`,
  `T2: ClassCastException`) and the same interleaving as the agent's log
  (`verify-logs/retrofit2.FindingServiceMethodCacheCastTest.classic.log`). `sc` re-run: FAIL in 35.5 s, same results.
- New: `tests/FindingServiceMethodCacheRealThreadsTest.kt`, plain JUnit with two real threads, no Lincheck. A call
  adapter factory holds thread 1's first parse until thread 2 is `BLOCKED` on the lock inside `loadServiceMethod`,
  then fails it; thread 1 calls again at once; who wins after the lock is released is left to the JVM. Result
  (`verify-logs/retrofit2.FindingServiceMethodCacheRealThreadsTest.realThreads.log`): parse fails every time —
  485 / 500 rounds `T2=ClassCastException`, 15 `T2=IllegalArgumentException`; parse fails only the first time —
  496 / 500 rounds `T1=[IllegalArgumentException, model] T2=ClassCastException`, 4 `T2=model`. Message: "class
  java.lang.Object cannot be cast to class retrofit2.ServiceMethod", thrown at `Retrofit.loadServiceMethod
  (Retrofit.java:260)`.
- New: `tests/FindingServiceMethodCacheTransientTest.kt`, the same Lincheck scenario on the valid method `good()`
  with a call adapter factory that throws on its first lookup only. Sequentially the first call fails and the other
  two get the model. `classic` FAIL in 11.4 s: `T1: IllegalArgumentException, model`, `T2: ClassCastException`
  (`verify-logs/retrofit2.FindingServiceMethodCacheTransientTest.classic.log`; trace: T2 reads `Object#2` at line 255
  while T1's retry parses successfully, then T1 puts the model at line 241).

**Upstream** (GET only). Known, not fixed. Issue #4113 ("Object cannot be cast to class retrofit2.ServiceMethod",
two callers) was closed by PR #4114 "Gracefully handle parse failure with locking" (merged 2024-03-27, in 2.11.0).
In PR #4114's review (2024-04-02) Endeavour233 described the three-caller race. PR #4126 "Check the Object from the
serviceMethodCache again" (open since 2024-04-11, still `open`, last updated 2026-02-05) adds a real-thread test
`annotationParsingFailureObservedByMultipleWaitingThreads` that "failed the test and throw a `ClassCastException` (3
failures out of 10 test attempts)" on trunk, and the fix: re-check `instanceof ServiceMethod` after taking the lock.
JakeWharton (2024-04-23): "I will get to it eventually". In PR #4126 the third caller is another waiting thread; in
F1 it is the first thread's retry. Same mechanism, same fix. Code unchanged in 3.0.0 and at trunk `4ae48f58`.

**Severity: high.** A service method call, Retrofit's core operation, throws a `ClassCastException`. When the parse
fails only once (a user factory with a transient error), the waiting caller fails for a method that parses fine and
whose retry would succeed. When it always fails (F1's scenario), the wrong exception hides the parsing error, which
is what 2.11.0 claims to have fixed.

`explanations/F1.md` and `stories/F1.json` were reviewed: the line numbers are correct. Changed: the brief and the
last section now cite the real-thread test, the "fails only once" paragraph now cites the verifier's test (and
`HttpServiceMethod.java:128`, line 237), and two story steps follow the `classic` trace (T1's second parse has
already thrown when T2 reads `L2`; the removal comes after). `--check-story`: 9 steps, 0 problems.

## Tool gaps

**G1. `MethodTooLargeException` under `sc`/`jmm` — genuine, new.** Not in `data/lincheck-issues.json` (the same
symptom appears in the RESULT.md of clojure (`clojure.lang.AFn`), penpot (G5), eclipse-collections, jeecgboot and
logseq). Reducer `tests/ToolGapMethodTooLargeTest.kt`: one thread parses the annotations of a valid method once.
`sc` PASS, with `[WARN] Unable to transform retrofit2/RequestFactory$Builder, proceeding without instrumentation`
and `org.objectweb.asm.MethodTooLargeException: Method too large: retrofit2/RequestFactory$Builder.
parseParameterAnnotation`, thrown from `ClassWriter.toByteArray` in `LincheckClassFileTransformer.doTransform`
(`verify-logs/retrofit2.ToolGapMethodTooLargeTest.sc.log`). `classic` PASS, no warning
(`verify-logs/retrofit2.ToolGapMethodTooLargeTest.classic.log`); the `classic` F1 traces show calls inside
`RequestFactory.Builder.build` (`RequestFactory.java:192`), so `classic` does instrument the class. What Lincheck does
wrong: the experimental checker's instrumentation inflates `parseParameterAnnotation`, 3,048 bytes of bytecode in
`retrofit-3.0.0.jar` (measured from the class file), beyond the JVM's 65,535-byte limit, and Lincheck then leaves the
**whole class** uninstrumented with only a warning. Its shared-memory accesses become invisible to `sc`/`jmm`: missed
bugs, or impossible outcomes when such a class touches shared state. No effect here: the builder works on its own new
objects and immutable shared state, and `classic`, which instruments it, gives the same F1 results.

**G2. L26 — genuine, catalogued (partly fixed); weak evidence.** `ServiceMethodCacheRacesTest`: `classic` PASS
(2,000 invocations, 74.7 s), `sc` and `jmm` TIMEOUT at 120 s. F1: `classic` finds the failure in 25.0 s (re-run
19.2 s), `sc` in 48.3 s (re-run 35.5 s), `jmm` in 86.2 s: two to three and a half times slower. The random
`ServiceMethodCacheTest` times out under `classic` too, so much of the cost is Retrofit's reflection-heavy parsing
under any instrumentation. Not a new defect or a regression; not reduced.

The `[WARN] Failed to get object field offset for field arg$1` / `arg$2` lines in the `classic` logs (also in the
verifier's runs) had no visible effect and are not counted as a gap.

## Notes

- Untested suspicion, outside this run's JDKs: the Java 8 variant of `retrofit2.DefaultMethodSupport` (used on JDK
  8–13 and Android) publishes the `Constructor<Lookup>` through a plain static field (line 42) after
  `setAccessible(true)` (line 41). A reader on a weakly ordered CPU could see the cached constructor before its
  `override` flag and get an `IllegalAccessException` from `newInstance` (line 45). JDK 17 and 21 load the
  `META-INF/versions/16` variant, so the kit cannot run it. Not a verdict.
- The agent's NO-FINDING passes (`OkHttpCallTest`, `CallArbiterTest`) were not re-run.

## Runs made (7 `hunt-*` calls, no jcstress, no herd)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/retrofit` (the agent's tests + three new files) | compiled 9 files |
| 2 | `hunt-run … retrofit2.FindingServiceMethodCacheCastTest classic 120` | FAIL, 19.2 s |
| 3 | `hunt-run … retrofit2.FindingServiceMethodCacheRealThreadsTest realThreads 120` | FAIL, 2.1 s (485/500, 496/500) |
| 4 | `hunt-run … retrofit2.FindingServiceMethodCacheTransientTest classic 120` | FAIL, 11.4 s |
| 5 | `hunt-run … retrofit2.FindingServiceMethodCacheCastTest sc 120` | FAIL, 35.5 s |
| 6 | `hunt-run … retrofit2.ToolGapMethodTooLargeTest sc 120` | PASS, with the `MethodTooLargeException` warning |
| 7 | `hunt-run … retrofit2.ToolGapMethodTooLargeTest classic 120` | PASS, no warning |

All with `HUNT_LOG_DIR=repos/retrofit/out/verify-logs`; logs in `out/verify-logs/`.
