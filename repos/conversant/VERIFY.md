# conversant/disruptor — verification of the second run

Verifier's re-check of `RESULT.md` / `findings.json` for `com.conversantmedia:disruptor:1.2.21` (JDK 17).
Sources read: `sources/com/conversantmedia/util/concurrent/*.java`; JDK 17 `BlockingQueue.java`, `Queue.java`,
`Striped64.java`, `LongAdder.java` fetched from openjdk/jdk17u into `scratch-verify/jdk/`;
upstream `master` (b5e9cc6e6b, 2024-12-24) into `scratch-verify/upstream/`.
7 `hunt-run` calls (logs in `out/verify-logs/`), no compile (classes were current), no jcstress; herd7 runs are free.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `DisruptorBlockingQueue.peek` (also `MPMCBlockingQueue.peek`) returns `null` for a never-empty queue, or an element the next `poll` does not find (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | Source of `peek`/`poll`/`offer`; classic traces; `classic` re-run of all three tests: FAIL; contract (BlockingQueue, Queue.peek); no caveat on `peek`; upstream issues and master |
| F2 `PushPullBlockingQueue`: the consumer's `peek` returns an element its next `poll` does not find (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | SPSC roles in the test (offer on the producer, peek and poll on the one consumer); source; classic trace; `classic` re-run: FAIL; contract; upstream |
| F3 `MultithreadConcurrentQueue.poll` loses an element through the plain `tailCache` (BUG-JMM-WEAK, models disagree) | **UNVERIFIED** (BUG-JMM-WEAK) | Graph against source; all litmus files against `herd/README.md`; herd re-run; added an x86 litmus (Never); `jmm` re-run: FAIL; `classic` (first run): PASS; same shape and same model split as run-1 QuestDB F22 |
| F4 store buffering between the two `LongAdder` cursors (LINCHECK-FALSE-POSITIVE) | **LINCHECK-FALSE-POSITIVE** (model, L11) | Graph events; herd re-run (JAM21, Arm CASL and LL/SC, x86 all Never); two control litmus files; `jmm` re-run: FAIL |

## F1. `DisruptorBlockingQueue.peek()` returns `null` for a queue that is never empty, or an element that the next `poll()` does not find

**Verdict: REAL-BUG, BUG-SC, severity medium.**

*Source.* `DisruptorBlockingQueue` does not override `peek`; it inherits the `final` method of
`MultithreadConcurrentQueue` (`MultithreadConcurrentQueue.java:163-165`): `return buffer[(int)(head.sum()&mask)];`
— one volatile read of the `head` `LongAdder` (`LongAdder.sum`, volatile `cells` and `base`), then a plain read of the slot.
Nothing re-checks `head` or consults `tail`. `poll` (`:130-160`) reads `head` (134), `tailCache`/`tail` (136), claims
the sequence with `headCursor.compareAndSet` (138), reads the slot (142), clears it with a plain store (145) and moves
`head` only in the `finally` (149). `offer` (`:93-127`) stores the element (113) and moves `tail` in the `finally` (117).
So (a) a complete `poll` between `peek`'s two reads makes `peek` read the cleared slot, and (b) a `peek` between lines
113 and 117 of `offer` returns the element while a following `poll` still sees `head == tail` and returns `null` (153).
`MPMCConcurrentQueue.peek` (`MPMCConcurrentQueue.java:117-119`, `buffer[(int)(head.get()&mask)].entry`) has the same
unchecked two reads; its `poll` moves `head` by CAS (97) and clears `entry` (110).
The classic traces show exactly this: `head.sum(): 0` at line 164, switch, the whole `poll(): 1`, then
`Array<Object>#1[0] ➜ null` at line 164 (`out/logs/FindingDisruptorPeekNullTest.classic.log`); for (b) the switch is
inside `tail.increment()` after `Array<Object>#1[0] = 1` (`FindingDisruptorPeekUnpublishedTest.classic.log`); for MPMC
`head.get(): 0`, switch, `poll(): 1`, `Cell#1.entry ➜ null`.

*Test.* All operations from any thread are legal: "This is the disruptor implemented for multiple simultaneous reader and
writer threads" (`MultithreadConcurrentQueue.java:26`). Each queue is created in the test class constructor; the only
object outside the scenario is the warm-up singleton, touched only at class initialisation. Results are `Int?`/`Boolean`.
No §B1/§B3 artefact: the failure is reproduced by the `classic` checker (plain interleavings, real memory).

*Contract.* The class implements `java.util.concurrent.BlockingQueue` and `Queue` (`DisruptorBlockingQueue.java:81`).
jdk17u `BlockingQueue.java:107-109`: "`BlockingQueue` implementations are thread-safe. All queuing methods achieve their
effects atomically using internal locks or other forms of concurrency control." `peek` is one of those methods
(the method summary table, "Examine … `peek()`", `BlockingQueue.java:79-81`). `Queue.java:206-207` (`peek`): "Retrieves,
but does not remove, the head of this queue, or returns null if this queue is empty." `ConcurrentQueue.java:46`:
"return the first element in the queue". The library documents `size()` as unreliable under preemption
(`MultithreadConcurrentQueue.java:206-213`, "Code should not depend on size for a correct result") but puts no such
caveat on `peek`; upstream has no statement that relaxes it (unlike Agrona's #216 in the first run).
Case (a) has no linearization at all: the queue holds 1 and 2 before the `poll` and 2 after it.
`element()` (`DisruptorBlockingQueue.java:198-203`) calls `peek` and throws `NoSuchElementException` for this
never-empty queue. Case (b): `peek` = 1 puts `offer` before `peek`, so the same thread's later `poll` (no other
consumer) must return 1.
`MPMCBlockingQueue` is documented as "Alternative implementation for benchmarking purposes" (`MPMCBlockingQueue.java:32`),
but it is a public `BlockingQueue` with no restriction on use; it is kept as a second instance of the same defect.

*Evidence.* `classic` FAIL for all three tests, by the agent and in my re-runs
(`out/verify-logs/FindingDisruptorPeekNullTest.classic.log`, `…PeekUnpublishedTest.classic.log`,
`FindingMpmcPeekNullTest.classic.log`); `sc` and `jmm` FAIL with the same results (agent's logs).

*Upstream.* Not found: the issue tracker (#1–#94) mentions `peek` only for `ConcurrentStack` on an empty stack
(#12/#13); searches for "poll null", "race", "lost", "tailCache", "ARM" give nothing relevant. `peek`, `poll` and
`offer` are unchanged on `master` b5e9cc6e6b (`MultithreadConcurrentQueue.java:232-234` there for `peek`,
`MPMCConcurrentQueue.java:117-119`); 1.2.21 is the latest release on Maven Central.

*Severity.* Medium, as the first run's Agrona `ManyToManyConcurrentArrayQueue.peek` (F13): `peek`/`element` give a wrong
answer, `offer`/`poll` and the queue state stay correct.

*Not run (reasoning only).* By the same window `peek` can also return a non-head element: `peek` reads `head` = 0, a
`poll` empties slot 0 and an `offer` wraps into slot 0 before the slot read. `MPMCConcurrentQueue` also has case (b):
`offer` stores `entry` (83) before it publishes `seq` (84).

## F2. `PushPullBlockingQueue`: the consumer's `peek()` returns an element that its next `poll()` does not find

**Verdict: REAL-BUG, BUG-SC, severity medium.**

*Threading contract.* "Transfers from a single thread writer to a single thread reader" (`PushPullConcurrentQueue.java:28`);
"Single thread implementation of disruptor" (`PushPullBlockingQueue.java:32`). The test respects it:
`offer` is in the `producer` group and only in thread 1; `peek` and `poll` are in the `consumer` group and both in
thread 2 (`tests/FindingPushPullPeekTest.kt`). `peek` reads `head`, the consumer's own cursor, so the consumer is its
natural caller; no third thread is involved.

*Source.* `offer`: `buffer[dx] = e;` (`PushPullConcurrentQueue.java:70`) then `this.tail.increment();` (71).
`peek`: `return buffer[(int)(head.sum() & mask)];` (125), no `tail`. `poll`: `head < tailCache` or
`head < (tailCache = tail.sum())` (84), else `return null` (92). Classic trace
(`out/logs/FindingPushPullPeekTest.classic.log`): `Array<Object>#1[0] = 1` at line 70, switch inside
`tail.increment()`, consumer `peek(): 1` (`head.sum(): 0`, `Array<Object>#1[0] ➜ 1` at 125), `poll(): null`
(`tailCache ➜ 0`, `tail.sum(): 0` at 84), then the producer's `casBase(0, 1)`.

*Contract.* As F1: the class implements `BlockingQueue` (`PushPullBlockingQueue.java:36`; `BlockingQueue.java:107-109`,
`Queue.java:206-207`). With one consumer, `peek` = 1 followed by `poll` = `null` fits no order of the three calls;
`element()` (`PushPullBlockingQueue.java:152-157`) returns 1 and `remove()` (147-149) then returns `null`.

*Evidence.* `classic` FAIL (agent and `out/verify-logs/FindingPushPullPeekTest.classic.log`); `sc`, `jmm` FAIL with the
same results.

*Upstream.* Not found (see F1); unchanged on `master` (`PushPullConcurrentQueue.java:139-140` and `193-195` there).

*Severity.* Medium (as F1): the consumer's `peek` runs ahead of its own `poll`; no element is lost.

Explanation fixed: one sentence of `explanations/F2.md` described the empty test of `poll` backwards.

## F3. `MultithreadConcurrentQueue.poll()` loses an element through the plain `tailCache` shared by consumers

**Verdict: UNVERIFIED (BUG-JMM-WEAK); would be critical if it occurred.**

*Source and graph.* Confirmed (`out/logs/FindingTailCacheRelayTest.jmm.log`, and my re-run
`out/verify-logs/FindingTailCacheRelayTest.jmm.log`, FAIL with the same results): producer `T0:30` plain slot store
(line 113), `T0:41` release CAS of `tail.base` (117 → `Striped64.java:181`); consumer A reads `tail` = 1 and writes
`tailCache` = 1 plainly (`T1:19`, line 136); consumer B reads `tailCache` = 1 plainly (`T2:12`, `rf: T1:19`), wins
`headCursor.compareAndSet(0, 1)` (`T2:21`, line 138) and reads the slot as `null` (`T2:27`, `rf: T-1:0`, line 142);
its happens-before frontier is `T-1:0, T0:3`. All three polls return `null` although `offer(1)` returned `true`.
`sc` PASS (agent), `classic` PASS (my run, `out/verify-logs/FindingTailCacheRelayTest.classic.log`): not an
interleaving bug.

*Checker artefact.* This is shape §B1.3: plain reads (`tailCache`, the slot) around a volatile CAS of the same thread,
which JAM21 orders and the checker does not (L11). It is not relayed visibility (§B1.1): A's `tailCache` store is
ordered after its acquire read of `tail`.

*Models.* Litmus files checked against `herd/README.md` (plain = `LDR`/`STR`, volatile read = `LDAR`,
`weakCompareAndSetRelease` = `CASL` or `LDXR`/`STLXR`, volatile CAS = `CASAL` or `LDAXR`/`STLXR` without a trailing
`DMB`); no allocation lies between the producer's slot store and its CAS, so no `DMB ISHST` is missing. Re-run:
`TailCacheRelay.java.litmus` JAM21 **Never** (`TailCacheRelayNoCas.java.litmus`, without B's CAS: Sometimes);
`TailCacheRelay-casal.litmus` Arm **Never**; `TailCacheRelay-llsc.litmus` Arm **Sometimes**;
`TailCacheRelayAcquireTwin-llsc.litmus` (acquire read of `tailCache`) Never; my `VerifyTailCacheRelay.x86-litmus`
x86-TSO **Never**. Only the Arm model for the LL/SC encoding allows it: B's `LDAXR` and slot load would have to be
satisfied before its older `tailCache` load, on which the `LDAXR` is control-dependent, while two other threads complete
their operations, in C2 code (C1 and the interpreter add a full fence after a CAS) on an ARMv8.0 core without LSE.

*Policy.* The first run withdrew the same shape with the same split as UNVERIFIED (QuestDB `MCSequence`, run-1 F22,
`data/rejected-candidates.json` key `questdb-mcsequence-cache`; also `jctools-mpmc-peek`). No stronger evidence exists
here: no Arm hardware run, and x86 cannot show it. Same verdict.

*Contract (if it were real).* `ConcurrentQueue.java:34` (`offer` "@return boolean - true if the operation succeeded"),
`:39` (`poll` "remove the first element from the queue and return it"), and for `DisruptorBlockingQueue`
`BlockingQueue.java:107-109`, `Queue.java:188-189`. Mitigating: "This code is optimized and tested using a 64bit HotSpot
JVM on an Intel x86-64 environment. Other environments should be carefully tested before using in production."
(`MultithreadConcurrentQueue.java:30-31`).

*Upstream.* Not found; `tailCache` and `poll` unchanged on `master` (`MultithreadConcurrentQueue.java:199-205` there).
The explanation and story of the agent were not reworked (only confirmed findings are); their line numbers are correct.

## F4. Store buffering between the two `LongAdder` cursors (`offer` false and `poll` null in one run)

**Verdict: LINCHECK-FALSE-POSITIVE (model), Lincheck defect L11.**

*Graph.* Confirmed (`out/logs/FindingPushPullIndexSbTest.jmm.log`; my re-run `out/verify-logs/FindingPushPullIndexSbTest.jmm.log`
FAIL with the same events): consumer `T0:72` release CAS of `head.base` (`LongAdder.increment` → `Striped64.casBase`,
`weakCompareAndSetRelease`, `PushPullConcurrentQueue.java:89`), `T0:82` volatile read of its own `head` (`rf: T0:72`),
`T0:90` volatile read of `tail.base` = 1 (`rf: T0:31`, missing `T1:30`); producer `T1:30` release CAS `tail.base` = 2
(line 71), `T1:40` own read, `T1:50` `head.base` = 0 (`rf: T-1:0`, missing `T0:72`), so `offer(2)` returns `false`
(line 74). `sc` PASS (agent). The `DisruptorBlockingQueue` variant has the same reads (`T0:101/122/130`, `T1:39/60/70`).

*Models.* Re-run: `IndexSb.java.litmus` JAM21 Never; `IndexSb-casl.litmus` (`CASL; LDAR; LDAR`) Arm Never;
`IndexSb-llsc.litmus` (`LDXR/STLXR; LDAR; LDAR`) Arm Never; `IndexSb.x86-litmus` (locked RMW, then loads) x86-TSO Never.
Two controls I added: `VerifyIndexSbNoOwnRead.java.litmus` (release CAS directly followed by the read of the other
cursor) JAM21 **Sometimes**, `VerifyIndexSbNoOwnRead-casl.litmus` Arm **Never**. So JAM21 forbids the real code only
through the own-cursor volatile read (two volatile reads in a row), while the hardware models forbid it because of the
CAS itself: a locked instruction on x86, and a release store (`CASL`/`STLXR`) followed by `LDAR` on Arm. Every model
forbids the outcome for the code HotSpot runs.

*Lincheck defect.* L11 (`LINCHECK-OPEN-DEFECTS.md`): "Lincheck's relaxed model orders volatile accesses only among
themselves, so the release, acquire and plain accesses on either side of the pair stay free"; its hardware statement
("on x86 a locked instruction, and on Arm `STLR`/`STLXR`/`CASAL` followed by `LDAR`") and its `LongAdder` entry
(also a `weakCompareAndSetRelease`) match. The cycle passes through two release-CAS writes, which are not endpoints of
the volatile PSC check. Note for the fix: the endpoint here is a *release-mode* RMW, not a volatile one, so a rule
limited to "a volatile write or RMW followed by a volatile access" would not remove this report.

## Runs made by the verifier
All with `HUNT_LOG_DIR=repos/conversant/out/verify-logs`, checker timeout 120 s:

| Class | Method | Result |
|---|---|---|
| FindingDisruptorPeekNullTest | classic | FAIL (3.7 s) |
| FindingDisruptorPeekUnpublishedTest | classic | FAIL (3.5 s) |
| FindingPushPullPeekTest | classic | FAIL (3.7 s) |
| FindingMpmcPeekNullTest | classic | FAIL (6.1 s) |
| FindingTailCacheRelayTest | jmm | FAIL (12.0 s) |
| FindingTailCacheRelayTest | classic | PASS (11.8 s) |
| FindingPushPullIndexSbTest | jmm | FAIL (6.0 s) |

herd7 (free): every file in `herd/` re-run; new files `herd/VerifyIndexSbNoOwnRead.java.litmus`,
`herd/VerifyIndexSbNoOwnRead-casl.litmus`, `herd/VerifyIndexSbSetRelease.java.litmus` (JAM21 Sometimes, a
`setRelease` sanity check) and `herd/VerifyTailCacheRelay.x86-litmus` (run with `herd7 -model x86tso-mixed.cat`).
