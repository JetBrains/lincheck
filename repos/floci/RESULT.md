# floci-io/floci — github:floci-io/floci@03a5a482bf1f230f2259d2dfd1a9c8503a77aba2 (+ io.floci:floci-core:0.1.0 sources)

floci is a local AWS emulator (a Quarkus application), not a library: the upstream sources at the pinned commit
(a sparse clone; `main` had moved on to 67499fa4 by then, and the two files of the findings are still unchanged on
`main` 22f47e16 of 2026-12-12). Its storage layer comes from `io.floci:floci-core:0.1.0`, whose class files are
Java 25 (version 69), so its eight storage sources were taken from the sources jar on Maven Central.
JDK 17. The tested classes and what they need are copied unmodified into `java-src/` and compiled with
`hunt-javac` into `lib/local-src.jar` (46 classes); none of the chosen files uses Java 22+ syntax.
Dependencies (`coordinates.txt`, `fetch-commands.txt`): jboss-logging 3.6.3.Final, Jackson 3.1.9
(`tools.jackson.core`), jakarta.enterprise.cdi-api 4.1.0, jakarta.inject-api 2.0.1, jakarta.annotation-api 3.0.0.
Every run used `HUNT_JVM_ARGS="-Dorg.jboss.logging.provider=jdk
-Djava.util.logging.config.file=./repos/floci/logging.properties"` (all logging off).

Budget: 10 of 18 `hunt-*` calls (one `hunt-fetch` failed: the parent POM of cdi-api 5.0.0 is missing on Central,
so cdi-api 4.1.0 is used); no jcstress run (no relaxed-memory candidate); herd not run.

Stubs (in `java-src/`, each marked "Hunt stub"; the other 23 files are byte-identical to upstream):
- `io/quarkus/runtime/annotations/RegisterForReflection.java`: an empty annotation, needed only to compile the
  model classes.
- `io/floci/aws/core/common/RequestContext.java`: `getAccountId()` throws; never called, since
  `AccountAwareStorageBackend.inMemory` passes no request context.
- `io/floci/aws/core/storage/StorageFactory.java`: `create(...)` throws; only the `@Inject` constructor of
  `WaitConditionSignals` calls it, the tests use the no-argument one.
- `io/floci/aws/config/EmulatorConfig.java`: an interface with the two Lambda limits; the tests use the limiter's
  constructor with explicit limits.
- `io/floci/aws/core/common/docker/ContainerLifecycleManager.java`: no-op `stopAndRemove` and
  `stopAndRemoveStrict` in place of Docker; the tests subclass it (`RecordingLifecycle`) to record the stopped ids.
- `io/floci/aws/core/common/docker/SidecarHealthHelper.java`: `probeHealth` returns true and `waitForHealth`
  returns at once, in place of the HTTP probe of the sidecar container.

## Scope
The survey read every production class of the 4044 Java files under `src/main/java` that uses `synchronized`,
`volatile`, atomics, explicit locks, `wait`/`notify`, blocking queues or concurrent maps with compound operations
(29 classes, `## Inventory`). Most of them are tied to Docker, sockets, files, their own executors, or a timed
`Object.wait`, which every checker mishandles (GUIDE-RUN3 §6). The four tested ones are the self-contained
primitives with a documented concurrency contract:
- `WaitConditionSignals`: the CloudFormation wait conditions; `DeleteStack` relies on `cancel` to end a wait that
  can otherwise hold a stack for 12 hours.
- `PerKeyContainerPool`: one sidecar container per CodeArtifact repository; its comments describe a
  register-vs-reset race that two upstream PRs (#4411, #4447) set out to close.
- `KeyedWriteLocks`: reference-counted per-key semaphores (EcrService).
- `LambdaConcurrencyLimiter`: the reserved and unreserved concurrency of Lambda functions.

Left out (details in the inventory): the SQS queue `GuardedMessageQueue` (Java 22 unnamed variables, JDK 21 APIs,
UUID and HMAC receipt handles), the long poll of `SqsService` and the other classes built on a timed wait, the
Lambda warm pools (Docker), the file storage, and the classes that start their own threads.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `io.floci.aws.services.cloudformation.WaitConditionSignals` | registry | ConcurrentHashMap of per-stack concurrent key sets (`computeIfAbsent(...).add`, `computeIfPresent` removal) + `synchronized`/`notifyAll` on each handle + timed wait | `tests/FindingWaitCancelLostTest.kt` |
| `io.floci.aws.core.common.docker.PerKeyContainerPool` | pool | ConcurrentHashMap of containers + per-key start-lock objects (`synchronized`) + `AtomicLong` generation + `volatile` refusal flag | `tests/FindingStopAllLeakTest.kt`, `tests/PerKeyContainerPoolResetTest.kt` |
| `io.floci.aws.core.common.concurrent.KeyedWriteLocks` | lock | reference-counted `Semaphore(1)` per key in a ConcurrentHashMap, entries created and removed in `compute()` | `tests/KeyedWriteLocksTest.kt` |
| `io.floci.aws.services.lambda.LambdaConcurrencyLimiter` | rate limiter | CAS loops on `AtomicInteger` counters in ConcurrentHashMaps + `synchronized` validate-then-set | `tests/LambdaConcurrencyLimiterTest.kt` |
| `io.floci.aws.core.common.concurrent.WorkerResetFence` | lock | `synchronized` + timed `Object.wait`/`notifyAll` + `volatile` | no: timed `Object.wait` in both loops (lines 71, 117), a §6 tool gap; correct by reading |
| `io.floci.aws.core.common.concurrent.KeyedWorkQueue` | queue | `synchronized` per-key queues drained by an executor of virtual threads | no: creates its own virtual-thread executor |
| `io.floci.aws.core.common.concurrent.VersionedSignal` | other | `synchronized` version counter + `notifyAll` + `TimeUnit.timedWait` | no: timed `Object.wait` (line 27) |
| `io.floci.aws.core.common.docker.DockerCircuitBreaker` | state machine | `AtomicBoolean`/`AtomicInteger` + `volatile` + `synchronized` + own `ScheduledExecutorService` | no: probes Docker on its own scheduler thread |
| `io.floci.aws.core.common.SweepWorker` | scheduler | `ReentrantLock` + `volatile` + `ScheduledExecutorService` | no: runs on its own scheduler thread; correct by reading |
| `io.floci.aws.core.common.MemoizedSupplier` | lazy init | one `volatile` field, unsynchronised resolution | no: "Concurrent first callers may resolve more than once" (its Javadoc): by design |
| `io.floci.aws.core.storage.AccountAwareStorageBackend` | map | `synchronized` + ConcurrentHashMap owner tracking + `volatile` | no: over the budget of four; compiled as the store of `WaitConditionSignals` |
| `io.floci.core.storage.InMemoryStorage` (floci-core 0.1.0) | map | `synchronized` writers + `volatile` ConcurrentHashMap replaced by a copy in `apply` | no: another artifact; used only as a store under test |
| `io.floci.aws.services.sqs.GuardedMessageQueue` | queue | `ReentrantLock` + `volatile` closed flag + persistent message list | no: Java 22 unnamed variables and JDK 21 APIs (no JDK 17 compile), UUID and HMAC receipt handles |
| `io.floci.aws.services.sqs.MessageList` | queue | immutable list, confined to `GuardedMessageQueue`'s lock | no: no concurrency of its own |
| `io.floci.aws.services.sqs.SqsService` (long poll) | other | `synchronized` + timed `Object.wait`/`notifyAll` per queue (lines 1552, 1639) | no: timed wait, and the whole service |
| `io.floci.aws.services.stepfunctions.HistoryChain` | other | `synchronized` + `AtomicLong`/`AtomicBoolean` + `volatile` | no: needs the ASL executor; atomic by construction |
| `io.floci.aws.services.stepfunctions.model.ExecutionStatusSubscription` | future | `synchronized` + `notifyAll` + `timedWait` | no: timed wait |
| `io.floci.aws.services.lambda.WarmPool` | pool | `synchronized` + ConcurrentHashMap + `CountDownLatch` + `timedWait` + `ScheduledExecutorService` | no: needs the Docker container launcher; timed waits |
| `io.floci.aws.services.lambda.ProvisionedConcurrencyPool` | pool | `synchronized` + `CountDownLatch` + `timedWait` + own executors (virtual threads) | no: Docker launcher, own executors, timed waits |
| `io.floci.aws.services.lambda.ResponseChunkQueue` | queue | `LinkedBlockingQueue` + `volatile` flag | no: a JDK queue and a flag, nothing of its own |
| `io.floci.aws.services.bedrockruntime.backend.CliSlots` | rate limiter | `synchronized` + `wait(timeout)`/`notifyAll` | no: timed `Object.wait` (line 58) |
| `io.floci.aws.services.redshift.proxy.BackendResponseCoordinator` | other | `ReentrantLock` + `Condition` | no: drives the PostgreSQL wire protocol over sockets |
| `io.floci.aws.services.lambdaweb.LambdaWebEnvironmentManager` | registry | atomics + `CompletableFuture` + ConcurrentHashMap + virtual threads + `volatile` | no: manages Docker environments |
| `io.floci.aws.services.cloudwatch.metrics.MetricKeyIndex` | map | ConcurrentHashMap + `volatile` built flag | no: JDK collections only |
| `io.floci.aws.core.storage.PartitionedFileStorage` | map | `ReentrantReadWriteLock` + per-partition `ReentrantLock` + ConcurrentHashMap + scheduler | no: file I/O |
| `io.floci.aws.core.storage.EntryJournal` | other | `volatile` writer + `synchronized` stream | no: file I/O |
| `io.floci.aws.services.ecr.registry.EcrRegistryManager` | other | `synchronized` + timed `wait`/`notifyAll` + `volatile` | no: runs a Docker registry; timed wait (line 723) |
| `io.floci.aws.services.codeartifact.SidecarRepositoryLease` | registry | ConcurrentHashMap of uses + `synchronized` + `volatile`; delegates to `PerKeyContainerPool` | no: over budget; its two pool calls are the control test's operations |
| `io.floci.aws.core.common.AwsDateHeaderFilter` | cache | one `volatile` cached header | no: reads the wall clock; a single volatile reference |

## Results
Each row is one `hunt-run-class` call: `jmm`, then `sc` because `jmm` did not pass, then `classic` because `sc`
did not pass. All tests use custom scenarios, except `LambdaConcurrencyLimiterTest` (8 random scenarios + 1 custom);
checker timeout 120 s; default loop bounds.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingWaitCancelLostTest | `io.floci.aws.services.cloudformation.WaitConditionSignals` | parentWait() ‖ nestedWaitReachableFromParent() | FAIL (33 s): `false` | TIMEOUT | FAIL (91 s): `false` | BUG-SC (F1) |
| FindingStopAllLeakTest | `io.floci.aws.core.common.docker.PerKeyContainerPool` | init ensureReady(a); stopAll() ‖ ensureReady(b); post leaked() | FAIL (23 s): `leaked() = 1` | FAIL (29 s): `1` | FAIL (32 s): `1` | BUG-SC (F2) |
| PerKeyContainerPoolResetTest | `io.floci.aws.core.common.docker.PerKeyContainerPool` (control: the production paths) | init ensureReady(a); resetAll() ‖ ensureReady(b); post leaked() — and stopContainer(b) ‖ ensureReady(b); post leaked() | PASS (38 s; 2 scenarios, 6000 invocations, exhausted in 0) | TIMEOUT | TIMEOUT | NO-FINDING |
| KeyedWriteLocksTest | `io.floci.aws.core.common.concurrent.KeyedWriteLocks` | critical/tryCritical/hold/unhold/entries, 3 custom scenarios | PASS (43 s; 3 scenarios, 3000 invocations, exhausted in 0) | TIMEOUT | TIMEOUT | NO-FINDING |
| LambdaConcurrencyLimiterTest | `io.floci.aws.services.lambda.LambdaConcurrencyLimiter` | invokeUnreserved/invokeReserved/reserveOther(n)/clearOther | PASS (72 s; 9 scenarios, 4500 invocations, exhausted in 0; 93 replay warnings, see Tool gaps) | TIMEOUT | TIMEOUT | NO-FINDING |

## Findings

### F1. WaitConditionSignals loses a cancellation: a wait that registers while another wait of the same stack ends sits in a set the map no longer holds, so `cancel` cannot wake it — BUG-SC
- Test: `tests/FindingWaitCancelLostTest.kt`; logs: `out/logs/FindingWaitCancelLostTest.{classic,jmm}.log`
  (`sc` timed out at 120 s).
- Scenario: a nested stack runs inside `parent` (`nestedStackStarted("nested", "parent")`). Thread 1 runs a wait of
  `parent` whose timeout has passed; thread 2 runs a 12-hour wait of `nested`. The wait listener (a test probe)
  answers, at the moment thread 2 starts holding its thread, whether `cancel("parent")` would find its handle, then
  ends the wait (so no timed wait runs inside the checker).

  | Thread 1 | Thread 2 |
  |---|---|
  | parentWait(): TIMEOUT | nestedWaitReachableFromParent(): false |

  In every sequential order the result is `true`.
- Explanation: `await` registers the handle in each set of its lineage with
  `waitingByStack.computeIfAbsent(id, key -> ConcurrentHashMap.newKeySet()).add(handle)`
  (`WaitConditionSignals.java:250`): the set is taken from the map first and added to afterwards. The `finally` of a
  wait that ends removes its handle and drops the set from the map once it is empty, in one `computeIfPresent`
  (lines 266-269). Thread 2's `computeIfAbsent` returns the set while thread 1's `computeIfPresent` is emptying it;
  thread 2's `add` lands after the set was removed (the classic trace shows thread 2's `add` waiting for thread 1's
  lock inside the set). `cancel` reads `waitingByStack.get(stackId)` (line 349), finds nothing and notifies nobody
  (lines 350-357). The wait checked `cancelledStacks` before (lines 254-255, 300), so it sleeps in `timedWait`
  (line 286) until its deadline, up to 43200 s (`WaitConditionCfnProvisioner.java:55`). All accesses are on
  ConcurrentHashMaps and monitors; the race is a plain interleaving.
- Contract: the `await` Javadoc, "{@link #cancel} ends the wait early, for the stack whose id is {@code stackId} or
  a stack it is nested in" (lines 239-240); the comment on the registration, "Registered before the first check of
  cancelledStacks, so a cancel either finds this wait to wake or is seen by that check" (lines 247-248); and the
  `cancel` Javadoc, "Ends the waits of the stack … and of the stacks nested in it, the running ones …"
  (lines 343-346). `DeleteStack` depends on it: "A wait condition would hold the execution until its Timeout, up to
  12 hours: it fails as cancelled instead" (`CloudFormationService.java:2426-2428`).
- Hardware: not applicable (BUG-SC).
- Upstream: not found; the file was last changed by #10313 (2026-12-06) and is identical on `main` 22f47e16.
- Impact: needs two waits in one lineage at once, one of them ending. At the pinned commit floci runs a stack's
  resources one after the other on one thread, nested stacks on their parent's thread
  (`CloudFormationService.java:5864`), and one execution per stack, so I found no production path that overlaps
  two waits of one lineage today. The class's API (a set of handles per stack) and its Javadoc allow it.
- Confidence: high for the race (classic and jmm traces, same result); low for a present-day trigger.

### F2. PerKeyContainerPool.stopAll() leaks a container that a concurrent first use registers after the sweep: `clear()` forgets it and the generation check does not notice — BUG-SC
- Test: `tests/FindingStopAllLeakTest.kt`; logs: `out/logs/FindingStopAllLeakTest.{classic,sc,jmm}.log`.
- Scenario: container `a` is running; `stopAll()` races the first `ensureReady("b")`; afterwards `leaked()` counts
  the containers that were started, never stopped, and are not tracked by the pool.

  | Thread 1 | Thread 2 |
  |---|---|
  | ensureReady(a): void | |
  | stopAll(): void | ensureReady(b): void |
  | leaked(): 1 | |

  Sequentially `leaked()` is 0 (`stopAll` first: `b` is started afterwards and tracked; `ensureReady(b)` first:
  `stopAll` stops it).
- Explanation: `stopAll` bumps `generation` (`PerKeyContainerPool.java:262`), walks `containers` with `forEach`
  and stops what it finds (lines 277-283), then calls `containers.clear()` (line 284). `ensureReady` reads the
  generation (line 170), starts the container (line 175), registers it (line 184), and compares the generation
  again (line 185). In the failing run the start reads the generation after the bump (1), registers `b` in slot 2
  of the map after the walk has passed it, and sees 1 again, so it returns normally; `clear()` then removes `b`.
  The container runs, `isTracked("b")` is false (lines 208-209), and no later stop can reach it.
- Contract: the field comment, "A changed generation is how a start still notices that a teardown happened while it
  was building, so it can stop what it just started instead of leaving it running with nothing left able to ever
  stop it again" (lines 46-48); the comment on the registration, "Registering first means stopAll() either sees it
  in the map and stops it, or runs entirely before this put and gets caught by the generation check below; there is
  no window where neither happens" (lines 181-183); and `stopAll`'s Javadoc, "Stops and removes every container
  this pool has started, then forgets them all" (line 260). The third case, a bump before line 170 and a sweep and
  clear after line 184, is the window.
- Hardware: not applicable (BUG-SC).
- Upstream: a residual of a known and supposedly fixed bug: #4411 "fix(codeartifact): stop sidecar containers on
  state reset and nuke" and #4447 "fix(codeartifact): close the remaining register-vs-reset gap in
  PerKeyContainerPool" (merged 2026-09-25 and 2026-09-28). The file is identical on `main` 22f47e16.
- Impact: `stopAll()` has no caller under `src/main` at the pinned commit. The production paths,
  `stopAllStrictExcept` (`SidecarRepositoryLease.java:167`) and `stopContainerStrict` (line 124), pass the control
  test `PerKeyContainerPoolResetTest` under `classic`, and they are safe by reading: they remove only the containers
  they stop, under each key's start lock, and never `clear()` the map.
- Confidence: high (all three checkers, the same outcome); the practical impact is limited to a public method with
  no production caller today.

## Tool gaps and limitations met
- **Tool gap: sc/jmm TIMEOUTs on lock-heavy and ConcurrentHashMap-heavy scenarios (L26).** `sc` and `jmm` timed out at 120 s
  for the three passing classes and `sc` for F1 (whose `jmm` found the failure at 91 s). All five classes go
  through ConcurrentHashMap bins, monitors or `AbstractQueuedSynchronizer`. None of them has plain shared fields
  that only `jmm` could reorder (every shared access is volatile, atomic, or under a lock or monitor), so the
  `classic` result is the verdict; I did not spend calls on runs with fewer invocations.
- **Limitation, not counted as a tool gap in `findings.json` (it caused no failure): replay warnings in
  `LambdaConcurrencyLimiterTest.classic`**: 93 "[WARN] Cannot reproduce the interleaving:
  cannot walk along the given interleaving path in the interleaving tree", as in shizuku's TG1. Some planned
  interleavings were therefore not explored, so this PASS is weaker than the other two. By reading, the limiter is
  linearizable for these operations: reservations are validated against reserved totals only, never against
  in-flight invocations, so an unreserved invocation that claims a permit just after a reservation shrank the pool
  has a sequential order (claim first) with the same results.
- **Field-offset warnings**: the usual "Failed to get object field offset" for the record components of
  `PerKeyContainerPool.StartedContainer` (`containerId`, `baseUrl`) and `WaitConditionSignals.Outcome`, and for
  lambda captures (`arg$1`, `arg$2`). These are final fields written in constructors, and no log has a replay error
  ("Expected to replay", "Check failed", `VerifyError`, "Failed to retransform"); no verdict depends on them.
- The classic checker's loop handling (§6): `ConcurrentHashMap.forEach` and `keySet` walks are 16-iteration loops.
  F2's failure was found anyway (the switch came at the 10th slot). The control's PASS is backed by reading (above).

## Notes
- A cancel is not run inside the F1 test: after the probe, floci's wait would sleep in a timed `Object.wait`, which
  the checkers do not model (§6). The probe reads the same map entry `cancel` reads (line 349), so its answer is
  exactly whether `cancel("parent")` would wake the wait. The private `waitingByStack` is read once by reflection in
  the test constructor; the operations do not use reflection.
- Untested suspicion, SQS: `GuardedMessageQueue.claimVisibleMessages` returns the live `Message` objects it mutated
  under the queue's lock (`setReceiveCount` and `setReceiptHandle`, `GuardedMessageQueue.java:131` and
  `:142`), and `SqsService.doReceiveMessage` hands them to the response outside that lock (`SqsService.java:1736`).
  With a visibility timeout of 0, a second `ReceiveMessage` could claim the same message and overwrite its receipt
  handle while the first response is serialised. Not tested: the class does not compile with JDK 17 (see Inventory).
- `upstream/` (sparse clone) and `upstream-dl/` (the floci-core jars) were deleted at the end; the commit and the
  sources-jar URL are in `coordinates.txt`, and `upstream-files.txt` lists the 9722 paths of the clone.
