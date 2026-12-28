# comet-ml/opik — github:comet-ml/opik@25d8c05df8da173c5b020210663b9f75298fb10d (apps/opik-backend, class level)

## Scope
JDK 17. 17 of the 18 `hunt-*` calls used: 1 fetch, 1 `hunt-javac`, 4 compiles (the first failed on two type errors
in the tests), 11 runs (9 `hunt-run-class`, 2 `hunt-run` for the plain JUnit methods of the F2 finding test).
No herd and no jcstress: the repository has no relaxed accesses, and both candidates are plain interleavings.

Opik is not published as a library. The JVM code is the Dropwizard backend `apps/opik-backend` at the pinned commit
`25d8c05df8da173c5b020210663b9f75298fb10d`, which is still the head of `main` on 2026-12-12 (checked with
`gh api -X GET repos/comet-ml/opik/commits/main`). Of the 2698 JVM files of the repository (`upstream-files.txt`),
1857 are backend production files, 838 backend tests, and 3 are semgrep rule fixtures. A sparse clone of
`apps/opik-backend/src/main/**` was read and deleted after use.

The backend targets Java 25 (`apps/opik-backend/pom.xml`, `<source>25</source>`), but the tested classes compile on
JDK 17. They were copied into `java-src/` with their packages and built with one `hunt-javac` call
(`-proc:none`, `lib/local-src.jar`, 14 classes). The unmodified copies are kept in `out/upstream-orig/` for diffing.

- Copied unmodified: `domain/ailabels/FreshSnapshot.java`, `domain/evaluators/UserLog.java`.
- Copied with Lombok's generated member written out by hand at the end of the class's opening line, so that every
  line number stays the upstream one (one changed line per file, `diff out/upstream-orig/... java-src/...`):
  `utils/AsyncUtils.java` (line 25, `@Slf4j` logger), `infrastructure/log/ClickHouseAppender.java` (line 34, `@Slf4j`
  logger), `infrastructure/llm/DelegatingHttpClient.java` (line 26, the protected `@RequiredArgsConstructor` with its
  null check), `api/Visibility.java` (line 23, the enum's `@RequiredArgsConstructor`).
- Stubs (each file starts with a `STUB` comment naming the upstream file; none carries behaviour the tests rely on):
  - `infrastructure/log/tables/UserLogTableFactory.java`: the interface and its DAO interface only; the tests
    implement it with a fake. The real implementation writes to ClickHouse over R2DBC.
  - `infrastructure/ClickHouseLogAppenderConfig.java`: the configuration POJO, the same five fields with written-out
    accessors, no Jackson or validation annotations.
  - `infrastructure/auth/RequestContext.java`: constants and getters only, referenced by `AsyncUtils`' context
    helpers, which the tests never call.
  - `utils/Offload.java`: the two members `AsyncUtils`' context helpers reference (the real one builds a virtual
    thread scheduler, a JDK 21 API). `usingClickHouseFuture` does not use it.

Library versions are the ones the backend resolves (`coordinates.txt`, `fetch-commands.txt`): reactor-core 3.8.5
(brought by redisson 4.8.0; Opik's PR #8606 also names "Reactor 3.8.5"), logback-classic 1.5.33 (dropwizard
dependencies BOM), langchain4j-http-client 1.22.0, lombok 1.18.46, jakarta.inject-api 2.0.1, jakarta.annotation-api
3.0.0, commons-lang3 3.20.0.

Survey: the grep of `GUIDE-RUN3.md` §2 over `apps/opik-backend/src/main` matches 96 files. There are no relaxed
accesses (`lazySet`, `setRelease`, `getAcquire`, `VarHandle`, field updaters, `Unsafe`), no explicit locks
(`ReentrantLock`, `ReadWriteLock`, `StampedLock`, `LockSupport`) and no `wait`/`notify`: the coordination is
`Atomic*`, `volatile`, a few `synchronized` methods, `Semaphore`s, `CompletableFuture`s, Reactor operators, Redis
(Redisson) and the database. Top files: `ClickHouseAppender` (18 hits), `RedissonLockService` (15),
`BaseRedisSubscriber` (14), `FreeFormSqlQueryDAO` (13, `CompletableFuture` API only), `FreeFormSqlQueryService` (12,
idem), `CsvDatasetExportProcessor` (12), `AiLabelsTickService` (10), `DelegatingHttpClient` (9),
`DatasetItemVersionDAO` (9), `InterceptingHttpClient` (8), `StatsClient` (8), `MetricsAlertJob` (8).

Chosen (four structures, in-process code with its own coordination and a written contract; GUIDE-RUN3 §2.3 (c) and
(d)):

- `com.comet.opik.domain.ailabels.FreshSnapshot`: the "latest value while fresh" holder behind the ai-labels gauges,
  an `AtomicReference` updated by check-then-act functions against a clock. Finding F1.
- `com.comet.opik.utils.AsyncUtils.usingClickHouseFuture`: the wrapper every ClickHouse v2 client call goes through,
  written after a production connection leak (OPIK-8576) to close each response "exactly once, whatever happens to
  the subscriber". Finding F2.
- `com.comet.opik.infrastructure.llm.DelegatingHttpClient.recoverAsync`: the retry-once future combinator of the LLM
  HTTP client decorators (an `AtomicReference` of the call in flight, cancellation forwarding). No finding.
- `com.comet.opik.infrastructure.log.ClickHouseAppender`: the logback appender that batches user-facing logs into
  ClickHouse (bounded queue, two CAS flags, a resubmitting flush). No verdict: every checker hangs or times out in the
  first scenario (G1).

Left out: everything that coordinates through Redis or the database (locks, semaphores, rate limiters, counters,
stream subscribers), the Quartz jobs, and classes whose concurrency is a JDK or Guava collection used as documented.
See the inventory.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| com.comet.opik.domain.ailabels.FreshSnapshot | state machine | `AtomicReference<Taken(value, at)>`: plain `set`, `updateAndGet` with the clock read inside (`update`) or once before (`keepFresh`); injected `Clock` | tests/FreshSnapshotTest.kt, tests/FindingFreshSnapshotKeepFreshTest.kt (F1) |
| com.comet.opik.utils.AsyncUtils (`usingClickHouseFuture`) | future | Reactor `Mono.usingWhen` over `Mono.fromFuture(supplier, suppressCancel = true)` + `doOnDiscard`, around the v2 client's `CompletableFuture` | tests/UsingClickHouseFutureTest.kt, tests/FindingUsingClickHouseFutureLeakTest.kt (F2) |
| com.comet.opik.infrastructure.llm.DelegatingHttpClient (`recoverAsync`) | future | `AtomicReference` of the future in flight, `whenComplete` callbacks, `isDone`/`isCancelled` re-checks | tests/RecoverAsyncTest.kt |
| com.comet.opik.infrastructure.log.ClickHouseAppender | buffer | bounded `LinkedBlockingQueue`; `AtomicBoolean` CAS flags `insertInFlight` and `flushScheduled`; `volatile` `lastInsert` future and `running`; `AtomicLong` drop counter; flushes on a `ScheduledExecutorService`; `static synchronized` singleton (`init`) | tests/ClickHouseAppenderTest.kt (no verdict: hang, G1) |
| com.comet.opik.domain.ailabels.AiLabelTaskRegistry | lazy init | `volatile` field + double-checked locking | no: a textbook DCL (volatile field, `synchronized` slow path), nothing beyond the pattern |
| com.comet.opik.domain.ailabels.AiLabelsTickService | other | `ConcurrentHashMap` throttle, `Collections.synchronizedList`, `volatile` flag, `FreshSnapshot` gauges | no: needs the Redis leader lock, ClickHouse and the inference client; its own primitive, FreshSnapshot, is tested |
| com.comet.opik.api.EncryptedAuthConfig | lazy init | `volatile` memo of the decrypted value | no: racy but idempotent memo of a pure function |
| com.comet.opik.infrastructure.TopicsConfig (`enabledWorkspaceStages`) | lazy init | `volatile` memo of a parse, keyed by the raw string | no: idempotent memo of a pure parse |
| com.comet.opik.infrastructure.bi.UsageReportService (`cachedAnonymousId`) | lazy init | `volatile` cache filled from the database | no: needs JDBI and a database |
| com.comet.opik.utils.Offload | lazy init | `static volatile` scheduler + `synchronized` configure | no: process-wide static state set once at start-up |
| com.comet.opik.infrastructure.inference.InferenceClient | pool | `Semaphore` permit pool per model; `AtomicBoolean cancelled` / `AtomicReference<Response> arrived` hand-off between a cancel and a late response | no: needs a Jersey client and real HTTP responses |
| com.comet.opik.api.resources.v1.events.EnvironmentAutoCreateListener | rate limiter | `Semaphore.tryAcquire` | no: delegation to a JDK semaphore |
| com.comet.opik.infrastructure.http.BodyDeadline | scheduler | `static` `ScheduledThreadPoolExecutor` for request-body deadlines | no: a real timer thread, static state |
| com.comet.opik.infrastructure.llm.vertexai.CancellableCalls | registry | set of in-flight calls over `ConcurrentHashMap` | no: delegation to a JDK concurrent collection |
| com.comet.opik.infrastructure.llm.openai.OpenAiResponsesStreamEnd | state machine | per-stream `AtomicBoolean` once-flag | no: a single CAS once-flag |
| com.comet.opik.infrastructure.llm.customllm.InterceptingHttpClient | future | `AtomicBoolean delivered`; retries through `DelegatingHttpClient.recoverAsync` | no: its coordination is `recoverAsync`, tested |
| com.comet.opik.infrastructure.bi.ActiveClientsService | cache | Guava cache `putIfAbsent` + Redis write | no: needs Redis |
| com.comet.opik.infrastructure.aws.AwsIamCredentialsResolver | cache | Guava `LoadingCache` | no: delegation to Guava |
| com.comet.opik.infrastructure.bi.StatsClient | future | `CompletableFuture` completed by the HTTP callback | no: delegation; needs an HTTP client |
| com.comet.opik.infrastructure.llm.LlmModelRegistryService | cache | `volatile` swap of an immutable registry snapshot, reloaded over HTTP | no: single-writer swap of an immutable value; needs HTTP |
| com.comet.opik.api.resources.v1.events.BoundedSpanAccumulator | buffer | none | no: confined to one subscriber by design |
| com.comet.opik.domain.CsvDatasetExportProcessor | other | `AtomicInteger`/`AtomicReference`/`CopyOnWriteArrayList` holders captured by lambdas of one reactive chain | no: the holders are used sequentially inside one chain; needs S3 and the database |
| com.comet.opik.infrastructure.llm.SharedTokenCache | cache | Redis + a distributed lock | no: needs Redis |
| com.comet.opik.infrastructure.redis.RedissonLockService | lock | Redisson locks and semaphores | no: needs Redis |
| com.comet.opik.domain.FreeFormSqlConcurrencyLimiter | rate limiter | Redis semaphores | no: needs Redis |
| com.comet.opik.infrastructure.redis.RedisRateLimitService | rate limiter | Redis Lua scripts | no: needs Redis |
| com.comet.opik.domain.TestSuiteAssertionCounterService | counter | Redis `RAtomicLong` | no: needs Redis |
| com.comet.opik.domain.ExperimentItemLedger | registry | Redis | no: needs Redis |
| com.comet.opik.api.resources.v1.events.BaseRedisSubscriber | event bus | Redis streams; `volatile` cursor serialized by `concatMap` | no: needs Redis streams |
| com.comet.opik.infrastructure.db.healthchecks.AbstractClickHouseHealthCheck | future | timed `CompletableFuture.get`, response released on abandonment | no: needs the ClickHouse client (the OPIK-8576 fix of #8606) |
| com.comet.opik.api.resources.v1.jobs.MetricsAlertJob, TraceThreadsClosingJob, StreamConsumerReaperJob, ClickHousePartitionMetricsJob | other | Quartz jobs: `volatile`/`AtomicBoolean` interrupt flags, `AtomicReference<Disposable>`, back-off atomics on `currentTimeMillis`, idempotent `AtomicReference` memos | no: Quartz, Redis and the database; single flags and idempotent memos |

## Results
Random scenarios: 2 threads; custom scenarios as listed in each test. Checker timeout 120 s (150 s for
`ClickHouseAppenderTest`). Every row is one `hunt-run-class` call (jmm, then sc only if jmm did not pass, then
classic only if sc did not pass), except the two plain JUnit methods of the F2 test (`hunt-run`). Every pass below was
checked for its execution count.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FreshSnapshotTest | com.comet.opik.domain.ailabels.FreshSnapshot | advance(s), set(v), update, keepFresh, fresh, latest; 8 random × 1000 + 1 custom | FAIL (11 s) | FAIL (14 s) | FAIL (19 s) | BUG-SC (F1) |
| FindingFreshSnapshotKeepFreshTest | com.comet.opik.domain.ailabels.FreshSnapshot | init set(1), advance(2); keepFresh ‖ advance(1), fresh; post fresh | FAIL (12 s) | FAIL (13 s) | FAIL (14 s) | BUG-SC (F1) |
| UsingClickHouseFutureTest | com.comet.opik.utils.AsyncUtils.usingClickHouseFuture | subscribe, cancel, complete, closes; 3 custom scenarios (subscription established before the race) | not run (jmm passed) | not run (jmm passed) | PASS (40 s; 145 invocations, exhausted in 3 of 3) | NO-FINDING |
| FindingUsingClickHouseFutureLeakTest | com.comet.opik.utils.AsyncUtils.usingClickHouseFuture | subscribe ‖ cancel; post complete, closes | FAIL (25 s) | FAIL (24 s) | FAIL (25 s) | BUG-SC (F2) |
| FindingUsingClickHouseFutureLeakTest (plain JUnit) | com.comet.opik.utils.AsyncUtils.usingClickHouseFuture | `zipWithFailedSibling`, `cancelInOnSubscribe` (pass when the leak reproduces) | — | — | — | both PASS: `querySent=true handlersOnFuture=0 responseAccepted=true closes=0` (F2) |
| RecoverAsyncTest | com.comet.opik.infrastructure.llm.DelegatingHttpClient.recoverAsync | failFirst, succeedFirst, failSecond, succeedSecond, cancel; @Validate; 6 random × 1000 + 5 custom | not run (jmm passed) | not run (jmm passed) | PASS (80 s; 537 invocations, exhausted in 11 of 11) | NO-FINDING |
| ClickHouseAppenderTest | com.comet.opik.infrastructure.log.ClickHouseAppender | append, runTasks, completeInsert; @Validate; 6 random × 500 + 2 custom | TIMEOUT (150 s, in scenario 1) | FAIL: "The execution has hung" (92 s, scenario 1) | FAIL: "The execution has hung" (93 s, scenario 1) | TOOL-GAP (G1), no verdict on the appender |
| ToolGapLbqDrainAfterInitTest | java.util.concurrent.LinkedBlockingQueue (G1 reduction attempt) | init offer, drain, offer, offer; offer ‖ drain | not run | not run | PASS (25 s; 4 invocations, exhausted) | does not reproduce G1 |
| ToolGapLbqDrainHangTest | the appender's logic in plain Kotlin (G1 reduction attempt) | scenario 1 of ClickHouseAppenderTest | not run | not run | PASS (81 s; 141 invocations, exhausted) | does not reproduce G1 |
| RecoverAsyncTest, first version (`out/logs/wrong-test/`) | com.comet.opik.infrastructure.llm.DelegatingHttpClient.recoverAsync | the test class as the sequential specification | FAIL | FAIL | FAIL | WRONG-TEST (see Notes) |

## Findings
### F1. FreshSnapshot.keepFresh() brings back a value a concurrent fresh() already reported stale — BUG-SC
- Test: `tests/FindingFreshSnapshotKeepFreshTest.kt`, logs: `out/logs/com.comet.opik.domain.ailabels.FindingFreshSnapshotKeepFreshTest.{classic,sc,jmm}.log`;
  found by `tests/FreshSnapshotTest.kt` (logs `...FreshSnapshotTest.{classic,sc,jmm}.log`).
- Scenario and observed results (all three checkers; refresh interval 1 s, so a value taken at t is fresh until t + 2):
  ```
  | set(1): void      |                  |
  | advance(2): void  |                  |
  | keepFresh(): void | advance(1): void |
  |                   | fresh(): null    |
  | fresh(): 1        |                  |
  ```
  Expected: thread 2's `fresh()` returns 1 (keepFresh ran first, at t = 2) or the final `fresh()` returns null
  (keepFresh ran at t = 3 and found the value stale). The classic trace switches inside `updateAndGet`, after the
  clock read.
- Explanation: `keepFresh()` reads the clock once at `FreshSnapshot.java:50` and judges freshness against that time
  inside `latest.updateAndGet` at line 51 (volatile CAS loop on an `AtomicReference`). Thread 2 advances the clock and
  its `fresh()` (lines 61-66, `isStale` line 70) sees the value 1 taken at 0 as stale at t = 3; thread 1's update
  function then checks the same value against its earlier `now` = 2, finds it fresh and stores it stamped with 2,
  so the final `fresh()` at t = 3 returns it. The random test also showed a second effect of the same early read:
  `keepFresh()` (clock read at t = 0) replaced a concurrent `set(2)` taken at t = 1 with `2` stamped 0, and
  `fresh()` at t = 3 returned null although the latest value was taken within two intervals (`init set(1);
  keepFresh ‖ advance(1), set(2); post advance(2), fresh`).
- Contract: `FreshSnapshot.java:46-47`: "Takes the latest value again now, if it is still fresh ... A stale value
  stays stale, so a pod that becomes leader again doesn't revive an old one." For the second effect, lines 14-15
  ("exported only while fresh: taken within two refresh intervals") and 60 ("The latest value while fresh"); the
  comment on `update()` at line 40 shows the intended rule: "The time is read in the update, so a concurrent update
  that lands later can't install an older one."
- Hardware: not needed (plain interleaving; the window is the time between lines 50 and 51).
- Impact: low. `AiLabelsTickService` calls `lastSweep.keepFresh()` at the start of each tick (line 315) while the
  OpenTelemetry callbacks read `lastSweep.fresh()` (line 679): a sweep gauge can reappear for up to two intervals
  after one export found it stale. The second effect needs `set` and `keepFresh` on two threads; in the backend both
  run on the tick thread.
- Upstream: not found. The class was added by the pinned commit itself (PR #10323, merged 2026-12-11); no issue or
  pull request mentions `FreshSnapshot` or `keepFresh` besides it.
- Confidence: high (deterministic interleaving, all three checkers, contract sentence explicit).

### F2. AsyncUtils.usingClickHouseFuture never closes the response when the cancel lands while the chain is being subscribed — BUG-SC
- Test: `tests/FindingUsingClickHouseFutureLeakTest.kt`, logs:
  `out/logs/com.comet.opik.utils.FindingUsingClickHouseFutureLeakTest.{classic,sc,jmm,zipWithFailedSibling,cancelInOnSubscribe}.log`.
- Scenario and observed results (all three checkers):
  ```
  | subscribe(): void | cancel(): void |
  | complete(): true  |                |
  | closes(): 0       |                |
  ```
  `subscribe` subscribes a subscriber that stores its subscription in `onSubscribe` and requests everything; `cancel`
  cancels through that subscription; `complete` completes the client's future with a response that counts its
  closes. Every order of the two parallel operations closes the response once. The classic trace switches right
  after the subscriber's `request` inside `onSubscribe`; thread 2's `cancel` reaches
  `MonoCompletionStage.MonoCompletionStageSubscription.cancel` (`cancelled = true`), and `complete()` then finds no
  dependent action on the future (`stack ➜ null`). Without a second thread, `Mono.zip(Mono.error(...), query)` and a
  subscriber that cancels inside `onSubscribe` both print `querySent=true handlersOnFuture=0 responseAccepted=true
  closes=0`.
- Explanation (reactor-core 3.8.5 sources in `sources/`): `Mono.fromFuture(supplier, true)` calls the supplier, i.e.
  sends the query, at subscription (`Mono.java:681`). `MonoUsingWhen.ResourceSubscriber.onSubscribe` calls the
  downstream `onSubscribe` before it requests the resource (`MonoUsingWhen.java:220-224`). A cancel in between goes
  through `ResourceSubscriber.cancel` (lines 229-232, no resource yet) to `MonoCompletionStage`'s `cancel`, which
  only sets the `volatile` flag `cancelled` (`MonoCompletionStage.java:149-150`; with `suppressCancel` the future is
  not cancelled, lines 153-156). The following `request` returns on that flag (lines 137-139) and never calls
  `future.handle(this)` (line 145). The discard happens only inside that handler (lines 96-101) and `usingWhen`'s
  cleanup only for a delivered resource, so the response the future accepts later is never closed.
- Contract: `AsyncUtils.java:65-68`: "Runs `consume` over a ClickHouse v2 client response and closes that response
  exactly once, whatever happens to the subscriber. **Callers must not close it themselves**"; lines 81-82: "It never
  arrives. Cancellation lands before the future completes. Suppressing the cancel keeps the future able to accept the
  value, and the discard handler closes it when it turns up."
- Hardware: not needed (plain interleaving; also reproduced by two single-threaded tests).
- Impact: for the two `DatasetItemVersionDAO` call sites (lines 4770 and 4949, `clickHouseClient.query`), an unclosed
  query response keeps its pooled connection: the OPIK-8576 failure mode the helper exists to prevent (PR #8606:
  "the pooled connection never comes back"; "the pool defaults to ten"). For the insert call sites
  (`JsonEachRowBulkInsert:160`, `CipxSpendBlockDAO:404`) PR #8606 states that `InsertResponse.close()` is empty, so
  only the contract breaks. The concurrent window is short (two lines in Reactor); the synchronous paths need a
  composition that cancels during subscription (a `zip` whose earlier source fails, a subscriber that cancels in
  `onSubscribe`).
- Upstream: not found. PRs #8606 (merged) and #8613 (closed) introduced the helper and discuss only the
  cancel-after-request and cancel-after-delivery windows; no reactor-core issue about `fromFuture` with
  `suppressCancel` cancelled before the first request (searched "suppressCancel", "MonoCompletionStage cancel before
  request", "fromFuture discard"; #4415 and #3735 are unrelated). `AsyncUtils.java` was last changed on 2026-12-10
  (`5a1b979f`), before the pinned commit.
- Confidence: high (the mechanism is shown deterministically and under all three checkers; the impact on production
  depends on how often a cancel hits that window).

## Tool gaps and limitations met
- **G1 (hang, not reduced): `ClickHouseAppenderTest` hangs every checker in its first scenario.** `sc` and `jmm`
  report "The execution has hung" for `init append, runTasks, append, append; append, append ‖ completeInsert,
  runTasks; post runTasks`: thread 1 has finished both appends, and thread 2's `runTasks` is at
  `LinkedBlockingQueue.drainTo` (`LinkedBlockingQueue.java:706` in JDK 17, `takeLock.lock()`), called from
  `ClickHouseAppender.flushLogs` (line 118), but it is *running* inside Lincheck's `Injections.beforeMethodCall`
  (`HashMap.getNode` under `jmm`, `Intrinsics.areEqual` under `sc`), not parked. No thread holds `takeLock` in that
  execution (thread 1's offers find the queue full and return without locking). The likely place is the
  `ReentrantLock` API model of the event-structure strategy (`ManagedStrategy.processLockApiCall` →
  `acquireLockApiMonitor`, a loop of `acquireMonitor` and `switchCurrentThread` that spins when the model believes
  the lock is held and no other thread can run); not verified. `classic` (which does not use that model) times out at
  150 s in the same scenario without a report. Two reductions pass under `jmm`: `tests/ToolGapLbqDrainAfterInitTest.kt`
  (the queue's lock sequence alone) and `tests/ToolGapLbqDrainHangTest.kt` (the appender's logic in plain Kotlin with
  the same scenario and validation). So the hang needs a part they leave out: Reactor's insert pipeline
  (`Mono.when(...).timeout(...).onErrorResume(...).doFinally(...)`, completed on thread 2), logback's
  `AppenderBase.doAppend`, the fake DAO's `Mono`, or the appender's lambdas. The appender has no verdict.
- `[WARN] Failed to get object field offset for field arg$1` (also `arg$2`, `arg$3`) appears in almost every run:
  the captured fields of lambda classes (hidden classes, which `Unsafe.objectFieldOffset` rejects). No effect on any
  result was seen; the passes above have exhausted explorations with hundreds of executions.
- No other pitfall of `GUIDE-RUN3.md` §6 was met: no `VerifyError`, no "Failed to retransform", no `exhausted` with
  zero executions.

## Notes
- **WRONG-TEST, fixed:** the first `RecoverAsyncTest` used the test class as the sequential specification and failed
  under all three checkers with `failFirst(): true ‖ cancel(): true`, then `state(): result=cancelled
  first=failed:401 first second=pending recoveries=0`. That outcome is allowed: the first future failed and the cancel landed before its
  callback ran, so `recoverAsync` correctly skips the retry (`DelegatingHttpClient.java:75`, `result.isDone()`); no
  order of atomic "fail" and "cancel" operations gives it. The test was rewritten to check the Javadoc's contract
  (lines 55-59) with `@Validate`. The old file and logs are in `out/logs/wrong-test/`.
- The `ClickHouseAppenderTest` runs replace Reactor's parallel scheduler (`Schedulers.setFactory`) with a timer that
  never fires, so an insert ends only through `completeInsert()`; the periodic flush tick is recorded and never run,
  because it also resets the drop counter the validation reads. The appender's own logic (without Reactor and
  logback) passed scenario 1 in `ToolGapLbqDrainHangTest`, which is no verdict on the class.
- `UsingClickHouseFutureTest` covers the windows the helper was designed for (cancel after the subscription, the
  answer racing the cancel, the answer before the subscription): no finding. F2 is the remaining window.
- No `*Fixed*` copies were written. For F1 the fix is the one `update()` uses (read the clock inside the update
  function); for F2 the cleanup has to be attached to the future as soon as the supplier returns it.
- `upstream/` was deleted after the work; `out/upstream-orig/` keeps the four modified files' originals (and the two
  copied unmodified) for diffing.
