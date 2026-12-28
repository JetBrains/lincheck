# netty/netty — io.netty:netty-common:4.2.21.Final, io.netty:netty-buffer:4.2.21.Final

## Scope
JDK 17. Every log starts with the implementations Netty selected in this JVM:
`NETTY_ENV hasUnsafe=true hasVarHandle=false … fixedMpsc=…shaded.org.jctools.queues.MpscArrayQueue`,
so the `Unsafe` variants were tested (`RefCnt.UnsafeRefCnt`, the shaded `Unsafe` JCTools queues);
`RefCnt.VarHandleRefCnt`, `RefCnt.AtomicRefCnt` and the shaded atomic and `VarHandle` queues were not.

Chosen, most valuable first (GUIDE §3a):

- `io.netty.util.concurrent.MpscIntQueue` (new in 4.2, Netty's own code): producer limit, elements and consumer
  index are published with `lazySet`. Contract: "A multi-producer (concurrent and thread-safe offer and fill),
  single-consumer (single-threaded poll and drain) queue of primitive integers."
- `io.netty.util.internal.RefCnt` through `io.netty.util.AbstractReferenceCounted`
  (`AbstractReferenceCountedByteBuf` delegates to the same class): `release` starts with a plain `Unsafe.getInt`.
- `io.netty.util.Recycler` in its shared mode (`Recycler(int maxCapacity, boolean unguarded)`: "a shareable
  Recycler which get() can be called concurrently from different Threads"): handle state moved with `lazySet`,
  pooled object in a plain field, shaded `MpmcArrayQueue` used through `relaxedOffer`/`relaxedPoll`.
- `io.netty.util.concurrent.ConcurrentSkipListIntObjMultimap` (new in 4.2): volatile/CAS only, but a
  substantially modified copy of the JDK skip list.
- Written but not run (budget, see Notes): the shaded JCTools queue behind `PlatformDependent.newFixedMpscQueue`,
  `DefaultPromise`, `DefaultAttributeMap`, `MpscIntQueue.fill`, the mutating operations of the skip list.

Left out:

- `MpscIntQueue.size()/isEmpty()` ("inherently racy and the result may be out of date"), `weakPeekReduce`
  ("weakly consistent"); `RefCnt.setRefCnt/resetRefCnt` ("should only be used in quiescent states") and
  `isLiveNonVolatile` (documented as a non-volatile, best-effort check); `Attribute.remove/getAndRemove`
  (deprecated, Javadoc: "special caution should be taken"); skip-list `size()`, iterators and bulk operations.
- The thread-local `Recycler` mode (pools only on `FastThreadLocalThread`s), `ImmediateEventExecutor`
  (thread-locals), `HashedWheelTimer`, `SingleThreadEventExecutor`, `NonStickyEventExecutorGroup`,
  `GlobalEventExecutor` (need running threads), `ResourceLeakDetector` (weak references, sampling).
- `AdaptivePoolingAllocator` as a whole (chunks of 128 KiB and more, a 1024-slot MPMC buffer pool per magazine,
  magazine choice by thread id): its flag-then-check protocol (`SizeClassedChunk.releaseSegment` /
  `markToDeallocate`) was only read, not run.

## Results
Random tests: 30 scenarios, 2 threads × 2 operations, 1 before, 1 after, up to 3000 executions each.
Custom-scenario tests (`Finding…`, `RefCntCrossObjectTest`): one or two hand-written scenarios, up to 10 000 executions.
"not run" means no JVM was started for that cell.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingMpscIntQueueOfferFullTest | io.netty.util.concurrent.MpscIntQueue | custom scenario: offer, poll | PASS | PASS | FAIL | BUG-JMM-SB (F1), jcstress reproduced |
| FindingSkipListContainsKeyTest | io.netty.util.concurrent.ConcurrentSkipListIntObjMultimap | custom scenarios: put, remove(k, v), containsKey | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingRefCntDeadRetainTest | io.netty.util.internal.RefCnt via io.netty.util.AbstractReferenceCounted | custom scenario: release, retain, refCnt | FAIL | FAIL | FAIL | BUG-SC (F3) |
| RefCntCrossObjectTest | io.netty.util.internal.RefCnt via io.netty.util.AbstractReferenceCounted (two objects) | custom scenario: retain, release(2) | PASS | PASS | FAIL | BY-DESIGN (F4: JMM-only behaviour, not counted as a bug) |
| RefCntTest | io.netty.util.internal.RefCnt via io.netty.util.AbstractReferenceCounted (two objects) | retain, release, release(2) | not run | not run | PASS | NO-FINDING |
| RecyclerSharedTest | io.netty.util.Recycler (shared pool, guarded handles) | get+recycle, get+unguardedRecycle, get+park, recycle parked | not run | not run | PASS | NO-FINDING |
| MpscIntQueueTest | io.netty.util.concurrent.MpscIntQueue | offer, poll, drain | not run | FAIL | not run | BY-DESIGN (drain; test too strict, see Notes) |
| MpscIntQueueFillTest | io.netty.util.concurrent.MpscIntQueue | offer, fill, poll | not run | not run | not run | not run |
| ShadedMpscArrayQueueTest | io.netty.util.internal.shaded.org.jctools.queues.MpscArrayQueue via PlatformDependent.newFixedMpscQueue | offer, poll, peek | not run | not run | not run | not run |
| SkipListMultimapTest | io.netty.util.concurrent.ConcurrentSkipListIntObjMultimap | put, remove(k, v), pollCeilingEntry, pollFirstEntry | not run | not run | not run | not run |
| SkipListMultimapReadTest | io.netty.util.concurrent.ConcurrentSkipListIntObjMultimap | put, remove(k, v), containsKey | not run | not run | not run | not run |
| DefaultPromiseTest | io.netty.util.concurrent.DefaultPromise | custom scenarios: trySuccess, tryFailure, cancel, setUncancellable, addListener | not run | not run | not run | not run |
| DefaultAttributeMapTest | io.netty.util.DefaultAttributeMap | hasAttr, attr().get/set/getAndSet/setIfAbsent/compareAndSet | not run | not run | not run | not run |

## Findings

### F1. `MpscIntQueue.offer` reports "full" for a queue a completed `poll` has made room in — BUG-JMM-SB
- Test: `tests/FindingMpscIntQueueOfferFullTest.kt`, log: `out/logs/FindingMpscIntQueueOfferFullTest.jmm.log`;
  hardware: `jcstress/NettyMpscIntQueueOfferFull.java`, log: `out/logs/jcstress.NettyMpscIntQueueOfferFull.log`.
- Scenario and results (capacity 2, "empty" value -1):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | poll(): 1 | offer(2): true |
  | poll(): -1 | offer(3): false |

  `poll(): -1` means the queue was empty after the first poll, so `offer(2)` came later,
  so at `offer(3)` the queue held one element of two — yet it returned `false`. No sequential order explains it.
- Explanation (`io/netty/util/concurrent/MpscIntQueue.java`): `poll` publishes the new consumer index with a
  release write, `CONSUMER_INDEX.lazySet(this, cIndex + 1)` (line 196; graph `T0:44 Write Release … consumerIndex write=1`),
  and the next `poll` reads the slot (`get(offset)`, line 180, volatile) and the producer index
  (`cIndex != producerIndex`, line 187, volatile, `read=1`) and returns the empty value (line 192).
  `offer` CASes the producer index (line 163, volatile) and stores the element with `lazySet(offset, value)` (line 170);
  the second `offer` finds `pIndex >= producerLimit` (line 151), re-reads the consumer index
  (`final long cIndex = consumerIndex`, line 152, volatile; graph `T1:32 … consumerIndex read=0`, `rf: T-1:0`,
  i.e. the initial value, not `T0:44`) and returns `false` (line 156).
  This is store buffering: consumer writes `consumerIndex` (release) then reads `producerIndex`;
  producer writes `producerIndex` then reads `consumerIndex`. The `lazySet` is not followed by a StoreLoad barrier,
  so each side can miss the other's write.
- Contract: `offer`: "@return true if the value was added to the queue, or false if the value could not be added
  because the queue is full."; `poll`: "Remove and return the next value from the queue, or return the "empty" value
  if the queue is empty." Neither is documented as relaxed (unlike `isEmpty`/`size`: "inherently racy").
- Hardware: reproduced on this x86-64 machine with jcstress:
  `true, true` (poll saw empty, offer saw full) in 25,621,094 of 246,136,578 samples (10.41%) across all configurations.
- Upstream: `MpscIntQueue.java` on branch `4.2` is identical to the tested file (fetched 2026-11-18).
  Not found in the tracker: PR #16023 "Fix MpscIntQueue bug" is about the empty-value initialisation,
  PR #16767 about `BuddyChunk.remainingCapacity`. The class says "This implementation is based on
  MpscAtomicUnpaddedArrayQueue from JCTools", and the upstream JCTools queue shows the same behaviour (`../jctools`, F1).
- Impact inside Netty (reasoned from the source, not run): `SizeClassedChunk.releaseSegment` only asserts the result
  (`assert segmentReturned`, `AdaptivePoolingAllocator.java:1930-1931`) and `BuddyChunk.releaseSegment` ignores it (line 2047).
  A spurious "full" needs an `offer` with no happens-before edge from the polls that made room;
  a segment or buddy is always handed to the releasing thread after the `poll`/`drain` that produced it,
  so with safely published buffers the free lists cannot look full. No allocator bug is claimed.
- Confidence: high that the behaviour is real; whether the maintainers call it a bug of the public queue
  or a documentation imprecision is their call.

### F2. `ConcurrentSkipListIntObjMultimap.containsKey` (and `get`) reports a key as absent although it is mapped during the whole call — BUG-SC
- Test: `tests/FindingSkipListContainsKeyTest.kt`,
  logs: `out/logs/FindingSkipListContainsKeyTest.{classic,sc,jmm}.log` (all three fail on the first scenario).
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1, 1): void | |
  | containsKey(1): false | put(1, 2): void |
  | | remove(1, 1): true |

  Key 1 is mapped to {1}, then {2, 1}, then {2}: never to nothing.
- Explanation (`io/netty/util/concurrent/ConcurrentSkipListIntObjMultimap.java`): `containsKey` is `doGet(key) != null`
  (line 1106). At the base level `doGet` walks `while ((n = b.next) != null)` (line 570) and, for a deleted node, a marker
  or a smaller key, only advances: `if ((v = n.val) == null || k == noKey || (c = cpr(key, k)) > 0) { b = n; }`
  (lines 573-575). It never re-reads the predecessor's link.
  The multimap's `doPut` no longer replaces the value of an equal key (commented-out lines 651-653);
  it links a new node in front of the first node with that key:
  `NEXT.compareAndSet(b, n, p = new Node<V>(key, value, n))` (lines 656-658).
  Interleaving reported by the classic checker: the reader executes `b.next ➜ Node#2` (the node of (1, 1)),
  the other thread runs `put(1, 2)` (new node in front of it) and `remove(1, 1)`
  (`VAL.compareAndSet(n, v, null)`, line 785), the reader then sees `n.val ➜ null`, steps over the dead node
  to the end of the list and returns `null`.
  In the JDK original this cannot lose a key, because a key has one node and is re-inserted only after it was absent.
  `findNode`, `findNear`, `doRemove` and `findFirst` are not affected: after `unlinkNode(b, n, noKey)` they loop and
  re-read `b.next`. All fields are `volatile` and updated by CAS, so SC and JMM agree.
- Contract: `containsKey`: "Returns true if this map contains a mapping for the specified key." (line 1096);
  `get`: "… or null if this map contains no mapping for the key." (line 1111);
  class Javadoc: "Insertion, removal, update, and access operations safely execute concurrently by multiple threads." (line 51);
  implementation notes: "ensuring that read-only methods report status and/or values no staler than those holding
  at method entry" (line 241) — "absent" held at no time.
- Hardware: an ordinary interleaving; the classic checker reproduces it on real memory. No jcstress test written.
- Upstream: file on branch `4.2` identical (fetched 2026-11-18); introduced by PR #16179 (merged 2026-02-02);
  the tracker search for the class name returns only that PR and its backport.
  Inside Netty only `isEmpty`, `pollCeilingEntry`, `put`, `remove(key, value)`, `size` and the iterator are used
  (`AdaptivePoolingAllocator.java:1081-1160`), so the allocator is not affected; the class is public API of netty-common.
- Confidence: high that it is real and violates the Javadoc; medium that it matters in practice (no internal caller).

### F3. `refCnt()` of a deallocated object reports 1 while another thread's `retain()` is failing — BUG-SC
- Test: `tests/FindingRefCntDeadRetainTest.kt`, logs: `out/logs/FindingRefCntDeadRetainTest.{classic,sc,jmm}.log`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | release(0): true | |
  | retain(0): IllegalReferenceCount | refCnt(0): 1 |

- Explanation (`io/netty/util/internal/RefCnt.java`, `Unsafe` variant; the other two variants have the same shape):
  the raw value is twice the count while the object is alive and odd once it is dead (lines 53-54:
  "Even => "real" refcount is (refCnt >>> 1)", "Odd => "real" refcount is 0").
  `retain0` adds first, `int oldRef = PlatformDependent.getAndAddInt(instance, VALUE_OFFSET, increment);` (line 428),
  and undoes the addition only after seeing an odd old value,
  `PlatformDependent.getAndAddInt(instance, VALUE_OFFSET, -increment);` (line 430), then throws (line 431).
  In between the dead object's raw value is 3, and `refCnt` is
  `PlatformDependent.getVolatileInt(instance, VALUE_OFFSET) >>> 1` (line 413), without a parity check: 1.
  Interleaving of the classic checker: `getAndAddInt(RefCnt#1, 12, 2): 1`, switch, `refCnt(0): 1`,
  `getAndAddInt(RefCnt#1, 12, -2): 3`.
  Netty 4.1 does not have this: `realRefCnt(rawCnt)` is `rawCnt != 2 && rawCnt != 4 && (rawCnt & 1) != 0 ? 0 : rawCnt >>> 1`
  (4.1 `ReferenceCountUpdater.java`); the parity check went away with PR #15764 "Simplify reference counting"
  (merged into 4.2 on 2025-11-06).
- Contract: `ReferenceCounted.refCnt()`: "Returns the reference count of this object. If 0, it means this object has
  been deallocated."; `IllegalReferenceCountException`: "raised when a user attempts to access a ReferenceCounted whose
  reference count has been decreased to 0 (and consequently freed)".
- Hardware: an ordinary interleaving; the classic checker reproduces it on real memory. No jcstress test written.
- Upstream: `RefCnt.java` on branch `4.2` identical (fetched 2026-11-18); nothing found in the tracker.
- Confidence: high that it is real. Severity low: it needs a `retain()` of an already released object (a usage error)
  racing with a `refCnt()` reader; `isLiveNonVolatile`, which guards buffer access, keeps the parity check.

### F4. `release(n)` throws `IllegalReferenceCountException` from a stale plain read although the references exist — BY-DESIGN (JMM-only behaviour)
- Classification: the behaviour is real under the JMM and absent under SC, and nothing in the Javadoc relaxes `release`,
  so a strict linearizability reading would call it BUG-JMM-WEAK. It is not counted as a bug here:
  each thread releases a reference that the other thread is retaining concurrently, with no ordering between them.
  A caller that owns the references it releases received them through a happens-before edge, which excludes the stale read;
  the plain read in `release0` is a deliberate fast path that is safe for such callers.
- Test: `tests/RefCntCrossObjectTest.kt` (already a minimized custom scenario; not renamed to `Finding…`
  because that would have needed another compile and three more runs),
  logs: `out/logs/RefCntCrossObjectTest.{classic,sc,jmm}.log`; Arm check: `herd/RefCntCross-*.litmus`.
- Scenario and results (two objects, each with one reference):

  | Thread 1 | Thread 2 |
  |---|---|
  | retain(0): ok | retain(1): ok |
  | release2(1): IllegalReferenceCount | release2(0): IllegalReferenceCount |

  Under SC one of the two `release(2)` calls runs after the `retain` of its object and returns `true`.
- Explanation (`io/netty/util/internal/RefCnt.java`): `retain` is a volatile read-modify-write
  (`getAndAddInt`, line 428; graph `T0:17`/`T1:15 Write Volatile RefCnt.value write=4`).
  `release0` reads the counter in plain mode, `curr = PlatformDependent.getInt(instance, VALUE_OFFSET);` (line 446;
  graph `T0:31`/`T1:29 Read Plain RefCnt.value read=2`, `rf: T-1:0` = the initial value) and, when `curr < decrement`
  (line 450), throws at once — the decision is not validated by the CAS of line 455.
  Store-buffering shape with plain reads: a volatile write orders nothing against a later plain read of another variable,
  so both reads may miss the other thread's completed increment.
  Netty 4.1 took this decision after a volatile read (`retryRelease0`: `int rawCnt = updater().get(instance)`).
- Contract: `ReferenceCounted.release(int)`: "Decreases the reference count by the specified decrement and deallocates
  this object if the reference count reaches at 0. @return true if and only if the reference count became 0 and this
  object has been deallocated". Nothing documents `release` as relaxed (only `isLiveNonVolatile` is).
- Hardware: not reproducible on x86 (`lock xadd` is a full barrier), no jcstress test written.
  Arm, with the instruction sequences of jdk17u C2 (`herd/hotspot/aarch64.ad` `get_and_addIAcq` → `atomic_addalw`,
  `macroAssembler_aarch64.cpp` lines 2651-2683) under `aarch64.cat` (`bin/hunt-herd`):
  `LDADDAL` + `LDR` (LSE, HotSpot's default when the CPU has it): Never;
  `LDAXR/ADD/STLXR` + `LDR` (ARMv8.0 cores or `-XX:-UseLSE`, no trailing `DMB`): Sometimes.
  The litmus tests assume the acquiring rule `get_and_addIAcq` (chosen when the node has a trailing membar);
  that C2 picks it for `Unsafe.getAndAddInt` was read from the `.ad` file, not checked on an Arm JVM.
- Upstream: not found; same file on branch `4.2`.
- Confidence: high that the JMM allows it; medium that an ARMv8.0 core shows it;
  high that it cannot affect a caller that follows the ownership rules of reference counting
  (such a release already fails under SC when it happens to run before the other thread's `retain`).

## Tool gaps and limitations met
- No new gap of the event-structure checker was hit: all three `sc` failures are explained by library code,
  and two of them were confirmed by the classic checker (the third, `MpscIntQueueTest`, has no classic run).
- `Unsafe.storeFence()` (known gap) is used by `PlatformDependent0.safeConstructPutInt` in the `RefCnt` constructor;
  not exercised, the counters are created before the threads start.
- `ConcurrentSkipListIntObjMultimap.acquireFence()` is a `MethodHandle` call to `VarHandle.acquireFence`;
  the checker does not see a fence there. Irrelevant here: every field of the class is volatile.
- Machine contention: a JVM start waited from a few seconds to about 7 minutes; 6 of 13 test classes were not run,
  and `RefCntTest` and `RecyclerSharedTest` have a `jmm` run only.
- `hasVarHandle=false` in this JVM: the `VarHandle` variants (`RefCnt.VarHandleRefCnt`, the shaded
  `*VarHandle*Queue` classes) were not exercised.

## Notes
- `MpscIntQueueTest` (random) fails under `sc` with `offer(3): true; drain(): []` in one thread against `offer(2): true`
  in the other (`out/logs/MpscIntQueueTest.sc.log`): thread 2 has claimed slot 0 with its CAS (line 163) but not stored it
  (line 170); `drain` returns at the first empty slot (lines 212-214) without looking at the producer index, although slot 1
  already holds 3. `drain` is documented as "Remove up to the given limit of elements", and the JCTools original
  (`MessagePassingQueue.drain`) is specified through `relaxedPoll` with "no strong commitment to the queue being
  empty at the end of a drain", so this is BY-DESIGN and the test was too strict. Removing `drain` from the test
  is the fix; it was not applied because another compile and run were outside the remaining budget
  (`classic` and `jmm` of this class were not run either).
- Run order and budget: the three `Finding…` classes were written from reading the sources and run first;
  after the coordinator's request to wrap up, five more runs were spent on `RefCntCrossObjectTest`
  (jmm, sc, classic), `RefCntTest` (jmm) and `RecyclerSharedTest` (jmm).
- Read but not run: `SizeClassedChunk.releaseSegment` (offer, then read `state`) against `markToDeallocate`
  (`STATE.set`, then `externalFreeList.size()`): all four accesses are volatile (`size()` uses the producer index, which
  `offer` advances by CAS), so the "implicit StoreLoad barrier" comment at `AdaptivePoolingAllocator.java:1932` holds.
- Candidate, not verified (code reading only, sequential, outside the hunt's scope):
  `ConcurrentSkipListIntObjMultimap.replace(key, oldValue, newValue)` (lines 1276-1296) looks only at the first node of
  the key (`findNode`) and returns `false` when its value differs, although another entry of that key may hold
  `oldValue`; the Javadoc says "Replace the specific entry with the given key and value … if such an entry exist".
  Missing: a single-threaded test.
- `tests/NettyWarmUp.kt` runs Netty's static initialisers once before the checker starts and prints the `NETTY_ENV` line.
  `DefaultPromiseTest` uses an inline executor (`InlineEventExecutor`) instead of `ImmediateEventExecutor`
  to keep thread-locals out of the checked code.
- `out/upstream/` holds the upstream files fetched for comparison (`RefCnt.java`, `MpscIntQueue.java` of branch 4.2,
  `ReferenceCountUpdater.java` of branch 4.1).
