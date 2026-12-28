# airlift/airlift — verification (run 2)

Tested release: `io.airlift:concurrent:305`, `io.airlift:stats:305`, on JDK 21
(`HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`, as in the agent's `RESULT.md`).
The newest release, 464, has Java 25 class files and cannot be loaded, so it was judged from its source
(`raw.githubusercontent.com/airlift/airlift/464/...`).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `DecayCounter.duplicate()` returns a torn copy | REAL-BUG (BUG-SC, medium), fixed in 436 (#2003) | source lines 33-34, 54-67, 89-94, 119; classic trace; classic re-run FAIL; `@ThreadSafe` Javadoc; PR #2003 diff, release 436 notes, tags 435/436/464 |
| F2 `a.merge(b)` ∥ `b.merge(a)` deadlock | REAL-BUG (BUG-SC, critical), fixed in 436 (#2003) | source lines 69-87, 107-113; classic trace; classic re-run FAIL (deadlock); PR #2003 diff and its comment; tags 435/436/464 |
| F3 `DynamicSizeBoundQueue.getSize()` reads 6 > 5 | REAL-BUG (BUG-SC, medium), not found upstream, still in 464 | source lines 81-88, 108-142; sc graph (rf and coherence of the `AtomicLong`); sc re-run FAIL; classic re-run PASS, explained by L24(a); whether the queue can hold more than the bound (no) |
| F4 `offer` returns `false` right after `poll` found the queue empty | BY-DESIGN | source lines 42-45, 81-88, 111, 217-227; classic re-run FAIL; exact wording of the class comment against addendum B4 |

## F1. `DecayCounter.duplicate()` can return a torn copy while an `add()` rescales the counter

**Source** (`sources/io/airlift/stats/DecayCounter.java`, 305).
The state is the pair of plain fields `landmarkInSeconds` and `count` (lines 33-34).
`getCount()` returns `count / weight(alpha, now, landmarkInSeconds)` (line 119), with `weight = Math.exp(alpha * (now - landmark))`
(`ExponentialDecay.java:53`), so `count` means something only together with its landmark.
`add` is `synchronized` (line 59). When `now - landmark >= 50` (line 63) it rescales:
`count = count / weight(...)` (line 92), then `landmarkInSeconds = newLandMark` (line 93), then `count += value * weight(...)` (line 66).
`duplicate()` (lines 54-57) is the only method that reads the state without the monitor:
`return new DecayCounter(count, alpha, ticker, landmarkInSeconds);`; the arguments are evaluated left to right, so `count` is read first.
Every other method that reads the state is `synchronized` or calls a `synchronized` one (`snapshot` and `toString` go through `getCount`).

**Evidence.** The classic trace (`out/logs/FindingDecayCounterDuplicateTest.classic.log`, re-run in
`out/verify-logs/FindingDecayCounterDuplicateTest.classic.log`, FAIL in 8 s): thread 2 reads `count ➜ 1.0` at line 56 and is switched out;
thread 1 runs the whole `add(1)` (count 1.0 → 0.4345982085070782 at line 92, landmark 0 → 50 at line 93, count → 1.434598208507078 at line 66);
thread 2 reads `landmarkInSeconds ➜ 50` and builds `DecayCounter(1.0, …, 50)`, whose `getCount()` returns 1.0.
Sequentially the copy reports e^(−50/60) = 0.4346 or 1.4346. The interleaving needs only the monitor of `add` and two unsynchronized plain
reads in program order; no relaxed reasoning. The `sc` value 0.1889 = 0.4346 × e^(−50/60) is the copy taken between lines 92 and 93
(an interleaving too); the `jmm` value 0.6235 = 1.4346 × e^(−50/60) (new count, old landmark) needs the two reads to be reordered — the same
defect, not needed for the verdict. No B1/B3 shape: the counter and the ticker are created in the test constructor, no JDK-internal read is involved.

**Contract.** `@ThreadSafe` on the class (`DecayCounter.java:24`, `com.google.errorprone.annotations.ThreadSafe`), whose Javadoc defines it
(error-prone 2.36.0, `ThreadSafe.java:30-32`): "An object is thread safe if no sequences of accesses (like reads and writes to public fields
or calls to public methods) may put the object into an invalid state, or cause it to violate its contract, regardless of the interleaving of
those actions at runtime." The class has no Javadoc of its own (the header at lines 16-23 is a `/*` comment); nothing documents `duplicate()`
as approximate. The maintainers' fix confirms the reading.

**Severity: medium.** The copy reports a decayed count off by the factor e^(α·Δt) (Δt ≥ 50 s since the old landmark: 1.0 instead of
0.4346 or 1.4346 here); the original counter stays correct. It is a statistic that is off, in an auxiliary operation; airlift's own
`Distribution.duplicate()` (`Distribution.java:65-67`) calls it under the monitor that guards all its updates, so only direct callers are exposed.

**Upstream: fixed in 436 (#2003).** PR https://github.com/airlift/airlift/pull/2003 "Extract exponential decay into DecayConfig and
DecayState" is merged (merge commit `3055f66`, 2026-06-15); its patch changes `public DecayCounter duplicate()` to
`public synchronized DecayCounter duplicate()`. Release 436 (https://github.com/airlift/airlift/releases/tag/436, 2026-06-25) lists #2003.
At tag 435 `DecayCounter.java:52` is still the unsynchronized `duplicate()`; at tag 436 it is `synchronized` (line 52). The newest release, 464,
has `public synchronized DecayCounter duplicate()` (`DecayCounter.java:74`): fixed. The GitHub search finds no separate issue for it.

## F2. `DecayCounter`: `a.merge(b)` and `b.merge(a)` at the same time deadlock

**Source.** `merge` is a `synchronized` method (line 69), so it holds `this`; inside it enters `synchronized (decayCounter)` (line 74).
`a.merge(b)` locks a then b, `b.merge(a)` locks b then a. Both are intrinsic monitors, so a waiting thread can neither time out nor be
interrupted: once each thread holds its first monitor, both block for good. `resetTo` nests the two monitors the same way (lines 107-113).
`CounterStat.merge` and `CounterStat.resetTo` (`CounterStat.java:52-59`, `81-87`) call these methods on their three `DecayCounter`s, so two
`CounterStat`s merged into each other deadlock too (read only, not run).

**Evidence.** Classic trace (`out/logs/FindingDecayCounterMergeDeadlockTest.classic.log`; re-run
`out/verify-logs/FindingDecayCounterMergeDeadlockTest.classic.log`, FAIL in 11 s): thread 2 enters b's monitor on entry to `merge` and runs `checkArgument`
(line 72), switch; thread 1 `MONITORENTER` (a), `checkArgument`, `MONITORENTER at DecayCounter.merge(DecayCounter.java:74)` →
"switch (reason: lock is already acquired)"; thread 2 `MONITORENTER` at line 74; "All unfinished threads are in deadlock".
`sc` and `jmm` report the same (agent's logs). Only monitors are involved: no memory-model reasoning.

**Contract.** `@ThreadSafe` (`DecayCounter.java:24`) with the error-prone definition quoted in F1; `CounterStat` says "instances of
{@code CounterStat} are thread-safe" (`CounterStat.java:32`). No lock-ordering rule is documented for `merge`. Upstream's fix comment names the case.

**Severity: critical** — a permanent hang of both callers (and of every later caller that needs either monitor).

**Upstream: fixed in 436 (#2003).** The same PR rewrites `merge` to snapshot the other counter under its monitor and then update `this`
under its own, with the comment "Holding only one monitor at a time avoids the deadlock that nested locking allows when a.merge(b) and
b.merge(a) run concurrently." Tag 435: `public synchronized void merge` (line 67) with nested `synchronized (decayCounter)` (line 72);
tag 436: `public void merge` (line 71) with two separate blocks (lines 81, 89). Release 464: `merge` takes one monitor at a time
(`DecayCounter.java:157-193`): fixed. **Not fixed in 464:** the deprecated `resetTo` ("a hack to work around limitations in Jmxutils")
still nests `synchronized` method + `synchronized (counter)` (`DecayCounter.java:211-222`), so `a.resetTo(b)` ∥ `b.resetTo(a)` can still
deadlock (read only; 464 cannot be loaded on JDK 21).

## F3. `DynamicSizeBoundQueue.getSize()` exceeds its guaranteed bound while a concurrent `offer` is being rejected

**Source** (`sources/io/airlift/concurrent/DynamicSizeBoundQueue.java`, 305).
`tryAcquireSizeReservation` (lines 108-131): `if (size.get() >= maxSize) return false;` (line 111, volatile read of an `AtomicLong`),
then `newSize = getAndAddOverflowChecked(size, elementSize)` (line 117) = `atomicLong.getAndAccumulate(delta, Math::addExact)` (line 141),
which returns the *old* value; if the old value `>= maxSize` it calls `size.addAndGet(-elementSize)` (line 127) and returns `false`.
`getSize()` returns `size.get()` (line 87).

**Evidence.** The `sc` execution (`out/logs/FindingDynamicSizeBoundQueueSizeTest.sc.log`; re-run
`out/verify-logs/FindingDynamicSizeBoundQueueSizeTest.sc.log`, FAIL in 11 s; results `offer(2): true`, `offer(2): false`, `size(): 6`, maxSize 3,
one element of size 2 before). In the graph (thread 1 = `T0`, thread 2 = `T1`) every racing access is on `AtomicLong#4.value`:
`T0:58` reads 2 at line 111 and `T1:10` reads 2 at line 111 (both rf the initial offer's write `T0:21`); `T0:64-68` is thread 1's read 2 and CAS 2 → 4 inside
`getAndAccumulate`; `T1:16-20` is thread 2's read 4 (rf `T0:68`) and CAS 4 → 6; `T0:108`, thread 1's `getSize()` at line 87, reads 6 with rf `T1:20`;
`T1:25-27` is thread 2's `addAndGet(-2)` 6 → 4. Coherence: `T-1:0 → T0:21 → T0:68 → T1:20 → T1:27` (0 → 2 → 4 → 6 → 4).
All are volatile reads and CASes on one location, read in coherence order: a sequentially consistent interleaving, no relaxed reasoning,
no JDK-internal read involved (the `ElementAndSize` record warnings concern fields that this result does not depend on).
Re-derived by hand from the source: both threads pass line 111 with size 2, the first CAS succeeds with old value 2 < 3, the second gets
old value 4 ≥ 3 and has not yet undone its add when `getSize()` runs. No sequential order gives 6 (sequentially the second parallel offer
reads 4 at line 111 and never adds).

**Why `classic` passes** (`out/verify-logs/FindingDynamicSizeBoundQueueSizeTest.classic.log`, PASS in 20 s; agent's log the same):
defect L24(a) (`./LINCHECK-OPEN-DEFECTS.md`, L24): the classic profile does not instrument the atomics, and `getAndAccumulate` is not in
the atomic-method tables, so it gets no switch point. `size.get()` at line 111 has a switch point before it, but nothing between it and the
`getAndAccumulate` at line 117 does, so in `classic` each thread's check and add run as one step and the window between them is unreachable.
That is exactly the window the bug needs.

**Contract.** `getSize()` Javadoc (lines 81-84): "Gets the current size of the queue. The size is guaranteed to be no larger than max size
plus the size of one element if {@link DynamicSizeBoundQueue#forcePut(Object)} is not used." The test never calls `forcePut`; observed 6 > 3 + 2.
(The class comment, lines 44-45, states the bound more weakly: "in the normal case, the queue should be no larger than …".)

**Is the excess visible only through `getSize()`?** Yes. An offer succeeds only when `getAndAccumulate` returned an old value below
`maxSize`, and the counter is never below the size of the stored elements (an offer reserves before `queue.add`, line 103; a poll subtracts
after `queue.poll`, lines 219-224). So the stored elements never exceed `maxSize − 1 + one element`; no offer succeeds beyond the bound.
The overshoot is the transient reservation of a rejected offer; with k rejected offers in the window it can be k elements.
Its other effect is that a third concurrent `offer` reads the inflated counter and is rejected, which is only a rejection, not an overfill.

**Severity: medium** — a query method (`getSize()`) is wrong for a while, beyond an explicitly guaranteed bound; contents are unaffected.

**Upstream: not found; still present in 464.** `DynamicSizeBoundQueue.java` at tags 435, 436 and 464 is byte-identical to 305 (`diff` empty).
The GitHub issue/PR search for `DynamicSizeBoundQueue` returns only #1104 ("Add DynamicSizeBoundQueue").

## F4. `DynamicSizeBoundQueue.offer()` returns `false` right after a `poll()` found the queue empty

**Source.** `poll()` removes the element from the `ConcurrentLinkedQueue` (line 219) and subtracts its size afterwards (line 224);
`offer` decides from the counter alone (line 111). The classic re-run
(`out/verify-logs/FindingDynamicSizeBoundQueueOfferAfterPollTest.classic.log`, FAIL in 12 s) shows it: thread 1's `queue.poll()` empties the node
(`item.compareAndSet(ElementAndSize#1, null): true`), thread 2's `queue.poll(): null`, thread 2's `size.get(): 2` at line 111 → `offer(2): false`,
then thread 1's `size.addAndGet(-2): 0`. The behaviour is real and the history is not linearizable.

**Contract — the exact wording.** The only candidate sentence is the class comment (lines 42-45): "To prevent starvation for adding large
elements, the queue will only block new elements if the total size has already been reached or exceeded. This means in the normal case, the
queue should be no larger than the max size plus the size of one element." `offer(T)` has no Javadoc; the class mirrors only the *method
signatures* of `BlockingQueue` (line 49). The sentence is not hedged as approximate, but it describes the admission threshold (some room
left versus room for the whole element), and the "total size" it speaks of is the queue's accounted size — the one the class itself calls
"the current size of the queue" in `getSize()` (lines 81-84) and bounds in the next sentence. At the moment of the rejection that size was
2 = `maxSize`: the condition the sentence names had been reached, and a `getSize()` by thread 2 at that point would have returned 2.
The anomaly exists only between `poll()`'s view of the linked queue and `offer`'s view of the counter, and no sentence promises that a
poll releases the size atomically with the removal, or that `poll`/`offer` are linearizable. Under addendum B4 ("false/null means
full/empty without a documented guarantee → by design") this is **BY-DESIGN**. The blocking `put`/`offer(timeout)` and `offerWithBackoff`
re-check after registering the dequeue future (lines 150-152, 170-172, 189-191), which `poll` completes after the subtraction (line 225),
so they only wait.

If the lead reads "total size" as the sizes of the elements present in the queue, this becomes a REAL-BUG of class BUG-SC (classic FAIL),
severity high (a non-blocking `offer` rejects an element that fits). I do not take that reading: it is not what the class defines as its size.
Upstream: not found; the code is unchanged in 464.

## Runs made (5 `hunt-*` calls, all with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`, `HUNT_LOG_DIR=repos/airlift/out/verify-logs`)

| Call | Result |
|---|---|
| `hunt-run repos/airlift FindingDecayCounterDuplicateTest classic 120` | FAIL, 8108 ms (`duplicateCount(): 1.0`) |
| `hunt-run repos/airlift FindingDecayCounterMergeDeadlockTest classic 120` | FAIL, 11010 ms (deadlock) |
| `hunt-run repos/airlift FindingDynamicSizeBoundQueueSizeTest sc 120` | FAIL, 11101 ms (`size(): 6`) |
| `hunt-run repos/airlift FindingDynamicSizeBoundQueueSizeTest classic 120` | PASS, 19525 ms (L24a) |
| `hunt-run repos/airlift FindingDynamicSizeBoundQueueOfferAfterPollTest classic 120` | FAIL, 12157 ms (`poll(): null`, `offer(2): false`) |

No compile was needed (`out/classes` was current). No herd7 or jcstress run: every candidate is a plain interleaving.
GitHub was read with GET requests only: `gh` failed (its wrapper needs a GitHub checkout), the REST API was rate-limited, so the PR,
its patch, the merge commit, the release page and the issue search were read from `github.com` pages and the sources from
`raw.githubusercontent.com` at tags 435, 436 and 464.

## Corrections made to the agent's files
- `explanations/F1.md`: the brief said "all its methods take the counter's lock, except `duplicate()`"; now "every method that reads or
  writes its state" (`getAlpha`, `snapshot`, `toString` take no lock themselves); added the 436 fix to the brief.
- `explanations/F2.md`: added why the wait is permanent (intrinsic monitors have no timeout) and that `resetTo` still nests in 464.
- `explanations/F3.md`: the brief said `offer` adds "before it checks whether the element fits" (it checks at line 111 first); now
  "before its final check"; the class comment does not say "the same" as `getSize()` (it says "in the normal case … should"); added that the
  stored elements stay within the bound. `stories/F3.json`: outcome reworded the same way. All three stories pass `--check-story`.
- `explanations/F4.md`, `stories/F4.json`: left as written (not a confirmed finding).
