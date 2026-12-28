# thingsboard — verification (github:thingsboard/thingsboard@03fddb46, the head of `master` on 2026-12-12)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `TbActorMailbox` loses a message told while the actor is being stopped (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Copied files and stubs against upstream; source of `enqueue`/`tryProcessQueue`/`destroy`; who tells and who stops; what the consumer does after the pack timeout, per queue strategy; classic re-run: FAIL; new real-thread test: 1,706 of 5,000,000 messages lost; contract; upstream (issues, PRs, v4.4.2, master) |
| F2 `TbMsgPackProcessingContext`: the consumer commits a pack although one of its messages failed (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Copied files and stubs against upstream; source of `onFailure`/`onSuccess`; the consumer's decision (`TbRuleEngineQueueConsumerManager`, `TbRuleEngineProcessingResult`, `TbRuleEngineProcessingStrategyFactory`); default queue configuration and the docs page; classic re-run: FAIL; new real-thread test with the consumer's blocking `await(2000 ms)`: 2,269 of 2,532,982 packs committed; upstream |
| Tool gap 1: `sc`/`jmm` too slow for `CaffeineTbTransactionalCache` and the first pack test | genuine, **L26** | The logs (no re-run) |
| Tool gap 2: a first `sc` run said "Invalid interleaving found" for a cache scenario and timed out in the minimizer | **unreproduced**, not a demonstrated defect (most likely an invocation timeout of the slow exploration, L26) | The logs, the Lincheck sources of the message, of the minimizer and of the deterministic `SecureRandom`; the exhaustive `sc` run of the same scenario |

Both findings are plain interleavings on atomic, volatile and concurrent-collection accesses, and both fail under the
classic checker and on real threads without Lincheck. No shape of addendum §B1 or §B3 is involved: every object under
test is created per invocation (per trial on real threads), and the racing fields belong to the library classes.
No log contains `VerifyError`, `Failed to retransform` or a replay error.

## Copied files and stubs

Every file under `java-src/` was fetched from `raw.githubusercontent.com/thingsboard/thingsboard/03fddb46…` (GET)
and diffed:
- 19 files are byte-identical (the actor interfaces, `TbActorMsg`, `TbActorStopReason`, `RecoveryAware`,
  `TbRuleEngineSubmitStrategy`, the queue message classes, the cache interfaces).
- 15 differ only by the Lombok code the agent wrote by hand, always appended to one existing line, so all other line
  numbers are upstream's: `TbActorMailbox` (lines 25, 47), `TbMsgPackProcessingContext` (25, 151), `Dispatcher` (13),
  `InitFailureStrategy` (14), `ProcessFailureStrategy` (12), `TbActorSystemSettings` (12), `RuleNodeInfo` (11),
  `TbRuleNodeProfilerInfo` (16), `TbRuleEngineProcessingResult` (24), `TbMsgProfilerInfo` (16),
  `CaffeineTbTransactionalCache` (32), `CaffeineTbCacheTransaction` (18, 28), `SimpleTbCacheValueWrapper` (14),
  `MqttOrderedAcknowledgementCtx` (28, 35, 117). Each expansion is a `log` field, plain getters/setters or the
  constructor that assigns the final fields, as Lombok generates them; no `equals`/`hashCode`/`toString` is used by
  the tested paths. `MsgType`: lines 7-9, three imports used only by Javadoc `{@link}`s, blanked.
- Stubs: `TransportProtos.ToRuleEngineMsg` (a type argument; the tests store `null` payloads, and neither the context
  nor the result reads them), `EntityType` (an opaque value in `TbActorId`), `TenantId` (the key of `exceptionsMap`,
  equality by UUID as upstream), `RuleNodeId` (profiler only, off without a debug logger),
  `RuleEngineException` (stored in `exceptionsMap` only; upstream additionally records a timestamp).
  None of them takes part in the racing code: F1 touches only the mailbox's own fields and queues; F2's racing lines
  (`TbMsgPackProcessingContext.java:81-84`, `:67-74`, `TbRuleEngineProcessingResult.java:30`) touch only
  `pendingMap`, `pendingCount`, `failedMap`, `successMap` and the latch. No stub or expansion can create the failures.

## F1. TbActorMailbox loses a message told while the actor is being stopped: neither processed nor passed to onTbActorStopped

**Source** (`java-src/org/thingsboard/server/actors/TbActorMailbox.java`, identical to upstream except the Lombok lines).
- `enqueue` (lines 95-118): `destroyInProgress.get()` (line 96, `AtomicBoolean`), then `highPriorityMsgs.add` /
  `normalPriorityMsgs.add` (lines 98/100, `ConcurrentLinkedQueue`), then `tryProcessQueue(true)` (line 102). If the
  flag is already set, `msg.onTbActorStopped(stopReason)` (lines 104-116).
- `tryProcessQueue` (lines 120-134) schedules `processMailbox` only if `ready.get() == READY` (line 121).
- `destroy` (lines 225-246): `stopReason` (226-228), `destroyInProgress.set(true)` (229), then a task on the dispatcher
  that sets `ready` to `NOT_READY` (232), calls `actor.destroy` (233) and drains both queues into `onTbActorStopped`
  (234-241).
- A sender that passed line 96 before line 229 and links its message after the drain finds `ready == false` and
  schedules nothing. Nothing reads the queues again: `DefaultTbActorSystem.stop` removed the mailbox from its map
  before `destroy` (`DefaultTbActorSystem.java:198-201`). The same holds for `tellWithHighPriority` (line 98).
  Check-then-act on atomics; no reordering involved. The agent's explanation is right.

**Threads.** `enqueue` runs on the sender's thread: any actor's dispatcher thread, a rule node's asynchronous callback
thread (`DefaultTbContext.tellNext`/`tellFailure` tell the rule chain actor directly, `DefaultTbContext.java:194, 399`;
`TelemetryNodeCallback.java:20-26` calls them from a Guava future callback), the queue consumer's thread
(`TbRuleEngineQueueConsumerManager.java:196`), transport and API threads. `destroy` runs on the stopping actor's
thread (e.g. the tenant actor stops its rule chains when the tenant moves to another server or rule-engine execution
is disabled: `TenantActor.java:297-300, 325-327`, `RuleChainManagerActor.java:63`), and the drain task on a thread of
the stopped actor's dispatcher, a work-stealing pool (`DefaultActorService.java:113`). The agent's example
(`RuleChainActorMessageProcessor.java:240, 259`) was wrong: those lines are a rule chain actor telling its parent,
the tenant actor; corrected in the explanation.

**Contract.** `TbActorMsg.java:12-17`: "Executed when the target TbActor is stopped or destroyed. For example, rule
node failed to initialize or removed from rule chain. Implementation should cleanup the resources." The mailbox
implements both sides (lines 104-116 and 234-241): every message is either processed or handed to
`onTbActorStopped`. Only the rule-engine messages override it (code search of the repository: `QueueToRuleEngineMsg`,
`TbToRuleNodeActorMsg`, `TbToRuleChainActorMsg`, `RuleNodeToRuleChainTellNextMsg`); each fails its `TbMsgCallback`
there (`QueueToRuleEngineMsg.java:52`, `TbToRuleNodeActorMsg.java:27`, `TbToRuleChainActorMsg.java:35`,
`RuleNodeToRuleChainTellNextMsg.java:47`). For all other messages the default is a no-op, so losing them changes
nothing.

**Effect after the timeout.** A lost rule-engine message never calls back. The consumer's
`packCtx.await(packProcessingTimeout)` returns `false` after the full timeout (2000 ms for all three default queues,
`DefaultSystemDataLoaderService.java:263, 287, 310`), the result is a timeout (`TbRuleEngineQueueConsumerManager.java:131-133`),
and the message is still in `pendingMap`, i.e. counted as timed out, not failed. Then
(`TbRuleEngineProcessingStrategyFactory.java`):
- HighPriority, "Retry failed and timeout" with unlimited retries (`DefaultSystemDataLoaderService.java:293-294`;
  factory lines 35-36, 83, 97-98): the message is resubmitted, as it would be after a failure, 2 s later.
- Main, "Skip all failures" (`DefaultSystemDataLoaderService.java:269`; `SkipStrategy`, lines 148-160): the pack is
  committed, as it would be after a failure.
- A queue configured with "Retry failed" (lines 31-32): timed-out messages are not reprocessed (lines 97-101) and an
  empty reprocess map commits (lines 107-111): the message is dropped, although a failure would have been retried.
  The docs list this strategy as "Retry failed messages only | Ignore timeouts".

**Evidence.** classic re-run: FAIL, `processed=[] stopped=[] lost=[2]`, the switch inside
`ConcurrentLinkedQueue.offer` after the check and before the node is linked
(`out/verify-logs/org.thingsboard.server.actors.FindingMailboxLostMessageTest.classic.log`), as in the agent's logs
(classic, sc, jmm). New real-thread test without Lincheck, `tests/FindingMailboxLostMessageRealThreadsTest.kt`: per
trial a fresh initialised mailbox; a sender thread tells message 2 while the test thread runs `destroy(null)` and the
dispatcher's tasks; nothing pauses a thread on purpose. Result: `trials=5000000 lost=1706 (first at trial 199)
processed=4816192 stopped=182102`, FAIL
(`out/verify-logs/org.thingsboard.server.actors.FindingMailboxLostMessageRealThreadsTest.realThreads.log`).

**Upstream.** Not found: GitHub issue and PR searches for `TbActorMailbox`, `destroyInProgress`, `onTbActorStopped`,
`mailbox destroy race` (the hits are unrelated: #4888 asks about `ProcessFailureStrategy`). `TbActorMailbox.java` is
the same in the newest release v4.4.2 (2026-12-09) and on `master`, whose head is still 03fddb46; its last change
(81c154ca, 2026-10-18) added a broadcast method.

**Severity: high.** The reproducer shows a message lost from the mailbox: neither processed nor stopped, so the stop
notification (the callback's failure) is lost. In the default queues the pack timeout recovers it, after stalling the
partition's consumer for the whole timeout; under the documented "Retry failed" strategy the message is dropped
instead of retried.

## F2. TbMsgPackProcessingContext: the consumer commits a rule-engine pack although one of its messages failed

**Source** (`java-src/org/thingsboard/server/service/queue/TbMsgPackProcessingContext.java`, identical to upstream
except the Lombok lines).
- `onFailure` (lines 78-90): `pendingMap.remove(id)` (81), `pendingCount.decrementAndGet() == 0` (83),
  `failedMap.put(id, msg)` (84), `exceptionsMap.putIfAbsent` (85), `countDown` if it was the last (87-89).
- `onSuccess` (lines 64-76): remove (67), decrement (69), `successMap.put` (70), `countDown` if last (73-75).
- Between lines 83 and 84 the failed message is in neither map. If the last other message's `onSuccess` runs there, it
  opens the latch.

**Consumer.** `TbRuleEngineQueueConsumerManager.processMsgs` (upstream at 03fddb46, lines 120-157):
`timeout = !packCtx.await(queue.getPackProcessingTimeout(), MILLISECONDS)` (131), `result = new
TbRuleEngineProcessingResult(queue.getName(), timeout, packCtx)` (133), `decision = ackStrategy.analyze(result)` (142),
then `if (decision.isCommit()) { submitStrategy.stop(); consumer.commit(); break; }` (149-152), else
`submitStrategy.update(decision.getReprocessMap())` (154). The result's `success` is fixed in its constructor:
`!timeout && ctx.getPendingMap().isEmpty() && ctx.getFailedMap().isEmpty()` (`TbRuleEngineProcessingResult.java:30`).
Every `RetryStrategy` returns a commit decision when `result.isSuccess()` (`TbRuleEngineProcessingStrategyFactory.java:74-76`);
`SkipStrategy` always commits (148-160). A `failedMap.put` that lands after line 133 changes only the log at line 137.
The test's `analyze()` (`tests/PackSupport.kt:53-60`) does exactly lines 131-133 and reads `isSuccess`.

**Contract.** https://thingsboard.io/docs/user-guide/rule-engine-2-5/queues/ (fetched 2026-12-12): "Processing
strategy collects all results for the pack. If all succeeded — ack the pack and commit the queue offset. If any
failed/timed out — loop back to submit strategy to resubmit only the failed messages."; the strategy table: "Retry
failed and timeout | Retry both | Retry both"; the default queues: "HighPriority | Burst | Retry failed and timeout |
Alarms, notifications, and critical steps — retries until success". The installer creates HighPriority with
`RETRY_FAILED_AND_TIMED_OUT`, retries 0 (`DefaultSystemDataLoaderService.java:292-294`), and 0 means no limit
(`maxRetries > 0 && …`, factory line 83). The SequentialByOriginator queue it creates also retries failures
(`RETRY_FAILED_AND_TIMED_OUT`, 3 retries, lines 317-318; the docs' table says "Skip all failures" for it).
Main uses "Skip all failures" (line 269); there F2 changes nothing.

**Evidence.** classic re-run: FAIL, `analyze(): commit [0,1,0]`; the switch is inside thread 1's `failedMap.put`, after
its decrement to 1 (`out/verify-logs/FindingPackCommitsFailedMessageTest.classic.log`), as in the agent's logs
(classic, sc, jmm). New real-thread test without Lincheck, `tests/FindingPackCommitsFailedMessageRealThreadsTest.kt`:
per trial a fresh pack of three messages (message 2 completed earlier); a "failer" thread fails message 0, a
"succeeder" thread completes message 1 once message 0 has left `pendingMap`, the test thread is the consumer; nothing
pauses a thread on purpose; after both callbacks return, message 0 is in `failedMap` in every trial (checked).
- `realThreadsBlockingAwait`, the consumer blocking in `await(2000, MILLISECONDS)` like the real one:
  `trials=2532982 commit=2269 (first at trial 17)`, FAIL
  (`out/verify-logs/FindingPackCommitsFailedMessageRealThreadsTest.realThreadsBlockingAwait.log`).
- `realThreads`, the consumer polling `await(0)`: `trials=5000000 commit=90553 (first at trial 43)`, FAIL
  (`out/verify-logs/FindingPackCommitsFailedMessageRealThreadsTest.realThreads.log`; run before the method was split
  into the two variants, same code).

**Upstream.** Not found: issue and PR searches for `TbMsgPackProcessingContext`, `failedMap`, `pendingCount`,
`failed message committed retry` (hits unrelated). `TbMsgPackProcessingContext.java` is the same in v4.4.2 and on
`master` (03fddb46). The sibling `org.thingsboard.server.queue.util.TbPackProcessingContext` has the same order
(agent's inventory); its users only log the failed map.

**Severity: high.** The context reports a pack as successful although one of its messages failed: the consumer commits
the offset and the failed message never gets the retry the HighPriority queue promises ("retries until success").

## Tool gaps

**1. Slow exploration of lock-heavy code — genuine, L26.** From the logs (no re-run):
`CaffeineTbTransactionalCacheTest` `jmm` TIMEOUT at 120 s inside scenario 1 of 6, `sc` (re-run) TIMEOUT at 120 s in
scenario 3 after passing 1 and 2, `classic` PASS, 2400 invocations in 112.6 s; scenario 1 alone under `sc`
(`CaffeineTbTransactionalCacheScenarioTest`): 42 executions, exhausted, in 111.2 s, about 2.6 s per execution.
The first `TbMsgPackProcessingContextTest` (2 × 2, 10 × 1000): `sc` and `jmm` TIMEOUT in scenario 6 of 10, `classic`
PASS, 8156 invocations in 95.3 s (`out/logs/first-run/`). No thread dump, no wrong verdict: only time.

**2. "Invalid interleaving found" in the first `sc` run of the cache test — unreproduced.**
`out/logs/first-run/CaffeineTbTransactionalCacheTest.sc.log` shows the message after scenario 1, two minimization
candidates, and the 120 s timeout. The message is printed for any `LincheckFailure` of a random scenario before
minimization (`lincheck-src/.../scenario/ExecutionScenarioChecker.kt:87-98`, `Reporter.kt:32-35`), so the log does not
say which failure it was. What it cannot be:
- L15/L29 or the agent's random-UUID guess: under the model checkers `SecureRandom.nextBytes`, which
  `UUID.randomUUID()` calls, is replaced by a generator seeded by the thread id, and its bytes are saved and replayed
  (`strategy/nativecalls/DeterministicRandomMethodDescriptor.kt:38-42, 101-110`; `strategy/managed/RandomTracker.kt:64`).
  And the same scenario, in which every `read()` keys `HashMap`s and `HashSet`s by such UUIDs, was explored
  exhaustively under `sc` (42 executions) without a replay error or a failure.
- L23: a false negative; it cannot produce a failure.
- The minimizer: it explains only the TIMEOUT that followed the failure (each candidate is another slow `sc` run).
The same test code and scenario passed in the re-run, so the failure depended on the run, not on the exploration.
The one run-dependent input left is time: the likeliest cause is the 30 s invocation timeout
(`LincheckSettings.kt:947`) hit by one execution of this slow exploration (L26) on the shared machine. That is a
plausible reading, not a demonstration; recorded as unreproduced, not as a defect. No run was spent on it.

The agent's other note (the first random `TbActorMailboxTest` timed out in the minimizer under all three checkers,
`out/logs/first-run/`) is a slow minimization of a real failure (F1), not a tool defect.

## Runs (7 `hunt-*` calls; no jcstress, no herd)

1. `bin/hunt-compile repos/thingsboard tests/FindingPackCommitsFailedMessageRealThreadsTest.kt tests/FindingMailboxLostMessageRealThreadsTest.kt`: compiled.
2. `hunt-run … org.thingsboard.server.actors.FindingMailboxLostMessageTest classic 120`: FAIL (4.1 s).
3. `hunt-run … FindingPackCommitsFailedMessageTest classic 120`: FAIL (5.8 s).
4. `hunt-run … FindingPackCommitsFailedMessageRealThreadsTest realThreads 120`: FAIL (40.8 s), 90,553 of 5,000,000.
5. `bin/hunt-compile … FindingPackCommitsFailedMessageRealThreadsTest.kt` (added the blocking variant): compiled.
6. `hunt-run … FindingPackCommitsFailedMessageRealThreadsTest realThreadsBlockingAwait 120`: FAIL (45.3 s), 2,269 of 2,532,982.
7. `hunt-run … org.thingsboard.server.actors.FindingMailboxLostMessageRealThreadsTest realThreads 120`: FAIL (12.6 s), 1,706 of 5,000,000.

All with `HUNT_LOG_DIR=repos/thingsboard/out/verify-logs`. Upstream files were read with `curl` from
`raw.githubusercontent.com` at 03fddb46 and v4.4.2 into `upstream/` (deleted afterwards); issues, PRs, releases and
commits with `gh api -X GET`.

Corrected in place: `explanations/F1.md` (the reachability example, what happens after the pack timeout, the
real-thread result), `explanations/F2.md` (the installer's lines 292-294 instead of 288-293, unlimited retries, the
real-thread results). The stories were correct; both pass `--check-story`.
