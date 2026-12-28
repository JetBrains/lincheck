# lysine-dev/retrofit — com.squareup.retrofit2:retrofit:3.0.0, com.squareup.retrofit2:adapter-rxjava:3.0.0

JDK 17. 3.0.0 is the newest release on Maven Central (`maven-metadata.xml`, 2026-12-12); its tag `3.0.0` is commit
`3ab0f1a2c18666adb79ebf4eacef6fbc40d3e801` (2025-05-15). The survey read the sparse clone of the pinned trunk commit
`4ae48f58fbb8656860615ba6aaeb1ef2fde6f017`, which is still the head of `trunk`. The tested classes are the same in
the release and on trunk: `OkHttpCall.java` and `CallArbiter.java` are identical, and `Retrofit.java` differs only
in Javadoc (the `QUERY` method and the repository URL). Every line number below is from the 3.0.0 sources jar
(`sources/`). Tests run against the released jars with okhttp 4.12.0, okio 3.6.0 and rxjava 1.3.8. No stubs.
9 of the 18 `hunt-*` calls used (1 fetch, 3 compiles, 5 `hunt-run-class`); no jcstress, no herd (no `jmm`-only
failure).

## Scope
Retrofit is an HTTP client library. Most of it parses annotations and converts bodies on one thread. Its own
concurrency is small: one cache, one call object, and the cancel/dispose flags of the call adapters. Three
structures were tested:

- `retrofit2.Retrofit.loadServiceMethod` (category (c), check-then-act on a concurrent map). A hand-written memoizer
  parses each service method once. It puts a per-method lock `Object` into a `ConcurrentHashMap<Method, Object>`,
  parses under that lock and replaces the lock with the parsed `ServiceMethod`. Since 2.11.0 it removes the lock
  when parsing fails. The proxy from `Retrofit.create` runs it on every service method call (Retrofit.java:177).
  The tests call the package-private method directly (tests in package `retrofit2`). Every invocation uses a fresh
  `Retrofit` (`newBuilder().build()` of a base instance), so a fresh cache.
- `retrofit2.OkHttpCall` (category (b)/(3)), the `Call` that every service method returns on the JVM, where the
  platform has no callback executor (`Platform.java:47-48`). `executed`, the lazily created raw call and the creation
  failure are guarded by `synchronized (this)`, and `canceled` is volatile and read outside the lock. `cancel()`
  sets the flag and then looks for the raw call (lines 257-267). `execute()`/`enqueue()` create the raw call and
  then look at the flag (lines 196-205, 125-148): a flag-then-check protocol. The raw call comes from a thread-safe
  fake `okhttp3.Call.Factory` (`tests/Support.kt`). The `RequestFactory` of a `@GET("/")` method is parsed once
  outside the checked executions. Contract (`Call.java:28-29`): "In either case the call can be canceled at any time
  with cancel", and `cancel()` (lines 57-61): "if the call has not yet been executed it never will be".
- `retrofit2.adapter.rxjava.CallArbiter` (category 4, CAS only), the RxJava 1 adapter's hand-off of the one response
  of a call to a subscriber: an `AtomicInteger` state machine WAITING / REQUESTED / HAS_RESPONSE / TERMINATED plus
  a volatile `response`. `request(n)` comes from the subscriber's thread and `emitResponse` from the OkHttp callback
  thread (`CallEnqueueOnSubscribe.java`). The test checks exactly-once delivery. `unsubscribe` is left out: RxJava's
  `isUnsubscribed()` checks are best effort, and a delivery racing an unsubscribe is allowed.

Left out (details in the inventory): the CompletableFuture/Guava/RxJava 2/3 adapters only forward `cancel` and
`dispose` to the call. `DefaultMethodSupport`'s racy static cache runs only on JDK 8–13 and Android: JDK 17 and 21
load the multi-release Java 16 variant, and `MethodHandles.Lookup(Class, int)` no longer exists there. The
`retrofit-mock` test-support classes are simple or need a thread pool with `Thread.sleep`. The converters have no
shared mutable state.

## Inventory
Survey: the grep of `GUIDE-RUN3.md` §2 over the production sources of every module of the clone (`retrofit`,
`retrofit-adapters/*`, `retrofit-converters/*`, `retrofit-mock`): 33 files match. 21 are false positives:
`allowUnsafeNonAsciiValues` (6 files), "Condition" in `@SuppressWarnings("ConstantConditions")` and comments
(13), "notify" in the Javadoc of `Call`, and the `CompletableFuture` adapter registration in `BuiltInFactories`.
The other 12 are below, together with classes found by reading the sources that the grep does not match
(`DefaultCallAdapterFactory`, `GuavaCallAdapterFactory`, `DefaultMethodSupport`, `Platform`, `Utils`,
`KotlinExtensions`).

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `retrofit2.Retrofit` (`serviceMethodCache`, `loadServiceMethod`) | cache | `ConcurrentHashMap<Method, Object>` holding a lock `Object` or the `ServiceMethod`; `synchronized` on the per-method lock; remove-on-failure and retry | `tests/ServiceMethodCacheTest.kt`, `tests/ServiceMethodCacheRacesTest.kt`, `tests/FindingServiceMethodCacheCastTest.kt` |
| `retrofit2.OkHttpCall` | state machine | `synchronized (this)` for `executed`/`rawCall`/`creationFailure` (lazy raw call), volatile `canceled` read outside the lock | `tests/OkHttpCallTest.kt` |
| `retrofit2.OkHttpCall.ExceptionCatchingResponseBody` | other | plain `thrownException` field | no: written and read by the converting thread only |
| `retrofit2.DefaultCallAdapterFactory.ExecutorCallbackCall` | other | delegates every method to `OkHttpCall`; the callback executor re-checks `delegate.isCanceled()` | no: delegation only; its executor is Android's main thread |
| `retrofit2.CompletableFutureCallAdapterFactory.CallCancelCompletableFuture` (and its twin in `adapter-java8`'s `Java8CallAdapterFactory`) | future | `CompletableFuture` subclass; `cancel(true)` also cancels the call | no: delegation to the JDK `CompletableFuture` |
| `retrofit2.adapter.guava.GuavaCallAdapterFactory.CallCancelListenableFuture` | future | Guava `AbstractFuture`; `interruptTask()` cancels the call | no: delegation to Guava |
| `retrofit2.DefaultMethodSupport` (Java 8 variant) | lazy init | plain static `Constructor<Lookup>` cache; `setAccessible(true)` before the plain publication (lines 38-43) | no: runs only on JDK 8–13 and Android; JDK 17/21 load `META-INF/versions/16` (`InvocationHandler.invokeDefault`), and `Lookup(Class, int)` does not exist on 14+. Static state. Untested suspicion: a reader can see the cached constructor before its `override` flag (unsafe publication of a mutated object) |
| `retrofit2.Platform` | lazy init | static final fields set in the static initializer | no: class initialization is synchronized by the JVM |
| `retrofit2.Utils.checkForKotlinUnit` | other | plain static boolean, only goes from `true` to `false` | no: idempotent, a stale read only repeats a harmless check |
| `retrofit2.KotlinExtensions` (`await`, `awaitNullable`, `awaitResponse`) | future | `suspendCancellableCoroutine` + `invokeOnCancellation { cancel() }` | no: suspend API; the coordination is kotlinx.coroutines' `CancellableContinuation` |
| `retrofit2.adapter.rxjava.CallArbiter` | state machine | CAS on `AtomicInteger` (4 states), volatile `response` and `unsubscribed` | `tests/CallArbiterTest.kt` |
| `retrofit2.adapter.rxjava.CallEnqueueOnSubscribe`, `CallExecuteOnSubscribe` | other | build a `CallArbiter` and call `enqueue`/`execute` | no: covered through `CallArbiter` |
| `retrofit2.adapter.rxjava2/3.CallEnqueueObservable.CallCallback` | listeners | volatile `disposed`, plain `terminated` | no: `terminated` is confined to the callback thread; dispose is best effort by the RxJava contract |
| `retrofit2.adapter.rxjava2/3.CallExecuteObservable.CallDisposable` | other | volatile `disposed` flag + `call.cancel()` | no: a single volatile flag |
| `retrofit2.mock.BehaviorCall` | state machine | `synchronized` `executed`, volatile `canceled` and `task` (`Future` of a thread-pool task) | no: test-support module; a cancel racing a running task is "an attempt" by contract; needs a thread pool and `Thread.sleep` |
| `retrofit2.mock.NetworkBehavior` | other | independent volatile settings, `java.util.Random` | no: independent volatile fields; `Random` is thread-safe |
| `retrofit2.mock.Calls.FakeCall` | state machine | `AtomicBoolean` `executed` and `canceled` | no: two independent atomics |

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after. Checker timeout 120 s. `hunt-run-class` runs `jmm`
first, then `sc` if `jmm` does not pass, then `classic` if `sc` does not pass either.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ServiceMethodCacheTest | retrofit2.Retrofit (loadServiceMethod) | good(), bad(): 8 random scenarios × 500 invocations | TIMEOUT | TIMEOUT | TIMEOUT | TOOL-GAP (G2: too slow; no result) |
| ServiceMethodCacheRacesTest | retrofit2.Retrofit (loadServiceMethod) | good() ‖ good(), post good(); bad() ‖ bad(), post bad() | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| FindingServiceMethodCacheCastTest | retrofit2.Retrofit (loadServiceMethod) | bad(), bad() ‖ bad() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| OkHttpCallTest | retrofit2.OkHttpCall | execute, enqueue, cancel, isCanceled, isExecuted, request, callbackResult, rawCalls; `@Validate` a cancel reaches the raw call; 8 random + 2 custom (cancel ‖ execute, cancel ‖ enqueue) | not run | not run | PASS | NO-FINDING |
| CallArbiterTest | retrofit2.adapter.rxjava.CallArbiter | request(1), emitResponse (one emitter thread), delivered; 8 random + 1 custom (request ‖ emitResponse) | not run | not run | PASS | NO-FINDING |

Execution counts of the passes: `OkHttpCallTest` jmm explored 10 scenarios in 56 executions, exhausted in all 10
(the fewest in one scenario: 2). `CallArbiterTest` jmm explored 9 scenarios in 27 executions, exhausted in all 9
(fewest: 1, a scenario of reads only). These counts are small because almost every access is volatile, CAS or
inside a lock. `ServiceMethodCacheRacesTest` classic ran 2 × 1000 invocations (not exhausted).

## Findings

### F1. A caller waiting on another caller's parsing lock gets a `ClassCastException` instead of the parsing error — BUG-SC
- Test: `tests/FindingServiceMethodCacheCastTest.kt`; logs:
  `out/logs/retrofit2.FindingServiceMethodCacheCastTest.{classic,sc,jmm}.log`. Plain-language write-up:
  `explanations/F1.md`, `stories/F1.json`.
- Scenario and results, the same under all three checkers. `bad()` is a service method without an HTTP method
  annotation, so every parse of it fails. The operation returns what the caller of `loadServiceMethod` gets.

  | Thread 1 | Thread 2 |
  |---|---|
  | bad(): IllegalArgumentException | bad(): ClassCastException |
  | bad(): IllegalArgumentException | |

  In every sequential order all three calls parse the method and throw `IllegalArgumentException` ("HTTP method
  annotation is required", RequestFactory.java:192).
- Explanation (Retrofit.java, `loadServiceMethod`, lines 214-263; the classic trace follows exactly these steps).
  T1 finds no entry (`serviceMethodCache.get`, line 217), creates a lock L1, enters `synchronized (lock)` (line 228),
  puts L1 into the map (`putIfAbsent`, line 229) and parses (line 235). T2 reads L1 (line 217). L1 is neither a
  `ServiceMethod` nor `null`, so T2 blocks on `synchronized (lookup)` (line 254). T1's parse throws. T1 removes the
  entry (line 238), rethrows and releases L1. Before T2 runs, T1's second call finds no entry and puts a new lock L2
  (lines 217-229). T2 then takes L1 and reads the map (line 255). It finds L2, which is not `null` (line 256), and
  casts it: `return (ServiceMethod<?>) result;` (line 260) → `ClassCastException`. The code assumes "Once we can
  take the lock, the map is guaranteed to contain the model or null" (comment, line 250). The field's Javadoc says
  the states "may only progress forward" (lines 66-68). The remove-on-failure path (line 238) moves an entry back
  to "no value", so any later caller can put a new lock there while an earlier waiter has not woken up yet. All the
  accesses are `ConcurrentHashMap` operations and monitors. It is an ordinary interleaving that needs no reordering.
  A failure that happens only once (for example a converter factory that throws on its first call) gives the same
  race, and then a valid method fails with a `ClassCastException` in the waiting caller.
- Contract: CHANGELOG.md, `## [2.11.0] - 2024-03-28`, **Fixed** (line 64 at the pinned commit): "Ensure that exceptions
  thrown from failure to parse method annotations can be observed by multiple threads/callers. Previously only the
  first caller would see the actual parsing exception and other callers would get a cryptic `ClassCastException`."
  The upstream test `RetrofitTest.annotationParsingFailureObservedByWaitingThreads`
  (`retrofit/java-test/src/test/java/retrofit2/RetrofitTest.java:1722`) asserts `IllegalArgumentException` for
  the waiting thread, but with two callers only.
- Hardware: not needed. All three checkers reproduce it as an interleaving.
- Upstream: **known, not fixed**. Issue #4113 (2024-03-21, the two-caller `ClassCastException`) was closed by PR #4114
  "Gracefully handle parse failure with locking" (merged 2024-03-27, released in 2.11.0). PR #4126 "Check the Object
  from the serviceMethodCache again" (opened 2024-04-11, still open) describes this three-caller case. It adds a
  test `annotationParsingFailureObservedByMultipleWaitingThreads` that fails on trunk "3 failures out of 10 test
  attempts". The maintainer answered "I will get to it eventually" (2024-04-23). The code is unchanged in 3.0.0 and
  on trunk `4ae48f58` (re-read with `raw.githubusercontent.com` on 2026-12-12).
- Confidence: high. The classic trace shows the interleaving step by step, all three checkers agree, the outcome
  contradicts a stated fix of the library, and an upstream contributor reproduced it with real threads.

## Tool gaps and limitations met
- **G1. `retrofit2.RequestFactory$Builder` is not instrumented under `sc`/`jmm`**: `[WARN] Unable to transform
  retrofit2/RequestFactory$Builder, proceeding without instrumentation` — `MethodTooLargeException: Method too
  large: retrofit2/RequestFactory$Builder.parseParameterAnnotation`. It appears in every `sc`/`jmm` log of the
  `loadServiceMethod` tests and in none of the `classic` logs, so the `classic` instrumentation still fits. Harmless
  here: the builder works on its own new objects and on immutable shared state, and the racing accesses
  (`ConcurrentHashMap`, monitors in `loadServiceMethod`) are instrumented. The same limit appears in the clojure and
  penpot runs (`clojure.lang.AFn`).
- **G2. L26 (partly fixed): the experimental checker is too slow on Retrofit's annotation parsing** (reflection, okhttp
  `HttpUrl`, exception construction). `ServiceMethodCacheTest` (random) times out inside its first scenario under
  `jmm` and `sc`. `ServiceMethodCacheRacesTest` times out in scenario 1 (`good() ‖ good()`) under `jmm` and in
  scenario 2 under `sc`. The three failing parses of F1 take 86 s (`jmm`) and 48 s (`sc`) to find the failure,
  against 25 s for `classic`. `classic` also timed out on the random test, after 7 of 8 scenarios × 500 invocations
  without hitting F1, although scenario 1 (`bad(), bad() ‖ bad(), good()`) contains it. The custom scenario was
  needed.
- `[WARN] Failed to get object field offset for field arg$1` / `arg$2` in the `classic` logs (lambda fields of the
  test's `Converter`/fixtures), not analysed. No effect on the results seen.

## Notes
- The tests are in package `retrofit2` (and `retrofit2.adapter.rxjava`) to reach the package-private
  `Retrofit.loadServiceMethod`, `OkHttpCall`, `RequestFactory` and `CallArbiter`. Everything shared (base `Retrofit`,
  `Method` objects, the parsed `RequestFactory`, the RxJava `Response`) is built once in `tests/Support.kt` and
  `ArbiterFixture` when JUnit constructs the test class, outside the checked executions. It is only read afterwards.
  The fixture warms up the JDK's reflection caches of both methods.
- `OkHttpCallTest` replaces the network with `FakeRawCall`. Its `execute()` always throws (`IOException("Canceled")`
  if it was canceled first, else `IOException("done")`), so `parseResponse` is not exercised. Only the call's
  synchronization protocol is under test.
- The random `ServiceMethodCacheTest` is kept with its TIMEOUT logs. `ServiceMethodCacheRacesTest` was added
  afterwards with the two races the memoizer was designed for. Both pass under `classic`, which confirms the 2.11.0
  fix for two callers.
- The upstream sparse clone (`upstream/`) was deleted at the end; `upstream-files.txt` lists the files of the
  pinned commit.
