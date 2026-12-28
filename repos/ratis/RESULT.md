# apache/ratis — org.apache.ratis:ratis-common:3.3.1

JDK 17 (the default). Lincheck `64b0c39d` (kit). 13 `hunt-*` calls: 1 fetch, 3 compiles, 9 runs.

## Scope
`ratis-common` is a utility library, not a library of concurrent data structures.
A grep over `sources/` finds no relaxed access mode anywhere
(`lazySet`, `setRelease`, `getAcquire`, `VarHandle`, `Unsafe`, field updaters: no hits).
The only `volatile` fields are `MemoizedBase.value`, `PeerProxyMap.PeerAndProxy.proxy`, `LifeCycle.name` and two
`ExitUtils` flags. Everything else is `Atomic*`, `synchronized` or a `ReentrantLock`.
So no `sc`/`jmm` difference was expected. The tests check the thread-safety contracts of the four structures the
brief named, most valuable first:

- `ReferenceCountedObject`, built with a fixed value (`Builder.setValue` → the private `ValueWrapper`).
  It is lock-free: one `AtomicInteger` changed with `getAndUpdate` (1 or more = retained, 0 = never retained,
  -1 = completely released). It also has the closer of `retainAndReleaseOnClose`, an `AtomicBoolean` CAS and then
  `release()`.
- `LifeCycle`: a state machine on one `AtomicReference<State>`.
  It has `transitionIfValid`, `compareAndTransition`, the CAS retry loop `transition(UnaryOperator)`, and
  `checkStateAndClose(closeMethod)`, documented as "the given close method will only be executed at most once"
  (`LifeCycle.java:303-307`).
- `MemoizedSupplier` (`MemoizedBase.init`): hand-rolled double-checked locking on the volatile `value`
  (`MemoizedBase.java:39-54`). "All the subclasses are thread safe." (`MemoizedBase.java:32`).
  The initializer publishes a box whose plain field is written after construction.
- `DataBlockingQueue`: "This class is threadsafe." (`DataBlockingQueue.java:40`).
  It has element and byte limits, and every method takes one `ReentrantLock`.
  Only the non-blocking methods are tested (`offer`, `poll`, `peek`, `remove`, `getNumElements`, `getNumBytes`).

Left out:
- `ReferenceCountedObject`'s `ConstructorWrapper`: every method is `synchronized`.
- `SlidingWindow.Client/Server`: every method is `synchronized`, over a `ConcurrentSkipListMap`
  (a JDK class the checker does not model reliably under `jmm`, addendum B1.4).
- `ResourceSemaphore` and `ResourceSemaphore.Group`: a JDK `Semaphore`.
  `Group.tryAcquire` holds the permits of the first resources while it tries the next ones, so a concurrent
  `tryAcquire` can fail even though no sequential order makes it fail. Nothing promises an atomic multi-resource
  acquire, so this would be `BY-DESIGN` under addendum B4.
- `OpenCloseState`: one `AtomicReference`.
- `PeerProxyMap`: needs `RaftPeer`/`RaftPeerId` (protobuf ids with static caches, addendum B3), and `close()` starts
  threads.
- `TaskQueue`: needs an executor. Its only unsynchronized method is `isEmpty()`, a racy size check (B4).
- `RefCountingMap`, `WeakValueCache`, `BiWeakValueCache`: `ConcurrentHashMap.compute`; weak references are
  nondeterministic.
- `AwaitForSignal`: blocks in `Condition.await`.
- `TimeoutScheduler`, `TimeoutExecutor`, `JvmPauseMonitor`, `Daemon`, `ReconfigurationBase`: threads and timers.
- `ExitUtils`, `CodeInjectionForTesting`, `BatchLogger`: static state.
- `DataQueue`, `LongMinMax`, `PureJavaCrc32C`: documented "NOT thread safe".
- `MemoizedFunction`, `MemoizedCheckedSupplier`: they share `MemoizedBase.init` with `MemoizedSupplier`.

The first run carries no copy of these structures: no JCTools, Agrona, ConcurrentLinkedHashMap or DataCarrier code.

## Results
Random scenarios: 8 × 1000 executions, 2 threads; custom scenarios as described in each test file.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ReferenceCountedObjectTest (first version, logs in `out/logs/first-version/`) | org.apache.ratis.util.ReferenceCountedObject (ValueWrapper) | retain, release, get, closer close/get from both threads; 2×3 | PASS | FAIL | FAIL | WRONG-TEST, i.e. F1 (BY-DESIGN) |
| ReferenceCountedObjectTest | org.apache.ratis.util.ReferenceCountedObject (ValueWrapper) | retain, release, get; closer close/get by one owner thread; 2×3 | PASS | not run | PASS | NO-FINDING |
| FindingCloserConcurrentCloseTest | org.apache.ratis.util.ReferenceCountedObject (retainAndReleaseOnClose) | custom: close() ‖ close(); get() | PASS (L24a) | FAIL | FAIL | BY-DESIGN (F1) |
| LifeCycleTest | org.apache.ratis.util.LifeCycle | transitionIfValid, compareAndTransition, transition(UnaryOperator), checkStateAndClose(closeMethod), getCurrentState; 2×3 | PASS | not run | PASS | NO-FINDING |
| MemoizedSupplierTest | org.apache.ratis.util.MemoizedSupplier | get, isInitialized, getInitializedValue; 2×2, no initial part | not run | not run | PASS | NO-FINDING |
| DataBlockingQueueTest | org.apache.ratis.util.DataBlockingQueue | offer, poll, peek, remove, getNumElements, getNumBytes; 2×2 | PASS | TIMEOUT | TIMEOUT | NO-FINDING (classic only) |
| DataBlockingQueueSmallTest | org.apache.ratis.util.DataBlockingQueue | 2 custom: offer ‖ poll at the byte limit and at the element limit | not run | not run | PASS | NO-FINDING |

The `classic` runs of `ReferenceCountedObjectTest` and `LifeCycleTest` were requested explicitly (addendum B2).
`jmm` had passed for both, but a `jmm` pass checks causal order, not real time.

## Findings
### F1. A second concurrent `close()` of a `retainAndReleaseOnClose` closer returns before the reference is released — BY-DESIGN
- Test: `tests/FindingCloserConcurrentCloseTest.kt`.
  Logs: `out/logs/FindingCloserConcurrentCloseTest.{jmm,sc,classic}.log`.
  It was first met in `out/logs/first-version/ReferenceCountedObjectTest.{jmm,sc,classic}.log`.
- Scenario and observed results (`sc` and `jmm` report the same):
  ```
  | close(): closed | close(): closed |
  |                 | get(): v        |
  ```
  The closer holds the object's only reference (count 1).
- Explanation (interleaving, from the `sc` trace):
  1. Thread 1's `close()` wins `closed.compareAndSet(false, true)` (`ReferenceCountedObject.java:92`).
     It calls `release()` (`:93`) and enters `count.getAndUpdate(n -> n <= 1? -1: n - 1)` (`:270`).
     It has not written the count yet.
  2. Thread 2's `close()` loses the CAS at `:92` and returns without releasing.
  3. Thread 2's `get()` reads `count.get()` = 1 (`:244`) and returns the value (`:250`).
  4. Thread 1's update then sets the count from 1 to -1 and calls the release method (`:277`).

  In any sequential order, the first `close()` releases the only reference before the second `close()` returns,
  so that `get()` must throw `IllegalStateException: Failed to get: already completely released.`
  Every access is an atomic (CAS or volatile), so this is not a relaxed-memory effect.
- Contract: "calling `UncheckedAutoCloseable#close()` one or more times is the same as calling `release()` once
  (idempotent)" (`ReferenceCountedObject.java:75-76`). That still holds: there is exactly one release.
  Nothing promises that a `close()` that loses the race waits for the winner's release.
  Both upstream callers use the closer from one owner, in try-with-resources:
  `NettyClientStreamRpc.java:369` and `DataStreamManagement.java:395` (ratis-3.3.1).
  Hence `BY-DESIGN`.
  `ReferenceCountedObjectTest` now restricts `close`/`closerGet` to one thread (`nonParallelGroup = "owner"`).
- Hardware: not needed (a plain interleaving; the thread only has to be preempted between two statements).
- Upstream: not found.
  Jira text search for `retainAndReleaseOnClose` returns RATIS-1990, RATIS-2197 and RATIS-2546, all unrelated.
  `ReferenceCountedObject.java` on `master` is identical to 3.3.1.
- Confidence: high for the behaviour (minimal custom scenario, reproduced under `sc` and `jmm`).
  High that it is not a bug, given the documented contract and the single-owner callers.

## Tool gaps and limitations met
- **L24a (classic false pass)**: `classic` passes `FindingCloserConcurrentCloseTest` and the first version of
  `ReferenceCountedObjectTest`.
  The classic strategy creates no switch point at `AtomicInteger.getAndUpdate`, so it cannot preempt thread 1
  between the `closed` CAS and the count update.
  The interleaving is real; `sc` finds it.
- **L26 (timeout)**: `DataBlockingQueueTest.sc` and `.jmm` hit the 120 s limit in their first scenario.
  That scenario has six locked operations plus an initial and a final one, each with a `ReentrantLock` and a
  `Condition.signal`. `classic` finished 9 scenarios in 61 s.
  The reduced `DataBlockingQueueSmallTest` (one offer racing one poll) passes `jmm` in 50 s.
  The timeout is attributed to L26 (slow lock-heavy code) by its shape. No hang report or thread dump was printed.
- Warnings `[WARN] Failed to get object field offset for field arg$1` / `arg$2` appear in the `DataBlockingQueue` logs.
  They come from the capturing lambdas (hidden classes) that build the message suppliers of
  `Preconditions.assertTrue` in `DataQueue.offer` (`DataQueue.java:105-109`).
  Those fields are read only when an assertion fails. No effect on the results was seen.

## Notes
- The first version of `ReferenceCountedObjectTest` let both threads close the shared closer and stopped at F1.
  It was fixed by giving the closer one owner thread (the Ratis usage) and run again.
  The custom scenario that raced two `close()` calls was replaced by one where the owner's `close()` races another
  thread's `release()`.
- `LifeCycleTest` requests only valid transitions, and reports CLOSING and CLOSED as one value.
  `checkStateAndClose` exposes CLOSING while its close method runs, by design.
  A concurrent `transitionIfValid(CLOSED)` during that window makes the closer's final `transition(CLOSED)` throw
  `ILLEGAL TRANSITION` (read from `LifeCycle.java:309-317`, not run).
  That is a client breaking the close protocol, so CLOSED/CLOSING/EXCEPTION are never requested by the test.
- All tested sources are identical to `master` (checked 2026-12-08): `LifeCycle`, `MemoizedBase`,
  `MemoizedSupplier`, `DataBlockingQueue`, `DataQueue`, `ReferenceCountedObject`.
  3.3.1 (tag 2026-09-08) is the latest release.
- No herd or jcstress runs: there is no `jmm`-only candidate.
