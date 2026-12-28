# HdrHistogram/HdrHistogram — org.hdrhistogram:HdrHistogram:2.2.2

Scout pass: 12 `hunt-*` calls (1 fetch, 3 compiles, 8 `hunt-run-class`), JDK 17.
Every entry under "Findings" is a *candidate* for the lead to re-verify; each one says what is verified and what is not.

## Scope
Four structures, chosen for accesses that are not volatile on both sides or for hand-rolled lock-free protocols:

- `org.HdrHistogram.packedarray.ConcurrentPackedLongArray` — a lock-free packed trie over an `AtomicLongArray`
  (`AbstractPackedArrayContext`), whose storage is replaced under a `WriterReaderPhaser`;
  the reference to the storage, `AbstractPackedLongArray.arrayContext`, is a **plain** field,
  and new leaves are zeroed with `lazySet`.
  It is the storage of `PackedConcurrentHistogram` (`Recorder(digits, true)`, `DoubleRecorder(digits, true)`)
  and of `PackedArrayRecorder`.
- `org.HdrHistogram.ConcurrentHistogram` — two `AtomicLongArray`s swapped under a phaser for auto-resize and
  value shifts, with plain fields (`countsArrayLength`, `highestTrackableValue`, the arrays' `normalizingIndexOffset`)
  and `lazySet` on the inactive array.
- `org.HdrHistogram.Recorder` — volatile active histogram plus phaser (the brief's main suggestion).
- `org.HdrHistogram.WriterReaderPhaser` — `flipPhase` initialises the next end epoch with `lazySet`;
  tested with the double-buffer pattern of its Javadoc over plain counters.

Threading contracts used by the tests:
`ConcurrentPackedLongArray`: "`add()` and `increment()` are the *only* safe concurrent operations … all other
operations, including `get()`, `set()` and `clear()` may produce "surprising" results if used on an array that is not
at rest" — `get` is called only after the threads have finished.
`ConcurrentHistogram`: "concurrent recording, auto-sizing, and value shifting are the only thread-safe behaviors" —
only `recordValue` and `shiftValuesLeft` run in parallel, all queries run afterwards.
`Recorder`: "supports concurrent `recordValue` or `recordValueWithExpectedInterval` calls";
`getIntervalHistogram` is `synchronized`.
`WriterReaderPhaser`: the eight assumptions of its Javadoc (writers inside critical sections, readers swap under
`readerLock()` and before `flipPhase()`).

Left out:
`SingleWriterRecorder` (test written and compiled, not run — the call budget was spent);
`ConcurrentDoubleHistogram`, `DoubleRecorder`, `PackedConcurrentHistogram`, `PackedArrayRecorder`
(built from the structures above; the double variants also need the auto-resize path that the experimental checker
cannot run, see tool gaps);
`AtomicHistogram` (atomics only, exercised inside `Recorder`);
`Histogram`, `IntCountsHistogram`, `ShortCountsHistogram`, `PackedHistogram`, `DoubleHistogram`
(not thread-safe by contract); `SynchronizedHistogram` (plain `synchronized`);
queries, copies and iterators running concurrently with recording (documented as unsupported).

## Results
Custom scenarios only (`iterations(0)`), two threads; invocation caps are in the test files (2 000 to 10 000).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingPackedArrayExpandLivelockTest | org.HdrHistogram.packedarray.ConcurrentPackedLongArray | increment ‖ increment (one adds a leaf); get afterwards | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingPackedArrayContextPublicationTest | org.HdrHistogram.packedarray.ConcurrentPackedLongArray | increment ‖ increment (one replaces the storage); get afterwards | not run | PASS | FAIL | F2; the printed execution is JMM-SPEC-ONLY (JAM21: Never) |
| FindingPackedArrayLastLeafLostAddTest | org.HdrHistogram.packedarray.ConcurrentPackedLongArray | add ‖ increment (one replaces the storage); get afterwards | PASS | TIMEOUT (300 s) | FAIL | BUG-JMM-WEAK (F2) |
| FindingShiftLosesRecordTest | org.HdrHistogram.ConcurrentHistogram | recordValue ‖ shiftValuesLeft; counts afterwards | FAIL | FAIL | FAIL | BUG-SC (F3) |
| FindingShiftStaleMaxTest | org.HdrHistogram.ConcurrentHistogram | recordValue ‖ shiftValuesLeft; counts afterwards | FAIL | FAIL | FAIL | BUG-SC (F4) |
| FindingAutoResizeStaleHighestTrackableTest | org.HdrHistogram.ConcurrentHistogram | recordValue ‖ recordValue (both auto-resize); getHighestTrackableValue, encode + decode afterwards | FAIL | FAIL | FAIL | BUG-SC (F5) from `classic`; `sc`/`jmm` failures are TOOL-GAP |
| RecorderTest | org.HdrHistogram.Recorder | recordValue ‖ getIntervalHistogram; recordValue ‖ recordValue | PASS | TIMEOUT (240 s) | TIMEOUT (240 s) | NO-FINDING (classic only) |
| WriterReaderPhaserTest | org.HdrHistogram.WriterReaderPhaser | writer critical sections ‖ swap + flipPhase over plain counters | not run | not run | PASS | NO-FINDING |
| SingleWriterRecorderTest | org.HdrHistogram.SingleWriterRecorder | recordValue ‖ getIntervalHistogram | not run | not run | not run | not run |

## Findings

### F1. `ConcurrentPackedLongArray.increment` never returns when two threads consolidate the same tree node — BUG-SC
- Test: `tests/FindingPackedArrayExpandLivelockTest.kt`,
  logs: `out/logs/FindingPackedArrayExpandLivelockTest.{classic,sc,jmm}.log`.
- Scenario and observed results (identical under all three checkers, "The execution has hung"):

  | Thread 1 | Thread 2 |
  |---|---|
  | increment(0): void | |
  | increment(0): void | increment(8): \<hung\> |

- Explanation.
  Index 8 needs a new leaf under the tree node that the walk for index 0 passes.
  `expandEntry` publishes a larger copy of the node (`casAtShortIndex`, `AbstractPackedArrayContext.java:527`)
  and then consolidates it (`:534`); a walker that finds a node with a previous version consolidates it as well
  (`:640`–`:641`), which the class comment allows explicitly (`:132`–`:135`:
  "Consolidation … of a given entry can occur concurrently by an an expanding thread and by multiple walking threads").
  The copy loop of `consolidateEntry` is

  ```java
  457:  boolean success = true;
  458:  do {
  459:      short indexAtSlot = getIndexAtEntrySlot(previousVersionIndex, sourceSlot);
  460:      if (indexAtSlot != 0) {
  463:          casIndexAtEntrySlotIfNonZeroAndLessThan(entryIndex, targetSlot, indexAtSlot);
  467:          success = casIndexAtEntrySlot(previousVersionIndex, sourceSlot, indexAtSlot, (short) 0);
  468:      }
  469:  }
  470:  while (!success);
  ```

  Both threads read the same non-zero slot (`:459`); one zeroes it (`:467` succeeds); the CAS of the other fails,
  so `success` is `false`; from then on `:459` reads 0, the `if` is skipped, `success` is never assigned again and the
  loop cannot end — a zeroed slot stays zero (`:93`–`:95`: "Once an entrySlotsIndexes[] slot is observed to contain a
  zero, it cannot change to a non-zero value").
  In the `classic` trace the thread of `increment(8)` reads `getIndexAtEntrySlot(20, 0): 4`, the other thread runs its
  whole `increment(0)` (which consolidates node 28 itself), then `casIndexAtEntrySlot(20, 0, 4, 0): false` and
  "loop(51 iterations) at AbstractPackedArrayContext.consolidateEntry(AbstractPackedArrayContext.java:459)".
  All accesses are volatile (`AtomicLongArray.get`/`compareAndSet`, `ConcurrentPackedArrayContext.java:64`, `:69`):
  this is a plain interleaving bug.
- Contract (`ConcurrentPackedLongArray` Javadoc): "supports concurrent accumulation, with the `add()` and
  `increment()` methods providing lossless atomic accumulation in the presence of multiple writers" and
  "a given thread will incur a total of no more than a capped fixed number (e.g. 74 in a current implementation) of
  non-wait-free add or increment operations during the lifetime of an array".
- Hardware: no relaxed memory involved. Not run with real threads (no jcstress in scout mode).
- Upstream: `master` is identical to 2.2.2 for this file (`out/upstream/`, fetched 2026-11-18);
  no issue or pull request found for "consolidateEntry", "livelock", "infinite loop", "hang", "stuck", "packed".
- Verified: three checkers, source explanation, contract.
  Not verified: a reproduction with real threads; the reach through `PackedConcurrentHistogram.recordValue`
  (`Recorder(digits, true)`), which calls `increment` inside two more writer critical sections — from reading,
  the spinning thread would also block every later `flipPhase`, i.e. `getIntervalHistogram()`.
- Confidence: high.

### F2. A concurrent `add` into a freshly published array context can be lost — BUG-JMM-WEAK
- Tests: `tests/FindingPackedArrayLastLeafLostAddTest.kt` (the execution JAM21 allows) and
  `tests/FindingPackedArrayContextPublicationTest.kt` (first version);
  logs: `out/logs/FindingPackedArrayLastLeafLostAddTest.{jmm,sc,classic}.log`,
  `out/logs/FindingPackedArrayContextPublicationTest.{jmm,sc}.log`; litmus tests in `herd/`.
- Scenario and observed results (`jmm`; run sequentially `get(0)` is 513, see the `HDR_PROBE` "last-leaf scenario"
  line of the logs; `classic` found no other result):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(0, 257): void | |
  | add(128, 1): void | |
  | add(0, 256): void | increment(136): void |
  | get(0): 257 | |

  First version: `increment(0) ‖ increment(136)` after the same two initial adds, `get(0): 257` instead of 258,
  `get(136): 1`.
- Explanation.
  `increment(136)` finds the storage full and replaces it in `ConcurrentPackedLongArray.resizeStorageArray`:
  it builds a new context, stores it with a **plain** write (`setArrayContext`, `ConcurrentPackedLongArray.java:53` →
  `AbstractPackedLongArray.java:31`; the field at `:22` is not volatile), calls `wrp.flipPhase()` (`:55`) and then
  re-adds the old values (`:67`–`:69`).
  A writer reads the field with a **plain** read inside its critical section (`AbstractPackedLongArray.java:166` →
  `:27`).
  The phaser only makes the flip wait for a writer that entered before it; it does not order what the resizer did
  *before* the plain store ahead of that writer.
  While building the new context the resizer zeroes each new leaf twice with `lazySet`, a release write
  (`AbstractPackedArrayContext.java:428` and `:765` → `ConcurrentPackedArrayContext.java:74`).
  Execution graph of the last-leaf test: the victim reads `arrayContext` from the resizer's write
  (`T0:1258`, `rf: T1:746`, no happens-before edge), walks the new tree with volatile reads up to the slot that points
  to the leaf (`T0:1288`, `rf: T1:716`, the CAS of `:764`), and adds with a volatile CAS that reads the first zero
  (`T0:1304`, `rf: T1:707`); the resizer's second `lazySet(leaf, 0)` (`T1:719`, `:765`) is ordered after the victim's
  write, and only volatile reads of the old context (`T1:722`–`T1:743`, `:699`) lie between it and the plain store
  `T1:746`.
  Coherence of the leaf: `T1:707 -> T0:1305 -> T1:719 -> T1:2165`; the add of 256 is overwritten by the zero.
  Under SC the victim can read the new reference only after `T1:746`, hence after `T1:719`.
- The two versions differ in which leaf the victim hits.
  In the first version it is a leaf after whose second `lazySet` (`T1:428`) the resizer still performs CASes before
  the plain store; JAM21 and the Arm model forbid that execution, so the first log shows the same race in a
  JMM-SPEC-ONLY shape. In the second version it is the leaf the resizer initialises last.

  | Litmus (`herd/`) | Model | Result |
  |---|---|---|
  | PackedCtxLostAddLastLeaf.java | JAM21 | Sometimes |
  | PackedCtxLostAdd.java (CAS between the `lazySet` and the plain store) | JAM21 | Never |
  | PackedCtxLostAddVolatileCtx.java (reference volatile) | JAM21 | Never |
  | PackedCtxFieldDefault.java (reader sees a default field of the new context) | JAM21 | Sometimes |
  | PackedCtxLostAddLastLeaf-lse, -llsc, -lse-flip | AArch64 | Sometimes |
  | PackedCtxLostAdd-casal | AArch64 | Never |
  | PackedCtxFieldDefault-casal / -nocas (control, not the library's code) | AArch64 | Never / Sometimes |

- Contract: `ConcurrentPackedLongArray` Javadoc, "lossless atomic accumulation in the presence of multiple writers".
  The usage example in the `WriterReaderPhaser` Javadoc declares the swapped reference volatile
  (`volatile Histogram activeHistogram;`, `WriterReaderPhaser.java:91`), as `Recorder.java:48` does.
- Hardware: impossible on x86 (TSO keeps the `lazySet` store ahead of the later reference store).
  The Arm model allows it for the last leaf (`DMB ISH; STR` … `LDAR` … `STR`), but the resizer reaches the next
  `DMB ISH` a few instructions after the reference store, so the window is tiny. Not run on hardware.
- Upstream: `master` identical for `AbstractPackedLongArray.java` and `ConcurrentPackedLongArray.java`;
  nothing related found for "arrayContext", "ConcurrentPackedLongArray", "volatile".
- Verified: `jmm` FAIL in both scenarios; `sc` PASS for the first, `classic` PASS for the second;
  source explanation; JAM21 and AArch64 verdicts on the distilled patterns.
  Not verified: `sc` for the second scenario (TIMEOUT, no failure printed before it);
  the default-field outcome of `PackedCtxFieldDefault` was not produced by the checker.
- Confidence: high that the JMM (JAM21) allows the lost add; low that it can be observed in practice.

### F3. `ConcurrentHistogram.recordValue` concurrent with `shiftValuesLeft` loses the recorded value — BUG-SC
- Test: `tests/FindingShiftLosesRecordTest.kt`, logs: `out/logs/FindingShiftLosesRecordTest.{classic,sc,jmm}.log`.
- Scenario and observed results (identical under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | record(1): void | |
  | record(1): void | |
  | record(0): void | shiftLeft(1): void |
  | counts(): n=3 c0=0 c1=0 c2=2 c4=0 c8=0 max=3 | |

  Both sequential orders give `n=3 c0=1 c1=0 c2=2 c4=0 c8=0 max=3` (probe lines of every log):
  the total count is 3, but the 0 is in no bucket.
- Explanation. The writer reads the volatile field `activeCounts` three times inside one critical section:

  ```java
  117:  activeCounts.atomicIncrement(
  118:          normalizeIndex(index, activeCounts.getNormalizingIndexOffset(), activeCounts.length()));
  ```

  The shift prepares the inactive array with the new offset, swaps the arrays (`ConcurrentHistogram.java:228`) and
  only then waits for writers (`flipPhase`, `:231`).
  `classic` trace: `record(0)` reads the receiver (old array, offset 0), the shift swaps and spins in `flipPhase`,
  `record(0)` reads the offset of the *new* array (1), computes `normalizeIndex(0, 1, 5): 4` and increments slot 4 of
  the *old* array; after the flip the shift re-offsets the old array and restores its zero count with
  `inactiveCounts.lazySet(zeroIndex, inactiveZeroValueCount)` (`:274`), which is slot 4 and the value saved at `:261`.
  `sc` graph: `AtomicLongArrayWithNormalizingOffset#5[4]: T-1:0 -> T0:167 -> T1:240`.
  All accesses involved are volatile or under the phaser: a plain interleaving bug.
  `addToCountAtIndex` (`:128`–`:129`) and the double path `recordConvertedDoubleValue` (`:168`–`:171`, four reads,
  the first one for the conversion ratio) have the same shape.
- Contract (class Javadoc): "A ConcurrentHistogram guarantees lossless recording of values into the histogram even
  when the histogram is updated by multiple threads, and supports auto-resize and shift operations that may result
  from or occur concurrently with other recording operations."
- Hardware: no relaxed memory involved; not run with real threads.
- Upstream: `master` identical. Issue #117 (open since 2017, "ArrayIndexOutOfBoundsException when running getMean on
  ConcurrentDoubleHistogram") reports the symptom a lost count produces: in 2.1.9 `AbstractHistogramIterator.next`
  line 103 throws when the total count exceeds the sum of the counts (`out/upstream/AbstractHistogramIterator-2.1.9.java`;
  2.2.2 throws `NoSuchElementException` at `:107`). The maintainer fixed one race there and wrote
  "There was probably more than one race … I now have to hunt for what's left".
- Verified: three checkers, source explanation, contract.
  Not verified: the double API (`ConcurrentDoubleHistogram`, where shifts are triggered by `recordValue` itself),
  the link to #117, and the consequence for `getMean()` — all three from reading only.
- Confidence: high for the integer API as tested.

### F4. `recordValue` concurrent with `shiftValuesLeft` leaves a maximum below a recorded value — BUG-SC
- Test: `tests/FindingShiftStaleMaxTest.kt`, logs: `out/logs/FindingShiftStaleMaxTest.{classic,sc,jmm}.log`.
- Scenario and observed results (identical under all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | record(1): void | |
  | record(4): void | shiftLeft(1): void |
  | counts(): n=2 c0=0 c1=0 c2=1 c4=0 c8=1 max=7 | |

  Sequentially: record then shift gives `c8=1 max=15`, shift then record gives `c4=1 max=7` (probe lines).
  Here the 4 was shifted to 8 and the maximum says 7.
- Explanation. `recordSingleValue` counts inside the phaser's critical section (`AbstractHistogram.java:561`) and
  updates the maximum afterwards, outside it (`:565`).
  `shiftValuesLeft` resets the maximum first (`maxValueUpdater.getAndSet(this, 0)`, `:887`), shifts (`:893`) and then
  re-applies the shifted old maximum (`:896`).
  A record whose count lands before the swap and whose `updateMinAndMax(4)` runs after `:887` stores the unshifted 4,
  which is larger than the re-applied 2. `sc` graph: `maxValue: T-1:0 -> T0:55 -> T1:103 -> T0:139`.
- Contract: `getMaxValue()`, "Get the highest recorded value level in the histogram", together with the class
  Javadoc quoted in F3.
- Hardware: no relaxed memory involved; not run with real threads. Upstream: `master` identical; not found.
- Verified: three checkers, source explanation.
  Not verified (from reading): `encodeIntoByteBuffer` and `add`/`copy` stop at the index of the maximum
  (`:1981`, `:2228`, `:757`–`:767`) and would drop the count above it; in the double path the maximum is updated
  inside the critical section, but the reset at `:887` still precedes the flip.
- Confidence: high.

### F5. Two auto-resizing `recordValue` calls leave `highestTrackableValue` too low; the encoded histogram cannot be decoded — BUG-SC
- Test: `tests/FindingAutoResizeStaleHighestTrackableTest.kt`,
  log: `out/logs/FindingAutoResizeStaleHighestTrackableTest.classic.log`
  (the `sc` and `jmm` logs show a tool gap, see below).
- Scenario and observed results (`classic`):

  | Thread 1 | Thread 2 |
  |---|---|
  | record(4): void | record(8): void |
  | highestTrackable(): 7 | |
  | counts(): n=2 c0=0 c1=0 c2=0 c4=1 c8=1 max=15 | |
  | roundTrip(): ArrayIndexOutOfBoundsException | |

  Sequentially, in either order: `highestTrackable()` is 15 and `roundTrip()` is `decoded n=2 max=15` (probe lines).
- Explanation. `ConcurrentHistogram.resize` works under the phaser's reader lock, but its caller continues outside it:

  ```java
  573:  resize(value);
  575:  addToCountAtIndex(countsIndex, count);
  576:  this.highestTrackableValue = highestEquivalentValue(valueFromIndex(countsArrayLength - 1));
  ```

  `classic` trace: thread 1 reads `countsArrayLength ➜ 4` (plain read, `:576`), thread 2 runs its whole
  `record(8)` (length 5, `highestTrackableValue = 15`), thread 1 writes `highestTrackableValue = 7` (plain write).
  `encodeIntoByteBuffer` writes that value into the header (`:1992`), `decodeFromByteBuffer` sizes the new histogram
  from it (`:2128`) and `fillCountsArrayFromSourceBuffer` then stores a count beyond its array (`:2221`).
- Contract: "Construct an auto-resizing ConcurrentHistogram with a lowest discernible value of 1 and an
  auto-adjusting highestTrackableValue" (`ConcurrentHistogram.java:490`), and the class Javadoc quoted in F3.
- Hardware: no relaxed memory involved; not run with real threads.
- Upstream: `master` identical. Issue #46 (2014, concurrent resizes) was closed by commit 1e02ce9
  ("Cleans up resize (updates highestTrackableValue) and tests"), which made `establishSize` update the field
  under the lock (`:380`); the maintainer wrote there that "highestTrackableValue was not being updated (which could
  also have presented a separate problem for encoding)". The unlocked update at `:576` was not found in the tracker.
- Verified: `classic` only, source explanation, sequential expectation.
  Not verified: `sc` and `jmm` cannot run this path.
- Confidence: high.

### F6. Sequential: after a shift, `recordValue` of a value just above the range is counted as 0 — BUG-SC (not a concurrency bug)
- Test: no Lincheck test (the default specification is the class itself);
  plain-JVM probes in `tests/HdrSupport.kt`, printed as `HDR_PROBE` lines at the top of every log:

  ```
  Histogram(1,15,0): record(1), recordValue(16): ArrayIndexOutOfBoundsException; n=1 c0=0 max=1 highestTrackableValue=15
  Histogram(1,15,0): record(1), shiftValuesLeft(1), recordValue(16): no exception; n=2 c0=1 max=31 highestTrackableValue=15
  ConcurrentHistogram(1,15,0): record(1), shiftValuesLeft(1), recordValue(16): no exception; n=2 c0=1 max=31 highestTrackableValue=15
  Histogram(1,15,0): record(1), shiftValuesLeft(1), recordValue(32): ArrayIndexOutOfBoundsException; n=1 c0=0 max=3 highestTrackableValue=15
  auto-resizing Histogram(0): record(1), shiftValuesLeft(1), recordValue(4): no exception; n=2 c0=1 max=7 highestTrackableValue=2
  ```

- Explanation. With a non-zero normalizing offset `normalizeIndex` accepts an index equal to the array length
  (`AbstractHistogram.java:2449`: `if ((index > arrayLength) || (index < 0))`) and wraps it to the slot of value 0;
  recording relies on an exception to reject a value or to auto-resize (`:560`–`:564`).
- Contract: `recordValue`, "@throws ArrayIndexOutOfBoundsException (may throw) if value is exceeds
  highestTrackableValue"; "a Histogram will auto-resize its dynamic range to include recorded values".
- Upstream: `master` identical; nothing related found for "normalizeIndex" or "shiftValuesLeft".
- Verified: the five probe lines. Outside the hunt's scope; listed because it was run.
- Confidence: high.

## Tool gaps and limitations met
- **Out-of-bounds index on an `AtomicLongArray`** (new): the experimental checker reads the element by reflection
  and stops with "Wow! You've caught a bug in Lincheck" — `InvocationTargetException` at
  `ArrayElementMemoryLocation.read(MemoryLocation.kt:303)`, "Index 3 out of bounds for length 3" — on the
  single-threaded `incrementAndGet(3)` that `ConcurrentHistogram` uses to trigger auto-resize
  (`out/logs/FindingAutoResizeStaleHighestTrackableTest.{sc,jmm}.log`). `classic` runs the path.
  The auto-resize of `ConcurrentHistogram`, and of every recorder built on it, cannot be checked under `sc`/`jmm`.
- **Model weaker than JAM21** (model note): `jmm` printed an execution for
  `FindingPackedArrayContextPublicationTest` in which a volatile CAS is ordered between two release writes of
  another thread, although that thread performs volatile CASes between the second release write and the plain store
  the first thread read; JAM21 and the Arm model say Never (`herd/PackedCtxLostAdd.java.litmus`, `-casal.litmus`).
- **Speed**: `RecorderTest` did not finish under `sc` or `jmm` in 240 s (`classic`: 49 s);
  the reader's wait in `Recorder` is `flipPhase(500000L)`, a real `TimeUnit.sleep` per loop iteration —
  probable cause, not verified.
  `sc` of `FindingPackedArrayLastLeafLostAddTest` (cap 3 000, executions of about 4 800 events) did not finish in
  300 s (`classic`: 18 s); `sc` of the sibling test (cap 2 000) passed in 39 s.
- A PASS log carries no exploration statistics, so `WriterReaderPhaserTest` (`jmm` PASS, cap 10 000) may or may not
  be exhaustive.
- `[WARN] Failed to get object field offset for field arg$1` / `arg$2` in `sc`/`jmm` logs; no effect seen.
- One `hunt-run-class` call (`RecorderTest`) outlived the 600 s limit of the shell tool and was continued in the
  background by the harness; nothing else was started until it had finished.

## Notes
- No test was changed after it had been run. `HdrSupport.kt` gained one probe line (last-leaf scenario) after the
  first two runs, so their logs have one `HDR_PROBE` line fewer.
- The probes also confirm the scenarios' premises: `physicalLength 16 -> 16 -> 32` (the storage is replaced by
  `increment(136)`, not earlier) and `16 -> 16` for the expand scenario.
- `FindingPackedArrayContextPublicationTest` and `FindingPackedArrayLastLeafLostAddTest` are built so that the
  victim never walks through a node the other thread expands; otherwise F1 would make them hang under `sc`.
- `FindingShiftLosesRecordTest` records two values 1 first, so that the shift cannot take its shortcut; see below.
- `WriterReaderPhaserTest` uses one writer thread because its buffers are plain counters.
- `out/upstream/` holds the `master` copies of the seven compared files and two files of tag `HdrHistogram-2.1.9`.
- Seen while reading, not tested, not counted as findings:
  - `AbstractHistogram.shiftValuesLeft` returns without shifting when `getTotalCount() == getCountAtIndex(0)`
    (`:874`); the two reads are not atomic with a concurrent `recordValue(0)`, which increments the count before the
    total. `DoubleHistogram.shiftCoveredRangeToTheRight`/`…Left` make the same comparison (`:485`, `:545`).
  - `ConcurrentHistogram.setAutoResize(boolean)` ignores its argument (`:431`: `this.autoResize = true;`).
