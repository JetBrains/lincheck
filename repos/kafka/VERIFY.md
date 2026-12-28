# Lead verification — apache/kafka, kafka-clients 4.4.0

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass), the logs and the sources.

| Agent candidate | Lead verdict | What was re-checked |
|---|---|---|
| F1 A `wakeup()` that lands just after a timed wait expires raises no `WakeupException` at all | Confirmed: BUG-SC. `AsyncKafkaConsumer.commitSync(timeout)` registers the commit future, waits with a timeout and calls `clearTask()` in `finally` (lines 1819–1823). If `wakeup()` completes the future exceptionally after the wait has given up, it stores `null` as the pending task (`wasTriggered ? null : …`, lines 44–51 of `WakeupTrigger.java`); `clearTask()` finds nothing, nobody reads the future again, and no later call raises the exception. The test repeats the three `WakeupTrigger` calls of `commitSync` and replaces the timed wait by its last look at the future; the consumer itself needs a broker and was not run. | `WakeupTrigger.java` lines 40–63, 76–82, 137–146; `AsyncKafkaConsumer.java` lines 1814–1826; log statuses (`FindingWakeupLostAtTimeoutTest`: all three FAIL). |
| F2 One `wakeup()` raises `WakeupException` in two consecutive blocking calls and leaves a third pending | Confirmed: BUG-SC. The update function passed to `pendingTask.getAndUpdate` completes the active future — a side effect — and `getAndUpdate` re-applies the function when its compare-and-set fails. | `WakeupTrigger.java` lines 40–63; log statuses (`sc` and `jmm` FAIL; `classic` PASS — the classic checker has no switch point inside `getAndUpdate`). |
| F3 `TopicPartition.hashCode()` can return 0 | Not counted: JMM-SPEC-ONLY, as the earlier instances of this shape (two plain reads of one field; JAM21 Sometimes, Arm model Never). | Log statuses (`sc` PASS, `jmm` FAIL). |
