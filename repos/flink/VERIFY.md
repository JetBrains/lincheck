# Verification — apache/flink 2.3.1 (flink-runtime, flink-streaming-java, flink-core; release-2.3.1 = `ae887b4e`)

Verifier's re-check of the testing agent's single candidate (F1), its WRONG-TEST note on `ProcessingTimeServiceImpl`
and its tool gap TG1.
JDK 17. Two `hunt-*` calls, both `hunt-run` re-runs of the F1 test (`classic` and `sc`), logs in `out/verify-logs/`;
the agent's logs in `out/logs/` are untouched. No jcstress and no herd: F1 is a plain interleaving.
Upstream checked with GET requests only: GitHub API (commits, compare, pulls, search), raw files on the release
branches, the sources jars of every 2.x release on Maven Central (unpacked into a scratch `upstream-dl/`, deleted
afterwards), Flink JIRA REST. JDK 17 `ArrayDeque.java` read from openjdk/jdk17u `master`; its line numbers match the
frames of the classic trace on the kit's JDK 17.0.21.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 An urgent `TaskMailbox.put` from another thread throws `ArrayIndexOutOfBoundsException` while the mailbox thread grows the batch (BUG-SC) | **REAL-BUG** (BUG-SC, critical) | `TaskMailboxImpl.java` 47-83, 193-340; JDK 17 `ArrayDeque` 149-158, 182, 259, 284-307, 418, 564; contract `TaskMailbox.java` 35-37, 176; classic re-run FAIL (same trace), sc re-run FAIL (1 of 8); thread roles and the exit path read in `MailboxProcessor`, `StreamTask`, `CheckpointedInputGate`, `Task`, `FutureUtils`, `FatalExitExceptionHandler`, `FlinkSecurityManager`; the FLINK-35051 commit and JIRA issue, 33dab9959a, master history, release branches, all 2.x sources jars, open backport PRs, JIRA and PR searches |
| `ProcessingTimeQuiesceLitmusTest` (two timer threads against `quiesce()`), WRONG-TEST | **WRONG-TEST** confirmed | `ProcessingTimeServiceImpl.java` 101-138; `SystemProcessingTimeService.java` 76-79 (`new ScheduledTaskExecutor(1)`); `StreamTask.java` 495-499, 610-614, 1722-1727; only `SystemProcessingTimeService` implements the tasks' `TimerService` in the runtime |
| TG1 classic with the default loop settings cannot replay its interleavings (3276 warnings, TIMEOUT) | genuine, catalogued **L24 (part b)**, not new | agent's first-run log against its and the verifier's raised-loop runs (0 warnings, FAIL in 31 s and 17.5 s); same symptom as shizuku TG1 (reduced there, `ToolGapLoopSwitchTest`), signal and floci; the agent presents it as known, so no new reproducer |

## F1. An urgent `TaskMailbox.put` from a thread other than the mailbox thread can throw `ArrayIndexOutOfBoundsException` while the mailbox thread grows its batch

**Source (confirmed).** `TaskMailboxImpl` keeps a lock-guarded `queue` (lines 50-54) and a `batch`
(`private final Deque<Mail> batch = new ArrayDeque<>()`, line 71) that only the mailbox thread is meant to touch and
that it changes without the lock: `batch.addFirst` in `putFirst` (line 326), and `addFirst`/`addLast` in
`moveUrgentMailsToBatchIfNeeded` (lines 265, 272), which runs from `createBatch` (193-196), `tryTake`, `take` and
`tryTakeFromBatch`. `put` sends urgent mails to `putFirst` (295-296), whose first statement is
`Mail peek = batch.peek();` (line 318), before the `isMailboxThread()` test (line 319). On another thread the value is
never used (it always takes the locked branch, 327-338), but the read runs against a deque that the mailbox thread
may be changing.
JDK 17 `ArrayDeque`: a new deque has 17 slots (line 182); `peek` → `peekFirst` (564) → `elementAt(elements, head)`
(418), two plain field loads, `elements` first, then `head`; `elementAt` is `es[i]` (259). `addFirst` stores at
`head = dec(head, 17)` and calls `grow(1)` when `head == tail` (287-290); `grow` publishes the 36-slot copy
(`elements = Arrays.copyOf(...)`, 149), and for a wrapped deque moves the first leg to the end and sets
`head += 19` (151-158). With 16 mails in the batch (`head` 0, `tail` 16), the mailbox thread's urgent `addFirst`
sets `head` 16, grows, and ends with `head` 35. A reader that loaded `elements` before line 149 and `head` after
line 157 evaluates `es17[35]`: `ArrayIndexOutOfBoundsException` out of `put`, and its mail is not enqueued.
The second shape the agent describes (`createBatch` → `addLast` of the 17th mail, `head` 0 → 19, lines 305-307) is
correct by the same code; it was not run.

**Thread roles.** The mailbox thread is the task thread (`TaskMailboxImpl(Thread)`); it calls `createBatch` at every
loop of `MailboxProcessor.processMail` (line 359), so the batch grows whenever 17, 36, … mails are pending at once,
and it puts urgent mails directly into the batch when it is the caller. Urgent puts from *other* threads in 2.3.1:
- `DefaultActionSuspension.resume()` off the mailbox thread → `sendControlMail` (`MailboxProcessor.java` 518-527,
  336-345; catches only `MailboxClosedException`). It runs from `ResumeWrapper` on the thread that completes the
  output or input availability future (`StreamTask.java` 705-707, 1982-2001): a buffer-recycling or network thread.
- `CheckpointedInputGate.waitForPriorityEvents` (125-142): with unaligned checkpoints, the thread that delivers a
  priority event (for remote channels the Netty thread, `RemoteInputChannel.onBuffer` → `notifyPriorityEvent`, line
  652) completes the priority future, and the callback calls `mailboxExecutor.execute(MailOptions.urgent(), …)`,
  which reaches `mailbox.put` (`MailboxExecutorImpl.java` 76); only `RejectedExecutionException` is caught. This
  urgent mail was added by FLINK-35051 too.
- `StreamTask.triggerCheckpointAsync` for unaligned checkpoints (1312-1318), called by
  `Task.triggerCheckpointBarrier` (1396-1440) on the TaskManager's RPC thread (source tasks).
- `reportThrowable` (292-305) from the legacy source thread (`SourceStreamTask.java` 218).
- `allActionsCompleted` → `sendPoisonMail` (holds the mailbox lock, so only the mailbox thread's lock-free
  `putFirst` path can race it), e.g. from `cancel()`'s completion callback (`StreamTask.java` 1167-1172).

**Where the exception goes.** On the first two paths the exception leaves a `thenRun` callback, so the dependent
future completes exceptionally inside `FutureUtils.assertNoException` (1180-1182 → `handleUncaughtException`
1235-1259), which calls `FatalExitExceptionHandler.uncaughtException`: "FATAL: Thread '…' produced an uncaught
exception. Stopping the process..." and `FlinkSecurityManager.forceProcessExit(-17)` (`FatalExitExceptionHandler.java`
41-50; `System.exit` or `Runtime.halt`, `FlinkSecurityManager.java` 210-218). The TaskManager process exits and every
task on it fails over. On the checkpoint-trigger path `Task` catches the throwable and fails the task
(`failExternally`, `Task.java` 1432-1440); on the `reportThrowable` path the exception replaces the reported error in
the source thread. The agent wrote "fails the checkpoint trigger" for that path; it fails the task (corrected in
the explanation).

**Contract.** `TaskMailbox.java:35-37`: "The mailbox is bound to a mailbox thread passed during creation. Most
operations may only occur through that thread. Write operations ({@link #put(Mail)} can be executed by any thread."
and `TaskMailbox.java:176` (on `put`): "Mails can be added from any thread." The class is annotated `@ThreadSafe`
(`TaskMailboxImpl.java:47`). The test respects the threading model: only `put` runs on the second thread;
`createBatch` and the other `put` run on the mailbox thread.

**Checker artefacts.** None of addendum B1/B3 applies. The mailbox and all mails are created inside the explored
block; no static state, records, reflection, clones or `MethodHandle`s; the exception is the JDK's real
`ArrayIndexOutOfBoundsException` from `elementAt`, not a checker error. The interleaving needs no reordering: the
reader's two loads are in program order and the writer's two stores are in program order.

**Evidence.**
- `classic` (verifier re-run, `out/verify-logs/FindingMailboxPutUrgentDuringBatchGrowTest.classic.log`): FAIL in
  17.5 s, `outcome 'ok ArrayIndexOutOfBoundsException 17'; expected 'ok ok 18'`, no replay warning. Trace: main
  (mailbox) thread `putFirst` → `batch.peek(): Mail#1`, `isMailboxThread(): true`, `addFirst` → `head = 16`,
  `grow(1)`, switch; Thread 1 `put(Mail#17)` → `peekFirst` → `elements ➜ Array<Object>#2` (17 slots), switch; main
  `Arrays.copyOf(Array#2, 36)`, `elements = Array#21`, `System.arraycopy(Array#21, 16, Array#21, 35, 1)`,
  `head = 35`; Thread 1 `head ➜ 35`, `elementAt(Array<Object>#2, 35): threw ArrayIndexOutOfBoundsException`;
  `mailbox.size(): 17`. Identical to the agent's log.
- `sc` (verifier re-run): FAIL, exhausted, `values={ok ok 18=7, ok ArrayIndexOutOfBoundsException 17=1}`. The agent's
  `jmm` log: FAIL, exhausted, 1 of 12.
- Frequency (not part of the verdict): the reader's window is the gap between two adjacent field loads, and the
  batch grows only when it reaches a new high-water mark (17, 36, 74 … mails), so in production the race needs the
  reader to be descheduled or slow exactly there. Rare, but legal on any JVM; the effect, not the likelihood, sets
  the severity.

**Upstream.**
- Introduced by FLINK-35051 "Treat handling of unaligned checkpoint barrier as the high priority mail" (JIRA: fix
  version 2.1.0, status Reopened), commit `f612013421bccb6e3141ff60a197cb1d28b0490f` (PR #26660, 2025-06-20). Its
  diff replaces `public void putFirst` beginning `if (isMailboxThread())` by `private void putFirst` beginning
  `Mail peek = batch.peek(); if (isMailboxThread() && peek != null && …)`.
- Releases (sources jars on Maven Central, `flink-runtime`): 2.1.0, 2.1.1, 2.1.2, 2.1.3, 2.2.0, 2.2.1, 2.2.2, 2.3.0,
  2.3.1 all contain `Mail peek = batch.peek();` as the first line of `putFirst` (line 309 in 2.1.0-2.1.3, 2.2.0, 2.2.1 and
  2.3.0; line 318 in 2.2.2 and 2.3.1). 2.0.2 (and the `release-2.0` and `release-1.20` branches) test `isMailboxThread()`
  first: not affected. 2.3.1 is the newest release (`maven-metadata.xml`, lastUpdated 2026-12-09).
- Branches today: `release-2.2` and `release-2.3` are byte-identical to the 2.3.1 file; `release-2.1` is identical to
  2.1.x. All three still have the race.
- Master (`ca85e88b`, 2026-12-11, also master's head): fixed, unreleased. Commit
  `33dab9959a8e9ae4d16fb5033f83604827f35d95` "[FLINK-41442][runtime] Keep urgent mails FIFO with a dedicated urgent
  queue" (committed 2026-11-30, PR #29954, compare: `ca85e88b` is 99 commits ahead of it) replaces `putFirst`/`putLast`
  by one `put` that takes the lock before touching any deque (urgent mails go to a new lock-guarded `urgentQueue`;
  `batch` is touched by other threads only under the lock in `drain`/`size`). Its message is about urgent-mail FIFO
  order, not this race: a side effect. History of the file on master: `6b13d1f0e0` (2026-11-17) reverted FLINK-35051
  (race gone), `135682e024` (2026-11-30) reverted that revert (race back), `33dab9959a` the same day (race gone).
- FLINK-41442 (Open; "Unaligned checkpoint trigger overtakes queued AddSplitEvent, splits lost on restore"; fix
  versions 2.4.0, 2.2.3, 2.3.2). Open backport PRs #30212 (`release-2.2`) and #30213 (`release-2.3`) revert FLINK-35051
  and restore the thread-first `putFirst`; neither is merged on 2026-12-12. No backport targets `release-2.1`.
- Not reported: JIRA searches (`TaskMailboxImpl`; `ArrayIndexOutOfBoundsException` + `mailbox`; `putFirst`;
  `ArrayIndexOutOfBoundsException` + `ArrayDeque`) and GitHub PR searches find nothing about it. The closest is the
  unmerged PR #26219 (2025, closed 2026-05), a different race in `drain()`.

**Severity: critical.** The reproducer shows a core write operation throwing and losing its mail; following the
exception on the resume and unaligned-barrier paths, `assertNoException` exits the TaskManager process
(`FatalExitExceptionHandler` → `forceProcessExit`), which the lead's brief rates critical.

**Explanation and story.** `explanations/F1.md`: line numbers and values checked; changes: the brief names both exit
paths and the exact releases; the `resume()` lines are 518-527; added the `CheckpointedInputGate` path and the
checkpoint-trigger outcome (task failure, `Task.java` 1432-1440); new section "Which releases have it" (2.1.0-2.3.1
affected, master fixed and unreleased, branches unchanged, open backport PRs). `stories/F1.json`: the throwing step's
source is now `ArrayDeque.java:259; TaskMailboxImpl.java:318`, and the head-read step says which value is new and
which is old; `--check-story`: 8 steps, 0 problems.

## ProcessingTimeServiceImpl two-timer-thread failure — WRONG-TEST confirmed

The agent's interleaving is valid with two timer threads: wrapper A decrements `numRunningTimers` to 0
(`ProcessingTimeServiceImpl.java:134`) and is paused before reading `quiesced`; wrapper B passes the first check
(120), increments (124), passes the second (130) and runs its callback; `quiesce()` sets the flag and sees 1 (103-105); A then reads the
flag and completes the future while B's callback runs. It needs two wrappers of one `ProcessingTimeServiceImpl`
running at once. In Flink they never do: `ProcessingTimeServiceImpl` is package-private and `@Internal`, created
only by `StreamTask.getProcessingTimeServiceFactory` (1722-1727) over the task's `timerService`, which is
`createTimerService(...)` (495-499, 610-614) = `new SystemProcessingTimeService(...)`, whose executor is
`new ScheduledTaskExecutor(1)` (`SystemProcessingTimeService.java` 76-79), a `ScheduledThreadPoolExecutor` with one
core thread: every timer of the task fires on that one thread, one after another. No other runtime class implements
`org.apache.flink.streaming.runtime.tasks.TimerService`. With one timer thread (`ProcessingTimeQuiesceTest`) the agent's
`jmm` run passes (27 executions, exhausted). Not a bug.

## Tool gap TG1 — classic replay warnings and TIMEOUT with the default loop settings (L24 b)

The agent's first `classic` run (`out/logs/first-run/FindingMailboxPutUrgentDuringBatchGrowTest.classic.log`)
printed 3276 "[WARN] Cannot reproduce the interleaving: cannot walk along the given interleaving path in the
interleaving tree" and timed out at 120 s. The program runs loops of 16-20 iterations (16 puts, the move loop of
`moveUrgentMailsToBatchIfNeeded`, the 19-iteration clearing loop of `ArrayDeque.grow`). With
`loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }` the agent's run and the verifier's re-run
fail with a clean trace and no warning (31 s, 17.5 s). That is the symptom shizuku's verifier reduced in
`repos/shizuku/tests/ToolGapLoopSwitchTest.kt` and catalogued as the open part of L24 (b) (the classic checker's
forced thread switch at every 10th loop iteration); signal and floci recorded the same. The agent presents it as
that known family, not as a new defect or a regression, so no new reproducer was written (step 4a). Genuine
(Lincheck's fault, a timeout instead of a report), L24, not new.

Also met, not reported as gaps: `LocalBufferPoolBlockingLitmusTest.jmm` TIMEOUT (second program, about 1000 events per
graph) is L26 (slow lock-heavy code under `sc`/`jmm`); `sc` explored both programs exhaustively.

## Runs

| # | Call | Result |
|---|---|---|
| 1 | `HUNT_LOG_DIR=repos/flink/out/verify-logs bin/hunt-run repos/flink FindingMailboxPutUrgentDuringBatchGrowTest classic 120` | FAIL, 17.5 s, `outcome 'ok ArrayIndexOutOfBoundsException 17'`, same trace as the agent's, 0 replay warnings |
| 2 | `HUNT_LOG_DIR=repos/flink/out/verify-logs bin/hunt-run repos/flink FindingMailboxPutUrgentDuringBatchGrowTest sc 120` | FAIL, 49 s, exhausted, `values={ok ok 18=7, ok ArrayIndexOutOfBoundsException 17=1}` |

No `upstream/` clone; the scratch `upstream-dl/` (sources jars' `TaskMailboxImpl.java`, JDK `ArrayDeque.java`) was
deleted.
