# Lead verification — Kotlin/kotlinx.coroutines, kotlinx-coroutines-core 1.11.0

Checked on 2026-11-18 against the agent's `RESULT.md` (a scouting pass) and the log statuses.
No finding came out of this repository.

| Agent result | Lead verdict | What was re-checked |
|---|---|---|
| `WorkQueue`, `LockFreeLinkedList`, `StateFlowImpl`: all scenarios and litmus programs pass under `jmm` | No finding. The `StateFlow` and `WorkQueue` litmus programs were explored exhaustively; for the Lincheck-style parts it is not known. | Log statuses. |
| `BufferedChannel`: passes on small samples | No finding, and weak evidence: 13 to 214 executions per program, one of two legal outcomes reached, 15 executions per scenario for the unlimited channel. | Log statuses. |
| T1 a coroutine started with `startCoroutine` inside checked code crashes the checker; T2 Lincheck's own suspending operations fail under the event-structure checker with a replay error | Accepted as reported; added to the Lincheck notes. | Statuses of `ChannelRendezvousTest` (`classic` PASS, `sc`/`jmm` FAIL with the internal error). |
