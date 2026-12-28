# apache/httpcomponents-core — org.apache.httpcomponents.core5:httpcore5:5.5

JDK 17. Second run, scout mode. 12 of the 18 allowed `hunt-*` calls were used.

## Scope

httpcore5 uses no relaxed access modes at all: no `lazySet`, `setRelease`, `VarHandle` or `Unsafe` anywhere in the
sources. Every shared field of the pools and futures is `final`, `volatile`, an `Atomic*`, or guarded by a
`ReentrantLock`. So `sc` and `jmm` cannot differ for these classes (GUIDE §3a, item 4), and the hunt looked for plain
interleaving bugs in the lock-free and partly locked code. Four structures, in the order of the brief:

- `org.apache.hc.core5.pool.RouteSegmentedConnPool` (since 5.4, `@Experimental`,
  `@Contract(threading = ThreadingBehavior.SAFE_CONDITIONAL)`): the lock-free `OFFLOCK` pool. It is built from
  `ConcurrentLinkedDeque`s, a `ConcurrentHashMap` and CAS counters, and has many hand-written race closers. This is
  the most valuable target. The tests use one route, one connection, no time to live, `null` request timeouts, a
  clock that never moves, and reusable releases only. Reasons: a graceful discard, cross-route reclaim
  (`tryReclaimAndAllocate` discards the victim) and a request timeout all start threads of the pool's own
  `ThreadPoolExecutor`s, which the checkers do not support.
- `org.apache.hc.core5.pool.LaxConnPool` (`@Experimental`, `SAFE`): per-route `ConcurrentLinkedDeque`s and atomic
  counters. Same setup.
- `org.apache.hc.core5.concurrent.ComplexFuture`: a `BasicFuture` that cancels its dependency. Javadoc
  (`ComplexFuture.java:35-37`): "Dependent process will get cancelled if the future itself is cancelled."
- `org.apache.hc.core5.concurrent.BasicFuture`: `completed`/`failed`/`cancel` run under a lock; `isDone`/`isCancelled`
  are lock-free volatile reads. `get(timeout)` (wall-clock) is left out, and `get()` is called only on a done future.

Left out:
- `StrictConnPool` (the default pool): every method runs under one `ReentrantLock`.
- `ComplexCancellable` and `CallbackContribution`: one `AtomicMarkableReference` CAS loop, and a trivial callback.
- The reactor and the HTTP/1.1 stream duplexers (`IOSessionImpl`, `AbstractHttp1StreamDuplexer`, …): they need
  sockets and an I/O reactor.
- `HttpAsyncRequester`, the main user of `ComplexFuture`: it needs a reactor (see Notes).

The library carries no copy of a structure the first run tested (no JCTools, Agrona or CLHM code).

Pool tests live in package `org.apache.hc.core5.pool` to reach the package-private constructors that take a `Clock`.
Every test warms up its classes in a companion `init` block, so that class initialisers do not run inside a
checked execution.

## Results

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `RouteSegmentedConnPoolTest` | `org.apache.hc.core5.pool.RouteSegmentedConnPool` | lease, release (reusable), getStats; 2 custom scenarios | FAIL (scenario 2: F1) | not run | not run | BUG-SC (F1) |
| `FindingRouteSegmentedLostWakeupTest` | `org.apache.hc.core5.pool.RouteSegmentedConnPool` | lease ∥ release; after: getStats, lease | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F1) |
| `LaxConnPoolTest` | `org.apache.hc.core5.pool.LaxConnPool` | lease, release (reusable), getStats; 3 custom scenarios | PASS | FAIL (checker internal error) | FAIL (checker internal error) | NO-FINDING; TOOL-GAP |
| `ComplexFutureTest` | `org.apache.hc.core5.concurrent.ComplexFuture` | setDependency, cancel, completed, isDone, dependency.isCancelled; 3 custom scenarios | FAIL | FAIL | FAIL | BUG-SC (F2) |
| `FindingComplexFutureLostCancelTest` | `org.apache.hc.core5.concurrent.ComplexFuture` | setDependency ∥ cancel; after: dependency.isCancelled | FAIL | FAIL | FAIL | BUG-SC (F2) |
| `BasicFutureTest` | `org.apache.hc.core5.concurrent.BasicFuture` | completed, failed, cancel, isDone, isCancelled, get-if-done; 8 random scenarios × 1000 | PASS | TIMEOUT | TIMEOUT | NO-FINDING (random scenarios missed the F3 shape) |
| `FindingBasicFutureDoneNotCancelledTest` | `org.apache.hc.core5.concurrent.BasicFuture` | cancel ∥ (isDone; isCancelled); after: isCancelled | FAIL | FAIL | FAIL | BUG-SC (F3) |

What exactly ran:
- `FindingRouteSegmentedLostWakeupTest`: the first version (after part `lease` only) ran with `hunt-run-class`:
  `jmm` TIMEOUT 120 s, `sc` TIMEOUT 120 s, `classic` FAIL in 20 s. Its logs are in `out/logs/v1/`. The `jmm`/`sc`
  logs in `out/logs/` are the same files. The final version adds `getStats` to the after part and ran with
  `classic` only (FAIL in 10 s, `out/logs/org.apache.hc.core5.pool.FindingRouteSegmentedLostWakeupTest.classic.log`).
  The experimental checkers had already timed out on the same parallel part.
- `RouteSegmentedConnPoolTest` ran with `classic` only, for the same reason (`sc`/`jmm` "not run").
- `LaxConnPoolTest`: the final version (custom scenarios) ran with `hunt-run-class`. A first version with random
  scenarios ran too (`out/logs/v1/`): `jmm` TIMEOUT, `sc` TIMEOUT, `classic` FAIL. That version was a WRONG-TEST
  (see Notes).

## Findings

### F1. RouteSegmentedConnPool: a lease racing with the release of the last connection waits while that connection sits idle — BUG-SC
- Test: `tests/FindingRouteSegmentedLostWakeupTest.kt`. Logs: `out/logs/org.apache.hc.core5.pool.FindingRouteSegmentedLostWakeupTest.classic.log`
  (final version), `out/logs/v1/…FindingRouteSegmentedLostWakeupTest.{jmm,sc,classic}.log` (first version). It is
  also the failure of `RouteSegmentedConnPoolTest` (scenario 2).
- Scenario and results (classic). One route, at most one connection (`defaultMaxPerRoute = maxTotal = 1`):
  ```
  | lease(): true                           |                |
  | releaseOne(): true                      | lease(): false |
  | stats(): leased=0 available=1 pending=1 |                |
  | lease(): true                           |                |
  ```
  In either order, the parallel `lease` must end up owning the connection: `leased=1 available=0 pending=0`, and the
  last `lease` must wait. `RouteSegmentedConnPoolTest` shows the same race when the releasing thread leases again
  (`releaseOne(): true; lease(): true [1,1]` against `lease(): false`). There the later lease barges in, although the
  other lease had already finished queueing its waiter.
- Explanation: `release` of a reusable entry first polls the waiter deque (`handOffToCompatibleWaiter`,
  `RouteSegmentedConnPool.java:429`, `seg.waiters.pollFirst()` at 710). Only then does it push the entry onto the
  idle deque (`offerAvailable`, 430/680). `lease` queues its waiter (`seg.waiters.addLast(w)`, 311) and then looks at
  the idle deque again (315). The whole lease fits between lines 429 and 430: it misses the entry, and the release
  has already missed the waiter. Afterwards `release` sees the waiter (432) but only calls `enqueueIfNeeded` (433),
  which returns because the route is already registered (883). `triggerDrainIfMany` (436) needs ≥ 8 pending routes
  (86, 979). The lease's retry (352) only tries a new allocation, and the route is at its limit (845). All accesses
  are volatile/CAS; this is a plain interleaving (a thread switch inside `ConcurrentLinkedDeque.linkFirst` before the
  CAS that links the node).
- Contract: `ConnPool.lease` (`ConnPool.java:47-48`): "Attempts to lease a connection for the given route and with
  the given state from the pool." `ConnPool.release` (67): "Releases the pool entry back to the pool." The pool's own
  comments state the liveness intent this run violates: `RouteSegmentedConnPool.java:348-351`, "Retry synchronously
  for this exact waiter so single-route progress does not depend on the asynchronous round-robin helper", and 387-388,
  the helper is "not a liveness mechanism for a single waiter". There is no Javadoc sentence that promises liveness
  in so many words. The consequence: the lease waits until a later call serves it by chance, or until its request
  timeout fails it with "Lease timed out" (650-656), although an idle connection is available.
- Hardware: not needed (SC interleaving). `sc`/`jmm` TIMEOUT at 120 s.
- Upstream: not found (JIRA HTTPCORE search for RouteSegmentedConnPool/OFFLOCK: no issues; GitHub PRs touching the
  class: #559, #575/#584, #586, #645/#649, #668, #722, #753, none about this race). The 5.5 code is unchanged on
  `master`: the only later commit (e2ad469644, PR #753, 2026-11-25) changes `pollAvailable`'s state matching.
- Confidence: high that the interleaving happens and leaves `leased=0 available=1 pending=1` (the classic trace shows
  every step). Medium on severity: the pool is opt-in (`PoolConcurrencyPolicy.OFFLOCK`; the bootstraps default to
  `STRICT`). A verifier could raise it with a plain JUnit stress test (two threads, release ∥ lease, then
  `getStats`).

### F2. ComplexFuture: a cancel() that races with setDependency() (or with completed()/failed()) leaves the dependency uncancelled — BUG-SC
- Tests: `tests/FindingComplexFutureLostCancelTest.kt` (logs `out/logs/FindingComplexFutureLostCancelTest.{classic,sc,jmm}.log`)
  and `tests/ComplexFutureTest.kt` scenario 2 (logs `out/logs/ComplexFutureTest.{sc,jmm}.log`).
- Scenario and results (all three checkers):
  ```
  | setDependency(): void        | cancel(): true |
  | dependencyCancelled(): false |                |
  ```
  Second shape (`ComplexFutureTest`, `sc` and `jmm`), with the dependency set before:
  ```
  | setDependency(): void        |                   |
  | cancel(): true               | complete(): false |
  | dependencyCancelled(): false |                   |
  ```
- Explanation: `setDependency` checks `isDone()` (`ComplexFuture.java:54`, a volatile read of `BasicFuture.completed`,
  `BasicFuture.java:79`) and then stores with `dependencyRef.set(dependency)` (57). A whole `cancel()` fits in
  between: `super.cancel` (86) sets `completed`/`cancelled` under the lock, then `dependencyRef.getAndSet(null)` (87)
  finds nothing. Second shape: `completed()` and `failed()` clear the reference unconditionally (73, 80), even when
  `super.completed` returned `false` because a `cancel()` already won the lock (72). The `cancel()` that won then
  takes `null` at line 87. All accesses are volatile/atomic or locked: plain interleavings.
- Contract: `ComplexFuture.java:35-37`: "Dependent process will get cancelled if the future itself is cancelled."
  Where it matters: `HttpAsyncRequester.connect` stores the connection request with
  `resultFuture.setDependency(future)` (`HttpAsyncRequester.java:242`). It does so inside the lease callback, in the
  thread that completes the lease, while the caller may cancel the returned future. That consequence was read from
  the code, not tested.
- A third non-linearizable outcome, which `classic` reported for `ComplexFutureTest` scenario 2, is not claimed:
  `complete(): true`, `cancel(): false`, `dependencyCancelled(): true`. A `cancel()` that loses to `completed()` still
  cancels the dependency when it runs before line 73. No documentation promises that the dependency of a completed
  future stays alive.
- Hardware: not needed (SC interleaving).
- Upstream: not found (JIRA HTTPCORE text search for ComplexFuture or setDependency: only HTTPCORE-588, about
  `ComplexCancellable`, resolved in 2019). The code is identical on `master`.
- Confidence: high for the interleaving and for the violated sentence. Medium for practical impact: the dependency
  is often already done when its `ComplexFuture` completes, which matters for the second shape.

### F3. BasicFuture: isDone() can return true while isCancelled() still returns false for a future that is being cancelled — BUG-SC (minor)
- Test: `tests/FindingBasicFutureDoneNotCancelledTest.kt`. Logs: `out/logs/FindingBasicFutureDoneNotCancelledTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):
  ```
  | cancel(): true      | isDone(): true       |
  |                     | isCancelled(): false |
  | isCancelled(): true |                      |
  ```
- Explanation: `cancel(boolean)` writes `completed = true` (`BasicFuture.java:184`) and then `cancelled = true`
  (185), both volatile, under the lock. `isDone()` (79) and `isCancelled()` (74) read them without the lock. A
  reader between the two writes sees a done, non-cancelled future, which later becomes cancelled. `get()` is not
  affected: it takes the lock (96-106).
- Contract: `java.util.concurrent.Future` class Javadoc: "Once a computation has completed, the computation cannot be
  cancelled." `isCancelled()`: "Returns true if this task was cancelled before it completed normally." A caller that
  tests `isDone() && !isCancelled()` and then calls `get()` gets a `CancellationException`. No such caller exists in
  httpcore5 (grep).
- Hardware: not needed (SC interleaving).
- Upstream: not found (HTTPCORE-456, "BasicFuture get() implementation doesn't handle cancellation", 2017, is about
  `get()` and is fixed). The code is identical on `master`.
- Confidence: high for the interleaving. Low for the impact; a reviewer may well rate it BY-DESIGN, because the
  window is between two writes of one `cancel()` call.

## Tool gaps and limitations met

- **Experimental checker too slow for RouteSegmentedConnPool** (L26): one custom scenario of three operations
  (lease; release ∥ lease; lease) did not finish within 120 s under either `sc` or `jmm`. The classic checker finds
  the failure in 10–20 s. `BasicFutureTest`'s random scenarios (lock plus exceptions) also timed out under both:
  scenario 1 of 8 was not finished. Effect: TIMEOUT.
- **Replay error inside `ConcurrentLinkedDeque`'s iterator** (`LaxConnPoolTest`, scenario 2, `sc` and `jmm`):
  `IllegalStateException: Expected to replay event with label [1, 111] Read^req(Itr@64::nextItem) but got
  Read^req(Itr@64::lastRet)`. It comes from `ConcurrentLinkedDeque$AbstractItr.remove` called by
  `LaxConnPool$PerRoutePool.getAvailableEntry` (`LaxConnPool.java:464`), and Lincheck reports it as "You've caught a
  bug in Lincheck". `classic` passes all three scenarios. Effect: crash (false failure). It belongs to the
  replay-error family of L15/L29; no reproducer was written (scout mode).
- `[WARN] Failed to get object field offset for field arg$1` in every log: harmless here.

## Notes

- **WRONG-TEST (fixed)**: the first `LaxConnPoolTest` used random scenarios with a `releaseOne` that releases an
  entry the lease callback delivered. A pool completes the future (and runs the callback) after it has reserved the
  connection. So a `releaseOne` running in that gap finds nothing to release, although the lease "has happened":
  `lease(): false; releaseOne(): false` ∥ `lease(): true`, classic, `out/logs/v1/…LaxConnPoolTest.classic.log`.
  This is an artefact of the test. All pool tests now use custom scenarios in which every parallel `releaseOne`
  releases the entry leased before the parallel part. The `RouteSegmentedConnPool` failures do not depend on this:
  the decisive state is in `getStats` after the parallel part.
- In `LaxConnPoolTest` the scenario of F1 passes `classic` (and passed `jmm` in the first version, before the
  random scenario that failed). `LaxConnPool` closes the window with `releaseSeqNum`: `lease` re-reads it after
  queueing (`LaxConnPool.java:510`), and `release` increments it after adding the entry (538).
- `pollAvailable(seg, null)` in 5.5 returns any idle entry regardless of its state (`RouteSegmentedConnPool.java:688-689`).
  `master` fixed this (PR #753). It is a sequential defect and was not tested.
- Untested observation: in `HttpAsyncRequester.connect`, when the lease completes inside `connPool.lease` (the
  `StrictConnPool` fires callbacks in the caller's thread, `StrictConnPool.java:234`), the callback's
  `setDependency(future)` (line 242) is overwritten by `setDependency(leaseFuture)` (line 257). A later cancel then
  reaches only the completed lease future. Not a candidate: it needs a reactor and was not run.
