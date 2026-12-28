# spring-projects/spring-framework — org.springframework:spring-core:7.0.10

Run on JDK 17 with `io.projectreactor:reactor-core:3.8.8` and `org.reactivestreams:reactive-streams:1.0.4`
on the class path (optional dependencies of spring-core that `core.io.buffer.SubscriberInputStream` needs;
3.8.8 is the version of the reactor BOM 2025.0.8 that Spring Framework 7.0.10 builds against).

The work was cut short by the lead agent because of machine contention:
four prepared test classes were **not run** (see the table), and two findings have only their `classic` run.

## Scope
Chosen, in the order of GUIDE §3a:

- `org.springframework.core.io.buffer.SubscriberInputStream` (package-private, reached through the public
  `DataBufferUtils.subscriberInputStream(Publisher, int)`): the only class of spring-core that uses relaxed access
  modes on a hot path — a work counter read with `getPlain`/`getAcquire` and written with
  `weakCompareAndSetRelease`/`weakCompareAndSetPlain`, a park/unpark handshake reset with `lazySet`,
  and plain `done`/`error` fields written by the publisher thread and read by the reader thread.
- `org.springframework.util.ConcurrentLruCache`: `lazySet` for the drain status, the read buffers and the size.
- `org.springframework.util.ConcurrentReferenceHashMap`: lock-free `get` over plain array slots (prepared, not run).
- `org.springframework.util.function.SingletonSupplier`: double-checked lazy initialisation.

Threading contracts used:

- `SubscriberInputStream`: one reader — `read()` throws `ConcurrentModificationException("Concurrent access is not
  allowed")` (`SubscriberInputStream.java:204`) — so `read` is in a non-parallel group; `close()` handles a concurrent
  reader explicitly (lines 356–361) and may come from any thread; the publisher's signals are serial
  (Reactive Streams rule 1.3: "onSubscribe, onNext, onError and onComplete signaled to a Subscriber MUST be signaled
  serially"), so `onNext`/`onError`/`onComplete` are in one non-parallel group.
- `ConcurrentLruCache`: "Simple LRU (Least Recently Used) cache, bounded by a specified cache capacity. […]
  Read and write operations are internally recorded in dedicated buffers, then drained at chosen times to avoid
  contention." Eviction is therefore only checked on quiescent states, after an operation that drains.
- `ConcurrentReferenceHashMap`: "A ConcurrentHashMap variant that uses soft or weak references for its entries. […]
  This implementation follows the same design constraints as ConcurrentHashMap".
- `SingletonSupplier`: "A Supplier decorator that caches a singleton result".

Left out: `core.io.buffer.OutputStreamPublisher` (same handshake as `SubscriberInputStream` but all of its state is
volatile/CAS; only its distilled pattern was checked, with herd: `Never`);
`util.concurrent.*` (`SettableListenableFuture` no longer exists in 7.0, the rest wraps `CompletableFuture`);
`cache.concurrent.ConcurrentMapCache` (spring-context, a `ConcurrentHashMap` wrapper);
`util.backoff.*`, `FastByteArrayOutputStream`, the `DataBuffer` implementations (not thread-safe by contract);
the `DataBufferUtils` channel publishers (need real asynchronous I/O);
`ConcurrentReferenceHashMap.size()/isEmpty()`, iterators, and `compute`/`merge` (the segment count "includes […]
references that have been garbage collected but not purged").

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after (`SingletonSupplierTest`: 3 threads × 2, 1 after,
10 scenarios × 2000 executions). Finding tests: one custom scenario, up to 10 000 executions.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SingletonSupplierTest | org.springframework.util.function.SingletonSupplier | get, obtain, get with default supplier | not run | not run | PASS | NO-FINDING |
| SubscriberInputStreamTest | org.springframework.core.io.buffer.SubscriberInputStream | 2 custom scenarios: onNext ×1–2, onComplete ∥ read ×2–3 | PASS | TIMEOUT (240 s) | FAIL (hung, scenario 1) | BUG-JMM-WEAK (F2) |
| FindingSubscriberLostWakeupTest | same | custom scenario (scenario 1 above) | not run | PASS | FAIL | BUG-JMM-WEAK (F2) |
| FindingSubscriberErrorLostTest | same | custom scenario: onError ∥ read | PASS | PASS | FAIL | BUG-JMM-WEAK (F1) |
| FindingSubscriberErrorGarbledTest | same | custom scenario: onError ∥ read | PASS | PASS | FAIL | BUG-JMM-WEAK (F1) |
| FindingSubscriberCloseNoCancelTest | same | custom scenario: read ∥ close, then cancelled | FAIL | not run | not run | BUG-SC (F3) |
| FindingLruOvershootTest | org.springframework.util.ConcurrentLruCache | custom scenario: get ∥ remove, get; then get, size | FAIL | not run | not run | BUG-SC (F4) |
| FindingLruLostDrainTest | org.springframework.util.ConcurrentLruCache | custom scenario: get ∥ get; then get, size | not run | not run | not run | candidate, not verified (C1) |
| FindingReferenceMapPublicationTest | org.springframework.util.ConcurrentReferenceHashMap (with a modelled ReferenceManager) | custom scenario: remove ∥ get | not run | not run | not run | candidate, not verified (C2) |
| ConcurrentReferenceHashMapTest | org.springframework.util.ConcurrentReferenceHashMap | put, putIfAbsent, get, containsKey, remove, replace | not run | not run | not run | not run |
| ConcurrentLruCacheTest | org.springframework.util.ConcurrentLruCache (capacity 100) | get, contains, remove | not run | not run | not run | not run |
| ToolGapLambdaCaptureTest | — | custom scenario | not run | FAIL | not run | TOOL-GAP |
| ToolGapOpaqueAllocationTest | — | custom scenario | not run | FAIL | not run | TOOL-GAP |

## Findings

### F1. `SubscriberInputStream.read()` can turn the publisher's `onError` into a clean end of stream, or into a `ReactiveException` without a cause — BUG-JMM-WEAK
- Tests: `tests/FindingSubscriberErrorLostTest.kt` (log `out/logs/FindingSubscriberErrorLostTest.jmm.log`) and
  `tests/FindingSubscriberErrorGarbledTest.kt` (log `out/logs/FindingSubscriberErrorGarbledTest.jmm.log`);
  both: `classic` PASS, `sc` PASS, `jmm` FAIL.
  herd: `herd/SubscriberErrorLost.java.litmus`, `herd/SubscriberErrorGarbled.java.litmus`, `herd/SubscriberErrorLost.litmus`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | onError(): void | read(): -1 |

  and, when the test insists on the publisher's own exception:

  | Thread 1 | Thread 2 |
  |---|---|
  | onError(): void | read(): ReactiveException (cause `null`) |

- Explanation: `done` and `error` are plain fields (`SubscriberInputStream.java:87`, `:89`).
  The publisher writes them one after the other, `this.error = throwable;` (line 150), `this.done = true;` (line 151),
  and only then publishes with `workAmount.weakCompareAndSetRelease` (line 181).
  The reader reads the work counter first (`getAcquire`, line 299), then `boolean done = this.done;` (line 305, plain),
  and after `return DONE` reads `this.error` twice (plain): `if (this.error == null) return -1;` (line 213),
  `throw Exceptions.propagate(this.error);` (line 217).
  When the reader's `getAcquire` came before the publisher's CAS, nothing orders the publisher's two plain stores
  before the reader's plain loads.
  First graph: `T1:33` reads `done = true` from `T0:16`, `T1:104` reads `error = null` from the initial state —
  message passing through plain fields; `read()` returns -1 and sets `closed`, so the error is lost for good.
  Second graph: `T1:104` (line 213) reads the error from `T0:15`, `T1:106` (line 217) reads `null` from the initial
  state — read-read incoherence; `Exceptions.propagate(null)` builds a `ReactiveException` with a `null` cause.
- Contract: `DataBufferUtils.subscriberInputStream`: "The InputStream terminates after an onError or onComplete signal,
  and stored buffers are read."
  The Javadoc does not spell out that the error is rethrown; the code does (lines 213–217),
  and a consumer that gets -1 treats a truncated body as complete.
- Hardware: not reproducible on x86 (TSO keeps the two stores and the two loads in order); no jcstress run.
  herd/JAM21: `Sometimes` for both shapes.
  herd/AArch64 for the first shape, with a `CASAL` between the reader's two loads: `Sometimes` — the Arm architecture
  allows it because the two plain stores are unordered. The second shape needs the JIT to make two reads of the same
  field disagree.
- Upstream: not found (searched issues and PRs for `SubscriberInputStream`); lines unchanged on `main` (2026-11-18);
  the near duplicate `org.springframework.http.client.SubscriberInputStream` (spring-web) was not tested.
- Confidence: high that the JMM allows both outcomes; medium-low that the first is observable on a real ARM core
  (the two stores are adjacent stores into one object), low for the second.
  A jcstress run on AArch64 hardware would raise it.

### F2. `SubscriberInputStream.read()` stays parked forever although `onComplete` has been signalled — BUG-JMM-WEAK (allowed by JAM21, not by the code HotSpot emits on x86 or AArch64)
- Test: `tests/FindingSubscriberLostWakeupTest.kt`, log `out/logs/FindingSubscriberLostWakeupTest.jmm.log`:
  `jmm` FAIL ("The execution has hung"), `sc` PASS (152 s), `classic` not run for this class —
  the identical scenario is scenario 1 of `SubscriberInputStreamTest`, whose `classic` run passed.
  herd: `herd/SubscriberLostWakeup.java.litmus`, `herd/SubscriberLostWakeupVolatileCas.java.litmus`,
  `herd/SubscriberLostWakeup-lse.litmus`, `herd/SubscriberLostWakeup-llsc.litmus`.
- Scenario and results (demand 4, one-byte buffers):

  | Thread 1 | Thread 2 |
  |---|---|
  | onNext(1): void | read(): 1 |
  | onComplete(): void | read(): \<hung\> |

- Explanation: a signal wakes the reader only when `addWork()` returns 0 (lines 153, 166).
  `addWork()` reads the counter with `getPlain` (line 173) and writes it with `weakCompareAndSetRelease` (line 181);
  `resume()` then does `if (this.parkedThread.get() != READY)` (line 188, volatile) before `getAndSet(READY)` and `unpark`.
  The reader, woken once by `onNext`, clears the indicator with `this.parkedThread.lazySet(null)` (line 401, release),
  finds nothing, takes the counter to 0 with `addAndGet` (line 321, volatile), reads `parkedThread` (line 385),
  installs itself with `compareAndSet(null, thread)` (line 394) and parks (line 395).
  In the graph the publisher's CAS in `onComplete` (`T0:114/115`) reads the reader's 0 (`T1:238`) and returns 0,
  yet its `parkedThread.get()` (`T0:119`) reads `READY` from its own earlier `getAndSet` (`T0:85`),
  although the reader's `lazySet(null)` (`T1:203`) and CAS (`T1:249`) are later writes of that variable.
  So `resume()` does nothing and the reader is never unparked.
  The model allows the stale read because the only thing that connects the publisher to the reader's later writes is the
  read half of a *release* CAS, which has the semantics of a plain `get` (Javadoc of `VarHandle.weakCompareAndSetRelease`:
  "as accessed with the memory semantics of get") and `getPlain`.
  (The same graph also shows the reader reading `done = false` at `T1:163`/`T1:207` after `true` at `T1:33`;
  that is incidental — the outcome only needs those reads to come before `onComplete`.)
- Contract: `DataBufferUtils.subscriberInputStream`: "The InputStream terminates after an onError or onComplete signal,
  and stored buffers are read."
- Hardware: not reproducible on x86 (the CAS is a locked instruction); no jcstress run.
  herd/JAM21: `Sometimes`; with a volatile `compareAndSet` in `addWork()` instead: `Never`.
  herd/AArch64 for HotSpot's instruction selection (`CASL` or `LDXR/STLXR` for the weak release CAS, `LDAR` for the
  volatile read, `DMB ISH; STR` for `lazySet`): `Never`, with and without LSE.
  So this is a weakness of the access modes as specified, not of any HotSpot build examined.
- Upstream: not found; lines unchanged on `main`. `OutputStreamPublisher`, which uses the same handshake,
  updates its counter with volatile `compareAndSet` only.
- Confidence: high that the access-mode semantics (JAM21, the checker) allow it; low that any current JVM exhibits it.
  A reviewer may prefer to file it as specification-level only.

### F3. `close()` during a blocked single-byte `read()` never cancels the subscription — BUG-SC
- Test: `tests/FindingSubscriberCloseNoCancelTest.kt`, log `out/logs/FindingSubscriberCloseNoCancelTest.classic.log`:
  `classic` FAIL (4.6 s); `sc` and `jmm` not run.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | read(): -1 | close(): void |
  | cancelled(): false | |

- Explanation: the reader holds the lock and is parked in `await()`.
  `close()` sets `closed`, fails `lock.tryLock()` and only wakes the reader:
  `if (!this.lock.tryLock()) { if (addWork() == 0) { resume(); } return; }` (lines 356–361) —
  the cancellation is left to the reader.
  The reader of `read(byte[], int, int)` does it: `else if (next == CLOSED) { requiredSubscriber().cancel();
  cleanAndFinalize(); return -1; }` (lines 271–275).
  The reader of `read()` does not: `else if (next == CLOSED) { cleanAndFinalize(); return -1; }` (lines 220–223).
  Nothing cancels later; a publisher that keeps emitting has every buffer discarded in `onNext` (lines 132–137).
- Contract: `DataBufferUtils.subscriberInputStream`: "If the InputStream is closed, the Flow.Subscription is
  cancelled, and stored buffers released."
- Hardware: an ordinary interleaving, one context switch; needs no relaxed memory.
- Upstream: not found; the branch is unchanged on `main`,
  and `org.springframework.http.client.SubscriberInputStream` (spring-web, v7.0.10) has the same two branches.
- Confidence: high. `sc`/`jmm` runs are missing only for completeness.

### F4. `ConcurrentLruCache` keeps more than `capacity` entries with nothing left to drain — BUG-SC (low severity)
- Test: `tests/FindingLruOvershootTest.kt`, log `out/logs/FindingLruOvershootTest.classic.log`:
  `classic` FAIL (3.6 s); `sc` and `jmm` not run.
- Scenario and results (capacity 1):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(1): 10 | |
  | get(2): 20 | remove(2): true |
  | | get(3): 30 |
  | get(3): 30 | |
  | size(): 2 | |

- Explanation: `get(2)` inserts its node with `this.cache.putIfAbsent(node.key, node)` (line 120) and is preempted
  before `processWrite(new AddTask(node))` (line 122).
  `remove(2)` takes the node out and drains its `RemovalTask`, whose `markAsRemoved` (lines 209–221) decrements the size
  (`this.currentSize.lazySet(this.currentSize.get() - 1)`, line 217) for a node that was never counted: 1 → 0.
  `get(3)` then counts 0 → 1 and `evictEntries()` (`while (currentSize.get() > capacity)`, line 287) evicts nothing.
  The late `AddTask` of the removed node corrects the count to 2 but skips the eviction, which runs only for a node
  that is still active: `if (this.node.get().isActive()) { evictionQueue.add(this.node); evictEntries(); }` (lines 280–283).
  The write queue is empty and the drain status is `IDLE`, so later hits change nothing;
  the surplus entry stays until the next cache miss.
- Contract: "Simple LRU (Least Recently Used) cache, bounded by a specified cache capacity";
  `capacity()`: "Return the maximum number of entries in the cache."
  Upstream treats an exceeded capacity as a bug: #37268 (fixed in 7.0.10), #37589 (fixed in 7.0.11).
- Hardware: an ordinary interleaving, one context switch.
- Upstream: this path not found; `AddTask.run()` is unchanged on `main`.
- Confidence: high that it happens; the effect is one surplus entry until the next miss.

### Candidates, not verified
- C1. `ConcurrentLruCache`: a drain request can be lost — `processWrite` announces a pending task with
  `drainStatus.lazySet(REQUIRED)` (line 139) and gives up when `tryLock()` fails, while the drainer, which has already
  found the write queue empty, has `lazySet(PROCESSING)` (line 146) still in flight and then succeeds with
  `compareAndSet(PROCESSING, IDLE)` (line 151). The task then waits for the next write or the 32nd buffered read
  instead of the next read. Would be BUG-JMM-SB (the litmus shape "R", allowed on x86).
  Evidence: herd only — `herd/LruLostDrain.java.litmus` (JAM21) `Sometimes`, `herd/LruLostDrain.litmus` (AArch64) `Sometimes`.
  Missing: every run of `tests/FindingLruLostDrainTest.kt`, and a jcstress test.
- C2. `ConcurrentReferenceHashMap`: a purge rebuilds every chain from new `Reference` objects and stores them into
  plain array slots (lines 801–808) that `get` reads without the lock (lines 663–666);
  `java.lang.ref.Reference.referent` is a plain non-final field, so a racing reader may take a live entry for a
  collected one and return `null` for a key nobody touched. Would be BUG-JMM-WEAK; HotSpot's barrier at the end of a
  constructor that writes final fields hides it.
  Missing: every run of `tests/FindingReferenceMapPublicationTest.kt`; and the test can only show it on a
  `ReferenceManager` that models `java.lang.ref.Reference`, because the checker does not see the real one.

## Tool gaps and limitations met
- A lambda that captures the test instance and reads one of its fields breaks replay under `sc`:
  `Failed to get object field offset for field arg$1`, then `Expected to replay event …`
  (`tests/ToolGapLambdaCaptureTest.kt`, `sc` FAIL; `classic` not run). Worked around with named classes.
- An object allocated inside uninstrumented JDK code (`ByteBuffer.wrap`) and stored into a tracked field gets a
  different object number on replay: `Expected to replay event … Write(…, 6) but got Write(…, 9)`
  (`tests/ToolGapOpaqueAllocationTest.kt`, `sc` FAIL; the first version of `SubscriberInputStreamTest` failed `sc` and
  `jmm` this way while `classic` passed). Worked around by allocating before the scenario.
- `java.lang.ref.Reference` and `ReferenceQueue` are not instrumented, so the checker cannot see the referent of the
  soft references `ConcurrentReferenceHashMap` is built on (C2).
- `sc` on the two-scenario `SubscriberInputStreamTest` timed out at 240 s; the first scenario alone took 152 s.
- The checker reports the first failing execution, which can contain weak reads the outcome does not need (F2).
- Queueing: one script call waited longer than the 10-minute limit of my shell, which continued it in the background;
  nothing else was started meanwhile.

## Notes
- Not run because of the stop: `ConcurrentReferenceHashMapTest`, `ConcurrentLruCacheTest`, `FindingLruLostDrainTest`,
  `FindingReferenceMapPublicationTest`; `sc`/`jmm` of F3 and F4; `classic` of `FindingSubscriberLostWakeupTest`.
  All of them compile.
- Renamed logs of earlier test versions: `SingletonSupplierTest.sc.lambda-version.log` (first tool gap) and
  `SubscriberInputStreamTest.{jmm,sc,classic}.inline-buffers.log` (second tool gap).
- `SubscriberInputStreamTest` and the `FindingSubscriber…` tests use an explicit sequential specification
  (`SubscriberInputStreamSpec`), because a sequential `read()` of an empty stream blocks.
  It was not checked on single-threaded scenarios of its own;
  its only validation is that `classic` and `sc` pass on the scenarios of F1 and `classic` on those of F2.
- herd results (`bin/hunt-herd`, files in `herd/`): `SubscriberErrorLost.java` Sometimes, `SubscriberErrorGarbled.java`
  Sometimes, `SubscriberErrorLost` (AArch64) Sometimes, `SubscriberLostWakeup.java` Sometimes,
  `SubscriberLostWakeupVolatileCas.java` Never, `SubscriberLostWakeup-lse`/`-llsc` (AArch64) Never,
  `LruLostDrain.java` Sometimes, `LruLostDrain` (AArch64) Sometimes.
- Seen while reading, not tested, not a concurrency bug: `ConcurrentLruCache.clear()` empties the read buffers
  (lines 436–443) without advancing `readCount`, so after a `clear()` with an undrained read the buffer of that
  thread is drained a lap late and recently read entries are evicted first.
- One rule slip: I ran `javap -version` directly once (under a second) while checking the class-file version.
- `out/upstream/` holds the `main` versions of the five source files that were compared (GitHub, read-only).
