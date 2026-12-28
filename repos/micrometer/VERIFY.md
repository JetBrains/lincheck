# Verification — micrometer-metrics/micrometer (io.micrometer:micrometer-core:1.18.0, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `TimeWindowMax` rotates twice for one elapsed step; `poll()` returns 0 while a sample still counts (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | `rotate()` lines 130-170 (elapsed time at 131-132 before the CAS at 138, never re-read under the lock); contract `DistributionStatisticConfig.java:408-415`; by reading, the ring repairs itself after bufferLength + 1 boundaries; classic re-run FAIL; main identical |
| F2 `StepValue.poll()` returns the value of the step before the last completed one during another thread's roll-over (BUG-SC) | **REAL-BUG** (BUG-SC, high) | `rollCount`/`poll` lines 68-87 (CAS 71 → supplier 72 → `previous` 77); "wrong, not late" against `poll` reading the clock itself (85), `noValue()` Javadoc (62-66) and the comment at 73-76, as spectator's F1; classic re-run FAIL; poller/publisher scheduling in `StepMeterRegistry`/`PushMeterRegistry`; main identical |
| F3 `StepBucketHistogram` loses a sample recorded during the roll-over (BUG-SC) | **REAL-BUG** (BUG-SC, high) | `valueSupplier` 63-72, `FixedBoundaryHistogram.getCountAtBuckets` 84-99 / `reset` 45-49 / `record` 51-55; `StepLong` uses per-cell `getAndSet` (no loss); permanent; upstream users (OTLP delta, SignalFx) and #3774; classic re-run FAIL; main identical |
| F4 a registry added to a `CompositeMeterRegistry` while another thread creates a meter never gets it (BUG-SC; sc/jmm CRASH) | **REAL-BUG** (BUG-SC, high) | `getOrCreateMeter` 685-750 (lock 711, listeners 738-740 before `meterMap.put` 741), listener `CompositeMeterRegistry.java:68-71`, `add`/`updateDescendants` 140-241; classic re-run FAIL; new classic test: later `inc()`, `add(r3)`, `inc()` do not repair it; #280 (same race, fixed 2017) and PR #1628 (2019, introduced today's order); main identical |
| F5 `CompositeCounter.increment()` throws `NullPointerException` while a registry is linked in (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, high) | `AbstractCompositeMeter.add` 70-89, field 37, `getChildren` 49-51, `CompositeCounter.increment` 30-34; JDK 17 `IdentityHashMap` (fields 177-189, `put` 448-451, iterators 715-746, 835); HotSpot barrier placement per tier (jdk17u sources); agent's litmus files checked (correct, reduced); new AArch64 litmus with key, value and a fully dependent reader: Sometimes, control with a barrier: Never; JAM21 Sometimes; x86 Never; sc PASS / jmm FAIL re-run |
| F6 `StepValueTest` jmm: a `LongAdder` add lost inside `Striped64` (LINCHECK-FALSE-POSITIVE) | **LINCHECK-FALSE-POSITIVE** (model) | the racing events of `out/logs/StepValueTest.jmm.log` are all inside `LongAdder`/`Striped64` (addendum B1.4); coherence `T0:44 -> T1:50 -> T0:45`; L10 + L11; `repos/jdk/herd/StripedCellLostAdd.java.litmus` and `StripedCellPublication-arm.litmus` re-run: Never |
| Tool gap: `IdentityHashMap.NULL_KEY` crashes `SnapshotTracker` | **new Lincheck defect** (tool; not in `LINCHECK-OPEN-DEFECTS.md`) | root cause in lincheck-src 64b0c39d (`SnapshotTracker.kt:37, 135, 150, 116-119`; bytecode of `restoreValues()`); 10-line reproducer `tests/ToolGapIdentityHashMapNullKeyTest.kt`, classic FAIL with the same NPE |
| Tool gap: replay error in `MeterRegistry.getMeters` | L20 (its lazy-instrumentation sub-case) — not L15 | logs of the agent; matches the guava `FuturesLitmusTest` case filed under L20 |
| Tool gap: NPE in `ExecutionImpl.add` at thread start, then a hang | closest catalogued: L25 (ktor sub-case); trigger here not determined | `Execution.kt:196-200`, agent's sc log |
| Tool gap: classic false livelock on the `registriesLock` spin | L32 | agent's logs, `Support.kt longFiniteLoops()` |

## Runs made

9 `hunt-*` calls (budget 10), logs in `out/verify-logs/`:

| Call | Result |
|---|---|
| `hunt-compile` of the two new tests only (`ToolGapIdentityHashMapNullKeyTest.kt`, `FindingCompositeAddLostChildPermanentTest.kt`) | compiled |
| `hunt-run FindingTimeWindowMaxDoubleRotateTest classic 120` | FAIL, `poll(): 5 \| poll(): 0` |
| `hunt-run FindingStepValueStalePollTest classic 120` | FAIL, `poll(): 0 \| poll(): 5` |
| `hunt-run FindingStepBucketHistogramLostCountTest classic 120` | FAIL, `snapshot(): [1, 0] \| record(5)`, then `snapshot(): [0, 0]` |
| `hunt-run FindingCompositeAddLostChildPermanentTest classic 120` (new) | FAIL, `inc() \| addR2()`, then `inc()`, `addR3()`, `inc()`, `r2Count(): null` |
| `hunt-run io.micrometer.core.instrument.composite.FindingCompositeChildrenDirectAddTest jmm 120` | FAIL, `inc(): NullPointerException` at `CompositeCounter.java:32` |
| `hunt-run io.micrometer.core.instrument.composite.FindingCompositeChildrenDirectAddTest sc 120` | PASS |
| `hunt-run ToolGapIdentityHashMapNullKeyTest classic 120` (new) | FAIL, `NullPointerException at SnapshotTracker.restoreValues(SnapshotTracker.kt:118)` |
| `hunt-run FindingCompositeAddLostChildTest classic 120` | FAIL, `inc() \| addR2()`, `r2Count(): null` |

herd7 (free; `out/verify-logs/herd.txt`): `herd/CompositeChildrenNpe.litmus` (new, AArch64) Sometimes;
`herd/CompositeChildrenNpeBarrier.litmus` (new, AArch64 control) Never; `herd/CompositeChildrenNpe.java.litmus` (new,
JAM21) Sometimes; the agent's `CompositeChildrenPublish.java.litmus` Sometimes, `.litmus` Sometimes, `.x86-litmus` Never,
`CompositeChildrenPublishVolatile.java.litmus` / `.litmus` Never / Never; `repos/jdk/herd/StripedCellLostAdd.java.litmus`
Never, `repos/jdk/herd/StripedCellPublication-arm.litmus` Never. No jcstress: no candidate is store buffering.

Reference material fetched with GET requests (copies in `scratch/`): `main` of micrometer (head `c767c380`,
2026-12-08); the ten source files of the findings on `main` are byte-identical to `sources/` (`scratch/main/`);
JDK 17 `IdentityHashMap.java` from openjdk/jdk17u (its line numbers match the traces of the installed 17.0.21;
`scratch/jdk/`); HotSpot jdk17u `templateTable_aarch64.cpp`, `c1_MacroAssembler_aarch64.cpp`, `c1_GraphBuilder.cpp`,
`parse1.cpp`, `macro.cpp` (`scratch/hs/`). `scratch/dis.py` prints the invoke instructions of one method of a class
file (used on Lincheck's `SnapshotTracker.class`; no JVM started).

## F1. `TimeWindowMax` rotates twice for one elapsed step when two threads rotate at the same boundary, so `poll()` returns 0 while a sample still counts

**Source** (`sources/io/micrometer/core/instrument/distribution/TimeWindowMax.java`). `record` and `poll` call
`rotate()` first (lines 86, 101). `rotate()` reads the clock (131) and the volatile `lastRotateTimestampMillis` (132,
field 46) and computes the elapsed time; only then does it take the `rotating` flag with
`rotatingUpdater.compareAndSet(this, 0, 1)` (138). Inside `synchronized (this)` (144-165) it uses the local elapsed
time and never re-reads the timestamp; it clears `ringBuffer[currentBucket]` (157), advances `currentBucket`
(158-160) and adds one step to the timestamp (162) per elapsed step; `finally` frees the flag (168). The CAS only
excludes overlapping rotations: a thread that computed its elapsed time before another thread's rotation and wins the
CAS after it rotates again. The agent's explanation is correct. Classic trace (re-run): thread 2 reads
`clock.wallTime(): 1`, `lastRotateTimestampMillis ➜ 0`, switch; thread 1's `poll(): 5` runs entirely (one rotation);
thread 2's `rotating.compareAndSet(0, 1): true`, one loop iteration at line 157, `maxSupplier.getAsDouble(): 0.0`.

**Contract.** `DistributionStatisticConfig.java:408-415`: "Samples are accumulated to such statistics in ring buffers
which rotate after this expiry, with a buffer length of bufferLength, hence complete expiry happens after this expiry
* buffer length." and "@param expiry The amount of time samples are accumulated to decaying distribution statistics
before they are reset and rotated." With expiry 1 ms and 2 buckets a sample of time 0 counts until time 2;
sequentially both polls at time 1 return 5 (the first rotates once, the second finds the elapsed time 0). The class
is used concurrently by design (atomic buckets, the CAS, the comment "Being rotated by other thread already", line
139): every timer and distribution summary records into it from application threads.

**Permanent or repaired.** Repaired, by reading the loop: after the double rotation the timestamp is one step ahead,
so the next boundary does not rotate and every later rotation is on time; only one bucket was cleared one step early.
For a ring of n buckets, `max()` covers one step less than documented right after the double rotation, one step more
n steps later (when that bucket becomes current), and after n + 1 boundaries the state equals that of a single
rotation. With the defaults (expiry 2 min, bufferLength 3, `DistributionStatisticConfig.java:44-45`) that is a wrong
`max()` for up to 2 minutes, twice.

**Checker artefacts.** None: classic interleaving; every object is built by the test instance; the clock is the
test's `ManualClock`. **Upstream.** Not found (issue search `TimeWindowMax`, "rotate concurrent max": #3298, #3087,
#7754 concern window lengths or idle gaps). `TimeWindowMax.java` on `main` is identical to 1.18.0.
`AbstractTimeWindowHistogram.rotate()` (lines 203-235) has the same shape by reading (elapsed time at 204, CAS at
210); not tested.

**Severity: medium.** A decaying statistic (`max()`) is wrong for up to bufferLength steps and then repairs itself; no
sample of the count/total is lost.

## F2. `StepValue.poll()` returns the value of the step before the last completed one while another thread rolls the step over

**Source** (`sources/io/micrometer/core/instrument/step/StepValue.java`). `poll()` = `rollCount(clock.wallTime());
return previous;` (84-87). `rollCount` (68-79): `lastInitPos.get()` (70), `compareAndSet(lastInit, stepTime)` (71),
`valueSupplier().get()` (72; `StepLong`: `current::sumThenReset`, `StepLong.java:33`), and only then the volatile store
`previous = (lastInit == stepTime - 1) ? v : noValue()` (77; field line 40). A poll that reads `lastInitPos` after the
CAS (70) skips the roll and returns `previous` (86) before line 77. The agent's explanation is correct; the re-run
classic trace switches right after `getAndSetBase(0): 5` inside line 72; the other poll reads `clock.wallTime(): 1`,
`lastInitPos.get(): 1`, `previous ➜ 0`.

**Wrong, not late** (the spectator F1 argument, checked against micrometer's code). (1) `poll()` reads the clock
itself (85); both polls read 1, so for both the last completed interval is [0, 1), which had 5 events; sequentially,
in either order, both return 5, and no linearization explains 0. (2) The 0 is `noValue()`, documented as the value
"that should be returned by poll if within the first step period or if the previous step didn't record a value"
(62-66); neither holds. (3) The code's own comment (73-76): "No activity means the previous interval should be set to
the `init` value." — the window publishes the no-activity value for an interval that had activity. Micrometer has no
per-value timestamp like spectator's `timestamp()`; the interval is the one the poll's own clock read names.

**Contract.** `StepValue.java:24-26` "Tracks 'values' for periods (steps) of time. The previous step's value is
obtained by calling poll."; `StepValue.java:82` "@return The value for the last completed interval.";
`StepCounter.java:23-25` "count() will report the number of events in the last complete interval". Concurrent polls
are the registry's design: `StepMeterRegistry.start` schedules `pollMetersToRollover` 1 ms into every step (126-129,
198-202), which calls `count()` on every meter (191-196); `PushMeterRegistry` publishes at least 2 ms into the step
(112-116, 167-175) and reads the same meters, as does user code. A publish that falls into a delayed poller's window
sends the previous step's value (or 0) and the completed step is never sent; in memory `previous` is right again as
soon as line 77 runs.

**Checker artefacts.** None (classic interleaving, test-built objects, `ManualClock`). **Upstream.** Not found (issue
search "StepValue race", `rollCount`, "StepCounter concurrent poll": #3957, #1156, #3832 are other problems).
`StepValue.java`, `StepLong.java` on `main` identical to 1.18.0. Same design and same window as spectator's
`StepLong` (`repos/spectator/VERIFY.md` F1, REAL-BUG high).

**Severity: high**, consistent with spectator F1: `poll()`, the core read of a step value, returns the wrong
interval's value; transient (one step per occurrence).

## F3. `StepBucketHistogram` loses a sample recorded while the step rolls over: counts are read and reset in two passes

**Source.** `StepBucketHistogram.valueSupplier` (63-72) holds `synchronized (fixedBoundaryHistogram)` around
`getCountAtBuckets()` (`FixedBoundaryHistogram.java:84-99`, `values.get(i)` at 89) and `reset()` (45-49,
`values.set(i, 0)` at 47). `recordLong` (48-50) calls `FixedBoundaryHistogram.record` (51-55,
`values.incrementAndGet(index)` at 54) without the lock. An increment of bucket i after its read and before its reset
is erased unread. Re-run classic trace: thread 1 reads `values[0].get(): 1` inside `getCountAtBuckets`, switch,
thread 2's `record(5)`, thread 1 finishes the read pass and `reset()`; results `snapshot(): [1, 0]` and, after
`tick()`, `snapshot(): [0, 0]` (the sequential outcomes are `[2, 0]`+`[0, 0]` or `[1, 0]`+`[1, 0]`). The agent's
explanation is correct.

**Contract.** `StepBucketHistogram.java:26-28` "A Histogram implementation which inherits the behaviour of step
meters, i.e. read and reset behaviour."; `StepValue.java:82` "@return The value for the last completed interval."
The step meters' read-and-reset loses nothing: `StepLong` uses `LongAdder.sumThenReset` (`StepLong.java:33`), which in
JDK 17 takes base and each cell with one `getAndSet` (the trace shows `getAndSetBase(0)` at `LongAdder.java:160`), so a
concurrent event falls into this step or the next. A fixed-boundary histogram's bucket counts are exact counts, not an
approximation (an `AtomicLongArray` of increments); addendum B4's "statistics" exemption is for approximate
quantities. The owning timer still counts the sample in `count()` (`StepTimer`'s `LongAdder`s), so the buckets stop
adding up to the count; upstream #3774 ("DeltaHistogram in SignalFx registry doesn't align with count and total") is
the maintainers treating that misalignment as a bug, and #3749/#3793 introduced this class to fix it. Users on
`main`: `OtlpStepBucketHistogram extends StepBucketHistogram` (`OtlpMeterRegistry.java:530`, delta temporality),
`SignalfxTimer.java:48`, `SignalfxDistributionSummary.java:45`.

**Permanent.** The sample is in no snapshot, ever.

**Checker artefacts.** None. **Upstream.** Not found (search `StepBucketHistogram`: #4954/#4955 memory, #3845 partial
step, #3774/#3793 alignment with count; none about concurrent recording). Main identical.

**Severity: high.** A recorded sample is lost for good (a lost update; the delta histogram no longer matches the
count).

## F4. A registry added to a `CompositeMeterRegistry` while another thread creates a meter never gets that meter

**Source.** `MeterRegistry.getOrCreateMeter` (685-750): under `meterMapLock` (711) it creates the meter (729), runs the
meter-added listeners (738-740) and only then `meterMap.put` (741). The composite's listener
(`CompositeMeterRegistry.java:68-71`) links the meter to `nonCompositeDescendants` under `registriesLock` and releases
it. `add(registry)` (140-160) takes `registriesLock` (not `meterMapLock`); `updateDescendants` (209-241) links only the
new descendants (`adds`, 224-226) to the meters of `getMeters()` (229; `MeterRegistry.java:415-421`, a lock-free copy
of `meterMap`), then publishes `nonCompositeDescendants` (238). A meter whose listener ran before the add and whose
`put` comes after the add's scan is linked to neither. Re-run classic trace: thread 1 switched inside
`meterMap.put` (`ConcurrentHashMap.initTable` after `table = Array<Node>#2`), thread 2's `addR2()` runs whole,
`r2Count(): null`. The agent's explanation is correct.

**Permanent** (verifier's test `FindingCompositeAddLostChildPermanentTest`, classic FAIL,
`out/verify-logs/FindingCompositeAddLostChildPermanentTest.classic.log`): after the race, `inc()`, `addR3()`, `inc()`,
then `r2Count(): null` (2.0 or 3.0 expected). `updateDescendants` never re-links an existing descendant, and
`composite.counter("c")` returns the existing composite counter (689-693). Only removing and re-adding `r2` would
repair it.

**Contract.** `docs/modules/ROOT/pages/concepts/registry.adoc` (default branch, copy `upstream/registry.adoc`) line 68:
"It is OK to add registries _after_ meters have been created with code like `Metrics.counter(...)`. These meters are
added to each registry, as it is bound to the global composite."; line 34: "The simple registry counter is
incremented, along with counters for any other registries in the composite." The note at line 37 ("Meters should be
registered _after_ registry configuration is completed ...") is advice whose stated consequence is only that
recordings made before the add are not reflected; the warning at `CompositeMeterRegistry.java:142-145` says the same.
Neither allows the registry to miss the meter. Upstream treated exactly this race as a bug: #280 (2017, "Race
condition in CompositeMeterRegistry#add": "If a meter is added by a user while ... add(MeterRegistry) calls
forEachMeter(), the meter will not have its CompositeMeter.add(MeterRegistry) method invoked"), closed by b432595
("Fix race in CompositeMeterRegistry#add (fixes #280)"). PR #1628 (merged 2019-10-17, fix of #1622) moved
`meterMap = meterMap.plus(mappedId, m)` from before the listeners to after them (its diff), which opened this window.

**Checker artefacts.** Classic reads real memory; the `[WARN] Failed to get object field offset for field arg$1`
(a captured lambda, L16) does not affect classic results; the `ignoreIdentityHashMapNullKey()` guarantee and the raised
loop bounds change no behaviour (see the tool-gap section). No static state: the warm-up runs before Lincheck.
**Upstream.** Known as #280 (fixed 2017), reintroduced by #1628; no open issue found; `main` identical.

**Severity: high.** Every recording of that meter is lost for the added registry, for the life of the process
(a lost update; arguably data loss).

## F5. `CompositeCounter.increment()` throws `NullPointerException` while a registry is linked in: the new children map is published through a plain field

**Source.** `AbstractCompositeMeter.add` (70-89): `registerNewMeter(registry)` (71), CAS `childrenGuard` false→true
(77), `new IdentityHashMap<>(children)` (79), `newChildren.put(registry, newMeter)` (80), plain store
`this.children = newChildren` (81; field declared plain at 37), `childrenGuard.set(false)` (85). The reader
`CompositeCounter.increment` (30-34) iterates `getChildren()` = `children.values()` (49-51) without reading the guard.
`CompositeMeterRegistry.updateDescendants` calls this `add` for every meter (233), so the direct call of the test is
the full path's racing part.

**What is published.** A new `java.util.IdentityHashMap`. JDK 17 (`IdentityHashMap.java` of jdk17u, line numbers equal
to the trace's): instance fields `transient Object[] table` (177), `int size` (184), `transient int modCount` (189),
`private transient Set entrySet` (926); `AbstractMap`'s `keySet`/`values` are transient non-final: **no final field**.
Stores before the publishing store: in the constructor `IdentityHashMap(Map)`, `init` allocates the table and stores
`table` (259), then `putAll` copies r1's entry through `entrySet()`/`EntryIterator` (allocating `EntrySet`,
`EntryIterator`, `Entry`) and `put` (modCount 448, key 449, value 450, size 451); the constructor returns; then
line 80's `put(r2, c2)` stores modCount, key slot, value slot and size (448-451) — **after** the constructor, with no
allocation. The jmm graph (agent's and verifier's run, identical): writer `T0:99 Alloc IdentityHashMap#21`,
`T0:100 Alloc Object[]#22`, `T0:101 table`, `T0:196/197` r1's slots, `T0:219` key r2, `T0:220` value c2,
`T0:221` size 2, `T0:222` children, `T0:225` guard release; reader `T1:6` children ← `T0:222`, `T1:18` size 2 ← `T0:221`,
`T1:29` table ← `T0:101`, slots 0, 1 ← `T0:196`, `T0:197`, slot 2 (`IdentityHashMap.java:725`) ← `T0:219`, slot 3
(`IdentityHashMap.java:835`) **null ← `T0:100`** (the allocation).

**HotSpot barriers (jdk17u sources).** Interpreter: `membar(StoreStore)` at every `_return` bytecode, i.e. at the end
of every `void` method (`templateTable_aarch64.cpp:2202-2206`), and after `_new`; so `putAll`'s and the constructor's
returns order the table store and r1's slots, but `put` returns a value (`areturn`) and nothing follows the slot
stores of line 80 before `putfield children`. C1: `membar(StoreStore)` after object and array allocation
(`c1_MacroAssembler_aarch64.cpp:259, 292`); the constructor-exit barrier only when the constructor wrote a final field
(or `AlwaysSafeConstructors`, off by default; or a volatile on IRIW-unsafe CPUs, not AArch64) (`c1_GraphBuilder.cpp:
1486-1491`). C2: `MemBarStoreStore` after an escaping allocation (`macro.cpp:1564ff`, `expand_initialize_membar`),
`MemBarRelease` at constructor exit under the same final-field condition (`parse1.cpp:1000-1004`). `IdentityHashMap`
writes no final field, and every allocation precedes line 80, so **no tier emits a barrier between line 80's stores and
line 81's store** (in C1/C2 none between r1's copied slots and line 81 either). G1's post-write barrier adds no fence
for stores into the fresh (young) table. The CAS (CASAL) and the guard's STLR do not help a reader that never reads the
guard. The reader's loads have address dependencies (children → map fields → table → slot), and the outcome needs no
reader reordering at all.

**Litmus files.** The agent's `herd/CompositeChildrenPublish.litmus` (CASAL; DMB ISHST for the last allocation; STR
value slot; STR children; STLR guard; reader LDR + address-dependent LDR) is correct for "map seen, value slot not
seen", only reduced (no key slot, no table pointer). The verifier's `herd/CompositeChildrenNpe.litmus` models the NPE
exactly: STR table; DMB ISHST (everything allocating, and the interpreter's `return` barriers); STR key; STR value;
STR children; STLR guard; reader children → table → key → value, each load address-dependent on the previous one
(stronger than the code needs): **Sometimes**. Control `herd/CompositeChildrenNpeBarrier.litmus` (a DMB ISHST before
STR children): **Never**. JAM21 `herd/CompositeChildrenNpe.java.litmus` and the agent's
`CompositeChildrenPublish.java.litmus`: **Sometimes**. x86-TSO (`CompositeChildrenPublish.x86-litmus`): Never. With
`children` volatile: Never under JAM21 and Arm.

**The NPE path.** `ValueIterator.next()` returns `traversalTable[nextIndex() + 1]` (835) for a slot whose key is
non-null (725-729); a null value is returned as is, and `c.increment(amount)` (`CompositeCounter.java:32`) throws:
"Cannot invoke `Counter.increment(double)` because `<local32>` is null" (re-run log line 42). Other outcomes of the same
race: `size` seen 0 → `index = table.length` (716) → every child skipped; an unseen r1 slot (possible in C1/C2) → r1's
increment silently lost; `count()` → `firstChild()` (53-56) can return null and throw too. A map seen with a null
`table` would also throw (inside the iterator, 716-724), but HotSpot orders the table store before the slot stores.

**Checker artefacts.** Not B1.1-B1.3 (two threads, direct writer→reader; no read-back; JAM21 agrees). Not B1.4 in
substance: the failing read is inside `IdentityHashMap`, but that class has no synchronisation the checker could
mis-model; the race is the library publishing a non-thread-safe map through a plain field, and herd7 (JAM21 and Arm)
confirms the outcome independently. No B3 shape: the composite counter, its old map, r1 and r2 are built by the test
instance; the new map is built in the scenario. Identity hash codes are constant under the checker (keys in slots 0
and 2); the outcome does not depend on slot positions. `sc` PASS and classic PASS (agent) show the outcome needs
relaxed memory.

**Contract.** `registry.adoc` line 34 ("The simple registry counter is incremented, along with counters for any other
registries in the composite.") and line 68 (adding registries after meters are created is OK). `Counter.increment()`
documents no exception; an NPE thrown into application code from a counter increment breaks the evident contract.

**Upstream.** Not found (search "AbstractCompositeMeter", "CompositeCounter NullPointerException", "composite children
volatile"). The field has been plain since v1.3.0 (v1.0.0 used a `CopyOnWriteArrayList`); #6846 (2025) only changed its
declared type to `IdentityHashMap`; `main` identical.

**Severity: high.** `increment()`, the core operation, throws (or silently drops increments); transient (only while
the new map's stores are in flight), needs weakly ordered hardware (Arm), not x86.

## F6. `StepValueTest` jmm: a `LongAdder` add is lost inside `Striped64.longAccumulate`

`out/logs/StepValueTest.jmm.log` (agent; `sc`/classic of the same class fail on F2's shape instead): result
`poll(): 9` after adds 3, 3, 3, 4. `T0:44 Alloc Cell#8`, `T0:45` volatile write 3 in `Striped64$Cell.<init>`
(`Striped64.java:126`), `T0:52` CAS `cellsBusy`, `T0:57` plain `Cell[]#7[0] = Cell#8` (`Striped64.java:248`); thread 1
reads the slot (`T1:43` ← `T0:57`), then `Cell#8.value` volatile **0 ← `T0:44`** (`T1:45`, `LongAdder.java:90`), and its
`compareAndSet(0, 4)` succeeds (`T1:50`); coherence `Cell#8.value: T0:44 -> T1:50 -> T0:45 -> T0:99` (log line 1094).
Every racing event is inside `java.util.concurrent.atomic.LongAdder`/`Striped64` (addendum B1.4). This is the catalogued
shape of **L10** ("A CAS reads the default of a volatile field of an object reached through a racy plain read, although
the constructor's volatile write comes before the publication: a `LongAdder` add is lost") together with **L11**
("`LongAdder`: a CAS reads the default 0 of a freshly attached `Cell`"); the same report as `repos/jdk`
`FindingLongAdderLostAddTest` and `repos/hystrix` `LongAdderSeededCellTest`. JAM21 and Arm forbid it
(`repos/jdk/herd/StripedCellLostAdd.java.litmus` Never, `StripedCellPublication-arm.litmus` Never, re-run).
**LINCHECK-FALSE-POSITIVE (model).** Not a Micrometer finding.

## Tool gaps

### New Lincheck defect: the snapshot tracker keeps `IdentityHashMap.NULL_KEY` as a key of its own `IdentityHashMap`

Not in `LINCHECK-OPEN-DEFECTS.md` (no entry mentions `IdentityHashMap`, `NULL_KEY`, `maskNull` or
`SnapshotTracker.kt:118`), nor in any other repository's files of the kit.

**Symptom.** Any checker, at the end of the first invocation that ran instrumented code reading the static
`java.util.IdentityHashMap.NULL_KEY`, fails before any verdict:
```
---- FAILURE: classic(ToolGapIdentityHashMapNullKeyTest)
java.lang.NullPointerException
	at org.jetbrains.lincheck.strategy.managed.SnapshotTracker.restoreValues(SnapshotTracker.kt:118)
	at org.jetbrains.lincheck.strategy.managed.ManagedStrategy.restoreMemorySnapshot$lincheck(ManagedStrategy.kt:219)
	at org.jetbrains.lincheck.strategy.managed.ManagedStrategy.runInvocation(ManagedStrategy.kt:230)
```
(`out/verify-logs/ToolGapIdentityHashMapNullKeyTest.classic.log:10-13`; the same lines under classic, sc and jmm in
`out/logs/toolgap-identityhashmap-nullkey/FindingCompositeAddLostChildTest.{classic,sc,jmm}.log:16-20`, where no key is
null: there the read comes from `unmaskNull` during key/entry iteration.) Note the NPE has no message: it is Kotlin's
`Intrinsics.checkNotNull`.

**Root cause** (lincheck-src 64b0c39d, `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/`):
1. JDK: `NULL_KEY` is a plain `Object` that `IdentityHashMap` stores in place of a `null` key: `maskNull` returns it
   for `null` (`IdentityHashMap.java:199-201`, reads the field only when the key is null), `unmaskNull` maps it back to
   `null` (206-208, reads the field on every call: key iteration, `Entry.getKey`, `forEach`, `putAll`, the copy
   constructor).
2. An instrumented read of that static field goes `ManagedStrategy.beforeReadField` (`ManagedStrategy.kt:1266-1277`) →
   `updateSnapshotOnFieldAccess` (1580-1582) → `SnapshotTracker.trackField(null, …)` (`SnapshotTracker.kt:58-65`) →
   `trackFieldImpl` (67-80) → `trackSingleField` (127-154): for a static field the class's node list is
   `trackedObjects.getOrPut(clazz)` (135); the value, the `NULL_KEY` object, is trackable (`isTrackableObject`,
   255-262), so `trackedObjects.putIfAbsent(childNode.initialValue, mutableListOf())` (150).
3. `trackedObjects` is itself a `java.util.IdentityHashMap<Any, MutableList<MemoryNode>>` (37). Putting `NULL_KEY` into
   it is indistinguishable from putting `null`.
4. `restoreValues()` (116-119) runs at the end of every invocation (`ManagedStrategy.kt:225-231`) and does
   `trackedObjects.keys.forEach { restoreValues(it, visitedObjects) }`; the key iterator unmasks the sentinel to `null`.
   The compiled method (`lincheck-3.8-SNAPSHOT.jar`, read with `scratch/dis.py`) has, at line 118, `Iterator.next()`
   followed by `Intrinsics.checkNotNull(Object)` (pc 60) before calling the private `restoreValues(Object, Set)`: the
   bare `NullPointerException`.
The same insertion can happen through `trackSingleArrayCell` (178) and the eager traversal of `java.util.*` values
(184-211) when a tracked JDK structure holds `NULL_KEY`.

**Shortest reproduction** (`tests/ToolGapIdentityHashMapNullKeyTest.kt`, no Micrometer code): a test-instance
`IdentityHashMap<Any?, Int>` and two operations, `map.put(null, v)` ‖ `map.get(null)`;
`bin/hunt-run repos/micrometer ToolGapIdentityHashMapNullKeyTest classic` → FAIL with the NPE above (3 s). `put(k, v)`
with a non-null key alone would not trigger it (no read of `NULL_KEY`); any iteration over an `IdentityHashMap`'s keys
or entries does (the composite logs). Effect: crash, all checkers; every test of code that uses
`Collections.newSetFromMap(new IdentityHashMap<>())`, copies or iterates an `IdentityHashMap`, or uses a null key.

**Workaround** (`tests/Support.kt` `ignoreIdentityHashMapNullKey()`): run `IdentityHashMap.maskNull`/`unmaskNull` as
ignored sections. Sound: both only compare their argument with the static final sentinel and touch no shared mutable
memory. **What a fix needs:** keep tracked objects in a map that cannot confuse a user object with its own sentinel
(e.g. wrap keys in an identity wrapper, or skip `IdentityHashMap.NULL_KEY` explicitly); a regression test with a null
key in an `IdentityHashMap` and one that iterates its keys.

### Other tool gaps of the agent (catalogued defects)

- **Replay error in `MeterRegistry.getMeters`** (`out/logs/FindingCompositeAddLostChildTest.{sc,jmm}.log:16`,
  `FindingCompositeChildrenPublicationTest.jmm.log:18`): `Expected to replay event with label [1, 1364]
  Alloc(UnmodifiableRandomAccessList@109) but got Write(ArrayList@108::a, 106)`, then `Check failed.` and "Wow! You've
  caught a bug in Lincheck". The replay meets an extra event, the store of `Arrays$ArrayList.a` in its constructor
  (`Arrays.asList`, `MeterRegistry.java:420`), that the recorded execution did not have. This is the
  lazy-instrumentation case filed under **L20** (guava `FuturesLitmusTest`: "The replay meets an allocation of
  `Arrays$ArrayList` … that the recorded execution did not have"; cause a hypothesis there). It happens during
  exploration, so it is not **L29** (the same kind of divergence in the trace-collecting replay), and it is not
  **L15** (an external object renumbered: the same event with a different value).
- **`NullPointerException` in `ExecutionImpl.add` at thread start, then "The execution has hung"**
  (`out/logs/FindingCompositeChildrenPublicationTest.sc.log:18-40`): `threadMap[event.threadId]!!`
  (`eventstructure/Execution.kt:196-200`) finds no entry for the thread when `EventStructureStrategy.onThreadStart`
  adds its start event. Closest catalogued: **L25**'s ktor sub-case ("an NPE in `EventStructureStrategy.onThreadStart`
  and a hang"); that case's trigger (a named `Thread` subclass) is absent here, so the cause is not determined.
- **Classic false livelock on the `registriesLock` spin** (`out/logs/run2-nullkey-workaround/
  FindingCompositeAddLostChildTest.classic.log:18-22`): the holder's 32-iteration `IdentityHashMap` scans are
  preempted ("active lock detected") and the waiting spin (`CompositeMeterRegistry.java:195-206`) hits the default
  loop bound: **L32**. `longFiniteLoops()` (`loopBound = 500`) is the documented remedy and changes no semantics.
- **Classic TIMEOUT** of `FindingCompositeChildrenPublicationTest` with the raised loop bounds: exploration cost of the
  full `CompositeMeterRegistry.add` path, no defect.
- **L10/L11** `LongAdder` (F6).

## Explanations and stories

All five corrected in place and checked (`--check-story`: 0 problems each). F1: re-run noted; added how the ring
repairs itself. F2: added the "wrong, not late" paragraph (lines 62-66, 73-76, 85). F3: added why step meters lose
nothing (`StepLong.java:33`), the permanence, the count/bucket misalignment and the upstream users. F4: added the
permanence test and why nothing re-links (`adds`, lines 224-226). F5: replaced the barrier paragraph with the per-tier
analysis and the new litmus results. Every line number was re-read in `sources/` (JDK lines in the jdk17u copy).
