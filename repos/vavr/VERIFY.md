# vavr-io/vavr (io.vavr:vavr:1.1.0) — verification

JDK 17. Three `hunt-*` calls: one compile (the new `tests/VerifyFutureCancelValueTest.kt` only) and two `classic` runs,
logs in `out/verify-logs/`. No herd7, no jcstress (no relaxed-memory candidate).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `Future.cancel` visible half-done: `isCancelled()` true while `isCompleted()` false (BUG-SC) | REAL-BUG (BUG-SC, medium) | `FutureImpl.java` lines 274–290, 326–339, 383–417 read; Javadoc of `Future` quoted (lines 45–48, 654/667, 811, 816–827); `classic` re-run FAIL with the same interleaving; new `VerifyFutureCancelValueTest.classic` FAIL: `isCancelled()` true, then `getValue().get()` throws `NoSuchElementException`; upstream `main` unchanged, no issue |
| T1. `HashMultimap.size()`: replay errors, impossible NPE under `sc`/`jmm` (TOOL-GAP) | TOOL-GAP confirmed, defect L16 (replay family L15/L16), no key | logs read; NPE on the captured `mapper` that `Iterator.map` null-checks at `Iterator.java:1814`; `classic` passes; not a library bug |
| T2. `sc`/`jmm` TIMEOUT on lock-heavy `PromiseTest`/`StreamTest` (TOOL-GAP) | TOOL-GAP confirmed, defect L26, no key | logs of `out/logs/v1/` read: TIMEOUT at 120 s in scenario 2 of 4 and 2 of 9; `classic` passes |

## F1. Vavr `Future.cancel` is visible half-done: `isCancelled()` returns `true` while `isCompleted()` still returns `false`

**Source** (`sources/io/vavr/concurrent/FutureImpl.java`, re-read; the agent's lines are right).
`cancelled` (line 62) and `value` (line 69) are `volatile`, each commented `GuardedBy("lock")` (lines 60, 67).
`cancel(boolean)` (lines 274–290): `isCompleted()` (275), `lock.lock()` (276), `isCompleted()` again (278),
`this.cancelled = true` (282), then `return tryComplete(Try.failure(new CancellationException()))` (283).
`tryComplete` (383–417) checks `isCompleted()` (385), takes the lock again (391, reentrant), checks again (393) and
only then writes `this.value = Option.some(Try.narrow(value))` (399).
The readers take no lock: `getValue()` returns `value` (328), `isCancelled()` returns `cancelled` (333),
`isCompleted()` returns `value.isDefined()` (338); `isFailure()` is `isCompleted() && getValue().get().isFailure()`
(`Future.java`, line 844).
So between lines 282 and 399 a reader sees `cancelled == true` and `value == None`.
Both writes are volatile and the reader's reads are volatile: no memory-model effect, a plain interleaving.
Other completers cannot interfere: every write of `value` is under the lock, and `cancel` holds it across both writes,
so the only effect is on lock-free readers.

**Contract** (vavr's own `io.vavr.concurrent.Future`, not `java.util.concurrent.Future`):
- `Future.java`, lines 45–48: "A {@code Future} has two states: … **Pending:** The computation is ongoing. Only a
  pending future may be completed or cancelled. … **Completed:** The computation has finished, either successfully
  with a result, with an exception, or via cancellation."
- line 667 (`cancel(boolean)`; the same at 654 for `cancel()`): "If the future is successfully cancelled, its result
  becomes a {@code Failure(CancellationException)}."
- line 823 (`isCompleted`): "Checks whether this {@code Future} is completed, i.e., whether it has finished with a
  value, failed, or was cancelled." / line 825: "@return {@code true} if the computation has completed in any state".
- line 816 (`isCancelled`): "Checks whether this {@code Future} was cancelled, i.e., its computation was interrupted
  before completion." — "before completion" refers to the computation being interrupted before it finished; it does
  not define a cancelled-but-pending state, since line 48 and line 823 count cancellation as completion.
- line 811 (`getValue`): "{@code None} if the {@code Future} is not yet completed; otherwise, {@code Some(Try)}
  containing the result, failure, or cancellation failure".

The documentation ties the two: a cancelled future is completed with a `Failure(CancellationException)`.
Nothing describes cancellation as a request completed later (in `FutureImpl`, `cancel` completes the future itself
before returning). With `cancel ‖ isCancelled; isCompleted` no sequential order gives `true` then `false`:
`cancel` first makes `isCompleted()` true, `cancel` last makes `isCancelled()` false.
Not BY-DESIGN, not WRONG-TEST (the test calls `cancel` and the status queries from two threads, which is what a
`Future` of an asynchronous computation is for).

**Checker artefacts.** None: the failure is shown by the `classic` checker on the real classes; no relaxed access,
no static state, no reflection. The future is created in the test constructor, which is fine for `classic`.
The interleaving switches threads inside `FutureImpl.tryComplete` (my run: after `isCompleted()` at line 393;
the agent's run: inside the reentrant `lock.lock()` at line 391); a real thread can be descheduled at either point,
and the reader path holds no lock.

**Evidence without Lincheck's memory model.**
- `HUNT_LOG_DIR=repos/vavr/out/verify-logs bin/hunt-run repos/vavr FindingFutureCancelTest classic 120` →
  `status=FAIL millis=20111`; `cancel(): true | isCancelled(): true, isCompleted(): false`; the trace reads
  `cancelled ➜ true` (line 333) and `value ➜ None#1` (line 338) after `cancelled = true` (line 282) and before
  `value = Some#1` (line 399). Same as the agent's `out/logs/FindingFutureCancelTest.{classic,sc,jmm}.log`.
- New `tests/VerifyFutureCancelValueTest.kt` (`cancel ‖ cancelledResult`, where `cancelledResult` reads
  `getValue().get().getCause()` once `isCancelled()` is true, as the `cancel` Javadoc invites):
  `classic` → `status=FAIL millis=17591`; `cancel(): true | cancelledResult(): NoSuchElementException`, thrown by
  `Option$None.get` (`Option.java:568`) after `cancelled ➜ true` (line 333) and `value ➜ None#1` (line 328).

**Severity: medium.** The status queries disagree while `cancel` runs: `isCancelled()` is `true` while
`isCompleted()` is `false`, `getValue()` is `None` and `isFailure()` is `false`. No completion is lost or
doubled; callbacks still run with the cancellation failure (`tryComplete` performs them after line 399), and the
blocking `get()`/`await()` wait for line 399. The library's own uses of `isCancelled()` (`FutureImpl.java:111`,
`Future.java:616`) only skip work and are safe. A caller acts wrongly only by combining two queries:
`if (f.isCancelled()) f.getValue().get()` throws `NoSuchElementException` (shown above), and a caller that branches
on `isCancelled()` and then `isCompleted()`/`isFailure()` takes the "still running" branch for a cancelled future.

**Upstream.** Not found. Newest release is v1.1.0 (2026-10-10), the version tested. On `main` (pushed
2026-11-18) `cancel` is unchanged (`FutureImpl.java`, lines 286–302: `this.cancelled = true` at 294 before
`tryComplete`), the readers are unchanged (345, 349–350), and the new `completeWithFailure` (lines 455–469) sets
`cancelled = true` (460) before `tryComplete` in the same order; the Javadoc is unchanged (`Future.java` on `main`,
lines 48–51, 722/737, 889, 896). Issue and PR searches (`isCancelled`, `cancel isCompleted`, `Future cancel`,
`cancelled race`, `cancel CancellationException`) find only unrelated items (#2408, #2552, #2010, #2750, #845,
#3280, #3297, #3323, #740).

**Explanation and story.** `explanations/F1.md` corrected: `tryComplete` does not build the `Try` (`cancel` does,
line 283), `tryComplete`'s check at line 385 added, `getValue()` (line 328) and the `NoSuchElementException`
(`Option.java`, line 568) added from the verifier's run, line ranges fixed (60–62/67–69, 385–399, 327–339).
`stories/F1.json`: step 3 source `283, 385, 391`, outcome mentions `getValue()`; `--check-story` reports
0 problems.

Note for reproduction: `FindingFutureCancelTest` and `VerifyFutureCancelValueTest` use `DirectExecutor`, which is
declared in `tests/PromiseTest.kt`.

## T1. `HashMultimap.size()` under `sc`/`jmm` (tool gap, no key)

`out/logs/MultimapSizeTest.sc.log` and `.jmm.log`, scenario 1 (`size()` ‖ `size(); size()`): two
`[ERROR] Expected to replay event with label [1, 76] Read^req(LeafSingleton@13::key) but got
ActorLabel(spanKind=End, threadId=1, actor=size())` / `… Read^rsp(…) but got ThreadFinish` (jmm: `[1, 78]`, `[1, 79]`),
then "The execution has hung" with `size(): NullPointerException` in thread 2 at `Iterator$35.getNext`
(`Iterator.java:1828`, `mapper.apply(that.next())`). The `mapper` is the captured parameter of `Iterator.map`, which
the same thread null-checked at line 1814 just before creating the anonymous iterator (line 1819); a real JVM cannot
read it as `null`. `classic` passes all 9 scenarios (`MultimapSizeTest.classic.log`, 37 s). The size cache itself
(`AbstractMultimap.java`, lines 62 and 232–238) is a benign race on an immutable `Integer`, documented as such
(lines 56–60), so there is no contract to break either.

Catalogued defect: **L16** of `LINCHECK-OPEN-DEFECTS.md` ("Objects the checker has not registered: … objects
captured by a lambda created before the execution …"), in the replay family with **L15**. The multimap and its trie
are built by the test constructor, which runs before tracking starts, and the iteration touches objects created
outside the execution (the static `EmptyNode.INSTANCE`, `HashArrayMappedTrie.java`, lines 285 and 291–292, and the
non-capturing lambda of line 226). The first replay diverges in control flow (the actor ends where the recorded
execution read a leaf key), and the NPE and the "hang" follow from the diverged replay. It is not **L29**: that
defect loses the trace of a genuine failure during trace collection ("Non-determinism found", "Reporting the second
execution"), and neither log contains those lines; here the failure itself is produced by the divergence.
The exact object whose identity breaks was not pinned down (no reproducer, as the agent says); that
`TreeMultimap` passes `jmm` with the same test shape points at the HAMT iteration path.

## T2. `sc`/`jmm` timeouts on lock-heavy scenarios (tool gap, no key)

`out/logs/v1/PromiseTest.{sc,jmm}.log` (TIMEOUT at 120 s in scenario 2 of 4) and `out/logs/v1/StreamTest.{sc,jmm}.log`
(TIMEOUT at 120 s in scenario 2 of 9); `classic` passes both. The operations run `ReentrantLock` (`FutureImpl`,
`Lazy.get`) and atomics on every call. Catalogued defect: **L26** (lock-based code is slow under the experimental
strategy: every AQS CAS and volatile read is an event with reads-from alternatives). The reduced second versions pass
`jmm`.

## Runs made

| # | Command (from `.`) | Result |
|---|---|---|
| 1 | `bin/hunt-compile repos/vavr repos/vavr/tests/VerifyFutureCancelValueTest.kt` | compiled 1 file |
| 2 | `HUNT_LOG_DIR=repos/vavr/out/verify-logs bin/hunt-run repos/vavr FindingFutureCancelTest classic 120` | FAIL, 20111 ms |
| 3 | `HUNT_LOG_DIR=repos/vavr/out/verify-logs bin/hunt-run repos/vavr VerifyFutureCancelValueTest classic 120` | FAIL, 17591 ms |

Upstream sources fetched for the check are in `out/verify-upstream/` (`FutureImpl.main.java`, `Future.main.java`).
