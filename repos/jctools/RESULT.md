# JCTools/JCTools — org.jctools:jctools-core:4.0.7

## Scope
The array and linked queues of `org.jctools.queues`, which publish indices and elements with ordered
(`putOrdered*`, i.e. release) and plain stores — exactly the code where relaxed memory can differ from SC.
`MpmcAtomicArrayQueue` was added as the `AtomicReferenceArray` twin of `MpmcArrayQueue` to isolate the
cause of F2. Left out: `size()`/`isEmpty()` (documented as estimates), the `relaxed*` operations
(documented as allowed to fail spuriously), `drain`/`fill`, the XADD and chunked queues and
`NonBlockingHashMap` (budget).

Threading contracts are taken from the class names and Javadoc ("any thread may call the offer method, but
only a single thread may call poll/peek" for MPSC): producer-only and consumer-only operations are bound
to non-parallel groups accordingly.

## Results
30 random scenarios, 2 threads × 2 operations, 1 before, 1 after, up to 3000 executions each.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| SpscArrayQueueTest | org.jctools.queues.SpscArrayQueue | offer, poll, peek | not run | PASS | PASS | NO-FINDING |
| MpscArrayQueueTest | org.jctools.queues.MpscArrayQueue | offer, poll, peek | not run | PASS | FAIL | BUG-JMM-SB (F1) |
| MpmcArrayQueueTest | org.jctools.queues.MpmcArrayQueue | offer, poll, peek | not run | PASS | FAIL | BUG-JMM-WEAK (F2) |
| MpmcAtomicArrayQueueTest | org.jctools.queues.atomic.MpmcAtomicArrayQueue | offer, poll, peek | not run | PASS | PASS | NO-FINDING |
| MpscLinkedQueueTest | org.jctools.queues.MpscLinkedQueue | offer, poll, peek | not run | PASS | PASS | NO-FINDING |
| SpscLinkedQueueTest | org.jctools.queues.SpscLinkedQueue | offer, poll, peek | not run | PASS | PASS | NO-FINDING |
| MpscUnboundedArrayQueueTest | org.jctools.queues.MpscUnboundedArrayQueue | offer, poll, peek | not run | PASS | PASS | NO-FINDING |
| FindingMpscOfferFullTest | org.jctools.queues.MpscArrayQueue | custom scenario | PASS | PASS | FAIL | BUG-JMM-SB (F1) |
| FindingMpmcPeekNullTest | org.jctools.queues.MpmcArrayQueue | custom scenario | PASS | PASS | FAIL | BUG-JMM-WEAK (F2) |

## Findings

### F1. `MpscArrayQueue.offer` reports "full" for a queue a completed `poll` has made room in — BUG-JMM-SB
- Test: `tests/FindingMpscOfferFullTest.kt`, log: `out/logs/FindingMpscOfferFullTest.jmm.log`;
  hardware: `jcstress/JCToolsMpscOfferFull.java`.
- Scenario and results (capacity 2):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(0): true | |
  | poll(): 0 | offer(1): true |
  | poll(): null | offer(2): false |

  `poll(): null` means the queue was empty after the first poll, so `offer(1)` came later, so at
  `offer(2)` the queue held one element of two — yet it returned `false`. No sequential order explains it.
- Explanation: `poll` publishes the new consumer index with an ordered store
  (`soConsumerIndex(cIndex + 1)`, `MpscArrayQueue.java:408`, a `putOrderedLong`) and then, in the next
  `poll`, reads the producer index (`lvProducerIndex`, volatile). `offer` CASes the producer index and,
  when the cached limit is reached, reads the consumer index (`lvConsumerIndex`, line 297) to recompute
  it, returning `false` at line 302.
  This is store buffering: the consumer's index store is not followed by a StoreLoad barrier, so the
  consumer can read the old producer index while the producer reads the old consumer index.
- Contract: `MessagePassingQueue.offer`: "@return true if element was inserted into the queue, false iff
  full"; the weaker behaviour is reserved for `relaxedOffer` ("may return false without the queue being
  full"). Upstream issue #21 (2014) ended with the maintainer keeping the strong guarantee for `offer`.
- Hardware: reproduced on this x86-64 machine with jcstress, `true, true` (poll saw empty, offer saw full)
  in 6,383,228 of 136,702,021 samples (4.67%) across all configurations.
- Upstream: not found in the issue tracker (#21 has the same symptom from a different cause).
- Confidence: high that the behaviour is real; whether the maintainers call it a bug or a documentation
  imprecision is their call.

### F2. `MpmcArrayQueue.peek` returns `null` although the queue is never empty — BUG-JMM-WEAK
- Test: `tests/FindingMpmcPeekNullTest.kt`, log: `out/logs/FindingMpmcPeekNullTest.jmm.log`;
  hardware: `jcstress/JCToolsMpmcPeekNull.java`.
- Scenario and results (capacity 2):

  | Thread 1 | Thread 2 |
  |---|---|
  | offer(1): true | |
  | offer(2): true | |
  | poll(): 1 | peek(): null |

- Explanation: `poll` CASes the consumer index (`casConsumerIndex`, `MpmcArrayQueue.java:264`) and only then
  clears the slot with a **plain** store (`spRefElement(buffer, offset, null)`, line 268). `peek` reads the
  consumer index, the slot's sequence, the element (volatile load, line 306), and re-reads the consumer
  index to validate (line 307). A plain store gives the reader no happens-before edge, so the reader may see
  the `null` and still read the old consumer index: validation passes and `null` is returned.
  The `AtomicReferenceArray` twin clears the slot with `lazySet` (a release write), which does order the
  earlier CAS before the reader's second index read — and `MpmcAtomicArrayQueueTest` passes under `jmm`.
- Contract: `MessagePassingQueue.peek`: "@return a message from the queue if one is available, null iff
  empty"; the code comments say "strict empty check, this ensures [Queue.poll() == null iff isEmpty()]".
- Hardware: needs the consumer's two stores to become visible out of order; x86 (TSO) cannot do that —
  jcstress observed 0 such samples, as expected. Possible in principle on ARM/POWER.
- Upstream: PR #295 (2020) added the index re-check for a different scenario; this one is not discussed.
- Confidence: high that the JMM allows it; medium that it is observable on real ARM hardware.

## Tool gaps and limitations met
- `sun.misc.Unsafe.putOrderedObject/Int/Long` were not modelled by the event-structure checker at all:
  every Unsafe-based queue failed `sc` on single-threaded scenarios. Patched in the scratch Lincheck copy
  (`lincheck-patched/`, `AtomicMethods.kt`); all runs above use the patched build.

## Notes
- First version of the test used an explicit sequential specification with capacity 2 for
  `SpscArrayQueue(2)`, whose real capacity is 4 — WRONG-TEST, fixed (capacity 4).
