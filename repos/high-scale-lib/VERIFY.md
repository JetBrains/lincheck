# Verification — stephenc/high-scale-lib (com.github.stephenc.high-scale-lib:high-scale-lib:1.1.4, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `Counter.get()` caches a sum that misses a concurrent add (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | Source `ConcurrentAutoTable.java:150-158, 199-208`; contract `:55-57`; a new verifier test without the post part fails under `classic` with the adder's own `get()` = 0; agent's test re-run under `classic` (FAIL) |
| F2 `NonBlockingHashMap.get` sees the 2nd of two puts and misses the 1st (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, high) | Source `NonBlockingHashMap.java:500-545, 553-690`; `ConcurrentMap` contract (class implements it, line 76); `jmm` FAIL / `sc` PASS re-run; HotSpot C2/C1/interpreter code read in openjdk/jdk17u; agent's litmus re-run, C1 file corrected, 4 litmus files added |
| F3 `NonBlockingHashMapLong.putIfAbsent(0, v)` from two threads: both `null` (BUG-SC, known) | **REAL-BUG** (BUG-SC, high) | Source `NonBlockingHashMapLong.java:304-314`; contract `:273-279`; `classic` re-run FAIL; upstream #5 thread and JCTools#434 / 8b7fb37 read |
| F4 `NonBlockingSetInt`: an element removed during a resize comes back (BUG-SC, known in JCTools) | **REAL-BUG** (BUG-SC, critical) | Source `NonBlockingSetInt.java:352-403, 481-580` of this copy; `classic` re-run FAIL, its trace checked line by line; JCTools#445 read |
| S1 NBHM `putIfAbsent(2,2)` = 2, then `get(2)` = `null` (JMM-SPEC-ONLY) | **SPEC-ONLY** | jmm graph: two plain reads of slot 65 going backwards (`T1:20` → `T1:44`); herd re-run: JAM21 Sometimes, Arm Never |
| S2 NBSI `remove(1)` reads the promoted vector's word as 0 (JMM-SPEC-ONLY) | **SPEC-ONLY** | jmm graph: `_nbsi` (plain) = new vector, then its word 0 = default; address dependency; herd re-run: JAM21 Sometimes, Arm Never |
| L1 NBHML: a thread reads back its own older CAS value (LINCHECK-FALSE-POSITIVE) | **LINCHECK-FALSE-POSITIVE** (model, L10) | jmm graph `T0:82`, `T1:47`, `T0:135`, `T0:171`; herd re-run: JAM21 Never, Arm Never |
| L2 NBSI: `add(63)` throws NPE (LINCHECK-FALSE-POSITIVE) | **LINCHECK-FALSE-POSITIVE** (model, L10) | jmm graph `T1:16` (`_new` = new vector) → `T1:32` (`getAndAdd`) → `T1:89` (`_new` = `null`); herd re-run plus two JAM21 controls |

## F1. `Counter.get()` can cache a sum that misses a concurrent `add`, also for the adding thread

**Source.** `CAT.sum` (`ConcurrentAutoTable.java:199-208`) returns the volatile `_sum_cache` (line 200) unless it is
`Long.MIN_VALUE`; otherwise it reads the stripes `t[i]` (plain, lines 204-205) and stores the sum (volatile, line 206).
`add_if_mask` CASes one stripe (lines 154-155) and clears the cache only if it holds a sum (lines 156-157).
A `get` that reads the stripes before the `add`'s CAS and stores its sum after the `add`'s check at line 156 leaves a
cached sum without the add; only the next `add` (or `set`) clears it.
The agent's explanation is right.

**Contract.** `ConcurrentAutoTable.java:55-57`, Javadoc of `get`: "Since other threads are updating furiously the
value is only approximate, but it includes all counts made by the current thread."
(the same words in a comment at `Counter.java:27-29`; `NonBlockingSetInt.java:126-128`: "Updates due to the calling
thread are immediately visible to calling thread.").
The brief asked whether the failure breaks only the "approximate" half. It breaks the second half:

- The agent's `FindingCounterStaleSumTest.classic` (its log and my re-run) fails with `get(): 0 | add(), get(): 1`
  and a final `get(): 0`. There thread 2's own `get` is right. Only the post-part `get`, which runs after both threads
  stopped, is stale. That breaks no explicit sentence (a quiescent counter is still "approximate" by the letter).
  `RESULT.md` wrongly shows `get(): 0` for thread 2 in its *classic* table; that outcome is in the `sc`/`jmm` logs.
- My `tests/VerifyCounterOwnAddTest.kt` uses the same scenario without the post part, so the only failing result is
  thread 2's own `get()`. Under `classic` it FAILS with `get(): 0 | add(): void, get(): 0`
  (`out/verify-logs/VerifyCounterOwnAddTest.classic.log`). Interleaving: T1 reads `_sum_cache` = MIN and all four
  stripes = 0 (lines 200, 204-205). T2's `add` CASes stripe 0 from 0 to 1 (line 155), reads `_sum_cache` = MIN
  (line 156) and returns. T1 stores 0 (line 206). T2's `get` reads `_sum_cache` = 0 and returns 0 (lines 200-201).
  This misses "all counts made by the current thread".

**Checker artefacts.** None. All accesses are volatile or CAS, except the stripe reads, which see the initial values.
`System.identityHashCode` is constant under the checker, so both threads use stripe 0. The race does not depend on it,
because the reader sums every stripe.

**Upstream.** Not found. stephenc/high-scale-lib has 11 issues, none about this, and no commit since 2013-01-29.
JCTools' `ConcurrentAutoTable` (master) has no `_sum_cache`, only `_fuzzy_sum_cache`, so its copy lacks the defect.

**Severity.** Medium: the counter, and the `size()` of `NonBlockingSetInt` (same class, line 478; shown by the agent's
`FindingNbsiSizeStaleTest.sc.log`), stays wrong until the next update. No count is lost from the stripes.

## F2. `NonBlockingHashMap.get` can see the second of two `put`s of one thread and miss the first

**Source.** Writer: `putIfMatch` claims the key slot with `CAS_key` (line 576, `Unsafe.compareAndSwapObject`,
helpers lines 175-180) and sets the value with `CAS_val` (line 671). Between them come `chm._slots.add(1)` (a counter
CAS) and the plain store `hashes[idx] = fullhash` (line 578). The writer reads `_newkvs` only after a failed key claim
(line 603). Reader: `get_impl` loads the key and value slots plainly (lines 512-513, helpers 173-174) and only then
reads the volatile `chm._newkvs` (line 525), which no `put` writes. On a key hit it returns `V` (lines 528-531).
The agent's jmm graph matches the source: `get(2)` reads key slot 64 = 2 (`rf: T0:140`) and value slot 65 = 2
(`rf: T0:177`), then `_newkvs` = null. `get(1)` reads key slot 22 = 1 (`rf: T0:37`) and value slot 23 = `null`
(`rf: T-1:0`), while the writer's value CAS `T0:74` precedes `T0:140` and `T0:177`.

**Contract.** `NonBlockingHashMap implements ConcurrentMap<TypeK, TypeV>` (line 76). The `ConcurrentMap` Javadoc
(openjdk/jdk17u `java/util/concurrent/ConcurrentMap.java:55-60`) says: "Memory consistency effects: As with other
concurrent collections, actions in a thread prior to placing an object into a `ConcurrentMap` as a key or value
happen-before actions subsequent to the access or removal of that object from the `ConcurrentMap` in another
thread." `put(1, 1)` precedes placing value 2, and `get(1)` follows the access of value 2, so `get(1)` must return 1.
The class Javadoc adds "It provides identical correctness properties as ConcurrentHashMap" (lines 16-18) and
"Retrievals reflect the results of the most recently completed update operations holding upon their onset"
(lines 38-39).

**Checker artefacts.** None of §B1/§B3 applies:

- There are two threads and no relayed visibility.
- No location is read twice.
- No fence is involved.
- No JDK class is in the race.
- The keys and values are the cached `Integer`s 1 and 2, used only by identity, with `hashCode` read from a final field.

**Evidence without Lincheck's model.** `sc` PASS and `jmm` FAIL, both re-run. The agent's `classic` log is a PASS.
Every herd result comes from `out/verify-logs/herd.txt`:

- JAM21: `herd/NbhmGetMp.java.litmus` gives Sometimes.
- Arm, for the code C2 emits:
  - The reader is `LDR` key, `LDR` value, `LDAR _newkvs` per `get`. aarch64.ad `loadP_volatile`/`loadN_volatile` give
    `ldar`, and the trailing `MemBarAcquire` is elided (`unnecessary_acquire`, `trailing_load`). There is no leading
    barrier.
  - The writer's CAS is `CASAL` with LSE, or `LDAXR`/`STLXR` without it. Strong CASes always take the acquiring rule
    (`needs_acquiring_load_exclusive` returns true), and the trailing membar is elided (`unnecessary_acquire`,
    `is_CAS`). So C2 emits no trailing `DMB`.
  - Results: `NbhmGetMp-casal` Sometimes and `NbhmGetMp-llsc` Sometimes. I added the full four-CAS writer with the
    reader's key and value loads and the graph's outcome (key2 = 1, val2 = 1, key1 = 1, val1 = 0):
    `NbhmGetMp-full-casal` Sometimes, `NbhmGetMp-full-llsc` Sometimes. With a `DMB ISH` after every CAS (C1's
    `casl`/`casw` end with `membar(AnyAny)`, `c1_LIRAssembler_aarch64.cpp:1533-1543`), `NbhmGetMp-full-dmb` is
    Sometimes too. The writer's stores are release-ordered in every variant, so writer barriers cannot forbid it.
- Allocation: no `new` runs in the scenario (`put` allocates nothing on this path, and the boxed 1 and 2 come from the
  `Integer` cache). Even with an allocation, `dmb ishst` would only order the writer's stores, which the CASes already
  order.
- Dependencies: none order the reader. `get(1)`'s slot addresses come from its own `_kvs` load and the hash of key 1.
  `get(2)`'s value feeds only branches (`V instanceof Prime`, `V == TOMBSTONE`), and Arm does not order later loads
  after a control dependency without an `ISB`.
- C1 and the interpreter forbid it, as the agent says. I corrected `herd/NbhmGetMp-c1.litmus`, because C1 emits
  `DMB ISH; LDR; DMB ISHLD`, not `LDAR; DMB ISHLD`. The sources are the leading `membar()` in
  `LIRGenerator::volatile_field_load` (`c1_LIRGenerator_aarch64.cpp:1379-1391`), the `membar_acquire` in
  `BarrierSetC1::load_at_resolved` (`barrierSetC1.cpp:189-191`), and, for the interpreter, the leading `DMB ISH` before
  a volatile getfield (`templateTable_aarch64.cpp:2418-2429`). `NbhmGetMp-c1` gives Never and
  `NbhmGetMp-full-c1reader` gives Never. So only C2-compiled `get` is exposed. That is enough for REAL-BUG under §D.
- x86-TSO: `NbhmGetMp.x86-litmus` gives Never, so it cannot reproduce on x86 and no jcstress test was run. It was not
  run on Arm hardware.

**Upstream.** Not found:

- stephenc/high-scale-lib: 11 issues, none about this.
- JCTools issue searches ("NonBlockingHashMap get volatile", "happens-before", "memory model", "stale") return #438,
  #205, #151 and #232, all about other defects.
- JCTools master's `get_impl` still loads K and V before `chm._newkvs` (`NonBlockingHashMap.java:653-666` there;
  code reading, not tested).

**Severity.** High: `get` returns `null` for a key whose `put` happens-before it under the `ConcurrentMap` contract.
`NonBlockingHashMapLong.get_impl` has the same shape: plain `_keys[idx]`/`_vals[idx]` at lines 509-510, and the
volatile `_newchm` at line 521 is read only after them, its value unused. The agent's
`FindingNbhmlGetMessagePassingTest` gives `jmm` FAIL and `sc` PASS. I did not re-run it.

## F3. `NonBlockingHashMapLong.putIfAbsent(0, v)` from two threads: both return `null`

**Source.** Key 0 lives in `_val_1` (line 128, plain field). `putIfMatch`'s `key == NO_KEY` branch reads it
(line 307), checks the expectation (lines 308-311), runs one `CAS` whose result is ignored (line 312), and returns the
value it read (line 313). The table path retries (`CHM.putIfMatch`, loop at lines 625-659, re-read at 653).
**Contract.** `putIfAbsent` Javadoc (lines 273-279): "Atomically, do a put if-and-only-if the key is not mapped.
Useful to ensure that only a single mapping for the key exists, even if many threads are trying to create the mapping
in parallel." **Evidence.** The `classic` re-run FAILS (`out/verify-logs/FindingNbhmlZeroKeyTest.classic.log`):
`putIfAbsent(1): null | putIfAbsent(2): null`, then `get(): 1`. Thread 2 reads `_val_1` = TOMBSTONE (line 307) and is
switched inside its CAS (line 312). Thread 1 reads TOMBSTONE, its CAS succeeds, and it returns `null`. Thread 2's CAS
then fails and it returns `null` (line 313). TOMBSTONE is a static sentinel compared by identity, so it is no
§B3 artefact.
**Upstream.** Known:

- stephenc/high-scale-lib#5, https://github.com/stephenc/high-scale-lib/issues/5, opened 2014-11-21. The reporter
  closed it on 2014-11-22, after Cliff Click said his own (H2O) copy re-reads the witness after a failed CAS. It was
  never fixed in this repository or in a release.
- That re-read fix was incomplete. JCTools#434, https://github.com/JCTools/JCTools/issues/434, closed on 2026-11-11,
  was fixed by JCTools commit 8b7fb37eb4, "Retry the CAS on the zero key value in NonBlockingHashMapLong".

`RESULT.md`'s "Fixed in JCTools by 8b7fb37 (JCTools#434)" is right for the final fix. #434 itself reports the later,
re-read variant, not the code of 1.1.4.

**Severity.** High: a core conditional operation returns a wrong result to one of two threads, and that thread's value
is never stored. The map content itself stays consistent.

## F4. `NonBlockingSetInt`: an element removed while the set grows comes back

**Source (this copy).** `help_copy_impl` (lines 533-580) freezes the old word with a CAS (line 551), reads the new
word plainly (line 560), and if it is 0, CASes it once from 0 to the old bits (line 565). Then it marks the old word
done with a CAS (lines 572-573). Promotion happens once `_copyDone` equals `_sum_bits_length` (lines 515-518). A new
word of 0 means both "not copied" and "copied, then emptied".
**Evidence.** The `classic` re-run FAILS (`out/verify-logs/FindingNbsiResurrectTest.classic.log`): before
`add(1): true`; `add(100): true | remove(1): true`; after `contains(1): true`. Its trace, step by step:

1. T1's `add(100)` installs the larger vector with `CAS_new` (line 490, via line 356) and helps (line 357).
2. In `help_copy_impl(0)`, T1 freezes old word 0 from 2 to `MIN+2` (line 551) and reads new word 0 = 0 (line 560).
   It is switched inside the CAS at line 565.
3. T2's `remove(1)` reads `_nbsi` = old (line 123), finds old word 0 frozen (lines 395-396) and helps (line 398).
   It copies new word 0 from 0 to 2 (line 565) and marks old word 0 done (line 572, `_copyDone` = 1, line 573).
4. In `help_copy()`, T2 freezes the empty nested word (line 551, `_copyDone` = 2, line 552) and promotes the new
   vector (line 518).
5. T2 clears bit 1 in the new word, from 2 to 0 (line 400), and returns `true`.
6. T1 resumes. Its CAS from 0 to 2 succeeds (line 565). Its CAS at line 572 fails, its promotion fails (line 518),
   and it adds 100 (line 375).

This is shown for this library's copy, not by analogy with JCTools.
**Contract.** Class Javadoc (line 16): "All operations are non-blocking and multi-threaded safe". The class is a
`Set` (`extends AbstractSet<Integer>`, line 38): after a completed `remove(1)` and no `add(1)`, `contains(1)` must be
`false`.
**Upstream.** Known for JCTools' copy: JCTools#445, https://github.com/JCTools/JCTools/issues/445, open, with fix PR
#446 proposed. It is not reported in stephenc/high-scale-lib.
**Severity.** Critical: the set's content is corrupted. A removed element reappears, and `size()` (1) no longer
matches the elements (1 and 100).

## S1. NBHM: `putIfAbsent(2, 2)` returns 2 and the same thread's next `get(2)` returns `null`

`NonBlockingHashMapTest.jmm.log` shows thread 2 reading value slot 65 = 2 (`T1:20`, plain, line 174 via line 569,
`rf: T0:74`). It then reads `_newkvs` (`T1:24`, volatile, line 603) and slot 65 = `null` (`T1:44`, plain, line 513,
`rf: T-1:0`). These are two plain reads of one location by one thread going backwards, with only a volatile read of
another location between them. That is §B1.2's read-read case, allowed by JAM21 and by no hardware.
herd re-run: `NbhmValueReadBackwards.java.litmus` gives JAM21 Sometimes, and `NbhmValueReadBackwards.litmus` gives
Arm Never (CoRR). x86 also keeps same-address loads coherent. `sc` and `classic` PASS. SPEC-ONLY, not a bug.

## S2. NBSI: `remove(1)` reads the promoted vector's word as 0

`FindingNbsiResurrectTest.jmm.log` shows thread 2 reading `_nbsi` (plain field, line 59, read at line 123) as the
new vector NBSI#9 (`rf: T0:354`, the promoting CAS). It reads that vector's `_bits` (final) and then `long[]#12[0]`
= 0 (`T1:12`, line 395, `rf: T0:75`, the array's initial value). This is although thread 1 CASed word 0 to 2
(line 565) before its promoting CAS (line 518). The word's address depends on the `_nbsi` load. Arm orders
address-dependent loads and JAM21 does not. herd re-run: `NbsiPromotedWordStale.java.litmus` gives JAM21 Sometimes,
and `NbsiPromotedWordStale.litmus` (with the `EOR`/`ADD` address dependency) gives Arm Never. SPEC-ONLY, not a bug.
The `classic` and `sc` failures of the same test are F4.

## L1. NBHML: a thread reads back its own older CAS value

`NonBlockingHashMapLongTest.jmm.log` shows the following, all lines in `NonBlockingHashMapLong.java`:

- `T0:82`: thread 1's initial `put(1, 2)` CASes `Object[]#6[1]` from `null` to 2 (line 457).
- `T1:47`: thread 2's `replace(1, 1)` CASes it from 2 to 1 (it read `T0:82`).
- `T0:135`: thread 1 reads 1 (plain, line 559, `rf: T1:47`).
- `T0:171`: thread 1 later reads its own 2 (plain, line 559, `rf: T0:82`).

A thread whose own write is co-before the value it has read gets the older value back. That is §B1.2, no
per-location coherence for plain reads. herd re-run: `NbhmlValueReadBackwards.java.litmus` gives JAM21 Never, and
`NbhmlValueReadBackwards.litmus` gives Arm Never. LINCHECK-FALSE-POSITIVE (model). The Lincheck defect is **L10**:
the read-read `rf;hb;rf⁻¹` coherence edge is dropped unless one read is at least opaque
(`WritesBeforeOrder.kt:166-171` per `LINCHECK-OPEN-DEFECTS.md`).

## L2. NBSI: `add(63)` throws `NullPointerException` while the set grows

`NonBlockingSetIntTest.jmm.log` (the report's `add(2) | add(1)` are elements 100 and 63) shows these events of
thread 2:

- `T1:16`: `NBSI#3._new` = NBSI#6 (plain, line 536, `rf: T0:59`, the only write, `CAS_new` from `null` at lines
  282-283).
- `T1:32`/`T1:33`: `_copyIdx.getAndAdd(512)` on the new vector (volatile RMW, line 505).
- `T1:85`: `_copyDone.get()` (volatile, line 515).
- `T1:89`: the same `NBSI#3._new` = `null` (plain, line 523, `rf: T-1:0`).

`help_copy` then returns `null`, and line 373 dereferences it. These are two plain reads of one location going
backwards across a volatile RMW, the §B1.2/§B1.3 shape. herd re-run: `NbsiNewReadBackwards.java.litmus` gives JAM21
Never and `.litmus` gives Arm Never (CoRR). The message-passing variants are Never, with Sometimes controls. I added
two JAM21 controls: without the `getAndAdd` the outcome is Sometimes (`NbsiNewReadBackwardsNoRmw.java.litmus`, the
S1 shape), and with the `getAndAdd` alone it is Never (`NbsiNewReadBackwardsRmwOnly.java.litmus`). So JAM21 forbids
it because of the volatile RMW, and the hardware forbids it anyway. LINCHECK-FALSE-POSITIVE (model). The Lincheck
defect is **L10** (no `vo`-based coherence for plain reads; the RMW's release/acquire edges are not used to order the
two plain reads). The `classic` failure of this test is F4, with element 63.

## Runs made

Seven `hunt-*` calls of the 10 allowed, all from `.`, logs in `out/verify-logs/`:

| # | Call | Result |
|---|---|---|
| 1 | `bin/hunt-compile repos/high-scale-lib repos/high-scale-lib/tests/VerifyCounterOwnAddTest.kt` | compiled 1 file |
| 2 | `hunt-run … VerifyCounterOwnAddTest classic 120` | FAIL (8122 ms): `get(): 0 \| add(): void, get(): 0` |
| 3 | `hunt-run … FindingCounterStaleSumTest classic 120` | FAIL (3838 ms): `get(): 0 \| add(), get(): 1`, after `get(): 0` |
| 4 | `hunt-run … FindingNbhmlZeroKeyTest classic 120` | FAIL (3864 ms): both `putIfAbsent` `null`, `get(): 1` |
| 5 | `hunt-run … FindingNbsiResurrectTest classic 120` | FAIL (4753 ms): `remove(1): true`, after `contains(1): true` |
| 6 | `hunt-run … FindingNbhmGetMessagePassingTest jmm 120` | FAIL (6459 ms): `get(2): 2, get(1): null` |
| 7 | `hunt-run … FindingNbhmGetMessagePassingTest sc 120` | PASS (6370 ms) |

`hunt-herd` (free): every file in `herd/` re-run with the agent's results reproduced; `herd/NbhmGetMp-c1.litmus`
corrected (still Never); added `NbhmGetMp-full-{casal,llsc,dmb,c1reader}.litmus`, `NbsiNewReadBackwardsNoRmw.java.litmus`
and `NbsiNewReadBackwardsRmwOnly.java.litmus`. All results are in `out/verify-logs/herd.txt`. No jcstress run (no
store-buffering candidate). HotSpot sources read from openjdk/jdk17u master: `aarch64.ad`,
`c1_LIRGenerator_aarch64.cpp`, `c1_LIRAssembler_aarch64.cpp`, `barrierSetC1.cpp`, `templateTable_aarch64.cpp`.

Explanations and stories reviewed:

- `explanations/F1.md`: the brief now cites the classic evidence, and the stripe and `Counter.java` comment wording
  are fixed.
- `explanations/F2.md`: the C1/interpreter sentence is corrected, the dependency and allocation points are added, and
  the steps are reordered so that `get(2)` returns before `get(1)`. `stories/F2.json` follows the new steps.
- `explanations/F3.md`, `explanations/F4.md`: small wording fixes.

All four stories pass `--check-story`.
