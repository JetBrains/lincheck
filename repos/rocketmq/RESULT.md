# apache/rocketmq — org.apache.rocketmq:rocketmq-store:5.5.1, org.apache.rocketmq:rocketmq-common:5.5.1

Scouting pass: 10 `hunt-*` calls (all used), 3 structures, no jcstress, JDK 17.
`rocketmq-remoting:5.5.1` was fetched as well; its sources were read, nothing in it was tested.
Everything below is a *candidate* for the lead to re-verify.
One run reported here was **not made by this pass**: while this file was being written the lead agent ran the test
I had compiled but not run (`AdaptiveLockTwoInsidePollTest`, classic; see `VERIFY.md`, which is the lead's file).
It is marked "lead's run" wherever it is used.

## Scope
The three modules use no relaxed access mode:
the grep of GUIDE §3a finds only `AtomicIntegerFieldUpdater`s over volatile ints (`DefaultMappedFile.java:76-78`)
and `sun.misc.Unsafe` for the page size (`DefaultMappedFile.java:66-68`).
Relaxed memory can therefore matter only through plain fields shared without a common lock.
The concurrency code is otherwise built from `Atomic*`, `volatile`, `synchronized` and JDK locks,
and most of it needs a running store (mapped files, sockets).

Chosen:

1. `org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl` (with `BackOffSpinLock`, `BackOffReentrantLock`) —
   the commit-log lock when `useABSLock` is set (`CommitLog.java:150-153`), and the only structure testable in isolation
   in which a **plain** field (`adaptiveLock`, line 33) takes part in a cross-thread protocol:
   a volatile gate (`state`), a volatile counter (`currentThreadNum`) and the plain field holding the current lock.
   Contract: `PutMessageLock` — "Used when trying to put message" (`PutMessageLock.java:20`), a lock around the append;
   `swap()` — "Locking mechanism switching" (`AdaptiveBackOffSpinLock.java:31`);
   the comment in `swap()`: "Ensures that no threads are in contention locks as well as in critical zones" (line 148).
2. `org.apache.rocketmq.common.ServiceThread`, `wakeup()` against `waitForRunning()` — a flag-then-check wakeup protocol,
   rewritten in 5.5.1 on `LockSupport` after upstream issue #10543.
   Contract: "the loop re-checks hasNotified, so no wakeup can be lost" (`ServiceThread.java:123-124`);
   "Publish the parking thread so wakeup() can target it (also handles restart)" (line 115).
   All three shared locations (`hasNotified`, `thread`, `stopped`) are atomic or volatile.
3. `org.apache.rocketmq.store.ReferenceResource` (`hold` / `release` / `shutdown` / `cleanup`) — the reference count that
   keeps a mapped file mapped while a reader uses it. All accesses atomic, volatile or under the monitor.
   The class has **no Javadoc**; the invariant is taken from a maintainer's comment (see F2).

Left out:

- `CountDownLatch2`: nothing in the fetched modules uses it any more
  (upstream code search on `develop`: only the class, its test, `ServiceThreadTest` and a doc); AQS state only.
  It is exercised by the control of structure 2.
- `PutMessageSpinLock`, `PutMessageReentrantLock`, `SemaphoreReleaseOnlyOnce`, `PositiveAtomicCounter`,
  `ConcurrentHashMapUtils` (delegates to `computeIfAbsent` on JDK 9+), `ConcurrentTreeMap` ("thread safe", one lock):
  one CAS or one lock each.
- `WaitNotifyObject`, `RunningFlags`: structure cap (see Notes for `RunningFlags`).
- `StatsItem`, `StatisticsItem` ("Warning: no guarantee of itemAccumulates consistency"), `StatisticsBrief`,
  `PerfCounter` ("May have concurrency problem, but it has no effect, we can ignore it."): statistics.
- `GroupTransferService`, `CommitLog.GroupCommitService` / `GroupCheckService`, `AllocateMappedFileService`,
  `MappedFileQueue`, `DefaultMappedFile`, `IndexFile`, `TimerWheel`, `TransientStorePool`, the HA and Netty classes:
  need a `DefaultMessageStore`, files, mapped or direct memory, or channels.
- `RemotingCommand`'s static `HashMap` caches (read without the lock they are written under, lines 349, 366, 372, 376):
  static state survives between the executions of a checker, and the code is reflective.
- `DataVersion`, the config classes, `AccAndTimeStamp`: plain fields, no statement about threads.

## Results
No random scenarios: custom scenarios (`iterations(0)`) and litmus programs only.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| AdaptiveLockUnlockSwapTest | org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl | custom: `lock(); counter++; unlock()` ∥ the same; unlock() swaps by itself | FAIL (71 s) | not run | not run | BUG-SC candidate (F1) |
| AdaptiveLockSwapTest | same | custom: `lock(); counter++; unlock()` ∥ `swap()`; automatic swap off | FAIL (11 s) | not run | not run | BUG-SC candidate (F1) |
| AdaptiveLockTwoInsideSwapTest | same | custom: enter critical section ∥ `swap()`, enter critical section; occupancy counted, `unlock()` failure ignored | PASS (113 s, cap of 100,000 interleavings, not exhaustive) | not run | not run | inconclusive (consequence of F1 not reached) |
| AdaptiveLockTwoInsideTest | same | custom: enter ∥ enter, enter; lock()/unlock() only | not run | not run | not run | — |
| AdaptiveLockTwoInsidePollTest | same | as AdaptiveLockTwoInsideSwapTest, critical section polls a flag twice | not run by this pass (compiled only); **lead's run: FAIL (3.6 s)** | not run | not run | BUG-SC candidate (F1): two threads inside the critical section |
| ServiceThreadWakeupLitmusTest | org.apache.rocketmq.common.ServiceThread | litmus, 3 programs: wait ∥ wakeup; wait ∥ wakeup ∥ wakeup; two waits by two threads in turn, a wakeup for each | n/a (litmus) | not run | PASS (54 s; exhausted: 53, 419, 2757 executions) | NO-FINDING |
| ServiceThreadWakeupLitmusTest, control | the protocol of 5.5.0 rebuilt on org.apache.rocketmq.common.CountDownLatch2 (not library code of 5.5.1) | litmus: wait ∥ wakeup | n/a | not run | "Concurrent test has hung" reported, as expected | known upstream (#10543), fixed in 5.5.1 |
| ReferenceResourceShutdownTest | org.apache.rocketmq.store.ReferenceResource | custom 1: `hold; look; release` ∥ `shutdown`; custom 2: `hold`, then `shutdown` ∥ `shutdown` | FAIL (scenario 2) | FAIL (scenario 2) | FAIL (scenario 2) | BUG-SC candidate (F2); contract not documented |

`sc` / `jmm` of the lock tests were not run:
`lock()` and `swap()` take an array index from `LocalTime.now().getSecond() % 2` (lines 82, 114),
so an execution cannot be repeated once the wall-clock second changes
(the event-structure checker compares every replayed event, `EventStructure.kt:1024`).
This is a prediction from reading, not an observed failure.
The classic runs read the real clock too (the traces show `getSecond(): 52` and `25`);
the two slots are symmetric, so the parity only selects which of two equal counters and sets is used.

## Findings

### F1. `AdaptiveBackOffSpinLockImpl`: a thread that passes the gate just before a swap locks the old lock; everybody else gets the new one (two threads in the critical section), and its `unlock()` throws — BUG-SC (candidate)
- Tests: `tests/AdaptiveLockUnlockSwapTest.kt` (lock()/unlock() only), `tests/AdaptiveLockSwapTest.kt` (explicit `swap()`);
  logs: `out/logs/AdaptiveLockUnlockSwapTest.classic.log`, `out/logs/AdaptiveLockSwapTest.classic.log`.
  Mutual exclusion: `tests/AdaptiveLockTwoInsidePollTest.kt`, log `out/logs/AdaptiveLockTwoInsidePollTest.classic.log` (lead's run).
- Scenario and observed results (`incrementUnderLock` is `lock(); try { c = counter; counter = c + 1; return c } finally { unlock() }`,
  the way `CommitLog.java:1087-1143` uses the lock).
  Lock()/unlock() only:

  | Thread 1 | Thread 2 |
  |---|---|
  | incrementUnderLock(): 0 | incrementUnderLock(): IllegalMonitorStateException |

  With an explicit `swap()` (what `unlock()` calls after releasing, line 99):

  | Thread 1 | Thread 2 |
  |---|---|
  | incrementUnderLock(): IllegalMonitorStateException | swap(): void |

  Sequentially no operation throws.
  Stack trace: `ReentrantLock$Sync.tryRelease` ← `BackOffReentrantLock.unlock(BackOffReentrantLock.java:31)`
  ← `AdaptiveBackOffSpinLockImpl.unlock(AdaptiveBackOffSpinLockImpl.java:96)`.

  Lead's run of `AdaptiveLockTwoInsidePollTest`
  (`enterCriticalSection` returns the number of threads it found inside the critical section; sequentially always 0):

  | Thread 1 | Thread 2 |
  |---|---|
  | enterCriticalSection(): 0 | swap(): void |
  | | enterCriticalSection(): 1 |

  In its trace Thread 1 holds the spin lock (`inside = 1`) when Thread 2, after its `swap()`, takes the mutex and
  reads `inside ➜ 1`.
- Interleaving of the first scenario, from the trace:
  1. T1 and T2, each in `lock()`: `state.get()` returns `true` (line 87).
  2. T1: `currentThreadNum.incrementAndGet()` → 1 (line 90), reads `adaptiveLock` = spin lock (line 91), locks it,
     critical section, `unlock()`: spin lock released (line 96), `currentThreadNum.decrementAndGet()` → 0 (line 97),
     `swap()`: `state.compareAndSet(true, false)` (line 147), `currentThreadNum.get()` → 0 (line 151).
  3. T2: `currentThreadNum.incrementAndGet()` → 1 (line 90), reads `adaptiveLock` = spin lock (line 91).
  4. T1: `adaptiveLock = ` mutex (line 156), `state.compareAndSet(false, true)` (line 164), returns 0.
  5. T2: locks the spin lock, which is free; `counter` 1 → 2; `unlock()` reads `adaptiveLock` = mutex (line 96) and
     calls `ReentrantLock.unlock()` on a lock it does not own.
- Explanation: `lock()` checks the gate (`state`, an `AtomicBoolean`: volatile read, line 87) *before* it announces
  itself (`currentThreadNum`, an `AtomicInteger`: volatile increment, line 90);
  `swap()` closes the gate (CAS, line 147), waits for `currentThreadNum == 0` (volatile read, line 151) and then
  replaces `adaptiveLock` (**plain** write, line 156 or 158; plain reads at lines 91 and 96).
  A thread between lines 87 and 90 is invisible to the swapper.
  This is a check-then-act race on volatile accesses: it needs no relaxed memory.
  The plain field adds nothing outside this window:
  a thread that incremented before the swapper's read of the counter makes the swapper wait for its decrement,
  and a thread that read `state` after the swap's final CAS is ordered after the write by that CAS.
  Cross-check with herd7 under JAM21, on the protocol distilled to one locker and one swapper
  (gate and counter as volatile accesses, the lock field plain; `herd/*.java.litmus`):
  `AdaptiveLockSwap` — old lock at line 91, new lock at line 96 — `Sometimes`;
  `AdaptiveLockSwapCountFirst` — the same with lines 87 and 90 exchanged (announce first, then check the gate),
  either read seeing the old lock — `Never`;
  `AdaptiveLockSwapCorr` — new lock at line 91, old lock at line 96, i.e. the two plain reads of one thread
  disagreeing the other way round — `Sometimes`: a relaxed-memory-only variant inside the same window
  (read-read incoherence on a plain field; needs compiler reordering, not checked against any hardware model, not run).
- Consequences:
  (a) in step 5 the mutex is free and the gate is open, so `lock()` of any other thread succeeds while T2 is inside:
  two threads in the critical section that appends to the commit log — observed in the lead's run above;
  (b), (c) are **by reading, not observed**.
  (b) `unlock()` throws before `currentThreadNum.decrementAndGet()` (line 97), so the counter never returns to 0:
  the next `swap()` that wants to switch spins forever in lines 150-152 with the gate closed,
  and then every `lock()` spins forever in lines 86-88;
  the spin lock taken in step 5 (`BackOffSpinLock.java:52`) is never released either.
  (c) The swap in the other direction (mutex → spin lock, line 158) has the same window;
  there the late thread's `unlock()` is `BackOffSpinLock.unlock()`, an unconditional CAS (`BackOffSpinLock.java:67`)
  that releases the spin lock whoever holds it, and the mutex it took stays locked.
- Contract: a lock ("Used when trying to put message", `PutMessageLock.java:20`; CommitLog relies on it for the append);
  the code states the invariant it wants before switching:
  "Ensures that no threads are in contention locks as well as in critical zones" (line 148).
  Configuration: "Use AdaptiveBackOffLock", `useABSLock = false` by default (`MessageStoreConfig.java:586-588`),
  so only brokers that switch it on are exposed.
- Test set-up: the lock is put into the state from which the next `swap()` switches
  (`setOptimalDegree(10000)`, `setNumberOfRetreat(slot, 1)`, public setters) instead of producing that state by contention;
  upstream's own `AdaptiveLockTest` reaches the mutex after a few contended rounds.
  The second scenario also calls `setOpen(false)`, so that `unlock()` does not swap and `swap()` is an operation of its own.
- Hardware: no jcstress (scout mode). Nothing in the interleaving depends on the memory model;
  the windows are a few instructions wide on each side.
- Upstream: not found — issue and PR searches for `AdaptiveBackOffSpinLock`, `BackOffSpinLock`, `currentThreadNum`,
  `useABSLock`, `IllegalMonitorStateException` (2026-11-18); the review of PR #8663 does not mention it.
  The file is identical on `develop`; the protocol is unchanged since the lock was added
  (PR #8663, merged 2024-10-23, first released in 5.3.2).
- Verified by this pass: the interleaving, by the classic checker, in two scenarios; every step explained from the
  source lines. Verified by the lead's run: two threads inside the critical section.
  Not verified: `sc` / `jmm` (not run, see Results); consequences (b) and (c).
  `AdaptiveLockTwoInsideSwapTest`, my first test for (a), passed its cap of 100,000 interleavings
  (the log has no statistics, so whether the cap was reached is not known);
  `AdaptiveLockTwoInsidePollTest` differs only in the two `poll()` calls inside the critical section
  (see "Classic checker and read-only busy-wait loops" below).
- Confidence: high for the interleaving, the exception and (a); medium for (b) and (c) until they are run.

### F2. `ReferenceResource.shutdown()`: two concurrent first calls both release the initial reference, and `cleanup()` runs while a successful `hold()` is outstanding — BUG-SC (candidate; no documentation says `shutdown()` may be called concurrently)
- Test: `tests/ReferenceResourceShutdownTest.kt`; logs: `out/logs/ReferenceResourceShutdownTest.{jmm,sc,classic}.log`
  (`…classic.first-run.log` is the classic run made before the other two; same report).
- Scenario and observed results, identical under all three checkers
  (`cleanups()` counts the `cleanup()` calls of a test subclass; `shutdown()` is `shutdown(Long.MAX_VALUE)`):

  | Thread 1 | Thread 2 |
  |---|---|
  | hold(): true | |
  | shutdown(): void | shutdown(): void |
  | cleanups(): 1 | |
  | refCount(): 0 | |

  Sequentially: `cleanups(): 0`, `refCount(): 1` — the reference taken by `hold()` is still there.
- Explanation: `shutdown` is a check-then-act on the volatile `available`
  (`if (this.available) { this.available = false; …; this.release(); }`, `ReferenceResource.java:44-47`).
  Both threads read `true` (jmm graph: `T0:23`, `T1:6`), both call `release()`:
  the `AtomicLong` goes 2 → 1 → 0 (`decrementAndGet`, line 57) and the second one runs `cleanup(0)` (line 63).
  All accesses are volatile or atomic; `sc` and `classic` fail in the same way.
  In `DefaultMappedFile` `cleanup` unmaps the file (`DefaultMappedFile.java:722`, `731`).
- Contract: the class has no Javadoc. A maintainer, on why `hold()` is synchronized (upstream issue #1780):
  "hold method must be mutually exclusive with the synchronized block below.
  Otherwise, it is possible that hold returns true and cleanup success."
  Upstream issue #10288 expects that "concurrent destroy is safe" for users of "the existing ReferenceResource protocol".
  Neither sentence says that two threads may call `shutdown()` / `destroy()` on the same file at once;
  **the property the scenario assumes is not promised in writing.**
- Reachability, by reading: `DefaultMappedFile.destroy` calls `shutdown` (`DefaultMappedFile.java:745`) and is reached
  from the periodic clean task (`ConsumeQueueStore.java:77`, `82-84`, `887` → `ConsumeQueue.java:543` →
  `MappedFileQueue.java:586`) and from the admin command `cleanExpiredConsumerQueue`
  (`DefaultMessageStore.java:1621-1624` → `ConsumeQueueStore.java:612`, `327` → `ConsumeQueue.java:1125` →
  `MappedFileQueue.java:810`) with no common lock; issue #10288 lists four such callers.
  Whether two of them really hit the same file within the two statements of lines 44-45 was not tested.
- Scenario 1 (one `shutdown`, one user) runs first and did not fail under any of the three checkers
  (cap of 10,000 executions each; the logs carry no statistics for it).
- Hardware: no jcstress (scout mode); no relaxed memory involved.
- Upstream: not found. Related: #10288 (JVM crash, a writer without a reference; fixed after 5.5.1 by PR #10566, which does not
  touch `ReferenceResource`). `ReferenceResource.java` is identical on `develop` and unchanged since 2016.
- Verified: the interleaving under `classic`, `sc` and `jmm`; explained from the source. Not verified: reachability in a broker.
- Confidence: high that the class behaves so; low to medium that maintainers call it a bug rather than a caller error.

## Tool gaps and limitations met
No reproducers were written (scout mode).

- **`unpark` is not consumed by the `park` it wakes (event-structure checker).**
  In the control's graph (`out/logs/ServiceThreadWakeupLitmusTest.jmm.log`) the single `T2:41: Unpark T1` is the sender of
  five `Park^rsp` events (`T1:92`, `122`, `156`, `198`, `256`).
  A thread that would block in its second `park` keeps spinning,
  and the lost wakeup of the control is reported as "Concurrent test has hung" instead of a deadlock.
  `LockSupport.park` may return spuriously, so this does not weaken the PASS of the 5.5.1 protocol.
- **Wall-clock-dependent code cannot be explored by `sc` / `jmm`** (`LocalTime.now()` in the lock, see Results);
  not run, from reading.
  `System.currentTimeMillis()` and `System.nanoTime()` are different: the checkers replace them by the constant 1337
  (`firstShutdownTimestamp write=1337` in the F2 graphs; `nanoTime` from reading `DeterministicTimeMethodDescriptor.kt`),
  which keeps F2 deterministic and means that the timeout path of `ServiceThread.waitForRunning` (lines 130-133)
  is never taken.
- **Classic checker and read-only busy-wait loops.**
  It switches threads before the conditional back-jump of a `do { v = shared } while (!v)` loop, also on the pass that
  leaves the loop: the traces show `state.get(): true` followed by `switch (reason: active lock detected)`.
  That is exactly the window of F1, which is why F1 was found quickly.
  It is probably also why `AdaptiveLockTwoInsideSwapTest` did not reach the two-threads-inside interleaving
  (two ordinary switches inside the first thread's critical section on top of the forced ones);
  that part is my reading of `LoopTransformer.kt` and `ManagedStrategy.kt`.
  `AdaptiveLockTwoInsidePollTest` puts two passes of such a loop into the critical section;
  in the lead's run all six switches of the failing trace are of this forced kind.
- A PASS log of the classic checker carries no statistics (was the cap of 100,000 interleavings reached?).
- `[WARN] Failed to get object field offset for field arg$1` for the lambdas of the litmus blocks; no effect seen.

## Notes
- The 10 calls: fetch; compile; `hunt-run` classic of AdaptiveLockSwapTest and AdaptiveLockUnlockSwapTest; compile;
  `hunt-run-class` ServiceThreadWakeupLitmusTest (stopped after `jmm` passed); `hunt-run` classic of
  ReferenceResourceShutdownTest; `hunt-run-class` ReferenceResourceShutdownTest (`jmm`, `sc`, `classic`);
  `hunt-run` classic of AdaptiveLockTwoInsideSwapTest; compile (adds AdaptiveLockTwoInsidePollTest, which I did not run).
  `out/logs/AdaptiveLockTwoInsidePollTest.classic.log` and `VERIFY.md` come from the lead agent.
  herd7 (free): three litmus files for F1, see there.
- `ServiceThreadWakeupLitmusTest`: a block terminates only if every `waitForRunning()` returns, so a lost wakeup
  would be reported as a deadlock or a hang. Covered: `wakeup()` against `waitForRunning()`.
  Not covered: the timeout, `stopped` and interrupt exits, `start()` / `shutdown()` (they log and start real threads).
  The control is my reconstruction of the 5.5.0 methods (from the `rocketmq-all-5.5.0` tag) on the library's
  `CountDownLatch2`; the reported execution has the waker's `countDown` (state 1 → 0) ordered before the waiter's
  `reset()` (state → 1), the interleaving of issue #10543. It ran under `jmm` only; `preFixControl` (both models) was not run.
- I first skipped `sc` / `jmm` for `ReferenceResourceShutdownTest` because `shutdown()` stores the current time;
  the classic trace showed the constant 1337, and the second call ran all three.
- Observed by reading, not tested, not counted as findings:
  (a) `RunningFlags` updates a `volatile int` with `|=` and `&=` (`RunningFlags.java:35`, `47`-`166`), a lost-update
  pattern; the flags are set from the periodic disk check (`DefaultMessageStore.java:2448-2564`), the dispatcher
  (`ConsumeQueue.java:772`) and others. No statement about threads in the class.
  (b) `EpochFileCache.doTruncateSuffix` sets the end offset on a copy: `lastEntry()` returns `new EpochEntry(…)`
  (`EpochFileCache.java:155`, `267-269`), so the remaining last entry keeps its old end offset. Sequential, not a race.
  (c) `RemotingCommand.isFieldNullable` reads a `HashMap` outside the lock it is written under and unboxes the result
  (lines 366-372); a `null` during a resize would throw, but the caller catches `Throwable` (line 334).
- Line numbers refer to the sources jars of 5.5.1 under `sources/`.
  `notes/dump_method_code.py` prints a method's bytecode without a JVM (used to check the shape of the loops).
