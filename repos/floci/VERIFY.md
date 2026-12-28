# floci-io/floci — verification

Verifier's re-check of the testing agent's two candidates, its passing classes, its stubs and its tool gaps.
Sources: `java-src/` (byte-compared with the upstream files at `03a5a482`, see *Stubs*), and a sparse clone of
`floci-io/floci` at the pinned commit `03a5a482bf1f230f2259d2dfd1a9c8503a77aba2` with every `src/main/**/*.java`
and `*.kt` file (4044 Java files, no Kotlin), its full commit history, and `main` `22f47e16d` fetched for comparison
(the clone was deleted at the end). Every run used
`HUNT_JVM_ARGS="-Dorg.jboss.logging.provider=jdk -Djava.util.logging.config.file=./repos/floci/logging.properties"`
(logging off) and `HUNT_LOG_DIR=repos/floci/out/verify-logs`; JDK 17.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `WaitConditionSignals` loses a cancellation when two waits under one stack id overlap (BUG-SC) | **REAL-BUG** (BUG-SC, low: latent) | Source lines 243-358 and the classic trace; classic re-run FAIL (`verify-logs/FindingWaitCancelLostTest.classic.log`); contract; reachability through every caller of the class at the pinned commit; upstream issues and PRs |
| F2. `PerKeyContainerPool.stopAll()` leaks a container registered after the sweep (BUG-SC) | **REAL-BUG** (BUG-SC, low: latent) | Source lines 139-199 and 260-311 and the classic trace; classic re-run FAIL (`verify-logs/FindingStopAllLeakTest.classic.log`); repository-wide search for callers; history of #4411, #4447 and of the callers through releases 2.2.0-2.6.0 |
| `LambdaConcurrencyLimiterTest`, `PerKeyContainerPoolResetTest`, `KeyedWriteLocksTest` (classic PASS, NO-FINDING) | passes stand | The first two re-run under `classic` with `loopIterationsBeforeThreadSwitch = 100` (GUIDE-RUN3 §6): PASS, no replay warning; `KeyedWriteLocks` has no loop of 10+ iterations in its parallel part |
| Tool gap: `sc`/`jmm` TIMEOUT on monitor/CHM/AQS-heavy scenarios | catalogued L26 | Logs: plain 120 s timeouts with no report; no verdict rests on `sc`/`jmm` |
| Limitation: 93 "Cannot reproduce the interleaving" warnings in `LambdaConcurrencyLimiterTest.classic` | catalogued L24 (b) | Gone (0 warnings) once the forced loop switch is raised to 100; the pass stands |

## F1. WaitConditionSignals loses a cancellation: a wait that registers while another wait under the same stack id ends puts its handle into a set the map has just dropped, so `cancel` cannot wake it

**Source (confirmed).** `await` registers its handle under every id of its lineage with
`waitingByStack.computeIfAbsent(id, key -> ConcurrentHashMap.newKeySet()).add(handle)` (`WaitConditionSignals.java`
250): two steps, the second outside the map's lock. A wait that ends runs, in its `finally`,
`waitingByStack.computeIfPresent(id, (key, waiting) -> { waiting.remove(handle); return waiting.isEmpty() ? null : waiting; })`
(266-269), which drops the set once it is empty. `cancel` adds the id to `cancelledStacks` and notifies the handles
of the set it reads with `waitingByStack.get(stackId)` (347-357). The wait checks `cancelledStacks` under the handle's
monitor before it sleeps (254-255, again at 282, through `settled`, 300) and sleeps in
`TimeUnit.NANOSECONDS.timedWait` (286) until a signal, a notification or the deadline (up to 43200 s,
`WaitConditionCfnProvisioner.java` 55). Failing order: wait B's `computeIfAbsent` returns wait A's set S (JDK 17's
lock-free fast path for a present key); A's `computeIfPresent` empties S and unlinks it; B's `add` puts its handle
into S, which no map entry holds. A `cancel` after B's last check at 282 finds no set and notifies nobody; B sleeps
until its deadline. All accesses are `ConcurrentHashMap` operations and monitors: a plain interleaving.

The classic trace (agent's and mine) matches this step by step: thread 1 inside `computeIfPresent` has just removed
H1 from S (`setTabAt(…, 0, null)`), thread 2's `computeIfAbsent("parent")` returns `KeySetView#1` (S), its
`S.add(H2)` waits for thread 1's bin lock inside S, thread 1 then sees `waiting.isEmpty(): true` and unlinks the
entry, thread 2's `add` completes, and the probe finds no set under `"parent"`. The bin-lock wait is an artefact of
the checker's constant identity hash (every `Handle` hashes to 0, so H1 and H2 share a bin of S); on a real JVM the
outcome only needs B's `add` to come after A's `isEmpty()` check, which no lock prevents. The agent's explanation
is correct.

**Contract.** `await` Javadoc: "{@link #cancel} ends the wait early, for the stack whose id is {@code stackId} or a
stack it is nested in" (`WaitConditionSignals.java` 239-240); the registration comment: "Registered before the first
check of cancelledStacks, so a cancel either finds this wait to wake or is seen by that check" (247-248); `cancel`
Javadoc: "Ends the waits of the stack whose id is {@code stackId}, and of the stacks nested in it, the running ones
and any they start later" (343-345). The field holds "The handles each stack's wait conditions are waiting on" (67),
a concurrent set per stack in an `@ApplicationScoped` bean; nothing in the class limits a stack id to one wait at a
time.

**Checker artefacts.** None of addendum §B1 (the evidence is `classic`). §B3: the instance, the nested-stack record
and the listener are created per invocation in the test constructor; the private map is read by reflection there
only (a read, not a write); the `Outcome` record's offset warnings are about final fields read after construction;
the constant identity hash changes only which bin the handles share, not the outcome (above). No replay error,
`VerifyError` or retransformation failure in the logs. The probe reads the same map entry `cancel` reads (349), at
the moment the wait would start to sleep, so its `false` means exactly that a later `cancel("parent")` wakes nothing.

**Evidence.** `classic` FAIL: `parentWait(): TIMEOUT`, `nestedWaitReachableFromParent(): false` (agent 33 s; my
re-run 34 s); sequentially the second result is always `true`. `jmm` FAIL with the same results (agent, 91 s);
`sc` TIMEOUT (L26).

**Reachability at the pinned commit.** The only production caller of `await` is
`WaitConditionCfnProvisioner.provisionWaitCondition`, with `ctx.engine().stackId()` (`WaitConditionCfnProvisioner.java`
124-125); `cancel` is called only by `DeleteStack` for a stack with a running execution (`CloudFormationService.java`
2421-2428). Two waits under one id of a stack's lineage overlap only if two executions touching that lineage run at
once, and floci's normal paths prevent that:
- an execution provisions a stack's resources one after the other in one loop on one thread
  (`CloudFormationService.java` 3266, `dispatcher.provision` inline at 3340), unlike AWS, which creates independent
  resources in parallel;
- a nested stack runs inside its parent's execution, on the same thread (5864-5870: "The child runs on this
  execution's thread");
- `UpdateStack` and `CreateChangeSet` refuse a stack whose status ends in `_IN_PROGRESS` (540-543, checked at 830-831);
  stack ids are ARNs with a UUID (`newStackId`, 6009-6010), so two stacks never share one; there are no retries.
- Cloud Control `CreateResource` provisions on its own executor with a standalone engine whose stack id is the
  constant `"cloudcontrol"` (`CfnResourceDispatcher.java` 343, `CloudFormationTemplateEngine.java` 97-102), so
  concurrent `AWS::CloudFormation::WaitCondition` creations through Cloud Control do overlap under one id and can hit
  the race; but nothing ever cancels `"cloudcontrol"`, so no cancellation can be lost there.

One route I found by reading and did **not** test: `UpdateStack` creates its change set under the stack's lock and
claims the execution in a second, separate step (`CloudFormationQueryHandler.java` 196-211). Two concurrent
`UpdateStack` calls whose change sets are both created before either is claimed both start an execution: the first
claim marks the other `AVAILABLE` change set `OBSOLETE` (2192-2195), and the second claim, with
`requireAvailable = false`, accepts any execution status that does not start with `EXECUTE_` (2176-2178) and does not
look at `runningExecutions` (2212; the Javadoc of `endExecution` even speaks of "An execution that a newer one has
replaced", 2270-2271). If that double execution is real, two waits of one stack can overlap and F1 becomes reachable;
the lead may want it checked as a separate CloudFormationService finding.

**Verdict: REAL-BUG, BUG-SC, severity low.** By the class's own contract this is a defect, not a usage rule: the
class keeps a set of waiting handles per stack and documents no restriction to one wait at a time, and its own
comment claims the property the race breaks. Not BY-DESIGN. Severity low because no designed floci path runs two
waits under one cancellable stack id at once (it is latent); were it reached, the effect would be high (a lost
notification: `DeleteStack`'s cancellation does not reach the wait, and the execution and its deferred delete wait
until the WaitCondition's Timeout, up to 12 hours).

**Upstream.** Not found: GitHub issue and PR search for `WaitConditionSignals` and for wait-condition
cancellation returns only #10313 (the PR that added the class, 2026-12-06) and #6765 (the original "DeleteStack does
not stop a create" report). The file is unchanged on `main` `22f47e16d`.

`explanations/F1.md` and `stories/F1.json` reviewed: line numbers checked against the source; corrected the brief
and the "the race is in the class" paragraph (reachability), step 6 (the bin-lock wait is the checker's constant
identity hash), steps 10-11 and the story's last steps (the wait checks once more at line 282, so the cancel is lost
when it comes while the wait sleeps), and removed a `stale` mark from a read that is not stale. `--check-story`: 0
problems.

## F2. PerKeyContainerPool.stopAll() leaks a container that a concurrent first use registers after the sweep: `clear()` forgets it and the generation check does not notice

**Source (confirmed).** `stopAll()` bumps `generation` first (`PerKeyContainerPool.java` 262), stops the retired
containers (263-272), walks `containers` with the weakly consistent `forEach` stopping what it meets (277-283) and
ends with `containers.clear()` (284). `ensureReady` reads the generation (170), passes the refusal check (171), starts
the container (175), registers it (184) and compares the generation again (185). When the bump comes before 170 and
the walk passes the new key's slot before 184, the start sees no change, returns normally, and `clear()` then drops
its entry: the container runs, was never stopped, and `isTracked` is false (208-209). The classic trace confirms it:
the walk reads slots 0-10 (slot 1 holds `a`, stopped), is switched out, thread 2 reads `generation.get(): 1`, puts
`b` into slot 2, reads 1 again and returns; the walk finishes slots 11-15 and `clear()` removes `b`. The bump needs
`a` to be present so that the `isEmpty()` early return (273-275) is not taken. The agent's explanation is correct.

**Contract.** Comment at the registration: "Registering first means stopAll() either sees it in the map and stops
it, or runs entirely before this put and gets caught by the generation check below; there is no window where neither
happens" (181-183); the field comment: the generation exists so a start "can stop what it just started instead of
leaving it running with nothing left able to ever stop it again" (46-48); `stopAll` Javadoc: "Stops and removes every
container this pool has started, then forgets them all" (260).

**Checker artefacts.** None: the failure is an interleaving shown by all three checkers; the pool, the recording fake
and the sets are created per invocation; the static logger is not on the race path; no replay error in the logs.
The stubs it uses (`ContainerLifecycleManager`, `SidecarHealthHelper`) are faithful (see *Stubs*).

**Evidence.** `classic` FAIL `leaked(): 1` (agent 23 s; my re-run 19 s); `sc` and `jmm` FAIL with the same result
(agent). Sequentially `leaked()` is 0.

**Reachability.** A repository-wide search of the pinned commit's production sources (every `src/main` `.java`/`.kt`
file) finds no call of `PerKeyContainerPool.stopAll()`: the only `stopAll` calls are other classes' own methods, and
the pool is used only by the CodeArtifact sidecar managers and `SidecarRepositoryLease`, which call `ensureReady`,
`isTracked`, `beginUse`/`endUse`, `refuseNewStarts`, `stopContainerStrict` (`SidecarRepositoryLease.java` 124) and
`stopAllStrictExcept` (167). Those two remove only what they stop, under each key's start lock, and never clear the
map, so a container registered after their key snapshot stays tracked; the agent's control
`PerKeyContainerPoolResetTest` passes under `classic` (also with the loop switch raised, below). The file is unchanged
on `main` `22f47e16d`.

History (commits on `main`): #4411 (2026-09-25) made the npm (Verdaccio) sidecar manager's
`stopManagedContainers()` call `pool.stopAll()`, run by `ContainerTeardowns.stopAll` on `/_floci/state/reset`,
`/_floci/state/nuke` and at shutdown, and added the generation (the pypi and NuGet managers did the same when they
arrived); #4447 (2026-09-27) moved the `put` before the generation check and claimed
"either stopAll()'s own sweep finds the container because the registration already landed, or the registration lands
after the sweep and the generation check catches it" — the residual case (bump before the read, sweep before the
`put`, `clear` after it) is F2. #7274 (2026-11-02, Verdaccio), #7438 and #7454 (2026-11-04, BaGetter and pypiserver)
replaced those calls with `SidecarRepositoryLease.stopManagedContainers` → `stopAllStrictExcept`. So releases 2.2.0
and 2.3.0 (two production calls) and 2.4.0 (three) shipped the leak on a reset or shutdown racing a repository's first
sidecar start, with the same `ensureReady`/`stopAll` code; 2.5.0, 2.6.0, the pinned commit and `main` have no caller.

**Verdict: REAL-BUG, BUG-SC, severity low.** The public method breaks its documented guarantee on a real JVM, so it
is not BY-DESIGN or a wrong test; but at the pinned commit it is unreachable from floci, so it is not a user-visible
bug today (latent). Were it called, the effect would be high (a leaked Docker container that nothing can stop).
It was user-visible in releases 2.2.0-2.4.0.

**Upstream.** Not reported: issue and PR search for `PerKeyContainerPool` and sidecar leaks returns only the PRs
above and unrelated sidecar PRs. #4447 set out to close exactly this register-vs-reset gap and left this case.

`explanations/F2.md` and `stories/F2.json` reviewed: line numbers and slot numbers checked against the source and the
trace; corrected the upstream paragraph (which PR added what, the releases in which `stopAll()` was the reset path),
added the reachability sentence to the brief, and removed a `stale` mark from a read of the newest value.
`--check-story`: 0 problems.

## Passing classes and the classic loop pitfall (GUIDE-RUN3 §6, L24 (b))

- `LambdaConcurrencyLimiter`: every operation runs `regionOf` (`LambdaConcurrencyLimiter.java` 307-326), a scan of
  about 25 characters of the ARN, once or twice (inside `reservedLock` through `writeReserved`). Re-run as
  `tests/VerifyLambdaConcurrencyLimiterLoopTest.kt` (the agent's class unchanged, with
  `loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }`): **PASS**, 9 scenarios, 4500
  invocations, **0** "Cannot reproduce the interleaving" warnings (93 at the default setting). The pass stands; the
  warnings were the forced switch inside `regionOf`. By reading too: reservations are validated against reserved
  totals only, never against in-flight permits, so an unreserved claim racing a reservation linearizes before it.
- `PerKeyContainerPool` control: `stopAllStrictExcept` copies `containers.keySet()`, a walk over the 16 bins of the
  map's table, in the parallel part. Re-run as `tests/VerifyPerKeyContainerPoolResetLoopTest.kt` with the same
  setting: **PASS**, 2 scenarios, 6000 invocations, no warning. The pass stands.
- `KeyedWriteLocks`: its parallel part has no loop of 10+ iterations (`compute` on a map of at most two keys, a
  one-permit `Semaphore`); the agent's pass (3 scenarios, 3000 invocations) stands without a re-run. (The header
  comment of `tests/KeyedWriteLocksTest.kt` cites line numbers — 248-265, 5, 7-8, 182-190 — that do not match the
  104-line `KeyedWriteLocks.java`; the code it tests is right: `compute` at 81-97.)

## Stubs

All six listed in `RESULT.md` were read against the upstream originals; the other 23 files of `java-src/` are
byte-identical to upstream (15 files at `03a5a482`) or to `floci-core-0.1.0-sources.jar` (8 files).
- `RegisterForReflection`: an empty runtime annotation; upstream is Quarkus's native-image hint. Faithful.
- `RequestContext.getAccountId()` throws: `AccountAwareStorageBackend.inMemory` passes no request context
  (`AccountAwareStorageBackend.java` 99-101), so it is never called. Faithful.
- `StorageFactory.create` throws: only `WaitConditionSignals`' `@Inject` constructor calls it; the tests use the
  no-argument constructor (`inMemory`). Faithful.
- `EmulatorConfig`: the two Lambda limits only; the tests use the limiter's explicit-limits constructor. Faithful.
- `ContainerLifecycleManager`: no-op `stopAndRemove`/`stopAndRemoveStrict`, recorded by the test's subclass. Upstream
  they stop and remove the Docker container (`stopAndRemove` logs failures, `stopAndRemoveStrict` may throw); the
  pool's control flow on the tested paths does not depend on more than "the container was asked to stop". Faithful.
- `SidecarHealthHelper`: `probeHealth` true, `waitForHealth` returns at once. Upstream an HTTP probe and a poll
  that throws after a deadline; they decide only reuse of a tracked container and the wait after the generation
  check, outside both race windows. Faithful.

## Tool gaps

- **`sc`/`jmm` TIMEOUT at 120 s** for `KeyedWriteLocksTest`, `LambdaConcurrencyLimiterTest`,
  `PerKeyContainerPoolResetTest` and `FindingWaitCancelLostTest.sc`: the logs show plain timeouts with no report and
  no replay error. Catalogued L26 (lock-heavy and CAS-retry code is slow under the experimental strategy; partly
  fixed per GUIDE-RUN3 §1), presented by the agent as such; not new, not a regression; not reduced. No verdict rests
  on `sc`/`jmm`.
- **93 "Cannot reproduce the interleaving" warnings in `LambdaConcurrencyLimiterTest.classic`**: the symptom of
  L24 (b)'s forced switch every 10 loop iterations, as in shizuku's TG1; with the switch at 100 the warnings vanish
  and the class still passes (above). Not new.

## Runs

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/floci` | failed: header of my new test (fixed) |
| 2 | `hunt-compile repos/floci` | compiled 7 files |
| 3 | `hunt-run FindingWaitCancelLostTest classic 120` | FAIL: `parentWait(): TIMEOUT`, `nestedWaitReachableFromParent(): false`, 33.8 s |
| 4 | `hunt-run FindingStopAllLeakTest classic 120` | FAIL: `leaked(): 1`, 19.4 s |
| 5 | `hunt-run io.floci.aws.services.lambda.VerifyLambdaConcurrencyLimiterLoopTest classic 150` | PASS: 9 scenarios, 4500 invocations, 0 replay warnings, 79.8 s |
| 6 | `hunt-run VerifyPerKeyContainerPoolResetLoopTest classic 150` | PASS: 2 scenarios, 6000 invocations, 119.5 s |

Six of ten `hunt-*` calls, no jcstress (both candidates are interleaving bugs), no herd (no relaxed-memory
candidate). Logs in `out/verify-logs/`.
