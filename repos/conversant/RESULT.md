# conversant/disruptor — com.conversantmedia:disruptor:1.2.21

JDK 17 (class files are Java 11). 17 `hunt-*` calls (1 fetch, 4 compiles, 12 `hunt-run-class`); herd7 runs are free.

## Scope
The ring-buffer queues of `com.conversantmedia.util.concurrent`. Their cursors are `LongAdder`s (written with
`Striped64.casBase`, a `weakCompareAndSetRelease`, read with volatile `sum()`), the slots are a plain `E[]`, and
`headCache`/`tailCache` are plain `long` caches of the other side's cursor. That is §3a.1–3 code.

Four structures:
1. `MultithreadConcurrentQueue` and its subclass `DisruptorBlockingQueue` (the library's flagship;
   `offer`/`poll`/`peek` are inherited and only wrapped with a wake-up `signal()`): "This is the disruptor implemented
   for multiple simultaneous reader and writer threads" (`MultithreadConcurrentQueue.java:26`). All operations from any
   thread. Also `DisruptorBlockingQueue.remove(Object)`, which locks the whole ring by moving both cursors with CAS
   ("This interface has been fixed to be properly concurrent, but will block the entire queue", line 328).
2. `PushPullConcurrentQueue` and its subclass `PushPullBlockingQueue`: "Transfers from a single thread writer to a single
   thread reader" (`PushPullConcurrentQueue.java:28`), "Single thread implementation of disruptor"
   (`PushPullBlockingQueue.java:32`). `offer` is bound to a `producer` non-parallel group, `poll`/`peek` to `consumer`.
3. `MPMCBlockingQueue` (Vyukov's bounded MPMC queue in `MPMCConcurrentQueue`: a volatile `seq` per cell publishes the
   plain `entry`), "Alternative implementation for benchmarking purposes" (`MPMCBlockingQueue.java:32`).
4. `ConcurrentStack` (push/pop under a CAS sequence lock, `peek` as an optimistic read; every access is an
   `Atomic*Array` access, so `sc` and `jmm` cannot differ): "Concurrent "lock-free" version of a stack."

The random tests use `offer`/`poll` (and `push`/`pop`/`peek` for the stack); `peek` of the queues is tested by custom
scenarios, so that the `peek` failure (F1, F2) does not hide the rest. Left out: `size()` ("possibly the size, or
possibly any value less than capacity()", `MultithreadConcurrentQueue.java:212`), `isEmpty`, `contains`, iterators,
`clear`, `drainTo`/`remove(E[])` (budget), all blocking and timed methods (`put`, `take`, `poll(timeout)` spin and
park in `AbstractWaitingCondition`), `ContendedAtomicLong/Integer` (thin wrappers of `AtomicLongArray`/
`AtomicIntegerArray`), `SequenceLock` (tested through `ConcurrentStack`), `FixedStack` and `Percentile` (not
thread-safe by design, no concurrency claim).

`tests/ConversantSupport.kt` runs every tested class once on the plain JVM before Lincheck starts (class
initialisation: `ContendedAtomicLong.CACHE_LINE` reads a system property, the `SpinPolicy` switch reads a synthetic
`$SwitchMap$` array). Every object under test is still created by the test class constructor.

## Results
Random tests: 2 threads × 2 operations, 1 before, 1 after; checker timeout 120 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| MultithreadConcurrentQueueTest | com.conversantmedia.util.concurrent.MultithreadConcurrentQueue | offer, poll (8 × 1000) | PASS | TIMEOUT | TIMEOUT | NO-FINDING |
| DisruptorRemoveTest | com.conversantmedia.util.concurrent.DisruptorBlockingQueue | offer, poll, remove(Object), values 1..2 (4 × 300) | not run | not run | PASS | NO-FINDING |
| FindingDisruptorPeekNullTest | com.conversantmedia.util.concurrent.DisruptorBlockingQueue | custom: offer, offer; poll ‖ peek | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingDisruptorPeekUnpublishedTest | com.conversantmedia.util.concurrent.DisruptorBlockingQueue | custom: offer ‖ peek, poll | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingTailCacheRelayTest | com.conversantmedia.util.concurrent.MultithreadConcurrentQueue | custom: offer ‖ poll ‖ poll; poll | not run | PASS | FAIL | BUG-JMM-WEAK (F3), models disagree |
| FindingDisruptorIndexSbTest | com.conversantmedia.util.concurrent.DisruptorBlockingQueue | custom: offer; poll, poll ‖ offer, offer | not run | PASS | FAIL | LINCHECK-FALSE-POSITIVE (F4) |
| PushPullConcurrentQueueTest | com.conversantmedia.util.concurrent.PushPullConcurrentQueue | offer (producer), poll (consumer) (8 × 1000) | not run | PASS | FAIL | LINCHECK-FALSE-POSITIVE (F4) |
| FindingPushPullIndexSbTest | com.conversantmedia.util.concurrent.PushPullConcurrentQueue | custom: offer; poll, poll ‖ offer, offer | not run | PASS | FAIL | LINCHECK-FALSE-POSITIVE (F4) |
| FindingPushPullPeekTest | com.conversantmedia.util.concurrent.PushPullBlockingQueue | custom: offer ‖ peek, poll | FAIL | FAIL | FAIL | BUG-SC (F2) |
| MPMCBlockingQueueTest | com.conversantmedia.util.concurrent.MPMCBlockingQueue | offer, poll (6 × 500) | not run | not run | PASS | NO-FINDING |
| FindingMpmcPeekNullTest | com.conversantmedia.util.concurrent.MPMCBlockingQueue | custom: offer, offer; poll ‖ peek | FAIL | FAIL | FAIL | BUG-SC (part of F1) |
| ConcurrentStackTest | com.conversantmedia.util.concurrent.ConcurrentStack | push, pop, peek (6 × 500) | not run | not run | PASS | NO-FINDING |

`MultithreadConcurrentQueueTest`: `jmm` was still in scenario 2 of 8 and `sc` in scenario 4 of 8 at 120 s (CAS retry
loops, Lincheck issue L26); `classic` passed all 8 scenarios in 51 s. The `jmm` PASS of `ConcurrentStackTest` took
114 s of the 120 s. The other runs took 3–78 s. herd7 results: `out/logs/herd.txt`.

## Findings

### F1. `DisruptorBlockingQueue.peek()` returns `null` for a non-empty queue, or an element that the next `poll()` does not find — BUG-SC
- Tests: `tests/FindingDisruptorPeekNullTest.kt`, `tests/FindingDisruptorPeekUnpublishedTest.kt`,
  `tests/FindingMpmcPeekNullTest.kt`; logs `out/logs/Finding{DisruptorPeekNull,DisruptorPeekUnpublished,MpmcPeekNull}Test.{classic,sc,jmm}.log`.
- Scenarios and results (capacity 2; the same results under `classic`, `sc` and `jmm`):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | offer(2): true | |
  | poll(): 1 | peek(): null |

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | peek(): 1 |
  | | poll(): null |

  `MPMCBlockingQueue` gives the first table too.
- Explanation: `peek` is `return buffer[(int)(head.sum()&mask)];` (`MultithreadConcurrentQueue.java:163-165`): it reads
  `head` (finished polls) and then the slot, and never consults `tail` or re-reads `head`. `poll` claims the slot with
  `headCursor.compareAndSet` (line 138), reads it (142), clears it with a plain store (145) and only then moves `head`
  (149). A whole `poll` fits between `peek`'s two reads (classic trace: `head.sum(): 0` at line 164, switch, `poll(): 1`,
  then `Array<Object>#1[0] ➜ null` at line 164). `offer` stores the element (113) before it moves `tail` (117); a `peek`
  in between returns it while `poll` checks `tail` (136) and returns `null`. Plain interleavings, no reordering.
  `MPMCConcurrentQueue.peek` (`MPMCConcurrentQueue.java:117-119`, `buffer[(int)(head.get()&mask)].entry`) has the same
  unchecked two reads; its `poll` clears `entry` at line 110 after the `head` CAS at line 97.
- Contract: `DisruptorBlockingQueue` and `MPMCBlockingQueue` implement `java.util.concurrent.BlockingQueue`:
  "`BlockingQueue` implementations are thread-safe. All queuing methods achieve their effects atomically using internal
  locks or other forms of concurrency control." (jdk17u `BlockingQueue.java:107-109`); `Queue.peek`: "Retrieves, but
  does not remove, the head of this queue, or returns null if this queue is empty." (`Queue.java:206-207`). The class
  Javadoc calls it "a lock free blocking queue" (`DisruptorBlockingQueue.java:33`); `ConcurrentQueue.peek`: "return the
  first element in the queue" (`ConcurrentQueue.java:46`). `element()` calls `peek` (`DisruptorBlockingQueue.java:198-203`)
  and so throws `NoSuchElementException` for a non-empty queue.
- Hardware: an interleaving; a thread switch inside `peek` (or between lines 113 and 117 of `offer`) is enough.
- Upstream: not found. In the issue tracker (#1–#94, issues and PRs) the only `peek` entries are #12/#13
  (`ConcurrentStack.peek` on an empty stack). `peek`, `poll` and `offer` are unchanged on `master` (b5e9cc6e6b, 2024-12-24; only the padding
  changed, PR #65).
- First run: JCTools `MpmcArrayQueue.peek` returned `null` only under relaxed memory (run-1 F2) because it re-checks the
  consumer index; Conversant's Vyukov copy has no re-check at all, so the same symptom needs no reordering.
- Confidence: high (three checkers, explained line by line from the source).

### F2. `PushPullBlockingQueue`: the consumer's `peek()` returns an element that its next `poll()` does not find — BUG-SC
- Test: `tests/FindingPushPullPeekTest.kt`; logs `out/logs/FindingPushPullPeekTest.{classic,sc,jmm}.log`.
- Scenario and results (capacity 2, one producer, one consumer; the same under all three checkers):

  | Thread 1 (producer) | Thread 2 (consumer) |
  |---|---|
  | offer(1): true | peek(): 1 |
  | | poll(): null |

- Explanation: `offer` stores the element with `buffer[dx] = e` (`PushPullConcurrentQueue.java:70`) and then moves
  `tail` with `this.tail.increment()` (71). `peek` is `return buffer[(int)(head.sum() & mask)];` (125) and never reads
  `tail`; `poll` decides by `tail` alone (84) and returns `null` (92). The classic trace switches inside
  `tail.increment()`, after line 70. The threading contract is respected: `peek` and `poll` run on the single consumer.
- Contract: as F1 (`BlockingQueue.java:107-109`, `Queue.java:206-207`); "Single thread implementation of disruptor"
  (`PushPullBlockingQueue.java:32`) permits one producer and one consumer, which the test uses.
- Hardware: an interleaving (a thread switch between lines 70 and 71).
- Upstream: not found (see F1); unchanged on `master` (`PushPullConcurrentQueue.java` there: lines 139–140 and 193–194).
- Confidence: high.

### F3. `MultithreadConcurrentQueue.poll()` loses an element through the plain `tailCache` shared by consumers — BUG-JMM-WEAK (candidate; models disagree)
- Test: `tests/FindingTailCacheRelayTest.kt`; logs `out/logs/FindingTailCacheRelayTest.jmm.log` (FAIL),
  `.sc.log` (PASS); `classic` not run.
- Scenario and observed results (capacity 2):

  | Thread 1 | Thread 2 | Thread 3 |
  |---|---|---|
  | offer(1): true | poll(): null | poll(): null |
  | poll(): null (post part) | | |

  `offer(1)` succeeded, yet no `poll` returns 1.
- Explanation (graph: T0 = Thread 1, T1 = Thread 2, T2 = Thread 3): the producer stores the element with a plain write
  (`T0:30 Write Plain Object[]#6[0]`, `MultithreadConcurrentQueue.java:113`) and moves `tail` with a release CAS
  (`T0:41 Write Release LongAdder#3.Striped64.base`, line 117 → `Striped64.java:181`). Consumer A reads `tail` = 1
  (`T1:18`, volatile, `rf: T0:41`) and writes `tailCache` = 1 with a plain store (`T1:19`, line 136). Consumer B reads
  `tailCache` = 1 with a plain load (`T2:12`, `rf: T1:19`), skips `tail`, wins `headCursor.compareAndSet(0, 1)` (`T2:21`,
  line 138, which read the initial 0), and reads the slot: `T2:27 Read Plain Object[]#6[0] read=null`, `rf: T-1:0`
  (line 142). B's happens-before frontier is `T-1:0, T0:3`: its only link to the producer is the plain `tailCache`
  write/read, which creates no happens-before edge, so JLS §17.4 allows the stale `null`. B clears the slot and moves
  `head` (145, 149) and returns `null`; A's CAS fails and A returns `null` (153); the post-part `poll` sees head = tail.
- Model cross-check (herd7, `herd/`): JAM21 `TailCacheRelay.java.litmus` **Never** (the volatile CAS is one
  acquire-and-release event that orders B's two plain reads; without it, `TailCacheRelayNoCas.java.litmus`,
  **Sometimes**); Arm `TailCacheRelay-casal.litmus` (CAS = `CASAL`, LSE) **Never**; Arm `TailCacheRelay-llsc.litmus`
  (CAS = `LDAXR`/`STLXR`, cores without LSE or `-XX:-UseLSE`) **Sometimes**: the acquire load orders only the later slot
  load, not the earlier `tailCache` load. x86-TSO keeps loads in order: not possible there. Reading `tailCache` with an
  acquire load makes it Never (`TailCacheRelayAcquireTwin-llsc.litmus`). Lincheck's verdict differs from JAM21 because of
  its issue L11 (a volatile CAS does not order the weaker accesses around it).
- Contract: `ConcurrentQueue.offer` "@return boolean - true if the operation succeeded" and `poll` "remove the first
  element from the queue and return it" (`ConcurrentQueue.java:34, 39`); for `DisruptorBlockingQueue`, which inherits this
  `poll`, `BlockingQueue.java:107-109` and `Queue.poll` "Retrieves and removes the head of this queue, or returns null
  if this queue is empty" (`Queue.java:188-189`). Mitigating: "This code is optimized and tested using a 64bit HotSpot
  JVM on an Intel x86-64 environment. Other environments should be carefully tested before using in production."
  (`MultithreadConcurrentQueue.java:30-31`).
- Hardware: not reproducible on x86; allowed by the Arm model only for the LL/SC encoding of the CAS; no Arm run.
- Upstream: not found; `tailCache` and `poll` unchanged on `master` (line 205 there).
- First run: the same shape (a consumer trusts a plain cache written by another consumer, then CAS, then a plain slot
  read) was QuestDB `MCSequence` (run-1 F22), withdrawn as UNVERIFIED for the same model split (JAM21 Never, Arm LL/SC
  Sometimes, no hardware run).
- Confidence: high that JLS §17.4 and the checker allow it and `sc` forbids it; low that it is observable on a real
  core (needs an ARMv8.0 core without LSE, C2-compiled code, and the oldest load of consumer B satisfied after its CAS
  and slot load). A jcstress run on such an Arm core would decide it.

### F4. Store buffering between the two `LongAdder` cursors — LINCHECK-FALSE-POSITIVE (model)
- Tests: `tests/FindingPushPullIndexSbTest.kt`, `tests/FindingDisruptorIndexSbTest.kt` (and the random
  `PushPullConcurrentQueueTest`, whose minimized failure is the same); logs `out/logs/Finding{PushPull,Disruptor}IndexSbTest.{jmm,sc}.log`.
- Scenario and observed results (capacity 2; `sc` passes):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(0): true | |
  | poll(): 0 | offer(1): true |
  | poll(): null | offer(2): false |

- Explanation: the consumer moves `head` with `head.increment()` → `Striped64.casBase` = `weakCompareAndSetRelease`
  (`PushPullConcurrentQueue.java:89`; PushPull graph `T0:72 Write Release LongAdder#7.Striped64.base write=1`), then its
  second `poll` reads its own `head` (`T0:82`, volatile, own write) and `tail` (`T0:90`, `rf: T0:31`, the old 1, not
  the producer's `T1:30` = 2). The producer moves `tail` (`T1:30`, release CAS), reads its own `tail` (`T1:40`) and then
  `head` (`T1:50`, `rf: T-1:0`, the old 0, not `T0:72`), so `offer(2)` sees a full queue (line 74). The
  `DisruptorBlockingQueue` graph has the same reads (`T0:130`, `T1:70`). This is the JCTools run-1 F1 shape, but here
  each cursor write is a CAS, not a `putOrdered` store.
- Model and hardware: JAM21 `herd/IndexSb.java.litmus` **Never** (the own volatile read of the released value followed
  by a second volatile read orders them); Arm `IndexSb-casl.litmus` (`CASL; LDAR; LDAR`) **Never** and
  `IndexSb-llsc.litmus` (`LDXR/STLXR; LDAR; LDAR`) **Never** (a release store before an acquire load stays in order);
  x86 `IndexSb.x86-litmus` **Never** (the CAS is a locked instruction; written as `xchgq` because this herd7 front end
  does not parse `cmpxchg`). The checker leaves a release CAS and the later volatile reads of the same thread unordered
  (Lincheck issue L11, which names `LongAdder`).
- Contract: would be `offer` returning `false` for a non-full queue; moot, the outcome cannot happen.
- Upstream: n/a. Confidence: high that it is a false positive.

## Tool gaps and limitations met
- L11 (model): a release CAS followed by volatile reads of the same thread is not ordered by the checker; every
  `LongAdder`-cursor queue of this library can fail `jmm` with the F4 store-buffering shape. `PushPullConcurrentQueueTest`
  stopped at it, so its random `jmm` run checked nothing beyond that point.
- L26 (performance): `MultithreadConcurrentQueue`'s CAS retry loops made `sc` and `jmm` time out at 120 s
  (`MultithreadConcurrentQueueTest`); the smaller budgets of `DisruptorRemoveTest` (4 × 300), `MPMCBlockingQueueTest`
  and `ConcurrentStackTest` (6 × 500) fitted. In `FindingTailCacheRelayTest` the losing consumer spun 11 times on
  stale volatile reads of `head`, which the checker allows.
- No crash: `SpinPolicy` switch maps and static fields caused no error with the warm-up in `ConversantSupport.kt`.

## Notes
- The `peek` custom scenarios are separate from the random tests on purpose; random tests contain no `peek`.
- Not tested, from reading the code only: (1) `DisruptorBlockingQueue.remove(Object)` removes every occurrence, not "a
  single instance" as `Collection.remove` says: the loop at `DisruptorBlockingQueue.java:346-358` does not stop at the
  first match (a sequential deviation; Lincheck's specification is the class itself, so it cannot see it).
  (2) Producers share the plain `headCache` (`MultithreadConcurrentQueue.java:69, 102`) the way consumers share
  `tailCache`; there the dependent access is the slot *store*, which a control dependency keeps in order on Arm.
  (3) `PushPullConcurrentQueue.remove(E[])` (consumer side) writes the producer's `headCache` (line 100).
- `MPMCBlockingQueue` is described as for benchmarking only; its `offer`/`poll` passed `jmm`.
- One `hunt-*` call of the 18 left unused.
