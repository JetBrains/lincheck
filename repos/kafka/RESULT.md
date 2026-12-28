# apache/kafka — org.apache.kafka:kafka-clients:4.4.0, org.apache.kafka:kafka-server-common:4.4.0

Scouting pass (the brief's "Scout mode", cap 10 `hunt-*` calls and 3 structures):
9 calls were used — 1 `hunt-fetch`, 3 `hunt-compile`, 5 `hunt-run-class` — on 3 structures. JDK 17.
Every entry under "Findings" is a *candidate* for the lead to re-verify; jcstress was not run.

## Scope
The two artifacts contain no relaxed-order accesses at all:
the guide's grep (`lazySet|putOrdered|setRelease|setOpaque|getAcquire|getOpaque|getPlain|weakCompareAndSet|sun.misc.Unsafe|VarHandle|FieldUpdater`)
matches only `Utils.java:121-122` (a `byteArrayViewVarHandle` that reads ints out of a `byte[]`)
and `ByteBufferUnmapper.java` (a method handle to `Unsafe.invokeCleaner`).
Relaxed memory can therefore matter only where a plain field is read without the lock that guards its writes.
Reading the sources for that (GUIDE §3a) left three kinds of code, one structure was taken from each:

1. **Racy caches in plain fields** — `org.apache.kafka.common.TopicPartition` (tested):
   `hashCode()` caches the hash in the plain field `hash` and reads it twice on the fast path.
   The same two-read shape, by reading only (not run):
   `MetricName.hashCode()` (`MetricName.java:108-109`), `TopicPartitionReplica.hashCode()` (`TopicPartitionReplica.java:56-57`)
   and `Bytes.hashCode()` (`Bytes.java:92-96`), whose result `Bytes.equals` compares first (`Bytes.java:107`).
   `Node.hashCode()` (`Node.java:131-143`) is the safe variant: one read into a local,
   and the cached value is a boxed `Integer`, whose `value` field is final.
2. **A lock-free state machine with a flag-then-check protocol** —
   `org.apache.kafka.clients.consumer.internals.WakeupTrigger` (tested):
   one `AtomicReference` updated only through `getAndUpdate`, with update functions that have side effects.
   It implements `KafkaConsumer.wakeup()` for the new consumer (`AsyncKafkaConsumer`, `group.protocol=consumer`;
   the default is `classic`, `ConsumerConfig.java:121`) and for `ShareConsumerImpl`.
   Only volatile/CAS accesses, so `sc` and `jmm` cannot differ (§3a item 4); chosen for its interleavings.
3. **Hand-rolled double-checked locking** — `org.apache.kafka.common.header.internals.RecordHeader` (tested):
   lazy `key()`/`value()` with three volatile fields and the plain field `keyBuffer` (`RecordHeader.java:27-30`),
   and a documented contract (see Results).

Threading contracts used in the tests:
`KafkaConsumer.java:442-447`: "The Kafka consumer is NOT thread-safe. […] The only exception to this rule is {@link #wakeup()},
which can safely be used from an external thread to interrupt an active operation." —
the application-side operations of the `WakeupTrigger` tests are in one non-parallel group, `wakeup()` is free.
`TopicPartition` and `RecordHeader`: see the findings and the Results table.

Read and left out, because every shared access is volatile, atomic or under one lock (no `sc`/`jmm` difference possible),
and the 3-structure cap went to the code above:
`CopyOnWriteMap` (volatile map, synchronized writers);
`KafkaFutureImpl` (a `CompletableFuture` wrapper);
`TimerTask` / `TimerTaskEntry` / `TimerTaskList` / `TimingWheel` / `SystemTimer`
(volatile `list` and `timerTaskEntry`, `next`/`prev` only under the list and entry monitors, a read-write lock around `advanceClock`;
`TimingWheel.java:94-95` documents "This class is not thread-safe. […] Simultaneous add calls are thread-safe",
and `TimerTaskEntry.java:46-48` documents the remaining cancel/re-insert race as "a rare case");
`DelayedOperation` / `DelayedOperationPurgatory` (volatile flag, `ReentrantLock`, `ConcurrentHashMap`, `ConcurrentLinkedQueue`;
needs 512 watcher lists and Yammer gauges per instance);
`Sensor` / `KafkaMetric` / `Metrics` (monitors); `SimpleMemoryPool` (atomics);
`ProduceRequestResult`, `FutureRecordMetadata`, `TransactionalRequestResult` (volatile fields and a latch);
`RequestFuture` (CAS plus `ConcurrentLinkedQueue`); `FetchBuffer` (one lock); `PositionsValidator` (atomics);
`SynchronizedCache` + `LRUCache` (monitor); `MetadataSnapshot` (published through the volatile `Metadata.metadataSnapshot`).
Out of scope: `BufferPool` (blocking allocation), `KafkaEventQueue`, `KafkaScheduler`, `ShutdownableThread`, login refreshers
(own threads and wall-clock time), the `timeline` classes ("requires external synchronization"),
the consumers, producer, admin client and network layer (need a broker or are documented as not thread-safe).

## Results
Custom scenarios only (`iterations(0)`, up to 10 000 executions); timeout 180 s; every run finished in under 4 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingWakeupLostAtTimeoutTest | org.apache.kafka.clients.consumer.internals.WakeupTrigger | custom scenario: timed-out call ‖ wakeup, then the next call (with a marker write for the classic checker) | FAIL | FAIL | FAIL | BUG-SC candidate (F1) |
| WakeupTriggerLostWakeupTest | org.apache.kafka.clients.consumer.internals.WakeupTrigger | the same scenario without the marker | PASS | FAIL | FAIL | BUG-SC candidate (F1); the classic PASS is a false negative of that checker (see Tool gaps) |
| WakeupTriggerTest | org.apache.kafka.clients.consumer.internals.WakeupTrigger | custom scenario: two blocking calls ‖ wakeup | PASS | FAIL | FAIL | BUG-SC candidate (F2); the classic PASS is a false negative of that checker (see Tool gaps) |
| TopicPartitionHashTest | org.apache.kafka.common.TopicPartition | custom scenario: hashCode ‖ hashCode | not run | PASS | FAIL | BUG-JMM-WEAK candidate (F3): compiler reordering only, JMM-SPEC-ONLY by the lead's precedent |
| RecordHeaderLazyTest | org.apache.kafka.common.header.internals.RecordHeader | two custom scenarios over key() and value(), 2 threads × 2 operations | not run | not run | PASS | NO-FINDING |

`RecordHeaderLazyTest` checks the contract of `ConsumerRecord.java:49-51`:
"each individual {@link org.apache.kafka.common.header.Header} instance is <b>read thread-safe</b>; that is,
it is safe for multiple threads to read the same header's key or value concurrently as long as no thread modifies it."
One header is built from buffers before the threads start, as the consumer builds it from a fetched record.

## Findings

### F1. A `wakeup()` that arrives when a timed wait has just expired raises no `WakeupException` at all — BUG-SC (candidate)
- Test: `tests/FindingWakeupLostAtTimeoutTest.kt`, logs: `out/logs/FindingWakeupLostAtTimeoutTest.{classic,sc,jmm}.log`;
  first seen with `tests/WakeupTriggerLostWakeupTest.kt` (`out/logs/WakeupTriggerLostWakeupTest.{sc,jmm,classic}.log`).
- Scenario and observed results (all three checkers report the same table for the finding test):

  | Thread 1 (application) | Thread 2 |
  |---|---|
  | timedOutCall(): void | wakeup(): void |
  | *both have returned* | |
  | nextCallAndWakeupExceptionRaised(): false | |

  `timedOutCall` is one blocking consumer call whose wait runs into its timeout, as `AsyncKafkaConsumer.commitSync(timeout)` makes it
  (`AsyncKafkaConsumer.java:1819-1823`): `wakeupTrigger.setActiveTask(commitFuture)`,
  `ConsumerUtils.getResult(commitFuture, requestTimer)`, and `wakeupTrigger.clearTask()` in `finally`.
  The wait is replaced by the last look that `CompletableFuture.get(timeout)` takes at the future when the time is up
  (`future.isDone`): completed by a wakeup → `WakeupException`, still pending → `TimeoutException`.
  The second operation is the next blocking call and returns whether any call has ended with a `WakeupException` so far.
  Sequentially it is always `true`; `false` means that the completed `wakeup()` had no effect, now or later.
- Explanation (event ids from `FindingWakeupLostAtTimeoutTest.jmm.log`; every racing access is volatile or a CAS):
  - application thread: `setActiveTask` installs the task
    (`T0:18 Write Volatile AtomicReference#4.value write=ActiveFuture#6`, `WakeupTrigger.java:77-79`);
    the wait gives up: `T0:20 Read Volatile CompletableFuture#2.result read=null`.
    In the real code this is the last read of `result` in `CompletableFuture.timedGet` (JDK 17 `CompletableFuture.java:1926`);
    after it the thread only throws — `TimeoutException` at `CompletableFuture.java:1960`,
    rethrown at `ConsumerUtils.java:230-231` — and reaches `finally`.
  - `wakeup()`: reads the task (`T1:9 … read=ActiveFuture#6`, `rf: T0:18`), completes its future
    (`T1:35 Write Volatile CompletableFuture#2.result write=AltResult#16`, i.e.
    `active.future().completeExceptionally(new WakeupException())`, `WakeupTrigger.java:46`),
    gets `true` and therefore stores `null` (`WakeupTrigger.java:51`: `return wasTriggered ? null : new WakeupFuture();`;
    `T1:40 Write Volatile AtomicReference#4.value write=null`). For `WakeupTrigger` the wakeup is now delivered.
  - application thread: `clearTask()` finds nothing to clear (`T0:30 … read=null`, `rf: T1:40`).
    Nobody reads `CompletableFuture#2` again, so the `WakeupException` stored in it is never seen.
  - next call: `setActiveTask` finds `null` (`T0:48`), its future stays pending (`T0:56 … read=null`),
    `T0:69 Read Volatile …wakeupExceptionRaised read=false`.
  The classic checker shows the same interleaving on real memory:
  `future.isDone(): false` → switch → `wakeup()` (`CompletableFuture#1.completeExceptionally(WakeupException#1): true`)
  → `trigger.clearTask()` → next call → `false`.
  The same three calls around a timed wait are in `awaitPendingAsyncCommitsAndExecuteCommitCallbacks`
  (`AsyncKafkaConsumer.java:1841-1847`) and in `collectFetch` (`:2054-2059`), where the timeout is swallowed
  (`catch (TimeoutException e) { return Fetch.empty(); }`) and `poll()` goes on.
  `ShareConsumerImpl` waits without a timeout under its active task (`ShareConsumerImpl.java:856-874`), so F1 is about
  `AsyncKafkaConsumer` only (by reading).
- Contract. `KafkaConsumer.java:1917-1919`: "Wakeup the consumer. This method is thread-safe and is useful in particular to
  abort a long poll. The thread which is blocking in an operation will throw {@link org.apache.kafka.common.errors.WakeupException}.
  If no thread is blocking in a method which can throw {@link org.apache.kafka.common.errors.WakeupException},
  the next call to such a method will raise it instead."
  `commitSync(Duration)` (`KafkaConsumer.java:996-997`): "@throws org.apache.kafka.common.errors.WakeupException
  if {@link #wakeup()} is called before or while this function is called".
  The Javadoc does not say which exception wins when a timeout and a wakeup coincide (`:1005-1006` also promises
  "TimeoutException if the timeout expires before successful completion"); it has no reading in which the wakeup disappears.
  Upstream treats that symptom as a bug: KAFKA-16577 (PR #15784, "The KafkaAsyncConsumer would occasionally fail to stop when
  wakeup() was invoked") and PR #21586 ("Which leads to the wakeup request never being fulfilled") fixed the two cases in which
  the future was *already completed*; the case here — future pending, waiter gone — passes both checks.
- Hardware: not run (scout mode; not a relaxed-memory pattern, any JVM).
  The window is the code between the last look of `get(timeout)` and the `finally` block,
  essentially the construction of two exceptions (by reading).
- Upstream: not found (GitHub PR search for `WakeupTrigger`, `wakeupTrigger clearTask`, "wakeup lost timeout commitSync", `setActiveTask`;
  JIRA not searched). `WakeupTrigger.java` on `trunk` (head a8f16c925e, 2026-11-18) is byte-identical to 4.4.0,
  and `AsyncKafkaConsumer.java` there has the same three calls around the same timed waits (`upstream/`).
- Verified: `classic` FAIL, `sc` FAIL, `jmm` FAIL on the minimized scenario; the interleaving explained from the Kafka and
  JDK 17 source lines; contract quoted.
  Not verified: a run of the real consumer (needs a broker) — the test repeats the consumer's three `WakeupTrigger` calls and
  replaces the timed wait by its last look at the future; how often the application-side timer expires before the
  background `CompletableEventReaper` completes the same future with a `TimeoutException`
  (`CompletableEventReaper.java:100-110`; in that order the wakeup is kept, by reading); hardware reproduction.
- Confidence: high that the interleaving exists; medium on how the maintainers weigh it
  (by reading: a shutdown that relies only on `WakeupException` keeps polling,
  the documented pattern with a `closed` flag, `KafkaConsumer.java:452-482`, survives it).
  The test differs from `WakeupTriggerLostWakeupTest` only by `timedOut = true`, a volatile write to a test field between the
  look and `clearTask()`, which gives the classic checker a switch point (see Tool gaps).

### F2. One `wakeup()` raises `WakeupException` in two consecutive blocking calls (and leaves a third pending) — BUG-SC (candidate)
- Test: `tests/WakeupTriggerTest.kt`, logs: `out/logs/WakeupTriggerTest.{sc,jmm,classic}.log`;
  hardware reproducer written but neither compiled nor run: `jcstress/KafkaWakeupTriggerDoubleWakeup.java`.
- Scenario and observed results (`sc` and `jmm` report the same execution; `classic` PASS, see Tool gaps):

  | Thread 1 (application) | Thread 2 |
  |---|---|
  | blockingCall(): true | wakeup(): void |
  | blockingCall(): true | |

  `blockingCall` is one blocking consumer call (`setActiveTask(future)`, wait, `clearTask()` in `finally`); the wait ends
  with the result (`future.complete(…)` succeeds) unless a wakeup has completed the future first; it returns whether the
  call ends with `WakeupException`. With a single `wakeup()` at most one of two calls can return `true` sequentially.
- Explanation (event ids from `WakeupTriggerTest.jmm.log`; every racing access is volatile or a CAS).
  `wakeup()` is `pendingTask.getAndUpdate(task -> { … })` (`WakeupTrigger.java:41-63`) and its update function completes the
  active future (`:46`). `AtomicReference.getAndUpdate` (JDK 17 `AtomicReference.java:184-193`) applies the function,
  then tries `weakCompareAndSetVolatile(prev, next)`, and on failure re-reads and applies the function again:
  - `T1:9`: `get()` reads `ActiveFuture#6` of the first call; the function completes its future
    (`T1:35 Write Volatile CompletableFuture#2.result write=AltResult#9`) and returns `null`;
  - the application thread sees the `WakeupException` (`T0:22 … result read=AltResult#9`, `rf: T1:35`: first call woken),
    clears the task (`T0:34 … value write=null`, `WakeupTrigger.java:139-146`) and starts the next call
    (`T0:50 … value write=ActiveFuture#13`);
  - `T1:39`: the compare-and-set `(ActiveFuture#6 → null)` reads `ActiveFuture#13` and fails; `T1:41` re-reads;
    the function runs a second time, creates a second `WakeupException#20` and completes the second call's future
    (`T1:67 Write Volatile CompletableFuture#11.result write=AltResult#14`; `T0:54`: second call woken);
  - the second call clears its task (`T0:66`), the compare-and-set fails again (`T1:71`), the third application of the
    function sees `null` and installs a `WakeupFuture` (`T1:77`), which the next `setActiveTask` turns into a third
    `WakeupException` (`WakeupTrigger.java:80-86`; by reading, not part of the scenario).
  In the real consumer the waking thread unparks the blocked application thread inside the update function,
  i.e. before its compare-and-set: `completeExceptionally` → `postComplete` → `Signaller.tryFire` → `LockSupport.unpark`
  (JDK 17 `CompletableFuture.java:2159-2164`, `:492-513`, `:1844-1851`) — from reading, not measured.
  The two `complete(…)` calls of the test fail in this execution, i.e. they change nothing:
  the execution uses only what `wakeup()`, `setActiveTask` and `clearTask` do.
- Contract. `KafkaConsumer.java:1917-1919` (quoted in F1): the blocked thread throws, or "the next call to such a method will
  raise it instead". `WakeupTrigger.java:34-39`: "If there are active tasks, complete it with WakeupException, then unset
  pending task […] If the current task has already been woken-up, do nothing."
  JDK, `AtomicReference.getAndUpdate` (`AtomicReference.java:176-178`): "The function should be side-effect-free,
  since it may be re-applied when attempted updates fail due to contention among threads."
  No Javadoc sentence says "exactly one WakeupException per wakeup()" in so many words.
- Hardware: not run. `jcstress/KafkaWakeupTriggerDoubleWakeup.java` lets the application actor really park in `get()`;
  the outcome to look for is `true, true`.
- Upstream: not found (same searches as F1, plus the review comments on `WakeupTrigger.java` in PRs #14118, #14746, #14752,
  #17304, #21586 for "getAndUpdate", "side effect", "twice"); `trunk` is byte-identical.
- Verified: `sc` FAIL and `jmm` FAIL with the same execution; explained from the Kafka and JDK source lines; contracts quoted.
  Not verified: confirmation by the classic checker (it cannot interleave inside `getAndUpdate`) or on hardware;
  the real consumer.
- Confidence: high that the interleaving exists (three volatile/CAS steps, documented re-application);
  low to medium on its frequency — the waking thread has to lose the CPU between `completeExceptionally` and its compare-and-set
  for as long as the application thread needs to leave the call.

### F3. `TopicPartition.hashCode()` can return 0 for a partition whose hash is 1108 — BUG-JMM-WEAK (candidate, compiler reordering only)
- Test: `tests/TopicPartitionHashTest.kt`, logs: `out/logs/TopicPartitionHashTest.{jmm,sc}.log`;
  herd7: `herd/HashDoubleRead.java.litmus`, `herd/HashDoubleReadVolatile.java.litmus`, `herd/HashDoubleReadArm.litmus`.
- Scenario and observed results. One `TopicPartition("t", 1)`, created before the threads start:

  | Thread 1 | Thread 2 |
  |---|---|
  | hash(): 1108 | hash(): 0 |

- Explanation. `TopicPartition.java:32` declares `private int hash = 0;` (plain), and `:50-58` is
  ```java
  public int hashCode() {
      if (hash != 0)          // 51: plain read
          return hash;        // 52: plain read, again
      …
      this.hash = result;     // 56: plain write
      return result;
  }
  ```
  Thread 1 computes and stores the hash (`T0:13 Write Plain TopicPartition#2.hash write=1108`, line 56).
  Thread 2 reads it at line 51 (`T1:6 Read Plain … read=1108`, `rf: T0:13`), takes the fast path, and its second read at
  line 52 takes the initial value (`T1:8 Read Plain … read=0`, `rf: T-1:0`).
  All three accesses are plain and nothing orders the write before either read, so each read may choose independently
  between the racing write and the initial value: read-read incoherence on a plain field. `sc` passes.
  herd7 agrees for the distilled shape under JAM21 (`HashDoubleRead`: `Sometimes 1 3`; volatile control: `Never 0 5`).
- Contract. `TopicPartition` has no statement about thread safety (`TopicPartition.java:25-27`: "A topic name and partition
  number"); it is a final class whose `topic` and `partition` are final, and Kafka hands its instances between threads
  (e.g. created by the application thread at `RecordAccumulator.java:429`, used as a `HashMap` key by the sender thread at
  `Sender.java:163` and `:221`). The contract the outcome breaks is `java.lang.Object.hashCode`:
  "Whenever it is invoked on the same object more than once during an execution of a Java application, the hashCode method
  must consistently return the same integer, provided no information used in equals comparisons on the object is modified."
  Whether two threads ever make the first `hashCode()` calls on one instance at the same time inside Kafka was not traced.
- Hardware: jcstress not run and not expected to reproduce: two loads of one address by one thread are coherent on x86
  and on ARMv8 (herd7, `HashDoubleReadArm.litmus`, a store against two loads: `Never 0 3`).
  The outcome needs a compiler that makes the second load older than the first; I have no evidence that any JVM does.
- Upstream: not found (PR search for "TopicPartition hashCode race", `"hash != 0"`, "benign race hashCode",
  "MetricName hashCode race", "Bytes hashCode thread"); `TopicPartition`, `MetricName`, `TopicPartitionReplica` and `Bytes`
  on `trunk` are byte-identical. PR #4350 (merged 2018) added the cache to `Node` "as it's done in the `TopicPartition` class";
  `Node`'s current code reads the field once.
- Verified: `jmm` FAIL, `sc` PASS; explained from the source lines and the graph; JAM21 and AArch64 cross-checks.
  Not verified: `classic` (not run, `sc` passed); the three sibling classes (same code shape, not run);
  the consequence that a `Bytes.equals` between equal arrays returns `false` when `Bytes.hashCode()` returns the stale 0
  (`Bytes.java:107`, by reading).
- Confidence: high that the code reads the field twice and that JLS §17.4 and JAM21 allow the 0; low that a current JVM shows it.
- Classification: BUG-JMM-WEAK by the letter of the vocabulary (needs compiler reordering);
  the lead filed the two earlier instances of this shape (resilience4j F1, akka F1) as JMM-SPEC-ONLY.

## Tool gaps and limitations met
- Classic checker: no switch point at `AtomicReference.getAndUpdate` (known from resilience4j, G1).
  `WakeupTriggerTest.classic` and `WakeupTriggerLostWakeupTest.classic` PASS where `sc` and `jmm` FAIL;
  in the second, all the interleaving needs is the whole of `wakeup()` between `future.isDone` and the `getAndUpdate` of
  `clearTask()` in the other thread.
  With a volatile write to a test field between the two (`FindingWakeupLostAtTimeoutTest`) the classic checker finds it.
- Event-structure checker under `Model.SC` prints every access as `Volatile` (`WakeupTriggerTest.sc.log`: no `Plain` line,
  `WakeupTriggerTest.jmm.log`: 60), so access modes can only be read from a `jmm` graph.
- A passing run prints nothing about the exploration (executions, exhausted or not):
  for `RecordHeaderLazyTest` I can only report "PASS in 2.4 s".

## Notes
- `hunt-*` calls, in order: `hunt-fetch`; `hunt-compile` (3 files); `hunt-run-class` for `TopicPartitionHashTest`,
  `WakeupTriggerTest`, `RecordHeaderLazyTest`; `hunt-compile` (4 files); `hunt-run-class WakeupTriggerLostWakeupTest`;
  `hunt-compile` (5 files); `hunt-run-class FindingWakeupLostAtTimeoutTest`. The tenth call was not used.
  The sources of the first three classes did not change between the compiles.
- Rule slip: I ran `java -version` once directly (not through a `hunt-*` script) while checking which JDK the installed
  `src.zip` belongs to. Nothing else ran outside the scripts.
- herd7 (no JVM slot): the three litmus files in `herd/`; an opaque-mode twin of `HashDoubleRead` was also `Sometimes 1 3`
  under `jam21.cat` and was deleted.
- `RecordHeaderLazyTest` gives the header an array-backed key buffer and a read-only value buffer.
  With an array-backed value buffer `Utils.toArray` (`Utils.java:303-314`) calls `System.arraycopy` on `buffer.array()`,
  an array the checker has not seen; reading `EventStructureStrategy.interceptArrayCopy` I expected that to fail
  inside the checker and avoided it. This was not tried, so it is not listed as a tool gap.
  The double-checked locking is the same on both branches.
- All classes that the operations use are loaded in the test classes' companion `init` blocks, which also check the
  sequential behaviour (a failed check would fail the run).
- `WakeupTrigger` paths not tested: `setFetchAction` / `setShareFetchAction` / `maybeTriggerWakeup` (the `poll()` path; by
  reading, a wakeup leaves a `WakeupFuture` there in either order) and `disableWakeups`.
- No wrong tests had to be fixed; no class failed to load; no timeouts.
- `jcstress/KafkaWakeupTriggerDoubleWakeup.java` and the upstream copies in `upstream/` (fetched 2026-11-18) are for the lead.
