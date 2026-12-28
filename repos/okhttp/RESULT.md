# lysine-dev/okhttp — com.squareup.okhttp3:okhttp-jvm:5.5.1 (Maven Central)

The newest release, from Maven Central (`fetch-commands.txt`: `bin/hunt-fetch repos/okhttp
com.squareup.okhttp3:okhttp-jvm:5.5.1 com.squareup.okio:okio-fakefilesystem-jvm:3.18.1`; okio 3.18.1 and
kotlinx-datetime came with it; okio-fakefilesystem was fetched for `DiskLruCache` and is not used by any test).
The release tag `parent-5.5.1` is commit `be5151ac3b63d3db405b9dbb62632c36cc6a657e` (2026-10-22). Line numbers are
those of the sources jar in `sources/`. The two findings are unchanged on `main` (`Dispatcher.kt` and `RealCall.kt`
downloaded from the default branch into `upstream-dl/`, same lines). **JDK 17.** No stubs, no copied sources.

Budget: **18 `hunt-*` calls of 18**: 1 fetch, 6 compiles, 8 `hunt-run-class`, 3 `hunt-run`. No jcstress, no herd
(both findings are plain interleavings; F1 needs no concurrency at all).

## Scope
okhttp-jvm 5.5.1 has 167 Kotlin source files (`sources/commonJvmAndroid`, `commonMain`, `jvmMain`). The survey grep
of `GUIDE-RUN3.md` §2 (plus `withLock|Lockable`, okhttp's own lock helpers) matched 36 of them; the top ones are
`Http2Connection` (39 matches), `Http2Stream` (36), `RealCall` (26), `Http2Writer` (15), `RealConnectionPool` (14),
`Lockable` (13), `DiskLruCache` (11), `RealWebSocket`, `TaskRunner`, `Dispatcher` (10 each), `RealConnection`,
`TaskQueue` (9), `RealDnsCache` (7). I read those and the DNS package (new in 5.x: `StateMachineDnsCall`,
`LookupDnsCall`, `RealDnsCache`, `MemoryCache`). OkHttp's locks are JVM monitors behind
`inline fun Lockable.withLock(action) = synchronized(this, action)` (`Lockable.kt:66-69`).

Chosen for testing (4 structures), in the order of `GUIDE-RUN3.md` §2.3:

- **`okhttp3.internal.dns.StateMachineDnsCall`** — category (a): a lock-free state machine (CAS on an
  `AtomicReference<State>`) that runs the A and AAAA transport queries in parallel and serialises the application
  callback *without a lock*: a thread that calls the callback holds a "lock held" flag in the CAS-published state,
  and other threads hand their records to it (`-StateMachineDnsCall.kt:39-40, 237-328`).
- **`okhttp3.internal.dns.RealDnsCache`** (behind the public `okhttp3.DnsCache`) — category (a): one
  `AtomicReference<State>` per DNS question, a CAS loop that merges equivalent queries into one network query,
  serves cached answers and revalidates them (`RealDnsCache.kt:107-270`).
- **`okhttp3.Dispatcher`** — category (b): the scheduler of asynchronous calls, one `synchronized` block over three
  `ArrayDeque`s and the per-host `AtomicInteger`s (`Dispatcher.kt:170-268`, rewritten in 5.2.0).
- **`okhttp3.internal.connection.RealCall`** — category (c)/(d): `cancel()` "is safe to be called concurrently"
  (`RealCall.kt:164`) and is a check-then-act on a `@Volatile` flag (lines 124, 168-178).

All four are tested at the class level: a `TaskRunner` with a backend that records tasks and runs them only when the
test drains it, a manual clock, an executor that records calls and runs none (like okhttp's own `DispatcherTest`),
fake transport queries completed by the test, a cleartext-only client (no TLS). No sockets, no threads
(`tests/OkHttpSupport.kt`).

Left out: `TaskRunner`/`TaskQueue` — Lincheck cannot instrument them (VerifyError, G2) and their backend runs real
threads; everything built on them that needs its tasks to run during the scenario (`RealConnectionPool` cleanup,
`Http2Connection`, `RealWebSocket`, `DiskLruCache` cleanup) — besides, those need sockets or a peer. The rest of the
inventory is below.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| okhttp3.Dispatcher | scheduler | one `synchronized` block in `promoteAndExecute` over `ArrayDeque`s (ready, running async, running sync) + `AtomicInteger` calls per host; `@Synchronized` getters/setters | tests/FindingDispatcherIdleCallbackTest.kt |
| okhttp3.internal.connection.RealCall | state machine | `@Volatile` `canceled`/`exchange` (check-then-act in `cancel`), `AtomicBoolean executed`, `AtomicReferenceFieldUpdater` CAS loop for `addEventListener`, `CopyOnWriteArrayList plansToCancel`, `synchronized` body/socket flags | tests/FindingRealCallCancelTwiceTest.kt, tests/ToolGapPreRunReferenceTest.kt |
| okhttp3.internal.connection.RealCall.AsyncCall | counter | `@Volatile var callsPerHost: AtomicInteger`, shared between calls to one host under the dispatcher's lock | through FindingDispatcherIdleCallbackTest |
| okhttp3.internal.dns.StateMachineDnsCall | state machine | CAS on `AtomicReference<State>`; callbacks serialised by a "lock held" flag in the state, hand-off of pending records/exceptions | tests/StateMachineDnsCallTest.kt (TIMEOUT, G3) |
| okhttp3.internal.dns.RealDnsCache | cache | CAS loop on one `AtomicReference<State>` per question (in-flight query + cached result); merged queries, revalidation, cancel | tests/RealDnsCacheTest.kt (TIMEOUT after scenario 1 of 5, G3) |
| okhttp3.internal.dns.MemoryCache | cache | `ConcurrentHashMap` get + `putIfAbsent`, eviction by iterator when the map reaches twice its size | through RealDnsCacheTest (one key; no eviction) |
| okhttp3.internal.dns.LookupDnsCall | state machine | CAS on `AtomicReference<State>`, blocking `Dns.lookup` run as a `TaskQueue` task | no: its work runs on `TaskQueue` (G2); same pattern as StateMachineDnsCall; budget |
| okhttp3.internal.concurrent.TaskRunner | scheduler | `synchronized` (`Lockable.withLock`) + `wait`/`notify` (`awaitNanos`, lines 324, 339), `ThreadPoolExecutor` backend | no: VerifyError when Lincheck instruments it (G2); real threads |
| okhttp3.internal.concurrent.TaskQueue | scheduler | the task runner's monitor; scheduled/cancelable tasks | no: VerifyError (G2) |
| okhttp3.internal.connection.RealConnectionPool | pool | `ConcurrentLinkedQueue` of connections, per-connection monitor, cleanup task on a `TaskQueue` | no: VerifyError (G2); connections need sockets |
| okhttp3.internal.connection.RealConnection | other | `Lockable` monitor around calls list, `noNewExchanges`, allocation limit, success/failure counters | no: needs a connected socket and route |
| okhttp3.internal.connection.FastFallbackExchangeFinder | other | `LinkedBlockingDeque` of connect results fed by `TaskRunner` tasks (happy eyeballs) | no: real connects on the task runner |
| okhttp3.internal.connection.ConnectPlan | other | `@Volatile canceled` + closing the raw socket from the canceling thread | no: real sockets |
| okhttp3.internal.connection.RealRoutePlanner | other | reuse checks under the connection's monitor | no: needs a pool and connections |
| okhttp3.internal.http2.Http2Connection | other | `Lockable` monitor + `wait`/`notifyAll`, stream map, settings, pings on `TaskQueue`s | no: needs an HTTP/2 peer and the task runner (G2) |
| okhttp3.internal.http2.Http2Stream | buffer | `Lockable` monitor + `wait`/`notifyAll` on flow-control windows and the source/sink buffers | no: owned by Http2Connection |
| okhttp3.internal.http2.flowcontrol.WindowCounter | counter | `@Synchronized` `update` and `unacknowledged` | no: two synchronized methods, correct by reading |
| okhttp3.internal.http2.Http2Writer | other | `synchronized` frame writes on one sink | no: serialisation only |
| okhttp3.internal.ws.RealWebSocket | queue | `synchronized(this)` message/pong queues + writer task on a `TaskQueue` | no: task runner (G2) and a stream |
| okhttp3.internal.cache.DiskLruCache | cache | `Lockable` monitor (`synchronized(this@DiskLruCache)`), journal, cleanup on a `TaskQueue` | no: cleanup task (G2); budget of 4 structures |
| okhttp3.Cache | counter | `synchronized(this@Cache)` hit/network/request counters around DiskLruCache | no: delegates to DiskLruCache |
| okhttp3.internal.publicsuffix.BasePublicSuffixList | lazy init | `AtomicBoolean` CAS + `CountDownLatch` + `synchronized` read of a resource | no: reads a bundled resource once; correct by reading |
| okhttp3.internal.Tags (`AtomicReference<Tags>.computeIfAbsent`) | map | CAS loop over an immutable linked map (`Tags.kt:115-134`) | no: budget; a retrying CAS on an immutable value |
| okhttp3.internal.platform.Platform | lazy init | `@Volatile` static `platform` | no: a static singleton |
| okhttp3.internal.http.DateFormatting | other | `ThreadLocal<DateFormat>` | no: thread confinement |

## Results
Checker timeout 120 s. `hunt-run-class` runs `jmm` first, then `sc` if `jmm` does not pass, then `classic` if `sc`
does not pass. All tests use custom scenarios, 1000 invocations each; the scenarios whose objects are built inside
the run start with a `setUp()` operation in the initial part (see G1).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingDispatcherIdleCallbackTest | okhttp3.Dispatcher | init enqueue ×2; finishOldest ‖ runningCalls; post idleCallbacks, runningCalls (plus the same with one enqueue); sequential specification `DispatcherIdleModel` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingRealCallCancelTwiceTest | okhttp3.internal.connection.RealCall | init setUp; cancel ‖ cancel; post isCanceled, canceledEvents | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingRealCallCancelTwiceTest, first version (call built in the constructor from `Shared.client`) | okhttp3.internal.connection.RealCall | cancel ‖ cancel; post isCanceled, canceledEvents | PASS (10 invocations, "exploration exhausted") | not run | PASS (2 executions, exhausted) | TOOL-GAP (G1): a false pass |
| ToolGapPreRunReferenceTest (run as ProbeInstrumentationTest) | RealCall and test-class copies of its check-then-act | cancel ‖ cancel; post canceledEvents, on cases A-K | A, D, J, K FAIL; B, C, E, E2, G PASS | A FAIL; B, E PASS | not run | TOOL-GAP (G1) |
| StateMachineDnsCallTest | okhttp3.internal.dns.StateMachineDnsCall | init setUp; respondA, respondAAAA, failA, failAAAA, cancel, isCanceled in 6 scenarios of 2-3 threads; `@Validate callbackContract` | TIMEOUT (scenario 1 of 6) | TIMEOUT (same) | TIMEOUT (same) | TOOL-GAP (G3); no verdict on the class |
| StateMachineDnsCallTest, first versions | okhttp3.internal.dns.StateMachineDnsCall | as above with Boolean results, objects built in the constructor; then with a hostname | FAIL; then TIMEOUT | CRASH (CME); then TIMEOUT | CRASH (CME); then TIMEOUT | WRONG-TEST (Boolean results); TOOL-GAP (G4, G3) |
| RealDnsCacheTest | okhttp3.internal.dns.RealDnsCache | init setUp (+query, respond, advance); query, respond, fail, cancelFirst, advance in 5 scenarios; `@Validate` one answer per query, one network query at a time | TIMEOUT (scenario 1 of 5 passed) | TIMEOUT (same) | TIMEOUT (same) | NO-FINDING in scenario 1; TOOL-GAP (G3) |

Logs: `out/logs/<Class>.<checker>.log` for the current versions; `out/logs/pre-run-fixtures/` (first versions of
the RealCall and DNS-call tests), `out/logs/idna-timeout/` (DNS-call test with the hostname `a.test`),
`out/logs/ProbeInstrumentationTest.classic.log` and `out/logs/probe2/` (the G1 probes). The three
`FindingRealCallCancelTwiceTest` logs are trimmed: the detailed trace of `setUp()` (50 MB in `sc`/`jmm`, mostly the
IDNA table printed as binary strings) is replaced by a marker line; the scenario, the result table, the interleaving
and the parallel part of the trace are as written by the scripts.

Every log has a `VerifyError` (G2) for `TaskRunner`, `TaskQueue` or `RealConnectionPool`. None of them is on the
path of the two findings: the `RealCall` trace shows the racing accesses at `RealCall.kt:169`, `171` and `177`, and
the Dispatcher result follows from the order of statements in one `synchronized` block whatever the interleaving.

## Findings
### F1. Dispatcher runs the idle callback when the last running call finishes and a waiting call takes its place — BUG-SC
- Test: `tests/FindingDispatcherIdleCallbackTest.kt`; logs: `out/logs/FindingDispatcherIdleCallbackTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):
  ```
  | enqueue(): void            |                   |
  | enqueue(): void            |                   |
  | finishOldest(): true       | runningCalls(): 1 |
  | idleCallbacks(): 1         |                   |
  | runningCalls(): 1          |                   |
  ```
  `maxRequests = 1`; `finishOldest()` reports the oldest submitted call as finished through `Dispatcher.finished`,
  as `AsyncCall.run` does at its end (`RealCall.kt:605`). The sequential specification models the documented
  contract (the callback runs iff no call runs after the promotion); the self-specification would repeat the bug.
  The first scenario (one call, nothing waits) passes: model and dispatcher agree there.
- Explanation (`Dispatcher.kt`): `promoteAndExecute` removes the finished call from `runningAsyncCalls`
  (lines 190-193), computes `becameIdle` from the running deques (206-209) and picks the idle callback (210), and
  only then promotes the ready calls into `runningAsyncCalls` (222-235); outside the lock it submits them (259) and
  runs the callback (267). With one running call and one waiting call, `becameIdle` is true although the waiting
  call takes the slot in the same block. No concurrency is needed. Until 5.1.0 `finished` ran the callback only if
  `runningCallsCount() > 0` was false *after* the promotion (`upstream-dl/Dispatcher.kt.5.1.0`, lines 190, 243-246);
  pull request #9110 ("Use a single synchronized block in Dispatcher", merged 2025-10-06, first released in 5.2.0)
  moved the check before the promotion.
- Contract: "A callback to be invoked each time the dispatcher becomes idle (when the number of running calls returns
  to zero)." (`Dispatcher.kt:82-84`, KDoc of `idleCallback`).
- Trigger in an application: a dispatcher with `maxRequests = 1`, or `maxRequestsPerHost = 1` and calls to one host,
  and a call enqueued while another runs. Effect: code hooked on idleness (shutting down, signalling a test framework
  that the network is idle) runs while a call is still running.
- Upstream: not found (issue searches `idleCallback`, `idle callback`, `Dispatcher idle`, `becameIdle`; the two hits,
  #6204 and #3310, are unrelated). okhttp's `idleCallbackInvokedWhenIdle` (`DispatcherTest.kt:322` on `main`) uses the default
  `maxRequests = 64`, so its second call never waits. Unchanged on `main`.
- Confidence: high (deterministic; read from the code; regression located).

### F2. Two concurrent `cancel()` calls deliver two `EventListener.canceled` events — BUG-SC
- Test: `tests/FindingRealCallCancelTwiceTest.kt`; logs: `out/logs/FindingRealCallCancelTwiceTest.{classic,sc,jmm}.log`.
- Scenario and results (all three checkers):
  ```
  | setUp(): void       |                |
  | cancel(): void      | cancel(): void |
  | isCanceled(): true  |                |
  | canceledEvents(): 2 |                |
  ```
- Explanation (`RealCall.kt`): `canceled` is `@Volatile` (line 124); `cancel()` reads it (169), writes `true` (171),
  cancels the exchange and the plans (172-175) and calls `eventListener.canceled(this)` (177). The classic trace:
  thread 2 reads `false` at 169 and is switched out; thread 1 reads `false`, writes `true` and delivers the event;
  thread 2 resumes past its check and delivers a second event. A volatile read and a volatile write are not an atomic
  test-and-set. Plain interleaving.
- Contract: "This is invoked at most once, even if [Call.cancel] is invoked multiple times." (`EventListener.kt:432`,
  KDoc of `canceled`, which also says "cancels may occur concurrently with other events", line 423). `cancel()`:
  "This method is safe to be called concurrently, but provides limited guarantees" (`RealCall.kt:164`) — the
  limits it lists concern which connection gets closed.
- Trigger: two threads cancel one call, e.g. the call-timeout watchdog (`RealCall.kt:81-82`) or
  `Dispatcher.cancelAll()` (`Dispatcher.kt:149-159`) and the application. Effect: listeners that count or log
  cancellations see one cancel twice; `exchange?.cancel()` and the plans' `cancel()` also run twice.
- Upstream: not found (searches `canceled twice`, `EventListener canceled`, `cancel concurrently`; #3375 is an
  unrelated 2017 report). Unchanged on `main`.
- Confidence: high that the race is real (three checkers, trace on lines 169-177); low-to-medium impact.

## Tool gaps and limitations met
- **G1 — a false pass when the object under test references an object created before the run** (cf. L16, listed as
  fixed in this kit). `tests/ToolGapPreRunReferenceTest.kt`: the same `cancel ‖ cancel` check-then-act is found on a
  test-class flag (A), with a lambda (J), or created by a pre-run factory (K), but **missed** when the flag object
  holds a reference to `Shared.client`, an `OkHttpClient` built before the run (G: 6 invocations, "exploration
  exhausted"), and on `RealCall`s of that client (B, C, E, E2: 10 invocations under `classic`, 2 executions under
  `sc`, even when the call is published through a static field). The first `FindingRealCallCancelTwiceTest` (call
  built in the constructor) passed the same way. Building the client and the call in an operation of the initial
  part finds the race under all three checkers. Effect: missed failure. I could not find the cause from the logs; the
  pre-run graph is the one with the hidden-class lambdas behind "Failed to get object field offset for field arg$1"
  and the classes of G2.
- **G2 — `VerifyError` when Lincheck retransforms `okhttp3.internal.concurrent.TaskRunner`, `TaskQueue` and
  `okhttp3.internal.connection.RealConnectionPool`** ("Failed to retransform classes in batch …, retrying one by
  one", then "Failed to retransform class …"; every log). Their locking is the inline
  `Lockable.withLock { } = synchronized(this, action)` (`Lockable.kt:66-69`). The classes run uninstrumented with
  real monitors: they could not be tested, and `RealDnsCacheTest` lets at most one thread reach the task runner per
  scenario. Same family as the run-3 pitfall "a non-local return out of an inlined `useLines`". Effect: untestable
  classes; possible real blocking.
- **G3 — the DNS tests time out (L26, partly fixed; here `classic` too).** First, `Dns.Request` and every
  `Dns.Record.IpAddress` canonicalise the hostname through the IDNA mapping (`-HostnamesCommon.kt:306-321`, a
  binary search over a large string table per character): with the hostname `a.test` one scenario did not finish in
  120 s, the watchdog's thread dump shows a test thread inside `IdnaMappingTable.findSectionsIndex`
  (`out/logs/idna-timeout/`). With an IPv6 literal (short path, lines 289-304) it still times out: the dumps show
  `classic` in `BaseObjectTracker.get` (`ObjectTracker.kt:616`, a list scan per field access) during `setUp`, and
  `sc`/`jmm` in `LincheckInstrumentation.ensureObjectIsTransformed` → `traverseObjectGraph` on read results (the
  call's graph reaches the task runner's `java.util.logging.Logger`). `RealDnsCacheTest` passes its first scenario
  under all three checkers and is killed in the second. Effect: timeout.
- **G4 — `ConcurrentModificationException` in `SnapshotTracker.restoreValues` (SnapshotTracker.kt:335)** under `sc`
  and `jmm` with the first `StateMachineDnsCallTest`, whose call was built in the constructor from pre-run fixtures
  (`out/logs/pre-run-fixtures/StateMachineDnsCallTest.{sc,jmm}.log`). Not seen again once everything was built in
  the run. Effect: crash.

## Notes
- `StateMachineDnsCallTest` first returned the Boolean results of the respond operations; `classic` rejected
  `respondAAAA(): false ‖ respondA(): true ‖ cancel()` — correct behaviour, because `cancel()` cancels the two
  transport queries one after the other (`-StateMachineDnsCall.kt:148-161`), so it is not atomic with respect to the
  answers. WRONG-TEST; the operations now return nothing and `@Validate callbackContract` checks the `Dns.Callback`
  contract (no overlap, nothing after the terminal event, each record once).
- The DNS tests use test-only hooks the library offers to its own tests: internal constructors reached with
  `@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")` and `@OptIn(OkHttpInternalApi::class)`.
- By reading, without a finding: `RealDnsCache`'s `cancel` removes the query from the in-flight list by CAS and
  schedules its failure, and `onResponse`/`onFailure` deliver to the list they replaced by CAS, so a query gets
  exactly one answer; `StateMachineDnsCall`'s hand-off re-reads the state after each callback
  (`updateStateAndCallCallbacks(lockHeldByThisThread = true)`, lines 325-327), so pending records are not stranded.
  Neither was checked to the end by the tools (G3).
- `tests/OkHttpSupport.kt` has a `ThreadDumpWatchdog`: hunt-run kills a hanging JVM without a thread dump, so the
  DNS tests start a daemon thread (outside the Lincheck run) that prints all stacks after 105 s. That is where the
  G3 diagnosis comes from.
