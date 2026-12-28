# Lead verification — resilience4j/resilience4j 2.4.0

Checked on 2026-11-18 against the agent's `RESULT.md`, the tests, the logs and the sources.

| Agent finding | Lead verdict | What was re-checked |
|---|---|---|
| F1 `EventProcessor.hasConsumers()` reads the plain flag `consumerRegistered` without the lock | Kept as JMM-SPEC-ONLY rather than a bug: the reported outcome needs two reads of one plain field by the same thread to go backwards in time, which no hardware does and a JIT would have to construct. The data race itself is real, and the flag is already gone on upstream master (PR #2335). | Agent's graph description; not re-run. |
| F2 `AtomicRateLimiter.changeLimitForPeriod` ‖ `changeTimeoutDuration` lose one of the two changes | Confirmed: BUG-SC. Both methods build the new config from `state.get().config` outside the update loop and install it whole. | Source lines 88–110; jcstress log: 2,376,466 lost updates in 143,929,728 samples (1.65%). |
| F3 `LockFreeFixedSizeSlidingWindowMetrics(1)`: second `record` throws `NullPointerException` | Confirmed: sequential bug. With one node `head.next` is null, and the head CAS installs it as the new head. | Source lines 86–125; `FindingLockFreeCountWindowOfOneTest.classic.log`; `CircuitBreakerConfig` Javadoc line 636 ("must be greater than 0"). |
| F4 `LockFreeSlidingTimeWindowMetrics` loses a recorded call | Accepted as reported, known upstream (#2574, fix PR #2575 open); shown by the classic checker only. | Not re-derived. |
