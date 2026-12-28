# apache/tomcat — org.apache.tomcat:tomcat-util:11.0.29, org.apache.tomcat:tomcat-coyote:11.0.29, org.apache.tomcat:tomcat-jdbc:11.0.29

Scout pass: 9 of the 10 allowed `hunt-*` calls, 3 structures, no jcstress. JDK 17 (17.0.21, x86-64).
Tomcat 11.0.29 was released on 2026-11-13; the code paths cited below are unchanged on upstream `main` (2026-11-18).

**Outcome in one line:** no relaxed-memory candidate; three plain-interleaving candidates found by reading the
sources (F1 confirmed by `classic` and `sc`, F2 by `classic`, F3 only by a real-thread replay); the `jmm` checker
gave no usable verdict on any of the three structures (internal error twice, not run once).

## Scope
Relaxed memory can matter only where shared state is accessed without a volatile/atomic/locked access on both
sides. The three artifacts have almost none of it in code that can be driven without a running server:
the §3a grep matches only `ByteBufferUtilsUnsafe` (reflective `sun.misc.Unsafe` for buffer cleaning) and
`JreCompat` (a `VarHandle` on `Field.modifiers`) — no `lazySet`, no access-mode `VarHandle`, no field updaters.
I read the candidate classes and ran a textual "inconsistent synchronization" scan (`tools/inconsistent_sync.py`).

Chosen (cap: three structures):
- `org.apache.tomcat.util.modeler.BaseModelMBean` (tomcat-coyote) — the one testable class where plain fields are
  written and read by different threads without a common lock (lazily created notification broadcasters).
- `org.apache.tomcat.util.buf.StringCache` (tomcat-util) — static cache whose lookups do not take the lock that
  `reset()` and training take; the volatile array field is read five times during one lookup.
- `org.apache.tomcat.util.threads.LimitLatch` (tomcat-util) — hand-written `AbstractQueuedSynchronizer` whose
  `tryAcquireShared` increments first and undoes the increment on failure. Only atomics and volatiles, so `sc`
  and `jmm` cannot differ; chosen for a specific lost-wake-up suspicion.

Left out, with the reason:
- `SynchronizedStack`, `SynchronizedQueue`, `ConcurrentLruCache`, `InlineExecutorService`,
  `KeyedReentrantReadWriteLock` (tomcat-util), `FairBlockingQueue` (tomcat-jdbc), `StreamStateMachine`,
  `ConnectionSettingsBase/Local`, `WindowAllocationManager` (tomcat-coyote): by reading, every shared mutable
  field is accessed under one lock or is volatile, so `jmm` cannot differ from `sc`; not run (cap).
  `MultiLockFairBlockingQueue` does not exist in 11.0.29.
- `ConcurrentCache`: `ConcurrentHashMap` plus a `WeakHashMap` under `synchronized`; weak references (GUIDE rule 4).
  Two plain-interleaving observations from the source, **not run**: `put` can drop an entry added concurrently
  (`ConcurrentCache.java:94-100`, `putAll` then `clear`), and `get` can re-install an older value over a concurrent
  `put` (`:61-80`). The Javadoc promises only "A thread-safe cache"; I treat both as by-design for a cache.
- `ManagedConcurrentWeakHashMap`: GC-driven.
- `ManagedBean`, `AttributeInfo`, `OperationInfo`, `NotificationInfo` (modeler descriptors): `HashMap`s written under
  a write lock but read without it (`ManagedBean.java:498, 545, 611` vs `:307, :342`), lazily cached plain fields.
  The only documented promise is "Lock for thread-safe access to the MBeanInfo cache" (`ManagedBean.java:61`);
  out of scope.
- Statistics (`RequestGroupInfo`, `UpgradeInfo`, `UpgradeGroupInfo`, `SlowQueryReport.QueryStats`), `UserDataHelper`
  ("not completely thread-safe" by its own Javadoc), `FastHttpDateFormat.getCurrentDate` (plain static
  `currentDate`, `:79`, behind a volatile timestamp, `:73`; wall clock): approximate by design or not deterministic.
- `ConcurrentDateFormat`, `ConcurrentMessageDigest`: `ConcurrentLinkedQueue` pools of JDK objects, no plain sharing.
- `ThreadPoolExecutor`/`TaskQueue` (a thread pool the test cannot control), `NioEndpoint`, `Nio2Endpoint`,
  `SocketWrapperBase`, `AbstractProcessor`/`AsyncStateMachine`, the HTTP/2 handler and streams (need a running
  endpoint; e.g. `AbstractEndpoint.maxConnections`, `:1030`, is a plain field), the JDBC `ConnectionPool` and its
  interceptors (need a driver; proxies and reflection).

## Results
Custom scenarios only (`iterations(0)`); checker runs used `-Dlincheck.logLevel=INFO`, so the logs carry the
number of invocations.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| BaseModelMBeanListenersTest | org.apache.tomcat.util.modeler.BaseModelMBean | custom: add1 ∥ add2, then send | FAIL (8 invocations) | FAIL (21 invocations) | FAIL — internal error of the checker, no verdict | BUG-SC candidate (F1); jmm: TOOL-GAP (T2, T3) |
| StringCacheResetTest | org.apache.tomcat.util.buf.StringCache | custom: toStringAb ∥ reset | FAIL (10 invocations, NullPointerException) | FAIL — internal error of the checker, no verdict | FAIL — internal error of the checker, no verdict | BUG-SC candidate (F2); sc, jmm: TOOL-GAP (T1) |
| StringCacheRetrainTest | org.apache.tomcat.util.buf.StringCache | custom: toStringAb ∥ reset, toStringZb, toStringZb | FAIL (12 invocations, wrong string) with `cacheSize=4`; first run with the default 200: false "hung" (T4) | not run | not run | BUG-SC candidate (F2, second symptom) |
| LimitLatchTwoAcquirersTest | org.apache.tomcat.util.threads.LimitLatch | custom, limit 1: up; then (up, down) ∥ (down, up, down); then count | TIMEOUT (240 s) | TIMEOUT (240 s) | not run | no checker verdict (T5, T6); see F3 |
| LimitLatchRealThreadsTest | org.apache.tomcat.util.threads.LimitLatch | real threads, not a Lincheck test: one method `lostWakeupReproduces` | n/a — PASS (the test asserts the hang; 2.2 s) | n/a | n/a | BUG-SC candidate (F3), latent in Tomcat itself |

## Findings
All three are *candidates*: found by reading, provisionally classified, to be re-verified.

### F1. `BaseModelMBean.addNotificationListener`: a listener registered concurrently with the first one is never notified — BUG-SC (candidate)
- Test: `tests/BaseModelMBeanListenersTest.kt`, logs: `out/logs/BaseModelMBeanListenersTest.classic.log`,
  `….sc.log` (both report the results below), `….jmm.log` (internal error, see T2/T3).
- Scenario and observed results (`send` returns 10 × deliveries to listener 1 + deliveries to listener 2;
  11 in both sequential orders):

  | Thread 1 | Thread 2 |
  |---|---|
  | add1(): void | add2(): void |
  | send(): 1 | |

- Explanation: the two broadcasters are plain fields (`BaseModelMBean.java:117`, `:122`) created lazily without
  synchronization:
  ```java
  if (generalBroadcaster == null) {                                         // 632  plain read
      generalBroadcaster = new BaseNotificationBroadcaster();               // 633  plain write
  }
  generalBroadcaster.addNotificationListener(listener, filter, handback);   // 635  plain read
  ```
  In the `sc` graph thread 1 reads `null` at :632 (`T0:22`, rf `Init`), writes broadcaster #8 at :633 (`T0:30`) and
  puts listener 1 into it; thread 2 has also read `null` at :632 (`T1:20`, rf `Init`), writes broadcaster #18 at :633
  (`T1:28`, after `T0:30`) and puts listener 2 into it. `sendNotification` (`:594`, `:597`) then reads #18
  (`T0:127`, rf `T1:28`), which holds listener 2 only. `attributeBroadcaster` has the same shape (`:641-642`, `:649`;
  `:510-511`, `:519`). The listener lists themselves are guarded (`synchronized (entries)`,
  `BaseNotificationBroadcaster.java:75`, `:216`); only the lazy creation races.
- Contract: Tomcat's Javadoc of `BaseModelMBean` **says nothing about thread safety**. The property comes from the
  JMX interface it implements (`ModelMBeanNotificationBroadcaster` → `javax.management.NotificationBroadcaster`,
  JDK 17 Javadoc): "When an MBean emits a notification, it considers each listener that has been added with
  `addNotificationListener` and not subsequently removed with `removeNotificationListener`." and
  "Implementations of this interface and of `NotificationEmitter` should be careful about synchronization."
  Every component registered through `Registry.registerComponent` is wrapped in a `BaseModelMBean`
  (`Registry.java:696-712`, `ManagedBean.java:371`, `:397`), and an MBean server calls it on the caller's thread.
- Relaxed memory: nothing beyond the plain-interleaving race could be shown. `sendNotification` reads the plain
  fields without synchronization, but (my reasoning, not a run) once a sender has seen a listener it has passed
  through the monitor of the list, which orders the earlier field write before its later reads.
  The `jmm` run did not reach a verdict.
- Hardware: not applicable (plain interleaving); no real-thread run.
- Upstream: `BaseModelMBean.java` is identical on `main`; no pull request found (searched `BaseModelMBean`,
  `generalBroadcaster`), nothing in the 11.0.x changelog. Bugzilla was not searched (GitHub access only).
- Verified: `classic` FAIL and `sc` FAIL with the same result; explained from the source lines; interface contract
  quoted. Not verified: that upstream regards the class as bound by that contract; how often two *first*
  registrations on one MBean overlap in a running Tomcat (afterwards registrations are serialized by the list monitor).
- Confidence: high that the interleaving loses a listener; medium that it is accepted as a bug.

### F2. `StringCache.toString` racing with `reset()`: `NullPointerException`, or the string of a different entry — BUG-SC (candidate)
- Tests: `tests/StringCacheTests.kt` (`StringCacheResetTest`, `StringCacheRetrainTest`); logs:
  `out/logs/StringCacheResetTest.classic.log`, `out/logs/StringCacheRetrainTest.classic.log`
  (`….sc.log`/`….jmm.log` of the first class: internal error, T1;
  `StringCacheRetrainTest.classic.cacheSize200.log`: false hang, T4).
- Setup of every test instance: char cache enabled (`setCharEnabled(true)`; it is **off by default**),
  `setTrainThreshold(0)`, cache trained with the single entry "ab".
- Scenario 1 and observed results (`classic`, 10 invocations); "ab" in both sequential orders:

  | Thread 1 | Thread 2 |
  |---|---|
  | toStringAb(): NullPointerException | reset(): void |

  `NullPointerException` at `StringCache.find(StringCache.java:656)` ← `StringCache.toString(StringCache.java:485)`.
- Scenario 2 and observed results (`classic`, 12 invocations, run with `-Dtomcat.util.buf.StringCache.cacheSize=4`);
  `toStringAb` returns "ab" in every sequential order:

  | Thread 1 | Thread 2 |
  |---|---|
  | toStringAb(): zb | reset(): void |
  | | toStringZb(): zb |
  | | toStringZb(): zb |

- Explanation: `toString(CharChunk)` tests the static volatile field once, `if (ccCache == null)` (`:397`, field at
  `:115`), and on the hit path calls `find(cc)` (`:485`), which reads the field four more times:
  ```java
  int pos = findClosest(name, ccCache, ccCache.length);                 // 655  two volatile reads
  if ((pos < 0) || (compare(name, ccCache[pos].name) != 0)) {           // 656  volatile read
      return null;
  } else {
      return ccCache[pos].value;                                        // 659  volatile read
  }
  ```
  `reset()` stores `null` at `:247` (volatile write under `synchronized (ccStats)`, a lock the hit path never takes);
  training later stores a new array at `:453`. Scenario 1: thread 1 has read the array at :397 and :655, thread 2
  runs `reset()`, thread 1 reads `null` at :656. Scenario 2: thread 1 has read the old array at :656 and its entry
  compares equal; thread 2 runs `reset()` and two lookups of "zb" (with threshold 0 the second builds the cache
  `[zb]`); thread 1 reads the new array at :659 and returns `ccCache[0].value`, the string of another key, without
  comparing again. The `ByteChunk` path has the same shape (`:284`, `:375`, `:548-554`; `null` at `:243`, new array
  at `:339`) — not run.
- Contract: the class Javadoc is "This class implements a String cache for ByteChunk and CharChunk." —
  **no explicit thread-safety promise**. The cache is static and reached from every `CharChunk.toString()` /
  `ByteChunk.toString()` (`CharChunk.java:446`, `ByteChunk.java:629`); the code comments show that concurrent
  lookups are intended ("If training, everything is synced", `:400`; "We don't care about safety for the stats",
  `:489`), and upstream's SpotBugs filter justifies the volatile array fields with "Array is only ever updated as
  a whole". `reset()` is public ("Resets all cache statistics and clears the cache.") and the instance is
  registered as the `type=StringCache` MBean (`StandardServer.java:953` on 11.0.x, in tomcat-catalina — read
  upstream, not part of the tested artifacts).
- Reach: the cache must be enabled (`tomcat.util.buf.StringCache.byte.enabled` / `char.enabled`, default `false`)
  and trained, and `reset()` must be invoked while requests are served. For the wrong string the retraining
  (`trainThreshold` + 2 lookups, 20 002 with the default) must also complete while one lookup sits between :656 and
  :659; the test used threshold 0. `cacheSize=4` only keeps `HashMap.clear()` below the classic checker's loop bound.
- Hardware: not applicable (plain interleaving); no real-thread run.
- Upstream: `find` and `reset` are unchanged on `main`; the only recent change is BZ 70296 (statistics as `long`);
  no pull request found (`StringCache`, `ccCache`). Bugzilla was not searched.
- Verified: both results under `classic`; explained from the source lines. Not verified: `sc`/`jmm` (tool gap T1),
  the `ByteChunk` twin, any run with default thresholds.
- Confidence: high for the exception; the wrong string is certain as an interleaving and very unlikely in practice.

### F3. `LimitLatch`: two threads stay parked in `countUpOrAwait()` although a share has been returned — BUG-SC (candidate, latent)
- Tests: `tests/LimitLatchTwoAcquirersTest.kt` (Lincheck; **no verdict**: `sc` TIMEOUT 240 s, `classic` TIMEOUT 240 s,
  `jmm` not run) and `tests/LimitLatchRealThreadsTest.kt` (real threads, PASS = hang reproduced),
  log `out/logs/LimitLatchRealThreadsTest.lostWakeupReproduces.log`:
  ```
  LIMITLATCH_REAL_THREADS countInWindow=2 countAfterRelease=1 queuedAtRelease=false xAcquiredBeforeWContinues=false
    count=0 limit=1 queued=[W, X] xState=WAITING wState=WAITING xAcquired=false wAcquired=false stuck=true
  LIMITLATCH_REAL_THREADS afterReleaseAll xAlive=false wAlive=false
  ```
- Scenario (limit 1, the only share is held): thread W and thread X call `countUpOrAwait()`, a third party calls
  `countDown()` once. Expected: one of them acquires. Observed in the real-thread run: count 0, limit 1, nobody
  holds a share, W and X both parked until `releaseAll()`.
- Explanation: `Sync.tryAcquireShared` changes the counter before it knows whether it may (`LimitLatch.java:44-57`):
  ```java
  long newCount = count.incrementAndGet();      // 46  AtomicLong, volatile read-modify-write
  if (!released && newCount > limit) {          // 47  volatile reads
      if (log.isDebugEnabled()) { log.debug(…); }   // 48-50
      count.decrementAndGet();                  // 52
      return -1;
  }
  ```
  Between :46 and :52 the counter is one higher than the number of shares. With JDK 17's
  `AbstractQueuedSynchronizer` (17.0.21; `acquire` at lines 636-726, `signalNext` 607-613, `releaseShared` 1093-1099):
  1. W, not queued yet, has failed twice and is in its third attempt after :46 (count 2). An unqueued thread makes
     this last attempt (AQS 666-690) and then enqueues itself (696-705); once queued behind another node it does
     not try again.
  2. The releaser runs `countDown()`: `tryReleaseShared` decrements (`:63`, count 1) and `signalNext(head)` finds
     nobody queued.
  3. X calls `countUpOrAwait()`: every attempt computes 1 + 1 > limit and fails; X enqueues as first node, sets
     `WAITING` (AQS 709-710), fails once more and parks (715).
  4. W executes :52 (count 0), returns -1, enqueues behind X and parks without another attempt.

  Nothing is left that would call `signalNext`: only a further `countDown()` or `releaseAll()` wakes the queue, and
  with no share out no `countDown()` is due. (With a larger limit the two waiters stay parked until some other
  holder returns its share.) The real-thread test holds W inside the window with a `java.util.logging` handler on
  LimitLatch's own debug message (`:49`), which is the one place where the library runs foreign code between :46
  and :52; without debug logging the window is a few instructions wide and needs a preemption.
- Contract (`LimitLatch.java:28-31`, `:124-128`, `:136-140`): "Shared latch that allows the latch to be acquired a
  limited number of times after which all subsequent requests to acquire the latch will be placed in a FIFO queue
  until one of the shares is returned."; `countUpOrAwait`: "Acquires a shared latch if one is available or waits
  for one if no shared latch is currently available."; `countDown`: "Releases a shared latch, making it available
  for another thread to use."
- Reach: **not reachable through Tomcat's own callers.** In 11.0.29 one thread per latch calls `countUpOrAwait`
  (`Acceptor.java:133`; `Nio2Endpoint.java:423`, `:461`, one accept in flight), and the 9.0.x and 8.5.x branches
  also start a single acceptor and ignore `acceptorThreadCount` (read upstream). It concerns other users of the
  public class, or a future second acquirer.
- Hardware: reproduced with real threads on this x86-64 machine, JDK 17.0.21, one run, deterministic by
  construction (the pause is injected, the rest is the unmodified library).
- Upstream: `LimitLatch.java` is identical on `main`; 10.1.x and 9.0.x have the same `tryAcquireShared`;
  no pull request found (`LimitLatch`, `countUpOrAwait`, "lost wakeup"); the changelog has only the debug message
  (BZ 68934). Bugzilla was not searched.
- Verified: explanation from Tomcat's and the JDK's source lines; the end state on a real JVM; contract quoted.
  Not verified: any model-checker result (T5, T6); behaviour without the injected pause (no stress run).
- Confidence: high that two acquirers can be left parked with a free share; whether upstream sees more than
  hardening in it while there is a single acceptor is open.

## Tool gaps and limitations met
No reproducers were written (scout rules); each entry names the run that shows it.
- **T1 — `sc`, `jmm`: static field state breaks replay.** `StringCacheResetTest`, both models, after 2 invocations:
  `Check failed` at `EventStructure.addResponseEvents` (`EventStructure.kt:1058`) while replaying the read of the
  static `StringCache.ccCache` (`StringCache.java:397`), then `Expected to replay event with label [0, 23]
  Read^req(…StringCache::accessCount) but got ActorLabel(spanKind=End, …)`, then "Wow! You've caught a bug in
  Lincheck". By my reading of the checker: the initial value of a static field is not cached —
  `InitializationLabel.getInitialValue` (`EventLabel.kt:240-242`) calls the memory initializer on every use and the
  `staticMemory` map (`:228`) is never written — so re-synchronising a replayed read re-reads the real field, and
  my test changes it between invocations (every test instance retrains the cache into a new array; `reset()`
  leaves `null`). Which of the two differences triggered the check I did not determine. The classic checker ran
  the same class without trouble.
- **T2 — `jmm`: an out-of-bounds array write in the tested code becomes an internal error.**
  `BaseModelMBeanListenersTest.jmm`, after 4 invocations: `ArrayIndexOutOfBoundsException` at
  `ArrayElementMemoryLocation.read` (`MemoryLocation.kt:301`) ← `EventStructureMemoryTracker.addWriteEvent`
  (`EventStructureStrategy.kt:694`, forced evaluation of the initial value) ← `ManagedStrategy.beforeWriteArrayElement`
  (`:1525`) ← `ArrayList.add` (`ArrayList.java:455`). The tested thread was about to execute `elementData[1] = e`
  on a zero-length array; the hook failed before the JVM could throw in that thread.
- **T3 — `jmm` model: the execution behind T2 is allowed only by the checker.** Inside the monitor of one
  `ArrayList`, thread 1 read `size == 1` (written by thread 2 in its critical section, `T1:87`) together with
  `elementData ==` the empty array from its own constructor write (`T0:71`), although thread 2's
  `elementData = new Object[10]` (`T1:85`, made after reading the empty array) precedes its unlock (`T1:88`) and
  thread 1's lock (`T0:92`). The two writes are unordered by happens-before because thread 2 obtained the list
  through a racy plain read of `attributeBroadcaster`. JAM21 forbids it: `herd/ListAddStaleArrayUnderLock.java.litmus`
  (monitor modelled as a volatile variable) → **Never**. Same family as overwrite-after-read coherence.
- **T4 — `classic`: false "The execution has hung" for a long finite loop.** `StringCacheRetrainTest` with the
  default `cacheSize` 200: `HashMap.clear()` walks the 256 slots of `StringCache.ccStats` (`HashMap.java:861`);
  after `loop(51 iterations)` the first invocation ends with "All unfinished threads are in livelock due to
  non-terminating loops" (`out/logs/StringCacheRetrainTest.classic.cacheSize200.log`). Avoided with the Tomcat
  property `-Dtomcat.util.buf.StringCache.cacheSize=4`.
- **T5 — size.** The two-thread LimitLatch scenario (up to 6 and 3 failing attempts, two atomic updates of one
  counter each, plus the AQS queue) produced no verdict in 240 s under `sc` (killed, no statistics) or under
  `classic` (100 000 invocations requested). The `sc` log also shows
  `[WARN] Failed to get object field offset for field arg$1` / `arg$2`, cause not investigated.
- **T6 — `classic` cannot report this kind of hang (by reading, not confirmed by a run).** The analysis section of a
  call is taken from the receiver's runtime class (`ManagedStrategy.kt:2293`), so AQS code running on a
  `LimitLatch.Sync` is a normal section, `shouldAllowSpuriousUnpark` (`:1149-1163`) allows spurious wake-ups, and
  `ModelCheckingParkingTracker(allowSpuriousWakeUps = true)` (`ModelCheckingStrategy.kt:74`, `:776-779`) makes `park`
  return at once: a "parked" waiter keeps retrying and acquires as soon as the pending increment is gone. The
  event-structure tracker ignores the flag (`EventStructureStrategy.kt:1087-1093`) and blocks, so only `sc`/`jmm`
  could have reported F3 — and they are the ones that timed out.

## Notes
- Calls, in order: (1) `hunt-fetch`; (2) `hunt-compile`, 4 files, once; (3) `hunt-run-class BaseModelMBeanListenersTest`
  (jmm, sc, classic); (4) `hunt-run-class StringCacheResetTest` (jmm, sc, classic);
  (5) `hunt-run LimitLatchTwoAcquirersTest sc 240`; (6) `hunt-run LimitLatchRealThreadsTest lostWakeupReproduces`;
  (7) `hunt-run StringCacheRetrainTest classic` (false hang, T4); (8) the same with
  `-Dtomcat.util.buf.StringCache.cacheSize=4`; (9) `hunt-run LimitLatchTwoAcquirersTest classic 240`.
  Plus one `hunt-herd` run (no JVM slot). Nothing was re-run "to be sure"; call 8 repeats call 7 with a
  different Tomcat setting because call 7 ended in a checker artifact.
- `LimitLatchRealThreadsTest` is not a Lincheck test: plain JUnit, real threads, bounded polling for thread
  states. I ran it because the classic checker cannot show this hang (T6) and the event-structure checker timed
  out; it is the only execution evidence for F3 and should be judged as such.
- `LimitLatchTwoAcquirersTest` uses an explicit sequential specification (`LimitLatchCounterSpec`, a plain counter)
  because `countUpOrAwait` blocks at the limit in a sequential run; the operations return nothing except the final
  count, so the only failure it could report is a hang. It never completed, so the specification is unexercised.
- The StringCache tests configure static state in the test-instance constructor (the cache is static); see T1.
- Side observation from the real-thread run: `getCount()` returned 2 with limit 1 (`countInWindow=2`), i.e. the
  pending increment of a failing acquirer is visible to `getCount()`/`getConnectionCount()`.
- `upstream/` holds the files fetched read-only from GitHub (`apache/tomcat` `main`, `11.0.x`, `10.1.x`, `9.0.x`,
  `8.5.x`) and the JDK 17.0.21 sources extracted from the local `src.zip`, which the line citations refer to.
- Comments were added to `LimitLatchTwoAcquirersTest.kt` (3 header lines) and at the end of `StringCacheTests.kt`
  after compilation; the compiled classes and the line numbers in the logs correspond to the code as run.
