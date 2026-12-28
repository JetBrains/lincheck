# Re-run of the reproducers on Lincheck 64b0c39d

Date: 2026-11-25. Lincheck: [JetBrains/lincheck@64b0c39d](https://github.com/JetBrains/lincheck/commit/64b0c39de2c1c72b0ccf19fb3d4bb8567aeac391)
(branch `lincheck-4.0-prep`), built by `./setup.sh` with its default revision; the harness and the tests use `LincheckSettings`.
JDK 17.0.21 (21.0 for the repositories that need it), Linux x86-64, 8 CPUs. Only the Lincheck tests were re-run: jcstress and herd7 were not.
The logs cited by `LINCHECK-OPEN-DEFECTS.md` are kept in `review/rerun-64b0c39d-logs/<slug>/`.

## Finding reproducers (`python3 scripts/run_findings.py`)

Each run was compared with its recorded status and with the kind of failure in the recorded log (`repos/<slug>/logs`).

| Finding | Run | Expected | Got | Failure compared with the recorded log |
|---|---|---|---|---|
| F01 | `FindingMpscOfferFullTest.jmm` | FAIL | FAIL | same kind of failure |
| F02 | `FindingMpscIntQueueOfferFullTest.jmm` | FAIL | FAIL | same kind of failure |
| F03 | `FindingUnicastSubjectStaleObserverTest.jmm` | FAIL | FAIL | same kind of failure |
| F04 | `cats.effect.unsafe.WstpLostWakeupLitmusTest.jmm` | FAIL | FAIL | same kind of failure |
| F05 | `FindingBoundedCacheStoreBufferingTest.jmm` | FAIL | FAIL | same kind of failure |
| F06 | `FindingAddGatingSequencesCapacityCheckTest.jmm` | FAIL | FAIL | same kind of failure |
| F08 | `FindingSkipListStaleGetTest.jmm` | FAIL | FAIL | same kind of failure |
| F08 | `FindingSkipListStaleGetOneSidedTest.jmm` | FAIL | FAIL | same kind of failure |
| F10 | `FindingAccumulatorLostAddTest.jmm` | FAIL | FAIL | same kind of failure |
| F11 | `FindingAddGatingSequencesTest.jmm` | FAIL | FAIL | same kind of failure |
| F12 | `FindingSubscriberErrorLostTest.jmm` | FAIL | FAIL | same kind of failure |
| F13 | `FindingManyToManyPeekNotHeadTest.jmm` | FAIL | FAIL | same kind of failure |
| F13 | `FindingManyToManyPeekNullTest.jmm` | FAIL | FAIL | same kind of failure |
| F15 | `ScArrayClearVsEnqTest.jmm` | FAIL | FAIL | same kind of failure |
| F16 | `CircularBufferSeqlockTest.jmm` | FAIL | FAIL | same kind of failure |
| F17 | `BitSetGetDuringGrowLitmusTest.jmm` | FAIL | FAIL | same kind of failure |
| F17 | `FindingBitSetGetDuringGrowTest.jmm` | FAIL | FAIL | now reports the program's `ArrayIndexOutOfBoundsException` as an invalid result; the study's build ended in an internal error (L07, fixed) |
| F18 | `FindingBoundedHubSlidePollTest.jmm` | FAIL | FAIL | same kind of failure |
| F18 | `FindingBoundedHubSlidePollUpTo1Test.jmm` | FAIL | FAIL | the invalid result is found, but collecting its trace fails with a replay error (L29) |
| F19 | `RuleManagerPublicationTest.jmm` | FAIL | FAIL | same kind of failure |
| F20 | `FindingCachedPipelinePublicationTest.jmm` | FAIL | FAIL | same kind of failure |
| F21 | `ExprEvalAsStringTest.jmm` | FAIL | FAIL | same kind of failure |
| F23 | `FindingPackedArrayLastLeafLostAddTest.jmm` | FAIL | FAIL | same kind of failure |
| F24 | `FindingRingBufferOfferAllTest.classic` | FAIL | FAIL | same kind of failure |
| F24 | `FindingRingBufferOfferAllHangTest.classic` | FAIL | FAIL | same kind of failure |
| F25 | `FindingReadOnlyCheckerLostUpdateTest.classic` | FAIL | FAIL | same kind of failure |
| F26 | `FindingStaleCloseStatementLeakTest.classic` | FAIL | FAIL | same failure (the old report also had an `Iteration` header) |
| F26 | `FindingStaleCloseFastListTest.classic` | FAIL | FAIL | same failure (the old report also had an `Iteration` header) |
| F27 | `FindingRangeTruncatedTest.classic` | FAIL | FAIL | same kind of failure |
| F28 | `AdaptiveLockTwoInsidePollTest.classic` | FAIL | FAIL | same kind of failure |
| F28 | `AdaptiveLockUnlockSwapTest.classic` | FAIL | FAIL | same kind of failure |
| F29 | `FindingPackedArrayExpandLivelockTest.classic` | FAIL | FAIL | same kind of failure |
| F30 | `FindingShiftLosesRecordTest.classic` | FAIL | FAIL | same kind of failure |
| F30 | `FindingShiftStaleMaxTest.classic` | FAIL | FAIL | same kind of failure |
| F31 | `org.redisson.pubsub.FindingLockEntryLostWakeupTest.classic` | FAIL | FAIL | no recorded log to compare with |
| F32 | `FindingRuleManagerRegexCacheNpeTest.classic` | FAIL | FAIL | same kind of failure |
| F33 | `MaxConnectionIdleActiveCloseTest.classic` | FAIL | FAIL | same kind of failure |
| F33 | `MaxConnectionIdleLostTimerTest.classic` | FAIL | FAIL | same kind of failure |
| F34 | `org.apache.cassandra.net.FindingManyToOneRemoveLosesOffersTest.classic` | FAIL | FAIL | same kind of failure |
| F35 | `FindingSinkUnicastCancelNpeTest.classic` | FAIL | FAIL | same kind of failure |
| F36 | `FindingSkipListContainsKeyTest.classic` | FAIL | FAIL | same kind of failure |
| F37 | `FindingLockFreeCountWindowOfOneTest.classic` | FAIL | FAIL | same kind of failure |
| F38 | `FindingRateLimiterConfigLostUpdateTest.classic` | PASS | PASS | same kind of failure |
| F39 | `FindingSubscriberCloseNoCancelTest.classic` | FAIL | FAIL | same kind of failure |
| F40 | `FindingLostShutdownTest.sc` | FAIL | FAIL | same kind of failure |
| F41 | `FindingBufferLostElementTest.classic` | FAIL | FAIL | same kind of failure |
| F42 | `FindingPoolFactoryGetTest.classic` | FAIL | FAIL | same kind of failure |
| F43 | `FindingUnboundedHubPollUnsubscribeTest.classic` | FAIL | FAIL | same kind of failure |
| F44 | `PropertyListenerStaleLoadTest.classic` | FAIL | FAIL | same failure once `tests/resources` is on the classpath (kit fix); without it the checker fails with a `ConcurrentModificationException` in `SnapshotTracker` |
| F45 | `FindingMultiReaderHashBagTrimToSizeTest.classic` | FAIL | FAIL | same kind of failure |
| F46 | `FindingSynchronizedStackMinOptionalTest.classic` | FAIL | FAIL | same kind of failure |
| F47 | `FindingConcurrentHashMapToStringTest.classic` | FAIL | FAIL | same kind of failure |
| F48 | `OutboundMessageQueueLitmusTest.classic` | FAIL | FAIL | same kind of failure |
| F49 | `TaskQueueCloseLitmusTest.classic` | FAIL | FAIL | same kind of failure |
| F50 | `FindingWakeupLostAtTimeoutTest.classic` | FAIL | FAIL | same kind of failure |
| F51 | `WakeupTriggerTest.sc` | FAIL | FAIL | same kind of failure |
| F52 | `FindingCacheGhostEntryTest.classic` | FAIL | FAIL | same kind of failure |
| F53 | `FindingLruOrphanedEntryTest.classic` | FAIL | FAIL | no recorded log to compare with |
| F54 | `ConcurrentAwaitableCounterTest.classic` | FAIL | FAIL | same kind of failure |
| F54 | `ConcurrentAwaitableCounterLitmusTest.sc` | FAIL | FAIL | same kind of failure |
| F55 | `NullableNumericAggregatorTest.classic` | FAIL | FAIL | same kind of failure |
| F56 | `FindingAutoResizeStaleHighestTrackableTest.classic` | FAIL | FAIL | same kind of failure |
| F57 | `StringCacheResetTest.classic` | FAIL | FAIL | same kind of failure |
| F57 | `StringCacheRetrainTest.classic` | FAIL | FAIL | same failure with `-Dtomcat.util.buf.StringCache.cacheSize=4` (now recorded in `data/findings.json`); without it the checker reports a hang in `HashMap.clear()` |
| F58 | `SlidingWindowMeterTickOverlapTest.classic` | FAIL | FAIL | same kind of failure |
| F58 | `SlidingWindowMeterWipedWindowTest.classic` | FAIL | FAIL | same kind of failure |
| F59 | `com.codahale.metrics.SharedMetricRegistriesDefaultTest.classic` | FAIL | FAIL | same kind of failure |
| F60 | `FindingBitSetScanDuringClearTest.classic` | FAIL | FAIL | same failure (the old report also had an `Iteration` header) |
| F61 | `FindingBitSetCloneTrimTest.classic` | FAIL | FAIL | same kind of failure |
| F62 | `ArrayQueueStaleSlotTest.classic` | FAIL | FAIL | same kind of failure |
| F63 | `CircularBufferTwoProducersTest.classic` | FAIL | FAIL | same kind of failure |
| F64 | `FindingSinkBestEffortErrorReplayTest.classic` | FAIL | FAIL | same kind of failure |
| F65 | `FindingDequePollFirstTest.classic` | FAIL | FAIL | same kind of failure |
| F66 | `FindingSynchronizedStackGetLastTest.classic` | FAIL | FAIL | same kind of failure |
| F67 | `MetricRegistryGetOrAddVsRemoveTest.classic` | FAIL | FAIL | same kind of failure |
| F68 | `LeapArrayRollOverTest.classic` | FAIL | FAIL | same kind of failure |
| F69 | `LockFreeSlidingTimeWindowMetricsTest.classic` | FAIL | FAIL | same kind of failure |
| F70 | `FindingLruOvershootTest.classic` | FAIL | FAIL | same kind of failure |
| F71 | `FindingDynamicCompositeAgentLostRemoveTest.classic` | FAIL | FAIL | same kind of failure |
| F72 | `ArrayQueueCachedIndexTest.classic` | FAIL | FAIL | same kind of failure |
| F73 | `FindingBoundedHubPollUpToTest.classic` | FAIL | FAIL | same kind of failure |
| F74 | `FindingStaleReverseSnapshotTest.classic` | FAIL | FAIL | same kind of failure |
| F75 | `io.grpc.internal.KeepAliveEnforcerOkHttpTest.classic` | FAIL | FAIL | same kind of failure |
| F76 | `RequestVariableShutdownRaceTest.classic` | FAIL | FAIL | same kind of failure |
| F77 | `DefaultNodeSelectorLitmusTest.classic` | FAIL | FAIL | same kind of failure |
| F78 | `FindingQuantileScrapeLosesSampleTest.classic` | FAIL | FAIL | same kind of failure |
| F79 | `FindingCounterWindowRolloverTest.classic` | FAIL | FAIL | same kind of failure |
| F80 | `FindingLruPutIfAbsentNoEvictionTest.classic` | FAIL | FAIL | no recorded log to compare with |
| F81 | `FindingThreeStateBitSetGetClearTest.classic` | FAIL | FAIL | same kind of failure |
| F82 | `com.intellij.util.containers.FindingLockFreeCowListRemoveTest.classic` | FAIL | FAIL | same kind of failure |
| F83 | `FindingRecordAboveRangeAfterShiftTest.classic` | FAIL | FAIL | same kind of failure |
| F84 | `BaseModelMBeanListenersTest.classic` | FAIL | FAIL | same kind of failure |
| F85 | `LimitLatchRealThreadsTest.lostWakeupReproduces` | PASS | PASS | same kind of failure |
| F86 | `MetricRegistryChildMirrorTest.classic` | FAIL | FAIL | same kind of failure |
| F88 | `FindingSpscLinkedArrayQueueNegativeSizeTest.classic` | FAIL | FAIL | same kind of failure |

95 of 95 runs ended with the recorded status.

## Tests the testing agents marked TOOL-GAP

Every `sc` and `jmm` run of a test class whose row in `repos/<slug>/RESULT.md` has the verdict TOOL-GAP and failed,
timed out or crashed in the study, run again (`out/toolgap-logs/` of the repository, 300 s per run).
4 rows name first versions of tests that were changed afterwards and no longer exist; they were not run.
The defect column is attributed from the error in the new log and from the agent's notes.

| Test | In the study | Now | Defect |
|---|---|---|---|
| `agrona/AtomicCounterTest.jmm` | FAIL | FAIL: checker error: ? | L18 (a `long` written into a `byte[]`) |
| `agrona/AtomicCounterTest.sc` | FAIL | FAIL: checker error: ? | L18 (a `long` written into a `byte[]`) |
| `agrona/ToolGapUnsafeUnparkTest.sc` | FAIL | PASS | L17 |
| `caffeine/ExpireAfterWriteCacheTest.jmm` | FAIL | TIMEOUT | L26 |
| `caffeine/ExpireAfterWriteCacheTest.sc` | TIMEOUT (240 s) | TIMEOUT | L26 |
| `caffeine/ExpiredEntryOverwriteTest.jmm` | FAIL | TIMEOUT | L26 |
| `caffeine/ExpiredEntryOverwriteTest.sc` | TIMEOUT (120 s) | TIMEOUT | L26 |
| `caffeine/ToolGapStoreStoreFenceTest.jmm` | FAIL | PASS | L05 |
| `clojure/LazySeqTest.jmm` | FAIL | PASS | L06 |
| `clojure/LazySeqTest.sc` | FAIL | PASS | L06 |
| `coroutines/ChannelRendezvousTest.jmm` | FAIL | FAIL: checker error: Expected to replay event with label [0, 46] Write(CancellableContinuationImpl@14::delegate, 15) but got Writ | L19 |
| `coroutines/ChannelRendezvousTest.sc` | FAIL | FAIL: checker error: Expected to replay event with label [0, 44] Write(CancellableContinuationImpl@14::delegate, 15) but got Writ | L19 |
| `elasticsearch/CacheTest.jmm` | FAIL | FAIL: invalid results reported | — |
| `elasticsearch/CacheTest.sc` | FAIL | FAIL: invalid results reported | — |
| `guava/AllAsListTest.jmm` | FAIL (checker error) | PASS | L15/L16 |
| `guava/FuturesLitmusTest.jmm` | FAIL: waiters and listeners pass exhaustively, inCompletionOrder hits a checker error | FAIL: checker error: IllegalStateException: Check failed. | L20 (`Check failed`) |
| `guava/SequentialExecutorTest.jmm` | FAIL (checker error) | FAIL: checker error: Expected to replay event with label [0, 56] Read^req(SequentialExecutorTest@4::pending) but got Read^req(Seq | L15/L16 (replay) |
| `guava/SequentialExecutorTest.sc` | FAIL (checker error) | FAIL: checker error: Expected to replay event with label [0, 55] Read^req(SequentialExecutorTest@4::pending) but got Read^req(Seq | L15/L16 (replay) |
| `hdrhistogram/FindingAutoResizeStaleHighestTrackableTest.jmm` | FAIL | FAIL: checker error: IllegalStateException: Check failed. | L30 (out-of-bounds index on an `AtomicLongArray`) |
| `hdrhistogram/FindingAutoResizeStaleHighestTrackableTest.sc` | FAIL | FAIL: checker error: IllegalStateException: Check failed. | L30 (out-of-bounds index on an `AtomicLongArray`) |
| `hystrix/com.netflix.hystrix.util.RollingNumberCumulativeSumRollTest.jmm` | FAIL | FAIL: invalid results reported | — |
| `hystrix/com.netflix.hystrix.util.RollingNumberCumulativeSumRollTest.sc` | FAIL | FAIL: invalid results reported | — |
| `neo4j/FindingReadOnlyCheckerLostUpdateTest.jmm` | FAIL (checker error) | FAIL: checker error: InaccessibleObjectException: Unable to make field private final java.util.function.Supp | L25 (`InaccessibleObjectException` for a field of `Collectors$CollectorImpl`) |
| `neo4j/FindingReadOnlyCheckerLostUpdateTest.sc` | FAIL (checker error) | FAIL: checker error: InaccessibleObjectException: Unable to make field private final java.util.function.Supp | L25 (`InaccessibleObjectException` for a field of `Collectors$CollectorImpl`) |
| `neo4j/FindingStaleReverseSnapshotTest.jmm` | FAIL (checker error) | FAIL: test assertion: java.lang.IllegalStateException: reverseSnapshot() does not reflect the sequence: [(a) set(5,meta): gapFree=5 | — |
| `neo4j/FindingStaleReverseSnapshotTest.sc` | FAIL (checker error) | FAIL: test assertion: java.lang.IllegalStateException: reverseSnapshot() does not reflect the sequence: [(a) set(5,meta): gapFree=5 | — |
| `neo4j/OutOfOrderSequenceTest.jmm` | FAIL (checker error) | PASS | L09 |
| `neo4j/OutOfOrderSequenceTest.sc` | FAIL (checker error) | PASS | L09 |
| `pulsar/ConcurrentLongHashMapTest.jmm` | FAIL | PASS | L07, L08, L09 |
| `pulsar/ConcurrentLongHashMapTest.sc` | FAIL | PASS | L07, L08, L09 |
| `pulsar/ConcurrentLongLongPairHashMapTest.jmm` | FAIL (second scenario) | PASS | L07, L08, L09 |
| `resilience4j/FindingBulkheadEventFlagTest.jmm` | FAIL (checker error) | FAIL: checker error: Expected to replay event with label [1, 45] Write(BulkheadOnCallPermittedEvent@24::creationTime, 25) but got | L15 (replay) |
| `resilience4j/LockFreeFixedSizeSlidingWindowMetricsTest.jmm` | FAIL (checker error, G2) | PASS | L02 |
| `resilience4j/LockFreeFixedSizeSlidingWindowMetricsTest.sc` | FAIL (checker error, G2) | PASS | L02 |
| `resilience4j/LockFreeSlidingTimeWindowMetricsTest.sc` | FAIL (checker error, G2) | TIMEOUT | L26 |
| `resilience4j/ToolGapClassicUpdateAndGetTest.sc` | FAIL (correct) | FAIL: invalid results reported | L24 (classic: no switch point at `updateAndGet`) |
| `resilience4j/ToolGapClonedArrayValueTest.sc` | FAIL (checker error) | PASS | L15 (array clone) |
| `resilience4j/ToolGapEnumValuesTest.sc` | FAIL (checker error) | PASS | L16 (`Enum.values()`) |
| `resilience4j/ToolGapJdkAllocatedValueTest.sc` | FAIL (checker error) | FAIL: checker error: Expected to replay event with label [0, 7] Write(DurationBox@5::duration, 6) but got Write(DurationBox@5::du | L15 (`Duration.ofSeconds`) |
| `rxjava/VolatileSizeArrayListTest.sc` | FAIL | FAIL: invalid results reported | — |
| `scala/LazyListTest.jmm` | FAIL: checker internal error (G3), no verdict | FAIL: checker error: Expected to replay event with label [0, 28] Read^req(CountingElement@5::evaluations) but got Read^req(scala. | L15/L16 (replay) |
| `scala/LazyListTest.sc` | FAIL: checker internal error (G3), no verdict | FAIL: checker error: Expected to replay event with label [0, 28] Read^req(CountingElement@5::evaluations) but got Read^req(scala. | L15/L16 (replay) |
| `spring/ToolGapLambdaCaptureTest.sc` | FAIL | FAIL: checker error: Expected to replay event with label [0, 7] Read^req(ToolGapLambdaCaptureTest@4::calls) but got Read^req(Tool | L16 (object captured by a lambda) |
| `spring/ToolGapOpaqueAllocationTest.sc` | FAIL | FAIL: checker error: Expected to replay event with label [0, 6] Write(ToolGapOpaqueAllocationTest@4::buffer, 6) but got Write(Too | L15 (replay) |
| `tomcat/BaseModelMBeanListenersTest.jmm` | FAIL — internal error of the checker, no verdict | FAIL: invalid results reported | — |
| `tomcat/BaseModelMBeanListenersTest.sc` | FAIL (21 invocations) | FAIL: invalid results reported | — |
| `tomcat/StringCacheResetTest.jmm` | FAIL — internal error of the checker, no verdict | FAIL: invalid results reported | — |
| `tomcat/StringCacheResetTest.sc` | FAIL — internal error of the checker, no verdict | FAIL: invalid results reported | — |

Outcome: 17 checker error, 14 PASS, 12 failure of the tested code reported (not re-verified), 5 TIMEOUT (48 runs).

## Review of the 12 runs that now report a failure of the tested code (2026-11-26)

Each failure report of the re-run (`review/rerun-64b0c39d-logs/<slug>/`) was compared with the findings and verdicts of
the study and explained from its trace. Three extra runs were made on Lincheck 64b0c39d for the Hystrix case:
`RollingNumberCumulativeSumRollNoYieldTest.classic` (FAIL) and `RollingNumberCumulativeSumReplayTest.replay`
(FAIL; a single-threaded replay on the plain JVM), whose logs are in `repos/hystrix/logs/`.

| Runs | What the report shows | Verdict |
|---|---|---|
| `elasticsearch/CacheTest` `sc`, `jmm` | `put(1,1) ‖ invalidate(1)` leaves `count() = 1` with no mapping and no notification; under `sc` also `put ‖ put` with `count() = 2` | **F52**, its `put` variants, which the study had shown with the classic checker only; no new finding |
| `hystrix/RollingNumberCumulativeSumRollTest` `sc`, `jmm` | after `tick(); increment() ‖ increment()`, `getCumulativeSum() = 1` | **new finding F89**: the study's report had the verdict `BY-DESIGN`; with default options and a plain-JVM replay it is a lost count, not an inexact bucket (see F89) |
| `neo4j/FindingStaleReverseSnapshotTest` `sc`, `jmm` | `reverseSnapshot() does not reflect the sequence` | **F74** (single thread), now also under the experimental checker; no new finding |
| `resilience4j/ToolGapClassicUpdateAndGetTest` `sc` | `setA(5) ‖ setB(7)` then `get(): a=0 b=7` on a JDK `AtomicReference` | the probe's intended result: the experimental checker sees the race that the classic one misses (L24); not a library finding |
| `rxjava/VolatileSizeArrayListTest` `sc` | one thread: `add(2)`, then `first(): 1` | **`LINCHECK-FALSE-POSITIVE` (tool)**: the list's own `get(int)` is answered with the `AtomicInteger` it extends; L22 is only partly fixed |
| `tomcat/BaseModelMBeanListenersTest` `sc` | `add1() ‖ add2()`, then `send(): 1` | **F84** under the experimental checker too |
| `tomcat/BaseModelMBeanListenersTest` `jmm` | `add1()` throws `ArrayIndexOutOfBoundsException` from `ArrayList.add` | **`LINCHECK-FALSE-POSITIVE` (model, L10)**: under the list's monitor the creating thread reads the new `size` with its own stale `elementData`, although the other thread replaced it after reading that write; JAM21, x86 and Arm forbid it |
| `tomcat/StringCacheResetTest` `sc`, `jmm` | `toStringAb()` throws `NullPointerException` while `reset()` runs | **F57** under the experimental checker too (the study's sc/jmm runs ended in a checker error) |

Outcome: one new finding (F89), two new false reports caused by Lincheck (`data/rejected-candidates.json`), L22
reopened as partly fixed; the other runs confirm F52, F57, F74 and F84 under more checkers.
