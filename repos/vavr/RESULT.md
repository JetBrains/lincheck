# vavr-io/vavr — io.vavr:vavr:1.1.0

JDK 17 (the class files are Java 8, version 52). 11 of the 18 `hunt-*` calls used (1 fetch, 2 compiles, 8 runs);
no herd, no jcstress (no relaxed-memory candidate). 1.1.0 is the newest release and still has `io.vavr.concurrent`,
so no 0.10.x artifact was needed.

## Scope
Vavr is a functional library: almost everything is an immutable persistent collection whose fields are all `final`.
The grep of `GUIDE.md` §3a finds no relaxed access mode, no `VarHandle`, no `Unsafe`, no field updater.
Shared mutable state exists only in four places, and those are the four structures tested:

- `io.vavr.Lazy` (brief): `get()` is double-checked locking over two `volatile` fields and a `ReentrantLock`
  (`Lazy.java`, lines 65–71, 171–187). Contract: "the computation is performed at most once" (line 40). The
  supplier returns an object whose plain fields are set after its constructor, so a reader that got it without a
  happens-before edge would see them unset; it also counts its calls, so a second evaluation shows.
- `io.vavr.concurrent.FutureImpl` behind `Promise.make(executor)` (brief), with a direct executor (callbacks run in
  the calling thread): `volatile value` and `volatile cancelled`, the callback queue `actions` a plain field under a
  `ReentrantLock` (`FutureImpl.java`, lines 55–92). Contract: `Promise` "API for concurrent completion"
  (`Promise.java`, lines 64–73), `Future` "two states" (`Future.java`, lines 45–48) and the callback rules
  (lines 51–54). `fired()` (callbacks run) is called only in the post part: callbacks run after the completed state is
  visible, by design ("make the completed state public *before* performing the actions", `FutureImpl.java`, line 390).
- `io.vavr.collection.Stream`: each `Cons` keeps its tail in a `Lazy` (`Stream.java`, lines 1988–1993), and
  `Stream.ofAll(iterable)` pulls elements from the shared iterator inside those suppliers (lines 2258–2259). Two
  threads walk one stream built over an iterator with a plain counter; an element pulled twice would shift the
  values.
- `io.vavr.collection.AbstractMultimap.size()`: the only plain racy field of the immutable collections, a
  `transient Integer size` cache (`AbstractMultimap.java`, line 62, filled at lines 232–238) whose Javadoc calls
  the race benign (lines 56–60). Tested through `HashMultimap` and, after a tool failure, through `TreeMultimap`.

Left out: `Function1`…`Function8.memoized()` and the checked variants (a `HashMap` behind one `ReentrantLock`
around the whole lookup-or-compute, e.g. `Function1.java`, lines 204–225) and `Function0.memoized()` (a `Lazy`,
`Function0.java`, line 199) — covered by `LazyTest` or trivially locked; `Future.find/sequence/firstCompletedOf`
(built on `onComplete`, with their own lock and atomics); `Future.await` (parks through
`ForkJoinPool.managedBlock`) and asynchronous `Future.of`/`run` (they need a thread pool); `Lazy.val`
(`java.lang.reflect.Proxy`, addendum B3); the `Iterator` implementations and the `JavaConverters` views (mutable,
single-threaded objects with plain fields, no thread-safety promise); the serialization proxies' `transient`
fields (used only while deserializing).
No copy of a first-run structure (JCTools, Agrona, ConcurrentLinkedHashMap, …) is in the library.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| LazyTest | io.vavr.Lazy | get / isEvaluated; 1 custom + 8 random scenarios, 1000 invocations | not run | not run | PASS | NO-FINDING |
| PromiseTest (first version) | io.vavr.concurrent.FutureImpl via Promise.make | trySuccess / isCompleted / getValue / onComplete, fired() in post; 4 custom scenarios, 2000 invocations | PASS | TIMEOUT | TIMEOUT | — (see second version) |
| PromiseTest | io.vavr.concurrent.FutureImpl via Promise.make | the same 4 custom scenarios, 300 invocations, one counter | not run | not run | PASS | NO-FINDING |
| FindingFutureCancelTest | io.vavr.concurrent.FutureImpl | custom: cancel(false) ‖ isCancelled(), isCompleted() | FAIL | FAIL | FAIL | BUG-SC (F1) |
| StreamTest (first version) | io.vavr.collection.Stream (Cons + Lazy tails) | get(1..3) / length(); 1 custom + 8 random scenarios, 1000 invocations | PASS | TIMEOUT | TIMEOUT | — (see second version) |
| StreamTest | io.vavr.collection.Stream (Cons + Lazy tails) | 2 custom scenarios (get(2) ‖ get(1), get(3); length() ‖ get(3), post length()), 500 invocations | not run | not run | PASS | NO-FINDING |
| MultimapSizeTest | io.vavr.collection.AbstractMultimap (via HashMultimap) | size / containsKey; 1 custom + 8 random scenarios | PASS | FAIL | FAIL | TOOL-GAP (T1) |
| TreeMultimapSizeTest | io.vavr.collection.AbstractMultimap (via TreeMultimap) | size / containsKey; 1 custom + 4 random scenarios, 500 invocations | not run | not run | PASS | NO-FINDING |

The first versions of `PromiseTest` and `StreamTest` timed out under `sc` and `jmm` (120 s each) in their second
scenario: `PromiseTest` passed scenario 1 (two `trySuccess`) and stopped in scenario 2 (`trySuccess(2)` ‖
`onComplete(); onComplete()`); `StreamTest` passed its custom scenario and stopped in the first random one (three
`length()` walks and a `get`). All first-version logs are copied to `out/logs/v1/`; in `out/logs/`, `PromiseTest.jmm.log` and
`StreamTest.jmm.log` are the second versions, and the `classic`/`sc` logs of these two classes are the first versions'
(the second versions passed `jmm`, so `sc` and `classic` were not run again).
The `jmm` passes of the second versions are within the stated invocation bounds (the harness does not report
whether the exploration was exhausted).

## Findings

### F1. `Future.cancel` is visible half-done: `isCancelled()` returns `true` while `isCompleted()` still returns `false` — BUG-SC
- Test: `tests/FindingFutureCancelTest.kt`, logs: `out/logs/FindingFutureCancelTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F1.md`, story: `stories/F1.json`.
- Scenario and results (the same under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | cancel(): true | isCancelled(): true |
  | | isCompleted(): false |

  `cancel()` is `future.cancel(false)` on the pending future of `Promise.make(directExecutor)`.
- Explanation: `cancel` takes the lock, checks that the future is pending, and sets the volatile flag
  `this.cancelled = true` (`FutureImpl.java`, line 282). Only then does it build
  `Try.failure(new CancellationException())` and call `tryComplete` (line 283), which takes the lock again (line 391)
  and stores the result with the volatile write `this.value = Option.some(...)` (line 399). Both fields are documented
  `GuardedBy("lock")` (lines 56–69), but the readers do not take the lock: `isCancelled()` returns `cancelled`
  (line 333) and `isCompleted()` returns `value.isDefined()` (line 338). The classic trace switches to thread 2 inside
  `tryComplete`'s `lock.lock()`, after line 282 and before line 399; thread 2 reads `cancelled → true` and
  `value → None`. This is a plain interleaving; no memory reordering is involved. By the code, `getValue()` (line 328)
  returns `None` and `isFailure()` (`Future.java`, line 844) returns `false` in the same window (not run).
- Contract: `Future.java`, lines 45–48: "A {@code Future} has two states: … Pending: The computation is ongoing. Only a
  pending future may be completed or cancelled. … Completed: The computation has finished, either successfully with a
  result, with an exception, or via cancellation." Line 823, `isCompleted()`: "Checks whether this {@code Future} is
  completed, i.e., whether it has finished with a value, failed, or was cancelled." Line 667, `cancel`: "If the future
  is successfully cancelled, its result becomes a {@code Failure(CancellationException)}." A future that reports
  itself cancelled is therefore completed; no sequential order gives `isCancelled() == true` followed by
  `isCompleted() == false`.
- Hardware: not run; it is an interleaving, not a memory-model effect. The window covers the creation of a
  `CancellationException` (with its stack trace) and one reentrant lock acquisition, so real threads can hit it.
- Upstream: not found. `cancel` is identical on `main` (`FutureImpl.java`, lines 286–302, last push 2026-11-18), and
  `main` adds `completeWithFailure` (lines 455–468), which sets `cancelled = true` before `tryComplete` in the same
  order for an `InterruptedException` cause. Issue search (`isCancelled`, `cancel isCompleted`, `FutureImpl cancel`
  pull requests) finds only unrelated #2010, #2408, #2552, #3107, #3323.
- Confidence: high that the behaviour is real (the classic checker shows it on the real classes, no stubs). The impact
  is small: no completion is lost or doubled, and only a reader that combines `isCancelled()` with `isCompleted()`,
  `getValue()` or `isFailure()` during the window sees the inconsistency. Reading `value` before `cancelled` in
  `isCancelled()` (`return isCompleted() && cancelled;`) would close it, since `cancelled` is written first.

## Tool gaps and limitations met
- **T1. `HashMultimap.size()`: replay errors and an impossible `NullPointerException` under `sc` and `jmm`.**
  `out/logs/MultimapSizeTest.{sc,jmm}.log`, scenario 1 (`size()` ‖ `size(); size()`):
  `[ERROR] Expected to replay event with label [1, 76] Read^req(LeafSingleton@13::key) but got
  ActorLabel(spanKind=End, threadId=1, actor=size())` (jmm: `[1, 78]`), then a second replay error, then
  "The execution has hung" with `size(): NullPointerException` in thread 2:
  `Cannot invoke "java.util.function.Function.apply(Object)" because "<local17>" is null` at
  `Iterator$35.getNext(Iterator.java:1828)` — the captured `mapper` of `Iterator.map`, a final field of an object the
  same thread has just created, which cannot be `null`. Classic passes all 9 scenarios. The same size cache reached
  through `TreeMultimap`, whose map iterates with an anonymous `RedBlackTree` iterator (`RedBlackTree.java`, lines
  278–298), passes `jmm`. Hypothesis, not verified: the `mapper` is the non-capturing lambda
  `node -> Tuple.of(node.key(), node.value())` of `HashArrayMappedTrie.java`, line 226, a call-site singleton
  created in an earlier execution, which the checker does not track (defects L15/L16 of
  `LINCHECK-OPEN-DEFECTS.md`). No reproducer written (scout budget).
- **T2. Slow exploration of lock-heavy scenarios.** See the first versions of `PromiseTest` and `StreamTest`
  above: `sc` and `jmm` TIMEOUT at 120 s where classic passes in 43 s and 71 s. Probably defect L26 (every
  execution replays `ReentrantLock`/AQS internals and atomic RMWs); fewer invocations or custom scenarios pass.
- Every `sc`/`jmm` log that runs `FutureImpl.perform` or the `Stream` suppliers prints
  `[WARN] Failed to get object field offset for field arg$1` (and `arg$2`): the fields of capturing lambdas
  (hidden classes). No failure here was traced to it; whether it hides behaviour from the passes is not known.

## Notes
- The tests create every object under test in the test class's constructor; the supplier, the iterator source, the
  executor and the callbacks are small named Kotlin classes, not lambdas. Keys start at 2 (`GUIDE-RUN2.md` §6).
- `Lazy.equals` calls `get()` (`Lazy.java`, line 280) and the checker calls `equals` on receivers (addendum B3);
  the tests have one `Lazy`/`Stream` each, and no spurious evaluation showed up in the results.
- `FindingFutureCancelTest` is both the structure test and the minimized test for `cancel`: `cancel` was kept out
  of `PromiseTest` so that the window would not mask the callback scenarios.
