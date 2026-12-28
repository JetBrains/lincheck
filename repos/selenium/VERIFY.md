# Verification — SeleniumHQ/selenium, selenium-grid 4.55.0

Verifier's re-check of the testing agent's `RESULT.md` / `findings.json`.
Sources read in `sources/` (4.55.0 sources jars); `SessionSlot.java` is identical on `trunk` today (`diff` against
`raw.githubusercontent.com/SeleniumHQ/selenium/trunk/...`). Lincheck sources: `./lincheck-src`, whose line
numbers match the stack traces of the kit's build (`AtomicMethods.kt:217, 457`, `ManagedStrategy.kt:1708, 2138`).
Verifier logs: `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `SessionSlot.execute` throws `NullPointerException` instead of `NoSuchSessionException` when the session stops during a command (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | source lines 70-71, 148-174, 177-183 and the callers in `LocalNode`, `ErrorFilter`, `ErrorCodec`, `HandleSession`, `RetryRequest`; re-ran `classic`: FAIL, same interleaving; new real-thread test without Lincheck: 1000 NPEs in 108,225 rounds (3.8 s); W3C WebDriver quote; upstream searched |
| G1. A byte-array view `VarHandle` crashes every checker (new) | **genuine, new defect** | reduced to one `get` in one thread (`tests/ToolGapByteArrayViewVarHandleMinTest.kt`): `jmm`, `sc`, `classic` all crash with "Unsupported VarHandle type"; cause read in `AtomicMethods.kt` |
| G2. `classic` reports a false hang when a lock holder scans a `HashMap` repeatedly (new) | **genuine**; L32 family (the part the integration fix leaves open), not the mall await-loop heuristic | reduced to `ReentrantLock` + an `IntArray` loop (`tests/ToolGapLockedLoopHangTest.kt`): default FAIL (hang), await-loop analysis off FAIL, `loopBound = 1000` PASS; cause read in `LoopDetector.kt`, `ModelCheckingStrategy.kt`, `ManagedStrategy.kt` |
| G3. `Instant.now()` breaks `sc`/`jmm` replay (known, spotube) | known gap, not re-run | log read: replay errors in `JsonOutput.writeEscaped`, "Non-determinism found"; F1 does not depend on it (classic evidence) |
| G4. `sc`/`jmm` "hang" on `LocalGridModel` (not reduced, maybe L26) | plausible L26, not re-run | thread dump read: thread 0 is running inside Lincheck's monitor bookkeeping (`Injections.lock` → `HashMap.getNode`), thread 1 waits for the read lock; no lock cycle, so no real deadlock is suggested |

## F1. `SessionSlot.execute` throws `NullPointerException` instead of `NoSuchSessionException` when the session stops while a command is forwarded

**Source** (`sources/org/openqa/selenium/grid/node/local/SessionSlot.java`). The running session is
`private volatile @Nullable ActiveSession currentSession;` (line 71; comment at line 70: "volatile ensures memory
visibility across threads when session is set after reservation"). `execute` (lines 177-183) reads it twice:
`if (currentSession == null) throw new NoSuchSessionException("No session currently running: " + req.getUri());`
(178-179) and `return currentSession.execute(req);` (182). `stop(reason, nodeId, nodeUri)` (148-174) checks
`isAvailable()` (149), reads the session data (154-156), stops the session (161), stores `currentSession = null`
(166), clears the counter (167), `release()`s (168) and fires a `SessionClosedEvent` (171-173). Both reads are
volatile; the race is a plain check-then-act: a `stop` whose line 166 falls between lines 178 and 182 makes line 182
dereference null. The agent's explanation is correct.

**Callers.** `LocalNode.executeWebDriverCommand` gets the slot from the session cache (847) and calls
`slot.execute(req)` on the request thread (852). The cache's removal listener `stopTimedOutSession` (259) calls
`slot.stop(closeReason, getId(), externalUri)` (386) when the entry expires (`expireAfterAccess`, 257; cleanup every
30 s, 269-270), when `LocalNode.stop(id)` invalidates it (1165; called after a `DELETE /session` at 853-855 and by the
node's stop-session route), and at shutdown (318, 1170). A command that obtained the slot just before the entry was
removed therefore runs `execute` concurrently with `stop`.

**Effect on Grid clients.** The NPE propagates out of `LocalNode.executeWebDriverCommand` (`callUnchecked` rethrows
runtime exceptions, 871-883). The Node's `ErrorFilter` (installed at `NettyServer.java:125`; `ErrorFilter.java:42-51`)
encodes it with `ErrorCodec`: an NPE matches no entry and becomes `DEFAULT_ERROR`, `"unknown error"`, HTTP 500
(`ErrorCodec.java:59-60`, 175-179), instead of `"invalid session id"`, 404 (line 76). The Router proxies the Node's
response unchanged (`HandleSession.execute`, 223-232); its retry filter retries a 500 only when the body is empty
(`RetryRequest.java:60-62` at tag `selenium-4.55.0`, fetched from GitHub; the selenium-http sources are not in
`sources/`), and the error body is not empty. So the client receives 500 `unknown error` whose message is the JDK's
`Cannot invoke "org.openqa.selenium.grid.node.ActiveSession.execute(...)" because "this.currentSession" is null`, and
the Java binding throws a generic `WebDriverException` instead of `NoSuchSessionException`. Nothing else differs: the
stop completes on its own thread, the session is removed and its event fired, no counter or connection is left behind
(the Router's handler is closed by try-with-resources, `HandleSession.java:226`), and the command would have failed in
either sequential order.

**Contract.** The class has no thread-safety Javadoc, but its own code defines the outcome for a slot without a
session — `NoSuchSessionException("No session currently running: ...")` (178-179) — and the volatile field (70-71)
exists for cross-thread reads. The Node is a W3C WebDriver remote end, and the standard fixes the answer for exactly
this race (https://www.w3.org/TR/webdriver2/, processing model): "If session is no longer in the list of active
sessions, then send an error with error code invalid session id and return."; error table: "invalid session id | 404 |
Occurs if the given session id is not in the list of active sessions, meaning the session either does not exist or
that it's not active." An NPE is not a documented outcome of anything. Upstream treats the same race family as a bug:
PR #18318 ("[grid] Don't fail node status when a session stops mid-read", merged 2026-11-19, in 4.55.0 as
`LocalNode.java:1316`) fixed the `isAvailable()`/`getSession()` check-then-act in `LocalNode.getStatus`.

**Checker artefacts.** None of addendum §B1/§B3 applies: the evidence is an interleaving of two volatile reads and
one volatile write in the library's own code; the fakes are created in the test constructor. The `sc`/`jmm` reports
lack a trace because of the wall clock (G3), so they are not used as evidence.

**Evidence without Lincheck's memory model.**
- `classic` re-run (`HUNT_LOG_DIR=repos/selenium/out/verify-logs bin/hunt-run repos/selenium
  FindingSessionSlotExecuteStopTest classic 120`): FAIL in 19.1 s, `start(): started`; `execute(): NullPointerException`
  ‖ `stop(): stopped`; post `execute(): NoSuchSessionException`. Trace: thread 1 reads `currentSession ➜ FakeSession#1`
  (178), switch; thread 2 runs `stop` through `currentSession = null`, `connectionCounter.set(0)`, `release()` and into
  the `SessionClosedEvent` JSON; switch; thread 1 reads `currentSession ➜ null` and `ActiveSession.execute` throws NPE
  (`out/verify-logs/FindingSessionSlotExecuteStopTest.classic.log`).
- Real threads, no Lincheck (`tests/VerifySessionSlotRealThreadsTest.kt`, new): one thread loops `slot.execute(command)`,
  the other loops `tryReserve` + `apply` + `stop`. FAIL in 4.9 s: `rounds=108225 seconds=3.8 execute: s1=39455623
  NoSuchSessionException=575972 NullPointerException=1000`, first NPE at `SessionSlot.execute(SessionSlot.java:182)`
  (`out/verify-logs/VerifySessionSlotRealThreadsTest.realThreads.log`).

**Upstream.** Not reported. GitHub issue and PR searches (`SessionSlot NullPointerException`, `"SessionSlot.execute"`,
`SessionSlot currentSession`, `"No session currently running"`, `SessionSlot race`, `"ActiveSession.execute"
NullPointerException`) return nothing about it; #16939 made the field volatile without touching `execute`; #18318
fixed the sibling race in `getStatus` only. `SessionSlot.java` on `trunk` is identical to 4.55.0.

**Severity: medium** (corrected from the implied "high"). The client-visible effect is the wrong error for a command
that fails anyway: 500 `unknown error` carrying an internal NPE instead of 404 `invalid session id`, so client code that
recognises an ended session (`NoSuchSessionException`) sees an unexplained server error. No data, session state,
notification or resource is lost, and the window is a few instructions wide.

**Explanation and story.** `explanations/F1.md`: line numbers checked against `sources/`; brief rewritten to name the
client effect and the real-thread evidence; step 5 corrected (in the log, thread 2 is still building the
`SessionClosedEvent` when thread 1 reads null — it fires the event afterwards, new step 7); W3C quote and the
real-thread run added. `stories/F1.json`: the same step change, outcome names the HTTP codes; `--check-story`:
8 steps, 0 problems.

## Tool gaps

### G1 (new defect). A byte-array view `VarHandle` crashes every checker

`MethodHandles.byteArrayViewVarHandle(ShortArray::class.java, BIG_ENDIAN)` returns a
`java.lang.invoke.VarHandleByteArrayAsShorts$ArrayHandle`. Lincheck lists the byte-array and `ByteBuffer` view classes
among the VarHandle classes (`lincheck-src/common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:648-667`,
merged into `varHandleClassNames` at 734-735, tested by `isVarHandle`, 741-744), so the call is intercepted as an
atomic method (`getAtomicAccessInfo`, 217). But `getVarHandleAccessInfo` (375-459) has branches only for array,
static-field and instance-field handles and ends in `else -> error("Unsupported VarHandle type: ...")` (457). The
exception is raised in `ManagedStrategy.processMethodEffectOnStaticSnapshot` (1708, from `beforeMethodCall`, 2138),
which every strategy runs, so `classic` crashes too ("Wow! You've caught a bug in Lincheck").

Reduction: `tests/ToolGapByteArrayViewVarHandleMinTest.kt` — one operation `read()` doing `SHORTS.get(bytes, 0)`,
a single-thread scenario, no writer. `hunt-run-class`: `jmm` FAIL (8.0 s), `sc` FAIL (8.3 s), `classic` FAIL (8.4 s),
all with `IllegalStateException: Unsupported VarHandle type: java.lang.invoke.VarHandleByteArrayAsShorts$ArrayHandle`
at `AtomicMethods.kt:457` (`out/verify-logs/ToolGapByteArrayViewVarHandleMinTest.*.log`). The agent's two-thread test
crashes the same way (`out/logs/ToolGapByteArrayViewVarHandleTest.*.log`), as did the Netty frames
(`VarHandleByteBufferAccess.setShortBE` ← `HeapByteBufUtil.setShort` ← `CloseWebSocketFrame.<init>`,
`out/logs/netty-varhandle-crash/`).

Not in `data/lincheck-issues.json`: L18 is a value-type mismatch through `Unsafe` (`ClassCastException`), and
`GUIDE.md` §5 lists "`byte[]` accessed as wider types" as unmodelled, but not as a crash of every checker on a single
read. Not reported upstream (JetBrains/lincheck issue search: "Unsupported VarHandle type", `byteArrayViewVarHandle`,
`VarHandleByteArrayAs`: nothing). Consequence: any code that reaches Netty 4.2 heap buffers cannot run under Lincheck
unless `-Dio.netty.varHandle.enabled=false` (or the property set before Netty loads) switches Netty to its other path.

### G2 (genuine; L32 family). `classic` reports a hang when a lock holder runs several loops of 10+ iterations

What Lincheck does wrong (`lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/`):
1. `BoundedLoopDetector.computeLoopDecision` (`LoopDetector.kt:259-269`) returns `SWITCH_THREAD` at every 10th
   iteration of *any* loop (`loopIterationsBeforeThreadSwitch = 10`), so each bounded scan of the lock holder of 10 or
   more iterations hands the CPU to the waiting thread ("switch (reason: active lock detected)").
2. The classic strategy lets every `park` end at once as a spurious wake-up (`ModelCheckingStrategy.kt:73`,
   `allowSpuriousWakeUps = true`; `isParked`, 753-758), so the waiter's `AbstractQueuedSynchronizer.acquire` loop
   (`AbstractQueuedSynchronizer.java:656`) keeps iterating — 10 iterations per burst, until its own switch.
3. The waiter's iteration count survives the switches. At 51 the detector answers `STUCK`; the waiter is not "running
   alone" (the holder can run), so `unlessRunningAlone` (`ManagedStrategy.kt:2524-2528`, the integration fix of L32)
   does not lift the bound, and the run fails with "The execution has hung … All unfinished threads are in livelock",
   although the holder progresses between the bursts and finishes after a bounded number of steps.

Reduction: `tests/ToolGapLockedLoopHangTest.kt` — no `HashMap`, no fair lock: `update()` holds a `ReentrantLock` while
it sums a 16-slot `IntArray` eight times; two threads run it, the post part reads the counter.
- `classic` (defaults): FAIL in 8.9 s, "The execution has hung"; the trace shows the holder switched out at iteration
  10 of each scan and the waiter's acquire loop at iterations 10, 20, …, 50, 51 while the holder is in its 6th scan.
- `classicNoAwait` (`awaitLoopsAnalysisEnabled = false`): FAIL in 10.8 s, the same hang — the await-loop analysis of the
  mall gap is not involved.
- `classicSwitch100` (`loopIterationsBeforeThreadSwitch = 100`): FAIL in 6.6 s, earlier and with no holder loop at
  all: the holder takes the lock, the exploration switches, and the waiter's spurious-wake-up loop runs 50 iterations
  in one burst. This confirms point 2/3 (the waiter's loop is what is counted) and shows that a switch threshold
  above the loop bound makes every contended `ReentrantLock` "hang". (The agent raised both settings for
  `LocalGridModelTest`, which avoids this.)
- `classicBound1000` (`loopBound = 1000`): PASS, 1000 invocations, 18.6 s.

Comparison with mall's `tests/ToolGapAwaitLoopTest.kt`: a different mechanism and the opposite effect. Mall's gap is the
static await-loop analysis (`LoopDetector.kt:196-199`, `onAwaitLoopPath`, every pass of a misclassified scan) and makes
`classic` *miss* interleavings; G2 is the dynamic every-10-iterations rule plus the cumulative loop bound, and makes
`classic` report a *false hang*. Both start from a bounded scanning loop being treated as a spin loop, which is the only
sense in which `GUIDE-RUN3.md` §6 ("the same heuristic as the mall item above") is right. Catalogue: L32 ("A finite
loop of more than 50 iterations is reported as a hang"); `GUIDE-RUN3.md` §1 lists L32 fixed only for "a long loop that
runs alone", and G2 is the case outside that fix (a waiting loop whose count accumulates while the other thread makes
progress), so it is the open remainder of L32, not a regression. The agent's original reproducer
(`tests/ToolGapLockedHashScanHangTest.kt`, fair `ReentrantReadWriteLock` + `HashSet` scans) shows the same trace shape
(`out/logs/ToolGapLockedHashScanHangTest.classic.log`); not re-run. Not reported upstream.

## Runs

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/selenium` (adds `VerifySessionSlotRealThreadsTest.kt`, `ToolGapByteArrayViewVarHandleMinTest.kt`, `ToolGapLockedLoopHangTest.kt`) | 11 files compiled |
| 2 | `hunt-run FindingSessionSlotExecuteStopTest classic 120` | FAIL, 19.1 s |
| 3 | `hunt-run VerifySessionSlotRealThreadsTest realThreads 150` | FAIL, 4.9 s (1000 NPEs in 108,225 rounds) |
| 4 | `hunt-run-class ToolGapByteArrayViewVarHandleMinTest 120` | jmm FAIL 8.0 s, sc FAIL 8.3 s, classic FAIL 8.4 s (crash) |
| 5 | `hunt-run ToolGapLockedLoopHangTest classic 120` | FAIL (hang), 8.9 s |
| 6 | `hunt-run ToolGapLockedLoopHangTest classicNoAwait 120` | FAIL (hang), 10.8 s |
| 7 | `hunt-run ToolGapLockedLoopHangTest classicSwitch100 120` | FAIL (hang), 6.6 s |
| 8 | `hunt-run ToolGapLockedLoopHangTest classicBound1000 120` | PASS, 1000 invocations, 18.6 s |

All with `HUNT_LOG_DIR=repos/selenium/out/verify-logs`. No jcstress or herd run (an interleaving bug). The header
comment of `ToolGapLockedLoopHangTest.kt` was updated with the observed results after run 8 (comment only; the
compiled classes are unchanged in behaviour).

## Notes for the lead

- `GUIDE-RUN3.md` §6, selenium item: the G2 false hang is not "the same heuristic as the mall item" — it does not depend
  on the await-loop analysis (run 6). Suggested wording: "a waiter's `AbstractQueuedSynchronizer` loop (every `park`
  wakes spuriously under `classic`) is counted against `loopBound` across switches; a lock holder with six or more
  loops of 10+ iterations makes it cross 50. Raise `loopBound` (not only `loopIterationsBeforeThreadSwitch`, which must
  stay below it)."
- The agent's code-reading suspicions (`LocalNewSessionQueue` timeout, `HandleSession` cleanup, `LocalNode.getSession`
  double read, `OneShotNode` plain fields) were not candidates and were not tested; `LocalNode.getSession` reading
  `slot.getSession()` twice (818, 822) is the same family as F1 and would give an NPE at line 822 in the same window.
