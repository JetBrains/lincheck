# Verification — bazelbuild/bazel @ 241f456ccc8c3114e1459b4e915d8a2573e27221

Verifier of the third run.
One candidate, F1, a plain interleaving in `MultisetSemaphore`'s bounded implementation: confirmed, but latent.
No Bazel code builds the bounded semaphore, and Bazel's Java packages are not a published library, so it is rated low.
The two tests that the agent edited after their runs were re-run; both now pass `jmm`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `MultisetSemaphore.acquireAll` blocks for a value another thread already holds (BUG-SC) | REAL-BUG (BUG-SC, low) | `java-src/` byte-identical to upstream; source lines 31-62, 137-201; Javadoc contract; `classic` re-run: FAIL, the same trace; reachability (GitHub code search, Bazel `BUILD` visibility, Maven Central); upstream history (`ce170540ba`) and issues |
| `QuiescingFutureTaskTest` scenario 3 removed after the run (WRONG-TEST) | agreed; re-run `jmm` PASS | Old `classic` log: scenario 3 failed (`start(0)` ‖ `runSubtask(): true, runSubtask(): false`); the result comes from the test's own queue executor. Re-run of the edited file: `jmm` PASS, 168 invocations, 3 of 3 scenarios exhausted |
| `ReaderPreferenceLitmusTest` completeness check relaxed after the run (WRONG-TEST) | agreed; re-run `jmm` PASS | Old `jmm`/`sc` logs failed only on `values.size >= 1000`. Re-run of the edited file: `jmm` PASS, 777 consistent executions of 999, all `free`, `#blocked = 0` |
| Tool gap: `sc`/`jmm` TIMEOUT of `EagerRequestBatcherTest` | genuine, L26, known | Logs read (`jmm`/`sc` `TIMEOUT millis=150000`; `classic` PASS, 600 invocations in 62 s); not re-run (lead's instruction) |

## What the tests run on

All ten files under `java-src/` are byte-identical to `src/main/java/...` of the pinned commit.
I fetched each one with `curl` from `raw.githubusercontent.com/bazelbuild/bazel/241f456c…` and compared it with `cmp`.
`MultisetSemaphore.java` has sha1 `ea398f39`, the same as on `master`.
`master` is still `241f456c` (committed 2026-12-12T00:57Z), so the code under test is the newest.
`lib/local-src.jar` (16:49) is newer than every file in `java-src/` (16:45).
Every test file had been touched after the last compile (17:34 against 17:19).
So I recompiled all tests with JDK 21 before the re-runs.

## F1. `MultisetSemaphore.acquireAll` of a value that a concurrent `acquireAll` is taking waits until that value is released (forever if it is not)

**Source** (`java-src/com/google/devtools/build/lib/concurrent/MultisetSemaphore.java`).
`newBuilder().maxNumUniqueValues(k).build()` returns a `NaiveMultisetSemaphore` (line 101), which holds a
`Semaphore(k)` (146), a monitor `lock` (140) and a `HashMultiset` guarded by it (141-142).
`acquireAll` (150-175) works in three steps:

1. it counts the values not in the multiset inside `synchronized (lock)` (152-154; `computeNumNeededPermitsLocked`, 177-182);
2. it leaves the lock and calls `semaphore.acquire(oldNumNeededPermits)` (156);
3. it counts again under the lock (157-158). If the count changed, it releases what it took and loops (159-167).
   Otherwise it adds the values (170) and returns.

`releaseAll` (185-195) removes one occurrence of each value under the lock.
It releases one permit for each value whose count drops from 1 to 0.
The agent's explanation is right.
An over-count in step 1 is corrected only in step 3, after `acquire` returns.
If the stale count exceeds the free permits, `acquire` blocks, and the thread waits for a release it does not need.
With K = 1, two `acquireAll({2})` calls both count 1 while 2 is not yet added, and both reach for the single permit.
With K ≥ 2 the same race corrects itself: the loser gets a spare permit, recounts 0 and gives the permit back (165).
Safety is not affected: permits are always taken before values are added under the lock, so at most K unique values
are held at a time.
The comment at 160-164 shows that the authors meant to handle this race ("another thread won the race to acquire the
first usage of one of the values … we either acquired too many or too few permits").

**Contract.**
`MultisetSemaphore.java:37-43`: "`acquireAll(valuesToAcquire)` atomically does the following: Computes `m`, the number of
values in `valuesToAcquire` that are not currently in the backing Multiset. Adds `valuesToAcquire` to the backing
Multiset. Blocks until `m` permits are available from the backing Semaphore. Acquires these permits."
The class is annotated `@ThreadSafe` (line 31).
Under this contract, the second call of the pair counts `m = 0` and returns.
The upstream unit test states the same property for a serial caller
(`src/test/java/com/google/devtools/build/lib/concurrent/MultisetSemaphoreTest.java:62-64` at the pinned commit:
"when we attempt to acquire permits for 2 of those same unique values, we don't block forever").
The Javadoc is stale in one respect: it describes the add-then-block order of the code before `ce170540ba`
("Fix MultisetSemaphore", 2018-08-13).
That order deadlocked in `testSimpleDeadlock` (b/112412784), and the fix moved the add after the acquire.
This does not rescue the behaviour.
Under the old order and under the fix's intended semantics alike, a value that another thread holds needs no permit.
Neither of the two sequential orders of the pair blocks.
The Javadoc does not allow a wait here: nothing in it says "may block spuriously" or "approximate".

**Checker artefacts.**
None of the shapes in addendum §B1/§B3 apply.
The structure is created inside the test instance.
There is no static state (the bounded class has none; `UnboundedMultisetSemaphore.INSTANCE` is not used).
There is no reflection, `MethodHandle` or relaxed access: only monitors and `java.util.concurrent.Semaphore`.
The `classic` hang is genuine.
The other thread has finished (`result: void`), and the hung thread spins in `AbstractQueuedSynchronizer.acquire`
(line 727) with `tryAcquireShared(1): -1` on every pass.
No release can come in the scenario.
This is not the false "lock holder in a loop" hang of `GUIDE-RUN3.md` §6, because no thread holds a lock.
None of the logs contains `Failed to retransform` or `VerifyError`.

**Evidence without Lincheck's memory model.**
I re-ran `classic`:
`out/verify-logs/FindingMultisetSemaphoreSpuriousBlockTest.classic.log`, FAIL in 24.4 s, "The execution has hung".
The scenario is `acquire(2) ‖ acquire(2)`, with the post part `release(2), release(2)` never reached.
The results are `acquire(2): <hung>` in thread 1 and `acquire(2): void` in thread 2.
The trace is the same as the agent's:

- thread 2 counts 1;
- thread 2 takes the permit in `semaphore.acquire(1)`;
- thread 1 counts 1 and blocks in `semaphore.acquire(1)` (`tryAcquireShared(1): -1`);
- thread 2 recounts 1, adds 2 and returns;
- thread 1 loops 5001 times in the AQS wait loop.

The agent's `sc` and `jmm` logs show the same window with the roles swapped.
`MultisetSemaphoreTest` (second scenario) found it first under all three checkers.
The explanation and the story now follow the `classic` trace.

**Reachability (lead's check).**

- **No bounded semaphore in Bazel.**
  A GitHub code search for `maxNumUniqueValues repo:bazelbuild/bazel` finds only `MultisetSemaphore.java` and its
  test. `MultisetSemaphore.newBuilder repo:bazelbuild/bazel` finds only the test.
  `MultisetSemaphore repo:bazelbuild/bazel` finds nine files.
  The production users get their semaphore from `MultisetSemaphore.unbounded()`:
  `SkyQueryEnvironment.makeFreshPackageMultisetSemaphore` (334-336), `TargetPatternFunction` (70) and
  `PostAnalysisQueryEnvironment` (203).
  The others only use the semaphore they are given: `RdepsVisitorUtils`, `DepsUnboundedVisitor`,
  `AbstractTargetOuputtingVisitor` and `RecursivePackageProviderBackedTargetPatternResolver`.
  `makeFreshPackageMultisetSemaphore` is `protected`, and nothing in the tree overrides it (code search: one hit, its
  definition). A Google-internal subclass could; that cannot be checked.
- **Not a published API.**
  `lib/concurrent/BUILD` restricts the library to `//src/main/java/com/google/devtools/build/lib:build_lib`, which is
  `package_group(packages = ["//src/..."])` (`lib/BUILD:32-35`).
  Maven Central has no `com/google/devtools/build` group (HTTP 404), and its class search for `MultisetSemaphore`
  returns nothing.
  The code search `MultisetSemaphore language:java -repo:bazelbuild/bazel` counts 155 files.
  The 100 it lists are all in forks, vendored copies of the Bazel tree and datasets.
  A Rust port (`liamwarfield/blaze`) is not JVM code.

So the defect is latent in Bazel today.
It would bite only in a build of Bazel that overrides `makeFreshPackageMultisetSemaphore` with a bounded semaphore, or
in other code that copies the class.

**Severity: low** (the lead's rule for latent code).
The effect the reproducer shows is a hang of `acquireAll`, which would be critical in reachable code.
It is permanent in the test because the releases come only after both calls.
For callers that acquire, work and release (Bazel's query visitors), the second thread waits for the holder's release
although it need not wait. It waits forever only if the holder waits for it.

**Upstream.**
Not found.
An issue search for `MultisetSemaphore` finds two unrelated issues: #7884, a list of classes for GraalVM, and #12310,
a Windows RBE failure; the class is not in either issue body.
A search for `acquireAll` finds nothing, and so do the pull-request searches.
The file history shows 1df80e54c3 (2016, introduced), 8b2e2459c6 (2017, naive synchronized version),
ce170540ba (2018, the current acquire-then-recount algorithm) and later only automatic clean-ups (2020, 2022).
The file is unchanged on `master`.

**Explanation and story.**
I rewrote `explanations/F1.md` "Step by step" and `stories/F1.json` to follow the re-run `classic` trace.
The agent's steps had both threads count before either took the permit; neither log shows that order.
I also added the stale-Javadoc note and the `unbounded()` remark.
Every line number cited was checked against `java-src/`.
`python3 publish/build_findings_report.py --check-story repos/bazel/stories/F1.json`: 6 steps, 0 problems.

## Re-runs of the edited tests

- **`QuiescingFutureTaskTest`.**
  The agent removed scenario 3 (`start(0) ‖ runSubtask(), runSubtask()`) after its run.
  Its old logs failed only there, with `runSubtask(): true, false` and a correct outcome
  (`value=v getValue=1 doneWithError=0`).
  `runSubtask` reads the test's own `QueueExecutor` while `start()` is still handing it subtasks one by one, and the
  library does not promise that `arrangeSubtasks` is atomic. WRONG-TEST, agreed.
  Re-run of the edited file (`out/verify-logs/com.google.devtools.build.lib.concurrent.QuiescingFutureTaskTest.jmm.log`):
  `jmm` PASS in 51 s, 3 scenarios and 168 invocations, the fewest in one scenario 9, exploration exhausted in 3 of 3.
  This includes the cancel scenario, which had never run before.
  `sc` and `classic` were not run, because `jmm` passed.
- **`ReaderPreferenceLitmusTest`.**
  The old `jmm`/`sc` logs failed only on the test's `values.size >= 1000` check.
  Re-run of the edited file (`out/verify-logs/com.google.devtools.build.lib.remote.ReaderPreferenceLitmusTest.jmm.log`):
  `jmm` PASS in 46 s, `exhausted=false completed=777`, `values={free=777}`, no exceptions.
  Of 999 invocations, 777 were consistent, 222 inconsistent and 0 blocked.
  `sc` and `classic` were not run, because `jmm` passed. The agent's old `classic` log had already passed
  (`Lincheck.runConcurrentTest(300)`, 8.4 s); that method did not change.

The recorded verdicts of both structures (NO-FINDING) now match the files.

## Tool gaps

- **L26 (known, open).**
  `EagerRequestBatcherTest` timed out under `sc` and `jmm` (`TIMEOUT millis=150000` in both logs), while `classic`
  passed 600 invocations in 62 s. Its bookkeeping uses Guava futures and `synchronized`.
  The first, monitor-based `EagerRequestBatcherCoreTest` (`out/logs/superseded/`) timed out the same way.
  The lock-free version passes `jmm` (428 invocations, 2 of 3 scenarios exhausted, 42 s).
  This matches L26 ("Lock-based code and CAS retry loops are slow under the experimental strategy"). It is not new and
  not a regression. Not re-run (lead's instruction).

## Runs made by the verifier (4 `hunt-*` calls, no jcstress)

All runs used `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`, the runs also `HUNT_JVM_ARGS="--enable-preview"`,
with logs in `out/verify-logs/`.

1. `bin/hunt-compile repos/bazel`: 6 files compiled.
2. `bin/hunt-run repos/bazel FindingMultisetSemaphoreSpuriousBlockTest classic 120`: FAIL, 24411 ms.
3. `bin/hunt-run-class repos/bazel com.google.devtools.build.lib.concurrent.QuiescingFutureTaskTest 120`: `jmm` PASS, 51179 ms.
4. `bin/hunt-run-class repos/bazel com.google.devtools.build.lib.remote.ReaderPreferenceLitmusTest 120`: `jmm` PASS, 46145 ms.
