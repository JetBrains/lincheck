# dataease — verification (run 3)

Code: `github:dataease/dataease@22b2fe0ea91ca630e1190fee6652dd68805ce501` (head of `dev-v3`, the default branch, on
2026-12-12), JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`) as the agent used.
The verifier's runs write to `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.
New test: `tests/VerifyExportQueuedCancelTest.kt`. Corrected: `explanations/F1.md` (rewritten for the single-thread
classification and the real-pool run), `stories/F1.json` (caption, outcome, one line number).
Story check: `publish/build_findings_report.py --check-story repos/dataease/stories/F1.json` → 8 steps, 0 problems.
`upstream/` (the caller files fetched with `curl` at the pinned commit) was deleted afterwards.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ExportTaskExecutionService`: a queued export task cancelled with `cancel()` is never drained (BUG-SC) | **REAL-BUG**, re-classified **BUG-SINGLE-THREAD**, medium | `java-src/` copies `diff`-identical to upstream at 22b2fe0. Source lines and JDK 21 `FutureTask` lines re-read. Contract lines 20-21, 107, 141. New plain test: one thread with `ManualPool`, and the service's own `init()` `ThreadPoolExecutor` with one real worker: both FAIL (handle 2 never drained, `activeCount()` = 1 for good). The same sequence under `classic`: FAIL. The agent's two-thread `classic` re-run: FAIL (same race outcome). Stubs, callers, upstream history, releases and issues checked. |

No tool gaps were reported; none met. `AiAdmissionLocalTest` (NO-FINDING) was not a candidate and was not re-run.
Budget: 4 `hunt-*` calls (1 compile, 3 runs), no jcstress, no herd (no relaxed-memory claim).

## F1. A queued export task cancelled with `cancel()` is never drained: its handle stays registered for good

**Source** (`java-src/io/dataease/exportCenter/manage/ExportTaskExecutionService.java`, identical to upstream).
`submit()` registers a `QUEUED` handle (52-53), gives the pool a wrapper (56-73) and then stores the `Future` (74).
The wrapper's `finally` sets `handle.exited = true` (69-72), also on the path where `tryStart()` (150-156) finds the
task cancelled (58-61). `ExportTaskHandle.cancel()` of a `QUEUED` handle sets `CANCELLED` and, when `future` is set,
calls `future.cancel(false)` (159-165). In JDK 21 `FutureTask.cancel` CASes `NEW` → `CANCELLED` (164-167) and
`run()` returns at once if the state is not `NEW` (307-310), so the wrapper never runs and `exited` stays `false`.
`drainCompleted()` removes only `exited` handles (108-118). The agent's explanation and lines are right.
All accesses are `synchronized`, `volatile`, `ConcurrentHashMap` or `FutureTask` operations; no relaxed memory involved.

**Classification.** The leak needs no concurrency: submit, cancel, the worker's run and the drain can happen one after
another, and every such order leaks. The two-thread Lincheck failure is the reverse: there the *documented* outcome
(`drain = [2]`) appears, because a `cancel()` between lines 53 and 74 finds `future == null`, and the checkers flag it
against the class's own (leaking) sequential behaviour. So the class is `BUG-SINGLE-THREAD`, not `BUG-SC`.

**Contract.** `ExportTaskExecutionService.java:20-21`: "导出任务统一执行服务：提交、登记、查询、移除执行句柄。取消请求只把状态置为
CANCELLING；任务真正退出后由包装器移除句柄。" (submits, registers, looks up and removes execution handles; ... after the task has
really exited, the wrapper removes the handle). Line 107 (`drainCompleted`): "返回已结束并被移除的 taskId，供上层推送状态与清理。"
Line 141 (`exited`): "工作线程真正退出后才置为 true；drainCompleted 以此回收句柄。" The wrapper's own queued-cancel branch (58-61)
and `tryStart`'s comment (149) show the design expects the wrapper to run for a task cancelled in the queue.
JDK `Future.java:93-95` (21): "if this task has not started when `cancel` is called, this task should never run."

**Evidence without Lincheck's memory model.**
- `verify-logs/VerifyExportQueuedCancelTest.plain.log` (FAIL, no Lincheck):
  `[ManualPool] cancel(2)=QUEUED_CANCELLED ran=1 drainCompleted()=[] activeCount()=1 handle2.state=CANCELLED
  handle2.exited=false future2.isCancelled=true`;
  `[ThreadPoolExecutor core=max=1] queue=1 state2BeforeCancel=QUEUED cancel(2)=QUEUED_CANCELLED poolTerminated=true
  completedTasks=2 drainCompleted()=[1] activeCount()=1 handle2.state=CANCELLED handle2.exited=false
  future2.isCancelled=true; second drainCompleted()=[]`. The real pool took the cancelled `FutureTask` from its queue
  (`completedTasks=2`) and terminated, so `ManualPool` does not distort the result.
- `verify-logs/VerifyExportQueuedCancelTest.classic.log` (FAIL): the one-thread sequence under the classic checker.
- `verify-logs/FindingExportQueuedCancelTest.classic.log` (FAIL): the agent's `submit(2) ‖ cancel(2)` scenario,
  `cancel = QUEUED_CANCELLED, runQueued = 1, drain = [2], active = 0`, the race that avoids the leak.
- The agent's `out/logs/FindingExportQueuedCancelTest.sequentialLeak.log` shows the same values as the `ManualPool` run.

**Stubs.** `CoreAiSetting`, `DEException` and `Translator` are referenced only by `AiAdmission`,
`CoreAiSettingRepository`, `AiErrors` and `tests/AdmissionSupport.kt`. `ExportTaskExecutionService` and
`ExportTaskState` import only `jakarta.annotation`, slf4j, Spring annotations and `java.util(.concurrent)`; both are
`diff`-identical to upstream. The stubs cannot change F1.

**Severity: medium.** Per cancelled-while-queued export, one `ExportTaskHandle` and its cancelled `FutureTask` stay in
`handles` for good; `FutureTask.finishCompletion` clears the callable (`FutureTask.java:436`), so the export's lambda
and its request objects are freed: the heap grows by a few small objects per such cancel. `activeCount()` and the
`active=` value of `logMetrics()` (126) stay one too high per leaked handle. Nothing gates on that count:
`activeCount()` has no caller on `dev-v3` (GitHub code search `activeCount repo:dataease/dataease`: only its
definition), and admission is the pool's `ArrayBlockingQueue` with `AbortPolicy` (47-48), which drains normally
because workers take cancelled `FutureTask`s off the queue (the real-pool run). The callers still clean up files and
the database row (`ExportCenterDownLoadManage.java:225-228`, `ExportCenterManage.java:425, 445-446` at 22b2fe0), and
no notification is lost: `checkRunningTask` (`ExportCenterDownLoadManage.java:195-212`) skips ids whose row is gone,
and both cancel paths delete the row. Task ids are snowflake ids and `retry` needs a `FAILED` row, so a leaked handle is
never replaced. High would need the count to gate admission or the handle to hold a real resource.

**Upstream.** Introduced by commit 71fb198 (2026-11-30, "fix: 【导出中心】重复取消或跨节点取消会提前清理运行中的任务"), which
changed `drainCompleted()` from `handle.future != null && handle.future.isDone()` (true for a cancelled `FutureTask`)
to the new `exited` flag (patch read with `gh api -X GET repos/dataease/dataease/commits/71fb198`).
The class was added on 2026-11-23 (0c60ba3) and is in no release: `ExportTaskExecutionService.java` is absent at
`v3.3.1` (2026-11-19) and `v2.10.29` (2026-11-26), and there is no tag or release after 2026-11-30. 71fb198 is the
last commit touching the file on `dev-v3`, whose head is still 22b2fe0 (2026-12-11). The repository has no `main`
branch; `dev-v3` is the default branch. Issues and PRs: no hit for `ExportTaskExecutionService`, `drainCompleted`,
"导出 取消 排队", "export cancel queued"; the one hit for "导出中心 取消" (#20192) is an unrelated front-end refresh.

**Runs** (all `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`, `HUNT_LOG_DIR=repos/dataease/out/verify-logs`):

| Call | Result |
|---|---|
| `bin/hunt-compile repos/dataease` | compiled 5 files |
| `bin/hunt-run repos/dataease VerifyExportQueuedCancelTest plain 120` | FAIL (expected), 1190 ms |
| `bin/hunt-run repos/dataease VerifyExportQueuedCancelTest classic 120` | FAIL (expected), 26057 ms |
| `bin/hunt-run repos/dataease FindingExportQueuedCancelTest classic 120` | FAIL (expected), 22081 ms |
