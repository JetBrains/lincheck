# comet-ml/opik — verification (github:comet-ml/opik@25d8c05df8da173c5b020210663b9f75298fb10d)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `FreshSnapshot.keepFresh()` brings back a value that a concurrent `fresh()` already reported stale (and can re-stamp a newer `set()` with an older time) — BUG-SC | **REAL-BUG** (BUG-SC, low) | Source lines 34-71 read; classic re-run of the minimized test FAIL (3.0 s) and of `FreshSnapshotTest` (second effect) FAIL (2.9 s); contract quoted (Javadoc 46-47, the upstream unit test `keepFreshDoesNotReviveAStaleValue`); callers read (`AiLabelsTickService`, `AiLabelsJob`): keepFresh on the tick thread, `fresh()` in the OpenTelemetry gauge callbacks; the second effect is not reachable from Opik's callers; upstream checked |
| F2. `AsyncUtils.usingClickHouseFuture` never closes the ClickHouse response when the cancel lands while the chain is being subscribed — BUG-SC | **REAL-BUG** (BUG-SC, high) | reactor-core 3.8.5 sources read (`Mono.fromFuture`, `MonoUsingWhen`, `MonoCompletionStage`, `MonoZip`); classic re-run FAIL (6.1 s); the plain-JUnit `zipWithFailedSibling` (no Lincheck) re-run reproduces the leak; client-v2 0.10.0, httpclient5 5.6.3 and httpcore5 5.4.3 sources read for which responses hold a connection and whether the pool reclaims it; callers read (`DatasetItemVersionDAO`, `JsonEachRowBulkInsert`, `CipxSpendBlockDAO`); upstream checked |
| G1 (tool gap). Every checker hangs on `ClickHouseAppenderTest` scenario 1 | **genuine Lincheck defect, L26** (performance), not the experimental change `tryLock` regression | Four reductions run under `sc`; a run with a 240-s invocation timeout makes the "hang" disappear; Lincheck's lock model read (`ManagedStrategy.processLockApiCall`, `EventStructureStrategy.chooseThread/acquireMonitor`, `EventStructure.addResponseEvents/canAppendLockResponse`) |

## F1. `FreshSnapshot.keepFresh()` revives a value a concurrent `fresh()` already reported stale

**Source** (`java-src/com/comet/opik/domain/ailabels/FreshSnapshot.java`, identical to upstream). One
`AtomicReference<Taken(value, at)>` (line 26). `keepFresh()` reads the clock once (line 50) and then runs
`latest.updateAndGet(taken -> taken == null || isStale(taken, now) ? taken : new Taken<>(taken.value(), now))`
(line 51), judging freshness against that earlier `now`. `fresh()` (lines 61-67) reads the reference and the clock
itself; `isStale` is `now.isAfter(taken.at() + 2 * interval)` (line 70). `update()` reads the clock *inside* its
update function (line 42), with the comment "The time is read in the update, so a concurrent update that lands later
can't install an older one" (line 40). The scout's explanation is correct.

**Evidence (classic, no memory model involved).** `FindingFreshSnapshotKeepFreshTest.classic`: FAIL
(`out/verify-logs/com.comet.opik.domain.ailabels.FindingFreshSnapshotKeepFreshTest.classic.log`):
`set(1); advance(2)` then `keepFresh() ‖ advance(1), fresh(): null`, then `fresh(): 1`. The trace switches inside
`updateAndGet` after `clock.instant()` returned 2; thread 2 moves the clock to 3 and `isStale(Taken(1 @ 0), 3)` is
true; thread 1's update function then checks `Taken(1 @ 0)` against 2, finds it fresh and CASes in `Taken(1 @ 2)`;
the last `fresh()` at 3 returns 1. No sequential order gives both results. Second effect,
`FreshSnapshotTest.classic`: FAIL (`out/verify-logs/...FreshSnapshotTest.classic.log`): `set(1)` then
`keepFresh() ‖ advance(1), set(2)`, then `advance(2), fresh(): null` — keepFresh (clock read at 0) replaces
`Taken(2 @ 1)` by `Taken(2 @ 0)`, so the value set at 1 is reported stale at 3. No checker artefact applies: plain
interleaving, an `AtomicReference` CAS loop, the test's own clock (an `AtomicLong`), objects created inside the
run. (The `Taken` record's fields produce `[WARN] Failed to get object field offset` but are only read by the thread
that created the record.)

**Contract.** `FreshSnapshot.java:46-47`: "Takes the latest value again now, if it is still fresh ... A stale value
stays stale, so a pod that becomes leader again doesn't revive an old one." The upstream unit test at the same commit,
`apps/opik-backend/src/test/java/com/comet/opik/domain/ailabels/FreshSnapshotTest.java:83-91`
(`keepFreshDoesNotReviveAStaleValue`), states the same rule sequentially. Class Javadoc lines 14-15: "exported only
while fresh: taken within two refresh intervals".

**Callers and effect** (`AiLabelsTickService.java` at the commit). `keepFresh()` is called only on `lastSweep`, at the
start of `tick()` (line 315). `tick()` runs from `AiLabelsJob.doJob` inside `lockService.bestEffortLock(LEADER_LOCK,
Mono.fromRunnable(() -> tickService.tick(start)), …)` (`AiLabelsJob.java:58-67`), one tick at a time per leader.
`lastSweep.set(…)` runs in the same `tick()` (line 672, inside `whenDue(SWEEP_LOCK, …).block()`), so `set` and
`keepFresh` never race in Opik: the second effect is unreachable there. `fresh()` is read by the three sweep gauges'
OpenTelemetry callbacks (lines 246, 249, 253 → `observed`, line 679) on the metric reader's thread, which does race
with `keepFresh()`. The other two snapshots (`inFlightBytes`, `lastJobs`) never call `keepFresh`. Downstream there is
no decision: no labels, no refresh and no sweep depend on `fresh()`; the effect is that one export omits the sweep
gauges and the following exports report the last sweep again, for at most two intervals after the stale report. The
revived value is the one the ticking leader was keeping fresh anyway (keepFresh read the clock while it was fresh),
so the documented scenario (a pod that regains leadership after its value went stale) is not affected: there
keepFresh's clock read already finds the value stale.

**Severity: low** — diagnostics only (a metric gauge drops out for one export and comes back).

**Upstream.** The class was added by the pinned commit itself (PR #10323, merged 2026-12-11); `main` is still at
`25d8c05d` (`gh api repos/comet-ml/opik/commits/main`, 2026-12-12). Issue and PR search for `FreshSnapshot`,
`keepFresh`: only #10323. Not known.

The explanation and story were checked line by line; the explanation now names the threads in Opik, the downstream
effect and the unreachability of the second effect. Story check: 7 steps, 0 problems.

## F2. `AsyncUtils.usingClickHouseFuture` loses the response when the cancel lands during subscription

**Source** (reactor-core 3.8.5 in `sources/`; `AsyncUtils.java` identical to upstream except the delomboked logger on
line 25). `usingClickHouseFuture` is `Mono.usingWhen(Mono.fromFuture(supplier, true).doOnDiscard(AutoCloseable.class,
closeQuietly), consume, closeQuietly)` (`AsyncUtils.java:119-123`). Confirmed step by step:
`Mono.fromFuture(supplier, suppressCancel)` is `defer(() -> new MonoCompletionStage<>(futureSupplier.get(), …))`
(`Mono.java:681`): the query is sent at subscription, unconditionally. `MonoUsingWhen.ResourceSubscriber.onSubscribe`
calls `actual.onSubscribe(this)` (line 223) before `s.request(Long.MAX_VALUE)` (line 224). A cancel in between goes
to `ResourceSubscriber.cancel()` → `resourceSubscription.cancel()` (lines 229-232) →
`MonoCompletionStageSubscription.cancel()`, which sets `cancelled = true` (`MonoCompletionStage.java:150`) and, with
`suppressCancellation`, leaves the future alone (line 153). The `request` of line 224 then returns at once
(lines 137-139) and `future.handle(this)` (line 145) never runs; the discard happens only inside that handler
(lines 96-101) and `usingWhen`'s cleanup only for a delivered resource. `Mono.zip` subscribes every source in a loop
(`MonoZip.java:219`) even after an earlier source failed and cancelled the others (line 516); the cancelled
`ZipInner` cancels the subscription it is handed in `onSubscribe` (`Operators.setOnce`, line 470).

**Evidence (no memory model involved).** `FindingUsingClickHouseFutureLeakTest.classic`: FAIL
(`out/verify-logs/com.comet.opik.utils.FindingUsingClickHouseFutureLeakTest.classic.log`): `subscribe() ‖ cancel()`,
then `complete(): true, closes(): 0`; the trace shows thread 2's `cancelled = true at
MonoCompletionStage.java:150` after thread 1's `CancellableSubscriber.onSubscribe` stored the subscription, and
`stack ➜ null at CompletableFuture.postComplete` (no dependent) when the future completes.
`FindingUsingClickHouseFutureLeakTest.zipWithFailedSibling` — plain JUnit, no Lincheck, one thread — re-run:
`result=-1 querySent=true handlersOnFuture=0 responseAccepted=true closes=0`
(`out/verify-logs/…zipWithFailedSibling.log`). The test models the client future with a plain
`CompletableFuture`, which is what the v2 client returns (`supplyAsync`, see below).

**Contract.** `AsyncUtils.java:65-68`: "Runs `consume` over a ClickHouse v2 client response and closes that response
exactly once, whatever happens to the subscriber. **Callers must not close it themselves**"; lines 81-82: "It never
arrives. Cancellation lands before the future completes. Suppressing the cancel keeps the future able to accept the
value, and the discard handler closes it when it turns up."

**Which callers leak a connection** (callers found by code search, read at the commit; client-v2 0.10.0, the
`clickhouse-java.version` of `apps/opik-backend/pom.xml`). The helper has four call sites:
`JsonEachRowBulkInsert.java:160` and `CipxSpendBlockDAO.java:404` (`client.insert`), `DatasetItemVersionDAO.java:4770`
and `:4949` (`client.query`). For inserts, client-v2 executes the request in try-with-resources and closes the
transport response before it returns the `InsertResponse` (`Client.java:1422-1426`, `1624-1626`), and
`InsertResponse.close()` is empty (`InsertResponse.java:20-21`): nothing leaks. A `QueryResponse` holds the
`TransportResponse` (the Apache `ClassicHttpResponse`) until `close()` (`QueryResponse.java:68-70`,
`HttpAPIClientHelper.java` `TransportResponseImpl.close`). Apache HttpClient 5.6.3 releases the connection at once
only when the response entity is absent or not streaming (`MainClientExec.java:170-172`); otherwise it stays leased
until the body is read or the response closed. Whether ClickHouse's answer to these `INSERT … SELECT` statements has
a streaming body was not checked against a server; the project documents query responses as holding their pooled
connection (`AsyncUtils.java:70-76`, PR #8606, PR #8613: "The two `DatasetItemVersionDAO` chains hold the
response …"). The scout's statement (only the two query paths can leak a pooled connection) is confirmed.

**Is the connection reclaimed later?** No. client-v2 builds a `PoolingHttpClientConnectionManager` with the LAX
policy (`HttpAPIClientHelper.java:238`) and only calls `closeExpired()` every 10 s (`doPoolVent`, lines 488-496);
a TTL (line 215) applies to pooled connections. httpcore5 5.4.3's `LaxConnPool` and `StrictConnPool` `closeIdle` /
`closeExpired` walk only the *available* entries (`LaxConnPool.java:268-285`, `StrictConnPool.java:632-649`); a
leased entry is never touched. No class of client-v2 0.10.0, httpclient5 5.6.3 or httpcore5 5.4.3 has a
`finalize`, `Cleaner` or `PhantomReference` (grep of the three sources jars). The lease is permanent, as the
helper's Javadoc says ("its pooled connection is gone for good", line 75).

**What cancels the chain in practice.** Client disconnects do not: the resource blocks on the chain
(`DatasetsResource.java:783-788`, `applyDeltaChanges(…)….block()`). Neither does a Reactor timeout (none in
`DatasetItemService` or the DAO paths read). The trigger is `Mono.zip`
failing fast: `applyDelta` combines `insertAdded.zipWith(insertEdited, Long::sum).zipWith(copyUnchanged, Long::sum)`
(`DatasetItemVersionDAO.java:4818-4834`), where `copyUnchanged` → `executeCopyVersionItems` → the query at line
4770. If an insert fails before `copyUnchanged`'s `ResourceSubscriber.onSubscribe` reaches line 224 — synchronously
during subscription, or on the client's `chc-operation` thread (the client is built with `useAsyncRequests(true)`,
`JsonEachRowBulkInsert.java:52-53`, `CipxSpendBlockDAO.java:385-387`) while the request thread is still subscribing
the sources and rendering the copy SQL — zip cancels the copy query, which is nonetheless sent (`Mono.java:681`) and
whose response is never closed. `editItemsViaSelectInsert` (line 4949) runs its queries through `concatMap` and
`flatMap`, which subscribe one inner at a time; I found no composition there that cancels during subscription.

**Severity: high** — a resource leak: each occurrence takes one pooled ClickHouse connection permanently (the
helper's own Javadoc says the pool "defaults to ten" and is shared by every v2 caller, so repeated occurrences wedge
the pod, line 75-76).

**Upstream.** PRs #8606 (merged 2026-09-29) and #8613 (closed) introduced the helper; their descriptions list two
windows, "the response never arrives — cancelled before the future completes" and "arrives and the subscriber then
goes away", not a cancel before the first request. No issue or PR mentions the gap (searched `usingClickHouseFuture`,
`suppressCancel`, `fromFuture`, `OPIK-8576`). `AsyncUtils.java` last changed 2026-12-10 (`5a1b979f`, #9942); `main`
is the pinned commit. Not known.

The explanation was corrected: the insert call sites lose nothing (the client closes their HTTP response itself), the
pool never reclaims a leased connection, and the realistic trigger (`applyDelta`'s `zip`) was added. Story check:
6 steps, 0 problems.

## G1 (tool gap). `ClickHouseAppenderTest` scenario 1 is reported as hung under `sc`/`jmm` — L26, not a regression

The appender's code cannot block in that scenario: `offer` on a full `LinkedBlockingQueue` returns at its fast path,
`drainTo` takes `takeLock` (JDK 17 `LinkedBlockingQueue.java:706`) and nobody else holds it; on a real JVM the
operations return at once. So the reports "The execution has hung, see the thread dump" are false.

Reductions and checks (all `sc`, the scenario of `ClickHouseAppenderTest` unless said, `minimizeFailedScenario = false`):

| Test | What it keeps | Result |
|---|---|---|
| `ToolGapAppenderNoLogbackTest` | the real appender, Reactor pipeline, fake DAO and `@Validate`; appends call `append()` under a plain monitor instead of logback's `doAppend` | TIMEOUT at 150 s, no report |
| `ToolGapLbqReactorHangTest` | no opik class, no logback: the scout's plain-Kotlin copy of the appender's logic plus the appender's Reactor insert pipeline (`Mono.when(save).timeout(..).onErrorResume(..).doFinally(..)`) | PASS, 141 invocations, exhausted, 61 s |
| `ToolGapAppenderSmallTest` | the real appender with logback; thread 1 appends once instead of twice | TIMEOUT at 150 s, no report |
| `ToolGapAppenderLongTimeoutTest` | the scout's exact setup and scenario, invocation timeout 240 s instead of the default 30 s | TIMEOUT at 360 s, **no hang report** |

(`ToolGapLbqReactorNoTimeoutTest`, `ToolGapLbqReactorDoFinallyTest` and `ToolGapLbqLogbackHangTest` were compiled
for further bisection and not run: the Reactor variant already passed, and the budget was spent.)

The scout's runs reported the hang ~92 s into the JVM (`sc` and `jmm` alike), i.e. ~60 s of exploration plus the 30-s
invocation timeout. With a 240-s invocation timeout a spinning thread would have been reported at ~300 s; nothing was
reported by 360 s, so the invocation that crossed 30 s finished (assuming the exploration of a fixed scenario is
deterministic, as the identical `sc` and `jmm` reports of the scout suggest). Together with the two other TIMEOUTs without a report, this is the experimental strategy being too
slow on this code, not a thread that waits forever. That is catalogued defect **L26** ("Lock-based code and CAS retry
loops are slow under the experimental strategy"; open, partly fixed by the experimental change), surfacing as a false "hung" report
through the invocation timeout. The dump lands at a lock acquisition in both runs, which fits where the API-level lock
model spends its time: for every non-reentrant lock request, `EventStructure.chooseResponse` tries the candidate lock
responses from the last one backwards (`EventStructure.kt:1156-1162`), and `canAppendLockResponse` rebuilds an
extended execution and runs a full consistency check for each candidate (lines 1297-1307). That is a reading of the
code, not a profile.

It is not conductor's regression in the experimental build (`ManagedStrategy.kt:1905-1912`, the `TRY_LOCK` branch acquiring the
monitor after reading the lock free): `LinkedBlockingQueue` calls only `lock()`, `unlock()` and `Condition.signal()`,
no `tryLock`, no thread holds `takeLock` at the dump, and a longer timeout makes the report go away. It is not L14
(blocking `take`/`put`; fixed in the kit): `offer` and `drainTo` never block. The `classic` TIMEOUT at 150 s is not a
hang report either and was not diagnosed further; it is not L24 (b), which produces false passes, not timeouts, and
L26 concerns the experimental strategy only. The appender still has no verdict.

## Runs (10 `hunt-*` calls; logs in `out/verify-logs/`)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` (all tests, with the new reductions) | compiled 11 files |
| 2 | `FindingFreshSnapshotKeepFreshTest classic 120` | FAIL, 3.0 s |
| 3 | `FindingUsingClickHouseFutureLeakTest classic 120` | FAIL, 6.1 s |
| 4 | `FindingUsingClickHouseFutureLeakTest zipWithFailedSibling 120` (plain JUnit) | PASS = leak reproduced (`closes=0`), 0.5 s |
| 5 | `ToolGapAppenderNoLogbackTest sc 150` | TIMEOUT, no report |
| 6 | `ToolGapLbqReactorHangTest sc 150` | PASS, 141 invocations, exhausted, 61 s |
| 7 | `hunt-compile` (`tests/ToolGapAppenderHangTest.kt` only) | compiled 1 file |
| 8 | `ToolGapAppenderSmallTest sc 150` | TIMEOUT, no report |
| 9 | `ToolGapAppenderLongTimeoutTest sc 360` | TIMEOUT, no hang report |
| 10 | `FreshSnapshotTest classic 120` | FAIL, 2.9 s (second effect of F1) |

The single 360-s run was chosen deliberately to separate a spin from slowness. Upstream files and the client-v2,
httpclient5 and httpcore5 sources jars were downloaded with GET requests into `upstream/` and `upstream-dl/` and
deleted after use.
