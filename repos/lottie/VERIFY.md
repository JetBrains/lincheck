# Verification — airbnb/lottie-android, com.airbnb.android:lottie:6.7.1

Verifier's re-check of the testing agent's single candidate. Sources read: `sources/` (the 6.7.1 sources jar; its
`LottieTask.java` is byte-identical to the `v6.7.1` tag, commit `c8addcb776f6cd940abaf55ae6b471e55b626eb9`, fetched
again with a GET). JDK 17. 5 `hunt-*` calls: 1 `hunt-compile` (one new file), 4 `hunt-run`. No jcstress, no herd
(plain interleaving).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `LottieTask` calls a listener twice when it is added after the worker set the result but before the main thread ran the posted notification (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines of `setResult`/`notifyListeners`/`addListener`/`notifySuccessListeners`; contract quote; the Android `Looper`/`Handler` fakes against Android's documented behaviour and AOSP's `Looper`; `classic`, `sc`, `jmm` re-run (all FAIL, control passes); a new run with real threads in a fixed order, no Lincheck (2 calls in all four variants, 1 in the controls); upstream #2449 / PR #2470 and the default branch via the GitHub API |

No tool gaps were reported, and none were met.

## F1. LottieTask calls a listener twice when it is added after the worker set the result but before the main thread ran the posted notification

**Source** (`sources/com/airbnb/lottie/LottieTask.java`, read line by line; the agent's lines are right):

- `setResult` (81-87) runs on the executor's worker at the end of `LottieFutureTask.done()` (210 or 212): it reads the
  volatile `result` (82), stores the new result (85) and calls `notifyListeners` (86).
- `notifyListeners` (147-154): `Looper.myLooper() == Looper.getMainLooper()` (149) is false on a pool thread, so it
  posts `this::notifyListenersInternal` to `handler` (152), a `Handler` of the main looper (53).
- `addListener` (94-102, `synchronized`) reads `result` (95), calls `listener.onResult` at once when a value is
  there (96-97), and then adds the listener to `successListeners` in any case (100).
- The posted `notifyListenersInternal` (156-167) reads `result` (158) and calls the `synchronized`
  `notifySuccessListeners` (169-176), which copies the set (172) and calls every listener in it (174).
- So a listener added after line 85 and before the posted message runs is called at line 97 and again at line 174.
  The monitor only orders the two calls. Failure listeners have the same shape (`addFailureListener` 121-129,
  `notifyFailureListeners` 178-190). All shared accesses are volatile or under the monitor: an interleaving bug.

**Contract.** `LottieTask.java:90`: "Add a task listener. If the task has completed, the listener will be called
synchronously." and `LottieTask.java:27`: "A task will produce a single result or a single failure." Upstream reads
these as "once": PR #2470's description calls the same double call a bug — "The listener was called twice because it
was called synchronously in addListener because it was already done and then because of the post, it was called
again." (https://github.com/airbnb/lottie-android/pull/2470).

**Checker artefacts.** None of the addendum §B1/§B3 shapes. No relaxed access is involved (`sc` and `jmm` give the
same two executions). The static fields the test writes (`LottieTask.EXECUTOR`, the fake's `Looper.mainLooper`) are
set at the start of every execution before any read. The `[WARN] Failed to get object field offset for field arg$1`
lines concern the final captured fields of lambdas and do not affect the result. And the outcome reproduces without
Lincheck (below).

**The Android fakes.** `GUIDE-RUN3.md` §3 forbids stubbing loopers and handlers whose behaviour the code relies on.
The agent did not stub them to no-ops: it wrote fakes that behave as Android does (`java-src/android/os/Looper.java`,
`Handler.java`). I checked the four properties F1 depends on against Android's API reference
(https://developer.android.com/reference/android/os/Looper, `.../Handler`) and AOSP's `Looper.java`
(https://android.googlesource.com/platform/frameworks/base/+/refs/heads/main/core/java/android/os/Looper.java):

| What F1 needs | Android | Fake | Same? |
|---|---|---|---|
| `myLooper()` on the executor's worker | "Return the Looper object associated with the current thread. Returns null if the calling thread is not associated with a Looper." (`sThreadLocal.get()`, AOSP Looper.java:419-420); `LottieThreadFactory` threads never call `Looper.prepare()` (LottieThreadFactory.java:18-26), so `null` | `null` on every thread except the main thread (Looper.java:36-39) | yes |
| `getMainLooper()` identity; `myLooper() == getMainLooper()` on the main thread | the static `sMainLooper` (AOSP Looper.java:150-152), one object for every thread; the main thread's thread-local looper is that object | the static `mainLooper`; `myLooper()` returns that same object on the main thread | yes |
| `Handler.post` from a non-looper thread | "Causes the Runnable r to be added to the message queue. The runnable will be run on the thread to which this handler is attached."; never run inside `post` | appends to the main looper's queue (Handler.java:17-20); only the main thread runs it | yes |
| When the posted message runs relative to `addListener` on the main thread | the loop dispatches one message at a time (`mQueue.next()` then `dispatchMessage`, AOSP Looper.java:196, 239): a message posted while the main thread runs some code (a click handler, `onCreate`, a frame) runs only after that code returns, never inside `addListener` | the queue is drained by `runPendingForTest()` after the main thread's own work (the test calls it after `addListener` and the joins) | yes |

FIFO order does not matter for F1 (one message per task). The fake leaves out what F1 does not touch (`post` failing
on a quitting looper, which the main looper never does; delayed, async and front-of-queue messages; sync barriers,
which can only delay the posted message and widen the window). The fake also never runs the posted message *before*
a later `addListener`, which Android allows when the add comes in a later message; that order gives one call, so
leaving it out removes no failing behaviour and adds none. The failing order itself is simple enough to follow by
hand from the source: worker finishes `setResult` → main thread calls `addListener` → main loop runs the message. Any
`Handler` that runs a runnable posted from another thread later on the main thread gives two calls in that order. So
the fakes reproduce the semantics F1 depends on, and the deviation from §3 does not weaken the evidence. The lead may
want `RESULT.md` to say this as plainly as it lists the fakes.

**Evidence that does not rely on Lincheck's memory model.**

- `classic` re-run (`out/verify-logs/FindingLottieTaskDoubleNotificationTest.classic.log`): the control passes 2000
  invocations; the scenario fails ("the listener was called 2 times"). The trace matches the source: the worker runs
  `setResult` (82, 85), `myLooper()` returns `null` (149), `handler.post` (152); then the main thread runs
  `addListener` (95, 97, 100); `runPendingForTest()` runs 1 message; `AtomicInteger.get()` returns 2.
- New test `tests/VerifyLottieTaskRealThreadsTest.kt`, plain JUnit with real threads and joins, no Lincheck
  (`out/verify-logs/VerifyLottieTaskRealThreadsTest.realThreads.log`): the worker is started and joined, then the
  listener is added, then the main loop runs the one posted message. Success and failure listeners, added on the main
  thread or on a background thread: **2 calls in all four cases**. Controls, the listener added before the worker
  starts or after the main loop ran the message: 1 call in all eight cases.
- `sc` and `jmm` re-runs: control exhaustive with 1 execution (`{1=1}`); scenario exhaustive with 2 executions
  (`{1=1, 2=1}`), the same under both models.

**Upstream** (GitHub REST API, GET only).

- Issue #2449, "LottieTask listener triggers twice if a cached url is retrieved a second time" (opened 2024-01-15,
  closed as completed 2024-02-27). Its trigger was a task created already done *on the main thread*: a cached
  composition (`LottieCompositionFactory.cache`, `new LottieTask<>(cachedComposition)`), whose `setResult` then always
  posted. Its repro app crashed with `IllegalStateException: Already resumed` when the listener resumed a coroutine.
- PR #2470, "Call LottieTask listeners synchronously when already on the main thread" (merged 2024-02-27, merge commit
  `f0f24b9550`; not in v6.3.0, first in v6.4.0, checked with the compare API). Its diff only adds the
  `myLooper() == getMainLooper()` branch (now line 149). A result set by the executor's worker still posts, so the
  same mechanism remains for that case.
- No issue or pull request about the worker-thread case. Searched: "listener twice", "called twice", "Already
  resumed", "LottieTask listener", "onResult twice", "addListener twice", "duplicate listener". Open PR #2706
  (looper check for `taskCache`) is about another bug. On the default branch, `master` = `05ea92e903` (2026-02-15,
  #2685), the logic is unchanged: `setResult` 93-99, `addListener` 106-114, `notifyListeners` 159-166 with
  `uiHandler`, `notifySuccessListeners` 181-188.

**How it reaches apps** (by reading, not executed). The agent's reading is right. `LottieCompositionFactory.cache`
returns the in-flight task from the static `taskCache` (782-784), even when the composition is already in
`LottieCompositionCache` (780, put by the worker), and removes it only in a listener (795-801) that runs in the posted
notification. So a main-thread request for the same key in the window gets the finished task. `addListener` on it
calls the listener at once, and the pending notification calls it again. `LottieAnimationView`'s `WeakSuccessListener`
(87-93) then calls `setComposition` twice; the second call plays the animation again when `autoPlay` is set
(668-670) and returns at 672-675.

**Severity: high.** A completion notification is delivered twice to one listener: a lost-or-repeated notification
of a core operation. The issue's repro shows the consequence: a callback that resumes a coroutine throws
`IllegalStateException: Already resumed` on the main thread. This matches earlier runs' rating of a terminal signal
delivered twice (mutiny F1, high).

**Deliverables corrected.** `explanations/F1.md`: the brief now says a plain run with real threads also shows the
double call; the upstream paragraph now names #2449's trigger (a task created already done on the main thread) and
what #2470 changed; the last paragraph describes the fake looper and the real-thread run. Every line number was
checked against `sources/`. `stories/F1.json`: checked, no change needed
(`--check-story`: 8 steps, 0 problems).

### Runs made by the verifier

| Call | Result | Log |
|---|---|---|
| `bin/hunt-compile repos/lottie repos/lottie/tests/VerifyLottieTaskRealThreadsTest.kt` | compiled 1 file | — |
| `hunt-run VerifyLottieTaskRealThreadsTest realThreads 120` | FAIL (expected): 2 calls in the window for all 4 variants, 1 in the 8 controls | `out/verify-logs/VerifyLottieTaskRealThreadsTest.realThreads.log` |
| `hunt-run FindingLottieTaskDoubleNotificationTest classic 120` | FAIL (expected), control passes | `out/verify-logs/FindingLottieTaskDoubleNotificationTest.classic.log` |
| `hunt-run FindingLottieTaskDoubleNotificationTest sc 120` | FAIL (expected): `{1=1, 2=1}`, exhausted, 2 executions | `out/verify-logs/FindingLottieTaskDoubleNotificationTest.sc.log` |
| `hunt-run FindingLottieTaskDoubleNotificationTest jmm 120` | FAIL (expected): `{1=1, 2=1}`, exhausted, 2 executions | `out/verify-logs/FindingLottieTaskDoubleNotificationTest.jmm.log` |

All `hunt-run` calls used `HUNT_LOG_DIR=repos/lottie/out/verify-logs`.
