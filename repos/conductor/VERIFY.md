# conductor-oss/conductor — verification

Tested artifacts: `org.conductoross:conductor-core|common|ai|agentspan:3.33.3` (tag `v3.33.3`, commit
`ced7a993946ca618f7d8a0fd97455c7e06c6a4ec`), JDK 21 (`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` on every
script call).
Upstream checked with GET requests at tag `v3.34.12` (`334a3e572848a5ff2ec8c14bb379030b902544cc`) and at `main`
(`fb3504f3b59bba4c6aed23f86c52a43ef6be5828`, 2026-12-12T14:59Z).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `LocalOnlyLock.deleteLock` removes a lock another thread holds, so two threads hold one workflow's lock (BUG-SC) | **REAL-BUG** (BUG-SC, critical) | Source of `LocalOnlyLock`, `Lock`, `ExecutionLockService`, the release/delete callers and the lock configuration; both classic tests re-run (FAIL, same outcomes); `LocalOnlyLock.java` byte-identical at `v3.33.3`, `v3.34.12` and `main`, callers unchanged; issues #1869, #1938 and PR #1898 read; effect of the second decide derived from the source. |
| F2. `AgentStreamRegistry` buffers two concurrent events out of id order; a resuming client loses one (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `send`, `openStream`, `BoundedEventBuffer`, `LocalEventStream`; classic re-run (FAIL, same results); `AgentStreamRegistry.java` byte-identical at `v3.33.3`, `v3.34.12` and `main`; docs and issue tracker searched. |
| G1. Contended `ReentrantLock.tryLock` hangs under `sc`/`jmm` (tool gap) | **genuine, new** — regression in the experimental build | Reduced to an untimed `tryLock()` litmus (`tests/ToolGapUntimedTryLockLitmusTest.kt`), run under `sc`: hangs in the second execution; cause read in `LockApi.kt`/`ManagedStrategy.processLockApiCall`; introducing PR found through the PR file lists of the experimental change–the experimental change. |
| G2. Minimizer moves actors of other threads into the init/post part (agent's note, not in `tool_gaps`) | **genuine, new** | Reproducer `tests/ToolGapMinimizerThreadIdentityTest.kt` (classic): the minimizer replaces a genuine two-thread race by a scenario in which both clients run on one Java thread; minimizer and `ThreadIdGen` sources and docs read. |

## F1. `LocalOnlyLock.deleteLock` removes a lock that another thread holds, so two threads hold the lock of one workflow

**Source** (`sources/com/netflix/conductor/core/sync/local/LocalOnlyLock.java`, confirmed):
the locks are fair `ReentrantLock`s created by the loader of a static Caffeine cache (lines 37, 40–41);
`acquireLock(id, timeToTry, unit)` is `LOCKIDTOSEMAPHOREMAP.get(lockId).tryLock(timeToTry, unit)` (line 58);
`releaseLock` unlocks the cached lock under `synchronized (LOCKIDTOSEMAPHOREMAP)` and swallows the
`IllegalMonitorStateException` of a non-holder (lines 94–107);
`deleteLock` is `LOCKIDTOSEMAPHOREMAP.invalidate(lockId)` with no check of the holder (line 113).
After the invalidation a thread that holds the old lock keeps it, and the next `get` loads a new free lock.

**Callers** (`WorkflowExecutorOps.java`, 3.33.3 sources): `decide(String)` takes the lock (line 1279);
on completion `decide(WorkflowModel)` calls `endExecution` (line 1357), which calls `completeWorkflow` (line 685),
which saves the completed workflow (line 745) and ends with `releaseLock` then `deleteLock` (lines 764–765).
`terminateWorkflow` calls `acquireLock(id, 60000)` and ignores the result (line 798), and its `finally` releases and
deletes (lines 928–930).
Unchanged at `v3.34.12` (same lines) and on `main` (release/delete at 816–817 and 1007–1008, ignored acquire at 876).
`LocalOnlyLock.java` and `Lock.java` are byte-identical in the sources jar, at `v3.34.12` and on `main`.
Two further paths read from the source and not run: when the sweeper holds the lock
(`org/conductoross/.../WorkflowSweeper.java:162`) and calls `decide` (line 180), or when `decide` ends in
`terminate` → `terminateWorkflow` (lines 2270, 2294), the thread holds the lock twice, the release drops one hold,
and the delete removes a lock that the deleting thread itself still holds — no race is needed for the removal.

**Is `local_only` the default?** Partly.
The code default of conductor-core is `noop_lock` (`ConductorCoreConfiguration.java:61–68`, `matchIfMissing = true`;
`additional-spring-configuration-metadata.json` says `"defaultValue": "noop_lock"`).
The server module's packaged `server/src/main/resources/application.properties:20` sets
`conductor.workflow-execution-lock.type=local_only` (same line at `v3.33.3`, `v3.34.12` and `main`), next to SQLite
persistence; the lock is enabled by default (`ConductorProperties.java:77`, `workflowExecutionLockEnabled = true`).
The `sqlite` lock type also creates a `LocalOnlyLock` (`SqliteConfiguration.java:187–191`, at `v3.33.3` and `main`).
So `LocalOnlyLock` is the lock of the server as shipped; the Docker Redis configurations use `redis`.

**Contract.** `Lock.java:41`: "Acquires a re-entrant lock on lockId, blocks for timeToTry duration before giving up";
`Lock.java:70` (`deleteLock`): "Explicitly cleanup lock resources, if releasing it wouldn't do so." — cleanup, not
forced removal; `RedisLock.deleteLock` is a no-op ("Noop for Redlock algorithm as releaseLock / unlock deletes it",
`redis-lock/.../RedisLock.java:87–89` on `main`).
`ExecutionLockService.java:44–47`: decides take the lock because "the workflow decide can be triggered through
multiple entry points, and periodically through the sweeper service".
`docs/devguide/running/deploy.md:327` (`main`): `local_only` — "Single-instance development only. **Not safe for
multi-instance.**"; `docs/devguide/faq.md:151`: on a single instance "the sweeper and an event or callback both
triggering a `decide` on the same workflow simultaneously" is a cause of a task scheduled twice, and "The locking
setting above resolves this case as well."

**Evidence (no memory model involved).** Both classic re-runs fail with the agent's outcomes:
holder path `FindingLocalOnlyLockHolderDeleteTest.classic` — `IllegalStateException: two threads hold the lock on
one id: T1=again T2=holds`; the trace has T2's `acquireLock` (a lock-free `ConcurrentHashMap` read) take lock #1 while
T1's `invalidate` is inside `computeIfPresent`, then T1's second `acquireLock` gets a new lock — equivalent to T2
acquiring anywhere between T1's release and delete.
Non-holder path `FindingLocalOnlyLockDeleteTest.classic` — `acquire(1): false, release(1), delete(1), acquire(1):
true ‖ acquire(2): true`, a plain sequence after T2's acquire.
The `sc`/`jmm` runs of the agent hang on tool gap G1 (below) and are not evidence either way.
No checker artefact of addendum §B1/§B3: plain interleavings; the `ReentrantLock`s are created inside each invocation
(the static cache is emptied first through the `@VisibleForTesting` `cache()`); no `VerifyError` or batch-retransform
failure in the logs.

**What a second decide of a just-completed workflow does.** The decide that gets the lock in the window reads the
workflow from the store after `completeWorkflow` saved it as COMPLETED (line 745, before the release at 764), or
after `terminateWorkflow` saved it as TERMINATED (line 852).
`decide(WorkflowModel)` returns at once for a terminal workflow, after `cancelNonTerminalTasks` for an unsuccessful
one (lines 1330–1335).
So at Conductor's own call sites the extra holder does not decide a running workflow: no task is scheduled twice and
no stale RUNNING copy is written by this path.
What remains is a lock that two threads hold, and, read from the source, an orphaned lease job: the extra holder's
own `releaseLock` either finds no entry and returns (lines 95–96) or cancels a later holder's job, so one lease job
(line 77) stays scheduled and deletes whatever lock the workflow has `lockLeaseTime` later (60 s), the mechanism of
#1869. That matters only if the workflow runs again (retry, rerun, restart) within that time.
Severity by the rubric: the reproducer shows the lock's mutual exclusion broken → **critical**; the lead may want to
note that the application-level damage at the current call sites is small.

**Upstream.** Not reported. Related, not duplicates:
#1869 (open) — a re-entrant acquire leaves an orphaned lease job that later calls `deleteLock` on a held lock; its
step 3 is the same `invalidate` without a holder check, but the trigger is the lease job, and its fix PR #1898 (open)
changes only the lease job (`asMap().remove(lockId, lock)`) and says "The public `deleteLock` is unchanged" — F1
survives that fix.
#1938 (open) — `PostgresLockDAO`: a non-holder's `releaseLock` deletes a held row; it mentions that
`completeWorkflow`/`terminateWorkflow` end with release then delete, but only for `PostgresLockDAO`.
No issue or PR names `LocalOnlyLock.deleteLock` called by `completeWorkflow`/`terminateWorkflow`.

**Explanation and story** corrected: the brief now says that the server's `application.properties` (not the core
default) selects `local_only` and that the `sqlite` type uses the same class; a section *What the second holder does*
was added. All line numbers re-read in `sources/`; `--check-story` reports 0 problems.

## F2. `AgentStreamRegistry` can buffer two concurrent events out of id order, and a client that resumes from its last event id loses the smaller one

**Source** (`sources/org/conductoross/conductor/ai/agentspan/runtime/service/AgentStreamRegistry.java`, confirmed):
`send` takes the id from the execution's `AtomicLong` (`incrementAndGet`, line 151) and sets it (line 152) before it
looks up the buffer (lines 155–156) and enters `synchronized (buffer)` (line 157), where it appends to the buffer
(line 158) and offers the event to the in-process streams (lines 159–164); SSE emitters are served after the monitor
(lines 167–173).
So two `send`s of one execution can enter the monitor in the opposite order of their ids.
`LocalEventStream.nextEvent` records the id of the returned event as `lastEventId` (line 398);
`openStream(id, lastEventId)` replays `buffer.eventsSince(resumeAfter)` (line 120), which keeps events with a
larger id (lines 351–359); SSE `register` uses the same filter (lines 93–100).
With buffer `[2, 1]` a client that read 2 and resumes from "2" never gets 1.
Callers: `AgentEventListener.emit` (a task/workflow status listener, line 400), `AgentService.java:1386`,
`AgentHumanTask.java:83`, `AgentChatCompleteTaskMapper.java:691` — they run on the threads that change task state,
so concurrent sends for one execution happen when two of its tasks change state at once.

**Contract.** `docs/documentation/api/agents.md:61` (`v3.33.3`, `v3.34.12`, `main`): "Open an SSE stream of agent
events. Supports `Last-Event-ID` reconnection."; class Javadoc (lines 34–35): "Events are buffered for reconnection
replay via `Last-Event-ID`"; line 59: "Per-execution monotonic event ID sequence"; `AgentEventStream.java:32`:
"Last event ID delivered to the caller". Upstream test `inProcessStreamReplaysAndThenCompletes`
(`AgentStreamRegistryTest.java:98–108` on `main`) resumes with `openStream("wf-1", "1")` and expects event 2.
No document calls the stream best-effort.

**Evidence.** Classic re-run fails with the agent's result: `open() ; send(): 1 ‖ send(): 2 ; resume(): first=2
replay=[]` — every sequential order gives `first=1 replay=[2;]`. The trace: T1 takes id 1 and is paused in
`buffers.computeIfAbsent` before the monitor; T2 sends event 2 completely; T1 appends event 1 after it.
`sc` and `jmm` fail the same way (agent's logs). Plain interleaving; no §B1/§B3 shape (`AgentStreamRegistry` is
created per invocation; the `LinkedBlockingQueue.take` of `nextEvent` runs in the post part with events available).

**Upstream.** `AgentStreamRegistry.java` is byte-identical in the sources jar, at `v3.34.12` and on `main`.
Not found in the tracker (searches `AgentStreamRegistry`, `Last-Event-ID`, `lastEventId`; the only registry issue is
#2021/PR #2022, aliases never removed).

**Severity: high** — a notification (an agent event) is lost for a client that reconnects; core
operation of the stream, no data in the store is affected.

**Explanation and story** reviewed: every line number re-read in `sources/`, values match the log; no change needed.
`--check-story` reports 0 problems.

## Tool gaps

### G1. A contended `ReentrantLock.tryLock` blocks under `sc`/`jmm` — genuine, new (regression in the experimental build)

Smallest reproducer `tests/ToolGapUntimedTryLockLitmusTest.kt`: two threads each call the untimed `tryLock()` of a
fresh `ReentrantLock` once and never unlock. Under `sc` the first execution gives `true false`; the second one is
reported as "Concurrent test has hung" (`exhausted=false completed=1`): in the graph both threads read
`AbstractQueuedSynchronizer.state` = 0 (T1:5, T2:5, both from the initial write), T1 takes the modelled monitor and
writes 1, and T2's `Lock^req` never gets a response. A real `tryLock()` is a CAS and never waits.
The agent's `tests/ToolGapTryLockBlocksTest.kt` shows the same for `tryLock(0, MILLISECONDS)`
(`out/logs/ToolGapTryLockBlocksTest.sc.log`, `.jmm.log`; classic passes, 54 invocations, exhausted).

Cause: `ManagedStrategy.processLockApiCall`, branch `TRY_LOCK, TRY_LOCK_TIMED`
(`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1905–1912` of the integration
build): `if (holdCount == 0 && !isFree()) false else { acquire(1); true }`, where `acquire` loops in
`acquireLockApiMonitor` until it gets the monitor. A thread that read "free" before another thread's acquisition
therefore waits for the monitor instead of failing; the KDoc above says that a timed `tryLock` "times out at once",
which the code does not do. Used only by the event-structure strategy (`EventStructureStrategy.modelsLockApi = true`).

Introduced by **the experimental change** ("Lincheck models `ReentrantLock` and its conditions like monitors in the
experimental model checker", the partial fix of L26), commit `experimental build` "Model ReentrantLock and its conditions at
the API level in the event-structure strategy", which adds `LockApi.kt` and the `TRY_LOCK` branch; the experimental change is stacked
on the experimental change and contains the same commits. Before the experimental change `tryLock` ran the AQS code (slow but correct). the experimental change's
`testTryLock` misses the hang because its contender unlocks, so a blocked `tryLock` later succeeds.
Not in `data/lincheck-issues.json`. Effect: every `sc`/`jmm` test in which two threads contend with `tryLock` and the
winner does not unlock in time reports a false hang (it blocked both F1 tests here).

### G2. The minimizer moves actors into the init/post part, which run on parallel thread 1's Java thread — genuine, new

`ExecutionScenarioMinimization.kt` tries moving the first actor of any parallel thread into the init part
(lines 53–75) and the last into the post part (lines 76–98), and collapses a scenario with one remaining parallel
thread into one thread (lines 162–165); the init and post parts run in the Java thread of parallel thread 1
(line 106: "init and post parts are placed in the 1st thread with id 0").
A moved actor keeps the arguments it was generated with, including a `ThreadIdGen` value, although `ThreadIdGen`
documents "The `0`-th thread specifies the init part of the execution, while the `t+1`-th thread references the post
part" (`ParameterGenerators.kt:261–265`) and the generator gives exactly those ids (`RandomExecutionGenerator.java`
lines 47, 85, 100). Lincheck's documentation does not say that operations must not depend on the executing Java
thread; the minimization docs (`docs/topics/lincheck-testing-strategies-options.md:20–25`) say it removes operations
"that do not change the behavior of the test".

Reproducer `tests/ToolGapMinimizerThreadIdentityTest.kt` (classic, one random scenario `tryLock(1) ‖ tryLock(2)`
on a deliberately racy owner lock): without minimization the report is the real race (`tryLock(1): true ‖
tryLock(2): true`, two Java threads); with minimization the report is `tryLock(1): true` in the init part and
`tryLock(2): true` after it, both running on `Thread#1` — the correct re-entrant result for one thread, so the
reported scenario is not a failure of the lock. The same shape is the agent's `LocalOnlyLockTest` `sc`/`jmm` report
(`acquire(1): true / acquire(2): true` in one thread), whose original failure (not printed) was most likely G1.
Effect: a false minimized failure that hides the original one; for owned or re-entrant locks it looks exactly like
broken mutual exclusion. Workaround: `minimizeFailedScenario = false`.

## Runs made by the verifier (6 of 10 `hunt-*` calls, no jcstress)

All with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` and `HUNT_LOG_DIR=repos/conductor/out/verify-logs`.

| Call | Result |
|---|---|
| `hunt-compile repos/conductor` | compiled 9 files (the agent's 7 tests + the two new tool-gap tests) |
| `FindingLocalOnlyLockHolderDeleteTest classic` | FAIL, 19.8 s — "two threads hold the lock on one id: T1=again T2=holds" |
| `FindingLocalOnlyLockDeleteTest classic` | FAIL, 19.9 s — `acquire(1): false, release, delete, acquire(1): true ‖ acquire(2): true` |
| `FindingAgentStreamResumeTest classic` | FAIL, 22.1 s — `resume(): first=2 replay=[]` |
| `ToolGapUntimedTryLockLitmusTest sc` | FAIL, 17.5 s — "Concurrent test has hung", `completed=1` |
| `ToolGapMinimizerThreadIdentityTest classic` | FAIL, 13.6 s — minimized report runs both clients on `Thread#1` |

Notes: `tests/FindingLocalOnlyLockDeleteTest.kt` and `tests/ToolGapTryLockBlocksTest.kt` were edited after the
agent's runs (15:22, logs 14:49–15:10); the re-compiled `FindingLocalOnlyLockDeleteTest` reproduced the logged
result; `ToolGapTryLockBlocksTest` was not re-run (the untimed litmus covers the same branch).
`upstream/` was not cloned; upstream files were read with `curl`/`gh api -X GET` into `/tmp`.
