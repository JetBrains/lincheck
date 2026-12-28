# okhttp — verification (run 3)

Library: `com.squareup.okhttp3:okhttp-jvm:5.5.1` (tag `parent-5.5.1`, commit `be5151ac`), JDK 17.
The verifier's runs write to `out/verify-logs/` (`out/verify-logs/noverify/` for the run without bytecode verification);
the agent's logs in `out/logs/` are untouched. New tests: `tests/FindingDispatcherIdleSingleThreadTest.kt`,
`tests/ToolGapBatchRetransformTest.kt`, `tests/ToolGapWithLockReturnTest.kt`. Corrected: `explanations/F1.md`,
`stories/F1.json` (rewritten for the single-thread reproduction), `explanations/F2.md` (small fixes).
Both story checks pass (`publish/build_findings_report.py --check-story`: F1 9 steps, F2 9 steps, 0 problems).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `Dispatcher` idle callback runs while a waiting call takes the slot (BUG-SC) | **REAL-BUG**, re-classified **BUG-SINGLE-THREAD**, medium | Source and the 5.1.0 / 5.2.0 / `main` versions; PR #9110. New single-thread test with two GET calls run through `AsyncCall.run`: FAIL on a plain JVM without Lincheck (`[1, 0]` for `maxRequests = 1` and for `maxRequestsPerHost = 1`) and FAIL under `classic`. Upstream searched. Corrected the agent's claim about OkHttp's own test. |
| F2 two concurrent `RealCall.cancel()` deliver two `EventListener.canceled` (BUG-SC) | **REAL-BUG** (BUG-SC), medium | Source lines 124, 168-180; contract `EventListener.kt:432`; `classic` re-run FAIL with the same interleaving. Upstream searched. |
| G1 false pass when the object under test references an `OkHttpClient` (TOOL-GAP, "cf. L16") | **Genuine Lincheck defect, new** (not L16) | Reduced to `ToolGapBatchRetransformTest` (8 probes) and explained from Lincheck's sources: classes of a retransformation batch that fails verification stay uninstrumented. The field order alone decides (P4 missed vs P5 found); with verification off all 8 probes find the race. |
| G2 `VerifyError` on `TaskRunner` / `TaskQueue` / `RealConnectionPool` (TOOL-GAP) | **Genuine Lincheck defect, new** (same family as magisk's G1; L17 has the same effect) | `-Xlog:exceptions=info` names the methods (`TaskRunner.activeQueues`, `TaskQueue.schedule`, `RealConnectionPool.closeConnections`). Reduced to a 6-line class: a non-local `return` out of `Lockable.withLock` after a method call. |
| G3 DNS tests time out (TOOL-GAP, L26) | not re-run (catalogued as L26) | Logs read: the runs also had failed retransformation batches (G1), so the "scenario 1 passes" of `RealDnsCacheTest` is not evidence. |
| G4 `ConcurrentModificationException` in `SnapshotTracker.restoreValues` (TOOL-GAP) | likely genuine, **not reduced** (budget) | Log and Lincheck source read; the crash is inside Lincheck's own iteration. The run started with a failed retransformation batch (G1). |

## F1. `Dispatcher` runs the idle callback while a call is running (since 5.2.0)

**Source** (`sources/commonJvmAndroid/okhttp3/Dispatcher.kt`). `AsyncCall.run` ends with
`client.dispatcher.finished(this)` (`RealCall.kt:605`) → `promoteAndExecute(finishedAsyncCall = call)` (275-277).
In one `synchronized` block (185-241) it removes the finished call (190-193), computes `becameIdle` from the running
deques as they are *then* (206-209) and picks `idleCallback` (210), and only afterwards promotes the ready calls into
`runningAsyncCalls` (222-235). Outside the lock it submits them (259) and runs the chosen callback (267). When the last
running call finishes while a call waits, `becameIdle` is true and the callback runs although the promotion filled the
slot again. The agent's explanation is right; the lines check out.
Regression: in 5.1.0 (`upstream-dl/Dispatcher.kt.5.1.0`) `finished` removed the call, then `promoteAndExecute()`
returned `runningCallsCount() > 0` computed after the promotion, and the callback ran only if that was false.
PR #9110 "Use a single synchronized block in Dispatcher" (merged 2025-10-06, commit `e3e99609`, in
`parent-5.1.0...parent-5.2.0`) moved the decision; `Dispatcher.kt` of `parent-5.2.0` already has `becameIdle`, and
`main` is identical to 5.5.1 (fetched, `diff` empty). The PR's description even says it "should fix some corner-cases
around unnecessary calls to idleCallback".

**Trigger.** With the default limits (64, 5 per host) no call can wait while only one runs, so it needs
`maxRequests = 1`, or `maxRequestsPerHost = 1` with calls to one host. Both shown.

**Contract.** "A callback to be invoked each time the dispatcher becomes idle (when the number of running calls returns
to zero)." (`Dispatcher.kt:82-84`). The feature's request (#2600, "Make Dispatcher easier to hook up to Espresso")
pairs it with `runningCallsCount() == 0` as the idle test. In the failing run the number of running calls goes from 1
to 1; it is zero only inside the lock, which no caller can observe. Nothing in the KDoc allows a callback while calls run.

**Evidence without Lincheck's memory model.** `FindingDispatcherIdleSingleThreadTest.plain` — one thread, no
Lincheck: a `Dispatcher` with a recording executor, an application interceptor that answers 200, two GET requests
(`Request.Builder().url(...).get()`), and the test thread runs each submitted `AsyncCall` (the real `AsyncCall.run`
path). The idle callback records `runningCallsCount()`:

```
RUN [maxRequests=1, GET a.test + GET b.test] after 2 enqueues: running=1 queued=1 submitted=1 | after call 1 ran: idleCallbacks(running seen)=[1] running=1 queued=0 submitted=1 | after call 2 ran: idleCallbacks(running seen)=[1, 0] running=0 failures=[]
RUN [maxRequestsPerHost=1, GET a.test + GET a.test] ... after call 1 ran: idleCallbacks(running seen)=[1] running=1 ... after call 2 ran: idleCallbacks(running seen)=[1, 0] running=0 failures=[]
```

Expected `[0]`. `classic` (the same single-thread block under `Lincheck.runConcurrentTest(10)`) fails the same check;
its trace shows `runningAsyncCalls.remove(AsyncCall#1)` at line 192, `runningAsyncCalls.isEmpty(): true` at 208,
`runningAsyncCalls.add(AsyncCall#2)` at 234, `Effects(..., Lambda#1)` at 237, then `idleCallback.run()` at 267 with
`runningCallsCount(): 1`. No checker artefact can be involved: the plain run has no Lincheck at all.
The agent's two-thread `FindingDispatcherIdleCallbackTest` (FAIL under all three checkers) is consistent but
unnecessary. Class: **BUG-SINGLE-THREAD** (the agent wrote BUG-SC).

**Upstream.** Not found: issue and PR searches on `lysine-dev/okhttp` (`idleCallback`, `idle callback`, `becameIdle`,
`Dispatcher idle`, `maxRequests idle`, and Dispatcher issues since 2025-10) return only #6204, #3310, #2600/#2601
(the feature, 2016) and #9110 itself. **Correction:** the agent wrote that OkHttp's `idleCallbackInvokedWhenIdle`
"uses the default `maxRequests = 64`"; its `setUp` sets `maxRequests = 20`, `maxRequestsPerHost = 10`
(`DispatcherTest.kt:64-65` on `main`), so its second call never waits — same conclusion, wrong number.

**Severity: medium.** A status notification is wrong: the idle callback fires while a call runs (spurious, not lost;
the callback after the last call still comes). Hooks that shut down or report "network idle" act too early.

## F2. Two concurrent `RealCall.cancel()` calls deliver two `EventListener.canceled` events

**Source** (`sources/commonJvmAndroid/okhttp3/internal/connection/RealCall.kt`). `@Volatile private var canceled`
(124). `cancel()` (168-178): `if (canceled) return` (169), `canceled = true` (171), `exchange?.cancel()` (172), plans
(173-175), `eventListener.canceled(this)` (177). A volatile read then a volatile write: not a test-and-set. Lines and
order confirmed; `main` has the same body (fetched).

**Contract.** `EventListener.kt:432`: "This is invoked at most once, even if [Call.cancel] is invoked multiple times."
Same KDoc, line 423: "cancels may occur concurrently with other events". `RealCall.kt:164`: "This method is safe to be
called concurrently, but provides limited guarantees" (the limits listed are about connections). The "best-effort" of
line 427 is about the call proceeding after a cancel, not about the event count. OkHttp cancels from other threads
itself: the call-timeout watchdog (`RealCall.kt:81-82`) and `Dispatcher.cancelAll()` (149-159).

**Checker artefacts.** None: plain interleaving under `classic`; the client, request and call are created inside the
run (`setUp` in the initial part); no B1/B3 shape. `RealCall` was instrumented in this run (switch points at 169, 171,
177), unlike in the agent's first version (G1).

**Evidence.** `classic` re-run: FAIL, `isCanceled(): true`, `canceledEvents(): 2`. Trace
(`out/verify-logs/FindingRealCallCancelTwiceTest.classic.log`): T2 reads `canceled ➜ false` at 169, switch; T1 reads
`false` at 169, writes `true` at 171, `eventListener.canceled` at 177 (`count.incrementAndGet(): 1`); T2 writes `true`
at 171 and calls `canceled` at 177 (`incrementAndGet(): 2`).

**Upstream.** Not found (issues/PRs: `canceled twice`, `cancel concurrently`, `EventListener canceled`,
`canceled event`, `cancel race`, `canceled at most once`; #9372/#9563 concern a test relay, #5790 added the event).

**Severity: medium.** `EventListener` is a "Listener for metrics events" (`EventListener.kt:25`): a cancellation is
counted twice (statistics off). The duplicate `exchange.cancel()` / `plan.cancel()` are idempotent here.

## Tool gaps

### G1. Classes of a failed retransformation batch stay uninstrumented — genuine, new

**What Lincheck does wrong** (kit sources `lincheck-src/`, line numbers match the stack traces in the logs). Under the
LAZY strategy, `ensureObjectIsTransformed(testInstance)` collects the classes reachable from the test instance
(breadth-first) and calls `retransformClasses` (`LincheckInstrumentation.kt:464-485`) in batches. The transformer
instruments a class only if its lazy request is still pending: `pendingLazilyTransformedClasses.remove(name)`
(`LincheckClassFileTransformer.kt:120-128`), and records it in `instrumentedClasses` (line 144) before the JVM has
accepted the bytes. The JVM calls the transformer class by class and stops at the first class that fails verification
(here G2); the whole batch is rolled back. The fallback retries each class alone (`retransformClass`, 488-497), but the
requests of every class up to the failing one were consumed by the failed batch, so the transformer returns `null` for
them: they stay **uninstrumented**, while `instrumentedClasses` says they are done, so they are never retried in that
run. Their field accesses are invisible: no switch points, "exploration exhausted" after a few invocations.

**Smallest reproducer** (`tests/ToolGapBatchRetransformTest.kt`): `cancel ‖ cancel` on a 6-line check-then-act class
`Flag` (the shape of `RealCall.cancel`), under `classic`, in eight test classes that differ only in their fields:

| Probe | Test-class fields (in order) | classic | verification off |
|---|---|---|---|
| P0 | `Flag(null)` | FAIL (race found) | FAIL |
| P1 | `Flag(null)`, `VeSyncReturn()` | FAIL | FAIL |
| P2 | `VeSyncReturn()`, `Flag(null)` | FAIL | FAIL |
| P3 | `Flag(null)`, `VeSyncNoReturn()` | FAIL | FAIL |
| P4 | `Flag(null)`, `TaskRunner(RecordingBackend())` (built in the constructor) | **PASS, 6 invocations, exhausted** | FAIL |
| P5 | `TaskRunner(RecordingBackend())`, `Flag(null)` | FAIL | FAIL |
| P6 | `Flag(PreRun.plain)` (object built before the run) | FAIL | FAIL |
| P7 | `Flag(PreRun.client)` (`OkHttpClient` built before the run; the agent's case G) | **PASS, 6 invocations, exhausted** | FAIL |

P4 and P5 differ only in field order: when `Flag` precedes `TaskRunner` (the class that fails verification) in the
batch, it stays uninstrumented; when it follows, it is retried and instrumented. Logs:
`out/verify-logs/ToolGapBatchRetransformTest.classic.log` (P4, P5: "Failed to retransform classes in batch of size 56",
no class named in the retry, because the failing class's own request was consumed too; P7: batch of 121, then
`RealConnectionPool` and `TaskQueue` fail again alone) and `out/verify-logs/noverify/ToolGapBatchRetransformTest.classic.log`
(`-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote`: no retransformation fails, all eight find the race).

**Catalogue.** Not L16: creation before the run is irrelevant (P4 builds the `TaskRunner` in the constructor, P6
references a pre-run object and is fine). New defect, triggered by any class that fails verification (G2 here, magisk's
`useLines` VerifyError too). Effect: silent false passes for every class that precedes the failing one in its batch.

**Consequence for this repository.** Every log of the agent's has a failed batch (the agent's G2 note). The two findings
are not affected (F1 needs no instrumentation; F2's race was found, so `RealCall` was instrumented), but passes are not
evidence: `RealDnsCacheTest` "scenario 1 passes" (batch of 5 failed) and the `StateMachineDnsCallTest` runs may have run
partly uninstrumented.

### G2. `VerifyError` for a non-local `return` out of `Lockable.withLock` — genuine, new (magisk G1 family)

**Which methods** (`HUNT_JVM_ARGS="-Xlog:exceptions=info"`, `out/verify-logs/ToolGapWithLockReturnTest.sc.log`):
`RealConnectionPool.closeConnections(J)J @3679: aload`, `TaskQueue.schedule(Task;J)V @2851: aload`,
`TaskRunner.activeQueues() @565: aload_3`, each "Bad local variable type … Type top (current frame, locals[3]) is not
assignable to reference type". In the source each has a non-local `return` out of `withLock { }` after a call:
`TaskRunner.kt:268-270` (`this.withLock { return busyQueues + readyQueues }`), `TaskQueue.kt:64-68`,
`RealConnectionPool.kt:255-257`. `withLock` is `inline … = synchronized(this, action)` (`Lockable.kt:66-69`).
The original classes load and run (okhttp works); only Lincheck's retransformed bytes fail.

**Smallest reproducer** (`tests/ToolGapWithLockReturnTest.kt`, `scRefined`,
`out/verify-logs/ToolGapWithLockReturnTest.scRefined.log`):

```kotlin
class RwWithLockReturnCall : Lockable {
    private var n = 0
    fun helper(): Int = n
    fun f(): Int {
        withLock { return helper() }
    }
}
```

fails (`RwWithLockReturnCall.f()I @402: aload_3`), as do R1 (`withLock { return list + list }`, the shape of
`activeQueues`) and R4 (`withLock { if (helper() > 0) return 1; n++ }`). These verify: R2 (the same with Kotlin's
`synchronized` directly), R5 (`withLock { list + list }` without the non-local return), R6 (a non-local return through a
one-level inline try/finally), R7 (through a plain inline function), V1-V5 (no call in the block, only
`ArrayList.size()`, or no non-local return). In the failing method (R3) the catch-all handler of the monitor (bci 378,
covering [93, 351] and itself) has the recorded frame `full_frame(@378, {this, Lockable, int}, {Throwable})`: local 3,
the monitor object that its `monitorexit` path loads at bci 402, is gone. Which Lincheck transformer causes it was not
bisected.

**Catalogue.** Not in `data/lincheck-issues.json`: L17 has the same effect ("`VerifyError`; the calling class stays
uninstrumented") but another trigger and is fixed. Same family as magisk's G1 (non-local return out of an inlined
`useLines`→`use` try/finally, "Bad local variable type … Type top"), probably the same defect: a non-local return through
an inline function that wraps a try/finally or monitor. Effect: the class runs uninstrumented (its races are invisible,
its monitors are real), and through G1 it also disables the classes before it in the batch.

### G3. DNS tests time out — not re-run

Presented as L26 (catalogued, partly fixed); not reduced. The watchdog dumps the agent captured show Lincheck internals
(`BaseObjectTracker.get`, `traverseObjectGraph`), i.e. checker cost, not a library hang. These runs also start with
failed retransformation batches (G1).

### G4. `ConcurrentModificationException` in `SnapshotTracker.restoreValues` — likely genuine, not reduced

`out/logs/pre-run-fixtures/StateMachineDnsCallTest.sc.log`: thrown by `ArrayList$Itr.next` in
`SnapshotTracker.restoreValues` (Lincheck's own node lists, `SnapshotTracker.kt:132` and an inlined frame "335"), from
`ManagedStrategy.restoreMemorySnapshot` between invocations. The test's task runner uses `RecordingBackend` (no foreign
threads), so the list is modified by Lincheck itself. The run started with "Failed to retransform classes in batch of
size 74" (G1), so it may be a consequence of G1/G2. Not reduced: a reproducer needs a compile and a run, beyond the
budget left.

## Runs

| # | Command (from `.`, `HUNT_LOG_DIR=repos/okhttp/out/verify-logs`) | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile repos/okhttp` | compiled 9 files | — |
| 2 | `hunt-run … FindingDispatcherIdleSingleThreadTest plain 120` | FAIL (`[1, 0]`, `[1, 0]`), 1.4 s | `verify-logs/FindingDispatcherIdleSingleThreadTest.plain.log` |
| 3 | `hunt-run … FindingDispatcherIdleSingleThreadTest classic 120` | FAIL, 74 s | `verify-logs/FindingDispatcherIdleSingleThreadTest.classic.log` (trimmed from 15 MB) |
| 4 | `hunt-run … FindingRealCallCancelTwiceTest classic 120` | FAIL (`canceledEvents(): 2`), 32 s | `verify-logs/FindingRealCallCancelTwiceTest.classic.log` (setUp trace trimmed from 2 MB) |
| 5 | `hunt-run … ToolGapBatchRetransformTest classic 300` | P4, P7 missed; others found | `verify-logs/ToolGapBatchRetransformTest.classic.log` |
| 6 | `HUNT_JVM_ARGS=-Xlog:exceptions=info hunt-run … ToolGapWithLockReturnTest sc 120` | PASS; 3 VerifyErrors (okhttp), none for V1-V5 | `verify-logs/ToolGapWithLockReturnTest.sc.log` |
| 7 | `hunt-compile repos/okhttp` (R1-R7 added) | compiled 9 files | — |
| 8 | `HUNT_JVM_ARGS=-Xlog:exceptions=info hunt-run … ToolGapWithLockReturnTest scRefined 120` | PASS; VerifyErrors for R1, R3, R4 | `verify-logs/ToolGapWithLockReturnTest.scRefined.log` |
| 9 | `HUNT_JVM_ARGS="-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote" hunt-run … ToolGapBatchRetransformTest classic 300` (log dir `…/noverify`) | all 8 probes find the race | `verify-logs/noverify/ToolGapBatchRetransformTest.classic.log` |

9 `hunt-*` calls, no jcstress (no store-buffering candidate), no herd. The two trimmed logs keep the failure, the
interleaving and the part of the trace that matters, with a `[VERIFIER: …]` marker where lines were cut. After run 7
only comment lines of the two `ToolGap*` tests changed (same line counts), so `out/classes` still matches them.
Upstream reads were GET only (`gh api -X GET`, `raw.githubusercontent.com`); no `upstream/` clone was made.
