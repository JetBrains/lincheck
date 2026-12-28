# Verification of the v2rayng tool gaps (step 4a)

The testing agent reported no candidate, so only the two entries of `tool_gaps` were re-checked.

| Tool gap | Verdict | What was re-checked |
|---|---|---|
| G1. A kotlinx.coroutines `launch` diverges on its first replay under `sc`/`jmm` | genuine; L19, the part its fix (the experimental change/the experimental change) does not cover; also the §6 coroutines pitfall, whose wording is too narrow | new reduction `tests/ToolGapCoroutineHandoffTest.kt`, run under `sc`: stdlib `createCoroutine` passes on one thread and across threads, kotlinx `launch` diverges on one thread and across threads; read the L19 fix's regression test and the instrumentation rules |
| L1. `withTimeoutOrNull` starts `DefaultExecutor`, which never ends | genuine limitation; the §6 pitfall; no catalogue id | the agent's `run1-timeout10s` logs (not re-run); `DefaultExecutor.kt:97-111` |

## G1. A kotlinx.coroutines `launch` diverges on its first replay under `sc`/`jmm`

**Verdict: genuine Lincheck defect. It is L19 ("`suspend` operations and `startCoroutine` under the experimental
strategy"), in the part that the L19 fix does not cover; not a regression of what the fix covers, and not new.
It is also the §6 pitfall "Coroutines launched from plain code", which was written from this repository's report;
the thread hand-off in its wording is not needed.**

What the agent showed: `launchCancelJoin` (a `launch` on a queue dispatcher, run by an "IO" thread while another thread
cancels and joins the parent) fails under `sc` with
`Expected to replay event with label [1, 48] Read^req(CombinedContext@26::element) but got Read^req(CombinedContext@110::element)`
in `kotlin.coroutines.CombinedContext.get` ← `kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:91)`,
then `Check failed` and "Concurrent test has hung"; `classic` passes.

Reduction (`tests/ToolGapCoroutineHandoffTest.kt`, `sc`, log `out/verify-logs/ToolGapCoroutineHandoffTest.sc.log`).
Each program has a second thread whose volatile write races with the coroutine's write, so the checker must replay;
every program is primed once in the same instrumentation install (`explorePrimed`), and every exploration reports
`#Restarted = 0`, so the restart on lazy instrumentation plays no part (the agent's claim holds).

| Program | Coroutine | Created / run by | `sc` |
|---|---|---|---|
| `stdlibSameThread` | `kotlin.coroutines.createCoroutine` + `resume`, context of two elements | one forked thread | PASS, exhausted, `{1, 2}` |
| `stdlibHandoff` | the same | main thread / forked thread | PASS, exhausted, `{1, 2}` |
| `launchSameThread` | kotlinx `launch` on `QueueDispatcher` | one forked thread | FAIL: `Expected to replay event with label [1, 240] Read^req(CombinedContext@30::element) but got Read^req(CombinedContext@69::element)` at `DispatchedTask.kt:91`, `Check failed`, "Concurrent test has hung" |
| `launchHandoff` | the same | main thread / forked thread | FAIL: the same at `[1, 48]` (`CombinedContext@26` vs `@69`) |

What this shows:
- The hand-off to another thread is not the trigger: the `launch` launched and run by the same thread diverges the same way.
- The stdlib coroutine machinery is not the trigger either: `createCoroutine` with a combined context passes with
  and without a hand-off.
  That is the shape of the L19 fix's own regression test
  (`lincheck-src/lincheck/src/jvm/test/org/jetbrains/lincheck_test/strategy/eventstructure/CoroutineObjectsReplayTest.kt`,
  `createCoroutineInsideExecution`), so what the fix covers still works in this kit.
- What fails is the dispatched start of kotlinx.coroutines: `launch` → `startCoroutineCancellable`
  (`kotlinx-coroutines-1.11.0/commonMain/intrinsics/Cancellable.kt:23-26`) →
  `createCoroutineUnintercepted(receiver, completion).intercepted()`.
  Both calls go to `kotlin.coroutines.intrinsics.IntrinsicsKt`, which Lincheck runs inside an ignored section
  (`lincheck-src/jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationUtils.kt:625-628`,
  `transformers/MethodCallTransformer.kt:59-63`), so the coroutine object and the `DispatchedContinuation` that
  `CoroutineDispatcher.interceptContinuation` (`commonMain/CoroutineDispatcher.kt:281`) creates inside `intercepted()`
  are allocated, and their fields written, out of the checker's view.
  The replay diverges at the first read of the coroutine's context in `DispatchedTask.run` (`DispatchedTask.kt:91`,
  `context[Job]`), where the recorded `CombinedContext` is met as a new object.
  This is L19's mechanism (objects of the coroutine machinery created outside the checker's view change identity on
  replay), reached through kotlinx's `startCoroutine` instead of the stdlib's.
- Hypothesis, consistent with the code and the log but not traced: the experimental change gives such objects a stable number by the
  position where a thread first meets them, but the values of their fields come from the allocation label of that
  number, which caches each field's initial value for all later executions
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventLabel.kt:244-246, 271-276`;
  `EventStructureObjectTracker.kt:132-142`).
  A replayed read of `DispatchedContinuation.continuation` would then return the previous execution's continuation,
  whose context is the previous execution's `CombinedContext`, unknown to the replay, hence the fresh number (`@69`,
  `@110`).
  In the stdlib programs the coroutine first reaches tracked code through an instrumented write (the constructor of
  `SafeContinuation`), not through fields written in the ignored section, which would explain why they pass.
  A stdlib-only check (`startCoroutine` with a `ContinuationInterceptor` that returns a queueing wrapper, the same path
  without kotlinx) was written but not run: the compile failed and the repository's budget was spent (see Runs).
- Why it ends as "Concurrent test has hung": after the replay error, the dispatching thread dies with an
  `IllegalStateException` in `onThreadFinish` ("Expected to replay … but got ThreadFinish"), and the main thread waits
  in `join` until the invocation timeout. No result of the library comes out of it.

Classification against GUIDE-RUN3 §1: the fix pull request of L19 (the experimental change, "fixed by the experimental change; tests") was checked on the
integration build with `coroutines/ChannelRendezvousTest` only (`the experimental run`), and its tests cover
the runner's continuations and `createCoroutine`.
A `launch` through a `CoroutineDispatcher` was never covered, so this is an open remainder of L19, not a regression.
For §6: "Coroutines launched from plain code and run on another thread" should read "A kotlinx.coroutines `launch` (or
any start through a `CoroutineDispatcher`) inside the checked code, on any thread"; plain `createCoroutine`/`resume`
is fine. `classic` handles both (the agent's `ToolGapCoroutineLaunchReplayTest.classic.log`, 200 invocations).

## L1. `withTimeoutOrNull` with a finite timeout starts `DefaultExecutor`, which never ends

**Verdict: genuine limitation; the §6 pitfall "A finite `withTimeoutOrNull` starts kotlinx.coroutines'
`DefaultExecutor` thread, which hangs all checkers". No catalogue id. Confirmed from the logs, not re-run.**

- Logs: `out/logs/RootServiceLifecycleTest.{classic,sc,jmm}.run1-timeout10s.log`.
  `classic`: "Concurrent test has hung", the thread in `INSTANCE.setEventLoop(DefaultExecutor#1)` and
  `loop(5001 iterations) at DefaultExecutor.kt:103`, "All unfinished threads are in livelock".
  `sc`/`jmm`: "Concurrent test has hung" for each program, then TIMEOUT at 120 s.
- Source: `DefaultExecutor.run` (`kotlinx-coroutines-1.11.0/jvmMain/DefaultExecutor.kt:97-111`) leaves its loop only
  when `tillShutdown = shutdownNanos - now` reaches 0, with `now = nanoTime()` (:108), which is `System.nanoTime()`
  (`jvmMain/AbstractTimeSource.kt:35-36`).
  Lincheck returns the constant 1337 for it
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/nativecalls/DeterministicTimeMethodDescriptor.kt:15-22`),
  so the keep-alive never expires and the global executor thread outlives the invocation.
- The same logs show `Failed to retransform classes in batch of size 2|3, retrying one by one: java.lang.VerifyError`
  at `EventLoopImplBase.scheduleInvokeOnTimeout`: by §6 the passes of those runs would not count, but they have none,
  and the hang is explained by the loop above.
- The agent's workaround (`teardownTimeoutMs = Long.MAX_VALUE`, which schedules no timer) is right, and the bounded
  wait it removes cannot be reached under the checkers anyway (the clock does not advance).

## Runs

4 of the 4 `hunt-*` calls; logs in `out/verify-logs/`.

| Call | Result |
|---|---|
| `hunt-compile repos/v2rayng repos/v2rayng/tests/ToolGapCoroutineHandoffTest.kt` | compiled |
| `hunt-run repos/v2rayng ToolGapCoroutineHandoffTest sc 120` | FAIL: `stdlibSameThread`, `stdlibHandoff` PASS; `launchSameThread`, `launchHandoff` FAIL (replay divergence) (71 s) |
| `hunt-compile` of the same file with the stdlib interceptor variant added | compile error (the head of the message was cut off) |
| `hunt-compile`, the same command started again by mistake | compile error; a wasted call |

The test file was put back to the version that was compiled and run; its class files and line numbers match the log.
