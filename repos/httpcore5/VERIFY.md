# httpcore5 — verification of the second run

Verifier's re-check of `org.apache.httpcomponents.core5:httpcore5:5.5` (JDK 17; 5.5 is the newest release on Maven
Central). All runs below are classic-checker or `sc` runs of custom scenarios; the logs are in `out/verify-logs/`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `RouteSegmentedConnPool`: a lease racing with the release of the last connection waits while that connection sits idle (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Lease/release protocol re-derived from `RouteSegmentedConnPool.java`; classic re-run FAIL; new `VerifyRouteSegmentedRecoveryTest` (classic FAIL) shows what serves the waiter later; contract (`PoolStats`, `PoolConcurrencyPolicy`, class comments); JIRA, GitHub, `master` |
| F2 `ComplexFuture`: `cancel()` racing `setDependency()` or `completed()`/`failed()` leaves the dependency uncancelled (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Both shapes re-derived from `ComplexFuture.java`/`BasicFuture.java`; classic re-run of shape 1 FAIL; new `VerifyComplexFutureCancelVsCompletedTest` gives shape 2 under classic (FAIL); caller in `HttpAsyncRequester`; HTTPCORE-588 (same race fixed in `ComplexCancellable`) |
| F3 `BasicFuture`: `isDone()` true while `isCancelled()` still false during `cancel()` (BUG-SC, agent offers BY-DESIGN) | **REAL-BUG** (BUG-SC, medium) | Lines 184/185 re-read; classic re-run FAIL; `Future` Javadoc of JDK 17 fetched and quoted; callers in httpcore5 grepped |
| Tool gap: replay error under `sc`/`jmm` in `LaxConnPoolTest` | Lincheck defect, replay-error family (L15 symptom, not L29) | Re-run `sc`: same error at the same event; isolated reproducer `VerifyToolGapMarkableDequeTest` passes `sc` |

## F1. RouteSegmentedConnPool: a lease racing with the release of the last connection waits while that connection sits idle

**Source.** The agent's explanation is correct; every line was re-read in
`sources/org/apache/hc/core5/pool/RouteSegmentedConnPool.java`.
- `release` of a reusable entry, when no other route has waiters (413, 966–969), first polls the waiter deque
  (`handOffToCompatibleWaiter`, 429; `seg.waiters.pollFirst()`, 710) and only then publishes the entry on the idle
  deque (`offerAvailable`, 430; `seg.available.addFirst(p)`, 680). That is check-then-act: it reads the other side's
  deque *before* writing its own.
- `lease` does it the right way round: it registers the waiter (`seg.waiters.addLast(w)`, 311; route registration
  `enqueueIfNeeded`, 312) and then looks at the idle deque again ("Late hit after enqueuing", 314–315).
- When `lease`'s 311–315 falls between `release`'s 710 and 680, both miss each other. `release` then sees the waiter
  (432) but only calls `enqueueIfNeeded` (433), which returns at once because the lease already registered the route
  (883). The round-robin helper runs only from `RR_MIN_PENDING_ROUTES` = 8 pending routes (86, 979), and even then it
  only allocates new entries (1077) and never hands over an idle one. The lease's synchronous retry (352) also only
  allocates, and the route is at its limit (845).
- All accesses are `ConcurrentLinkedDeque`/`Atomic*`/CAS: a plain interleaving. In both classic traces the switch
  sits inside `ConcurrentLinkedDeque.linkFirst` before the CAS that links the new node (JDK line 320ff), i.e. the entry
  is not yet visible: a legitimate interleaving point, no checker artefact (§B1/§B3 do not apply: fresh pool per
  invocation, warm-up outside, no static state, no lambdas of the test instance, `"route".hashCode()` ≠ 1).

**Is the waiter stuck?** The pool has no periodic task of its own (the `timeouts` executor only runs per-waiter
timeout tasks). Re-derived from the source and shown by `VerifyRouteSegmentedRecoveryTest`, the waiter is served only by
a later event:
- a later `lease` on the route takes the idle entry (280, barging past the waiter), and *its* `release` hands the
  entry to the waiter (429, 710–719, 722). The verifier's test shows exactly this:
  `stats(): leased=0 available=1 pending=1`, `futuresDone(): done,waiting`, then `lease(): true`, `releaseOne(): true`,
  `stats(): leased=1 available=0 pending=0`, `futuresDone(): done,done,done`. With more connections per route, any
  other leased connection's release serves it too;
- a user-called `closeIdle`/`closeExpired` that discards the idle entry, followed by `serveOnePendingIfPossible`
  (510–520, 539–549), which allocates a fresh entry for the waiter;
- the waiter's request timeout: the timeout task fails it with `TimeoutException("Lease timed out")` (650–656) after
  the full timeout, although an idle connection was there all the time. With no timeout (`null` →
  `Timeout.DISABLED`, 237; nothing scheduled, 647–648) the lease waits until one of the events above; on a route with
  no further traffic, forever. HTTPCLIENT-2437 (comment of 2026-11-14) confirms that OFFLOCK enforces request
  timeouts on its own, so with a timeout the effect is "fails after the timeout".

**Contract.** No Javadoc sentence promises liveness in so many words; the documents that make the outcome wrong:
- `PoolStats.java:74-75` (`getPending`): "Gets the number of connection requests being blocked awaiting a free
  connection. This can happen only if there are more worker threads contending for fewer connections." The observed
  stats are `leased=0 available=1 pending=1`: a request blocked although a free connection exists and none is in use.
- `PoolConcurrencyPolicy.java:46`: OFFLOCK is "Lock-free, route-segmented pool: avoids blocking leases during slow
  connection disposal." The enum documents relaxations where it makes them (`LAX`, line 37: "lax connection max
  limit guarantees"); OFFLOCK documents none.
- The class's own statements of intent: `RouteSegmentedConnPool.java:348-351` "Retry synchronously for this exact
  waiter so single-route progress does not depend on the asynchronous round-robin helper", and 387–388: the helper
  is "a throughput optimization for genuinely multi-route contention, not a liveness mechanism for a single waiter".
- Nothing says lease hand-off is approximate: the class's two "best-effort" remarks concern disposal (112) and the
  cross-route reclaim hint queue (122–123). The class is `@Experimental` (`Experimental.java:36`: "marked as
  experimental"), which does not relax its behaviour. `ConnPool.java:47-48` ("Attempts to lease a connection …") and
  50–51 (the request "can get automatically cancelled by the pool in case of a request timeout") do not allow a lease
  to wait while a connection is idle.

**Evidence without Lincheck's memory model.** Classic checker (interleavings on the real JVM memory): agent's run FAIL
in 9.9 s, verifier's re-run FAIL in 21.6 s with the same results and the same trace. `sc`/`jmm` TIMEOUT at 120 s
(L26), as the agent reported; not re-run.

**Upstream.** Not found: JIRA HTTPCORE and HTTPCLIENT have no issue mentioning `RouteSegmentedConnPool`; the one
OFFLOCK hit, HTTPCLIENT-2437, is about request timeouts on an idle pool (OFFLOCK unaffected). GitHub: PRs #559, #575,
#584, #586, #645, #649, #668, #722, #753 touch the class; none is about this race. `master` differs from 5.5 only in
`pollAvailable`/`compatible` (e2ad469644, PR #753, 2026-11-25); `release` 393–446 and `lease` 267–391 are unchanged.

**Severity: high.** The release's hand-off to a waiting lease is lost: the lease waits for its whole request timeout
and fails, or without a timeout waits until unrelated traffic on its route or an eviction pass rescues it, while a
connection sits idle. It is not rated critical because the next release on the route (or a `closeIdle`/`closeExpired`
pass) serves the waiter; the hang is permanent only for a lease without a request timeout on a route that sees no
further lease. The pool is opt-in (`PoolConcurrencyPolicy.OFFLOCK`; both bootstraps default to `STRICT`,
`AsyncRequesterBootstrap.java:276`, `RequesterBootstrap.java:208`).

**Explanation and story.** `explanations/F1.md` corrected: the brief and the section "Why nobody serves the waiter"
now say what serves the waiter later (lines 280, 429, 510–520, 539–549, 650–656, 237, 647–648), that the helper never
hands over idle entries (1077), the `PoolStats` contract, the bootstrap lines, step 11 (hand-off at the next release),
and the measured times. `stories/F1.json`: caption names the verifier's test, the "stale" mark on the late look at
the idle list was dropped (nothing newer had been written yet), two `after` rows show the hand-off at the next release
(values from `verify-logs/…VerifyRouteSegmentedRecoveryTest.classic.log`). `--check-story`: 14 steps, 0 problems.

## F2. ComplexFuture: a cancel() racing with setDependency() (or with completed()/failed()) leaves the dependency uncancelled

**Source.** Confirmed in `sources/org/apache/hc/core5/concurrent/ComplexFuture.java`.
- Shape 1: `setDependency` reads `isDone()` (54; volatile read of `completed`, `BasicFuture.java:79`) and then stores
  `dependencyRef.set(dependency)` (57). A whole `cancel()` fits in between: `super.cancel` (86; `BasicFuture.java`
  179–193, under the lock) completes the future, `dependencyRef.getAndSet(null)` (87) finds nothing. The dependency
  stored afterwards is never cancelled.
- Shape 2: with the dependency set, `cancel()` wins the lock (86), `completed(2)` loses (`super.completed` returns
  `false`, 72) but clears the reference unconditionally (73; `failed` does the same at 80), and `cancel()` then takes
  `null` (87).
- All accesses are volatile, `AtomicReference` or locked: plain interleavings. No §B1/§B3 shape.

**Contract.** `ComplexFuture.java:35-37`: "Dependent process will get cancelled if the future itself is cancelled."
In both shapes `cancel()` returns `true` and the dependency is not cancelled. httpcore5 treated the same check-then-set
race in the sibling class as a bug: HTTPCORE-588 (2019, fixed in 5.0-beta9), "ComplexCancellable may not be Cancel
CancellableDependency"; `ComplexCancellable.setDependency` now uses a CAS loop on an `AtomicMarkableReference` whose
mark means "cancelled" (`ComplexCancellable.java:54-62`). `ComplexFuture` carries no `@Contract`, but it is a `Future`
built for cross-thread use (an `AtomicReference` field; completed by I/O threads, cancelled by callers).

**What an uncancelled dependency means for callers** (read from code, not run). `HttpAsyncRequester.doConnect`
returns a `ComplexFuture` (196). When the lease completes, the lease callback starts the session request and stores it
with `resultFuture.setDependency(future)` (242), in the thread that completes the lease, while the caller may cancel
the returned future. If the cancel lands in shape 1's window, the session request keeps running; when it succeeds,
its callback assigns the session to the pool entry and calls `resultFuture.completed(endpoint)` (219–220), which
returns `false` on the cancelled future. Nobody holds the endpoint, so the pool entry is never released: one pool slot
and one connection leak.

**Evidence without Lincheck's memory model.** Shape 1: `FindingComplexFutureLostCancelTest.classic` FAIL (agent 4.4 s,
verifier 8.1 s; switch between `isDone(): false` and `dependencyRef.set`). Shape 2: the agent saw it only under
`sc`/`jmm` (`ComplexFutureTest`; its classic run reported a third, unclaimed outcome first). The verifier's
`VerifyComplexFutureCancelVsCompletedTest` asserts only "cancelled but dependency alive" and fails under classic
(9.9 s): `setDependency(): void | cancel(): void ∥ complete(): void | cancelledButDependencyAlive(): true`; the switch
is inside `lock.unlock()` of `BasicFuture.cancel` (188), then the whole `completed(2)` runs, then `getAndSet(null): null`.

**Upstream.** Not found for `ComplexFuture` (JIRA text search "ComplexFuture": 0 issues; "setDependency": only
HTTPCORE-588; GitHub search: PRs #349 and #227, unrelated). `ComplexFuture.java` on `master` is identical to 5.5.

**Severity: high.** A cancellation is lost: `cancel()` returns `true` but the dependent process keeps running ("an
update or notification is lost"); in `HttpAsyncRequester` this can leak a leased pool entry (code reading).

**Explanation and story.** `explanations/F2.md` checked line by line; added the classic evidence for shape 2, the
leak path in `HttpAsyncRequester` (219–220) and the HTTPCORE-588 precedent (`ComplexCancellable.java:54-62`).
`stories/F2.json` is correct as written (shape 1, values from the classic log); `--check-story`: 5 steps, 0 problems.

## F3. BasicFuture: isDone() can return true while isCancelled() still returns false for a future being cancelled

**Source.** Confirmed in `sources/org/apache/hc/core5/concurrent/BasicFuture.java`: `cancel(boolean)` writes
`completed = true` (184) and then `cancelled = true` (185), both volatile, under `lock` (179–188); `isCancelled()` (74)
and `isDone()` (79) read without the lock. A reader between 184 and 185 sees a done, non-cancelled future, which then
becomes cancelled. `get()` (96–106) and `get(timeout)` take the lock and are not affected.

**Contract.** `BasicFuture.java:41`: "Basic implementation of the `Future` interface." JDK 17 `Future.java`
(fetched from openjdk/jdk17u), lines 46–47: "Once a computation has completed, the computation cannot be cancelled.";
117–118 (`isCancelled`): "Returns `true` if this task was cancelled before it completed normally."; 125–129
(`isDone`): completion "may be due to normal termination, an exception, or cancellation". The observed history —
`isDone() == true`, then `isCancelled() == false`, then `isCancelled() == true` after `cancel()` returned `true` — has no
linearization: if `cancel()` precedes `isDone()`, `isCancelled()` must be `true`; otherwise `isDone()` must be
`false`. Nothing in httpcore5 documents the status methods as approximate. So the agent's BY-DESIGN option is
rejected: the window is short, but the class exposes a state ("completed, not cancelled") that the `Future` contract
says can never turn into "cancelled". A caller that tests `isDone() && !isCancelled()` and then calls `get()` gets a
`CancellationException` (`getResult`, 89–90). No such caller exists in httpcore5 (grep of `isCancelled()`:
`StrictConnPool` 295/314/437 and `LaxConnPool` 590 test `isCancelled()` alone, to drop cancelled lease
requests).

**Evidence without Lincheck's memory model.** `FindingBasicFutureDoneNotCancelledTest.classic` FAIL (agent 7.3 s,
verifier 8.7 s), switch between `completed = true` and `cancelled = true`.

**Upstream.** Not found (HTTPCORE-456 is about `get()` and cancellation, fixed in 2017); `BasicFuture.java` on
`master` is identical to 5.5.

**Severity: medium.** A status method (`isCancelled()`, and in combination `isDone()`) is wrong for a while; no
result, notification or resource is lost.

**Explanation and story.** `explanations/F3.md` checked line by line; added the `Future` line numbers, the
`BasicFuture.java:41` sentence and the no-linearization argument; the brief now names the two pools that use
`BasicFuture`. `stories/F3.json` is correct as written; `--check-story`: 6 steps, 0 problems.

## Tool gap: the replay error of LaxConnPoolTest under sc and jmm

The agent's logs and the verifier's `sc` re-run show the same first error, at the same event, during the exploration
of scenario 2 (`releaseOne(); lease()` ∥ `lease()`):
`Expected to replay event with label [1, 111] Read^req(Itr@64::nextItem) but got Read^req(Itr@64::lastRet)`
(`[1, 117]` under `jmm`) in `ConcurrentLinkedDeque$AbstractItr.remove` ← `LaxConnPool$PerRoutePool.getAvailableEntry`
(`LaxConnPool.java:464`), then "Wow! You've caught a bug in Lincheck." The recorded execution read `nextItem`
(`hasNext()` after a failed `AtomicMarkableReference.compareAndSet` at 463, response `nextItem = 0`), the replay took
the other branch and called `it.remove()`; the control flow diverged on replay. `classic` passes all three scenarios.

Catalogue match: this is the replay-error family, but **not L29** itself: L29 is the replay of an already *failing*
execution to collect its trace ("Non-determinism found", "Reporting the first execution without execution trace"),
and none of that appears here — no invalid result had been found. The symptom is that of **L15** (exploration replay
breaks, "Expected to replay event …", "Wow! You've caught a bug in Lincheck", classic passes), whose root-cause family
(L15/L16/L20: identities or state that are not stable across replays) is the likely cause; the exact trigger is not
determined. The divergence is deterministic (same label in two runs). The verifier's isolation attempt,
`VerifyToolGapMarkableDequeTest` (the same `ConcurrentLinkedDeque<AtomicMarkableReference>` mark-and-`it.remove()` loop
in the same thread shape, without the pool), **passes** `sc` in 11.9 s, so the trigger needs more of the pool's context
(the `ConcurrentHashMap` of leased entries, the pending deque, `releaseSeqNum`). Suggested catalogue note: an
exploration-time replay divergence with a control-flow (not value) mismatch, reproducer
`repos/httpcore5/tests/LaxConnPoolTest.kt` (`sc`, scenario 2).

## Notes for the lead

- F1: if a lease without a request timeout on a route that gets no further lease counts as a permanent hang,
  raise F1 to critical; the verifier rated the effect as a lost hand-off (high) because any later release on the route,
  a `closeIdle`/`closeExpired` pass or the request timeout ends the wait.
- Untested observation of the agent, confirmed by reading only: in `HttpAsyncRequester.doConnect`, when the pool
  completes the lease inside `connPool.lease` (`StrictConnPool.lease` fires callbacks in the caller's thread, 234),
  the callback's `setDependency(future)` (242) is overwritten by `setDependency(leaseFuture)` (257), so a later cancel
  reaches only the completed lease future and not the session request. Single-threaded, outside the hunt's scope;
  not a candidate.

## Runs made by the verifier

8 `hunt-*` calls, no jcstress.

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `bin/hunt-compile repos/httpcore5` (adds the three `Verify*` tests) | compiled 11 files | — |
| 2 | `FindingRouteSegmentedLostWakeupTest classic` | FAIL, 21642 ms | `out/verify-logs/org.apache.hc.core5.pool.FindingRouteSegmentedLostWakeupTest.classic.log` |
| 3 | `VerifyRouteSegmentedRecoveryTest classic` | FAIL, 26450 ms | `out/verify-logs/org.apache.hc.core5.pool.VerifyRouteSegmentedRecoveryTest.classic.log` |
| 4 | `FindingComplexFutureLostCancelTest classic` | FAIL, 8054 ms | `out/verify-logs/FindingComplexFutureLostCancelTest.classic.log` |
| 5 | `VerifyComplexFutureCancelVsCompletedTest classic` | FAIL, 9934 ms | `out/verify-logs/VerifyComplexFutureCancelVsCompletedTest.classic.log` |
| 6 | `FindingBasicFutureDoneNotCancelledTest classic` | FAIL, 8677 ms | `out/verify-logs/FindingBasicFutureDoneNotCancelledTest.classic.log` |
| 7 | `VerifyToolGapMarkableDequeTest sc` | PASS, 11857 ms | `out/verify-logs/VerifyToolGapMarkableDequeTest.sc.log` |
| 8 | `LaxConnPoolTest sc` | FAIL (Lincheck internal error, same as the agent's), 72093 ms | `out/verify-logs/org.apache.hc.core5.pool.LaxConnPoolTest.sc.log` |

All with `HUNT_LOG_DIR=repos/httpcore5/out/verify-logs`, timeout 120 s. Upstream files fetched with GET requests into
`out/verify-upstream/` (`master` copies of the three classes, JDK 17 `Future.java`).
