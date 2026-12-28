# stephenc/high-scale-lib — com.github.stephenc.high-scale-lib:high-scale-lib:1.1.4

## Scope
high-scale-lib is Cliff Click's library of lock-free structures, published by Stephen Connolly (1.1.4 is the last
release). Four structures were tested, all from `org.cliffc.high_scale_lib`, all on JDK 17:

- `Counter` / `ConcurrentAutoTable` — the striped counter; the maps and `NonBlockingSetInt` count with it.
- `NonBlockingHashMap` — the lock-free map ("identical correctness properties as ConcurrentHashMap").
- `NonBlockingHashMapLong` — its `long`-keyed variant (key 0 is stored outside the table).
- `NonBlockingSetInt` — a lock-free bit-vector set of non-negative `int`s that grows by a cooperative copy.

Left out:

- `NonBlockingIdentityHashMap` and `NonBlockingHashtable` are copies of `NonBlockingHashMap`.
  `System.identityHashCode` is constant under the checker, so the identity map would put every key in one probe chain.
- `NonBlockingHashSet` is a wrapper over `NonBlockingHashMap`.
- The iterators, `keySet`/`values`/`entrySet`, `size()` of the maps (it is a `ConcurrentAutoTable`, see F1) and
  `estimate_get` were left out.
- A resize of the hash maps was not tested: the default table holds 32 pairs, and a resize needs more keys than a
  Lincheck scenario can hold at an affordable cost. The resize of `NonBlockingSetInt` was tested; it needs only
  one element of 63 or more.
- `NonBlockingSetInt`'s bulk operations (`union`/`intersect` constructors) and `clear` were left out.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `NonBlockingHashMapTest` | `org.cliffc.high_scale_lib.NonBlockingHashMap` | put/get/remove/putIfAbsent/replace/remove(k,v)/replace(k,o,n), keys 1–3 | PASS | PASS | FAIL | JMM-SPEC-ONLY (S1) |
| `FindingNbhmGetMessagePassingTest` | `org.cliffc.high_scale_lib.NonBlockingHashMap` | put/get | PASS | PASS | FAIL | BUG-JMM-WEAK (F2) |
| `NonBlockingHashMapLongTest` | `org.cliffc.high_scale_lib.NonBlockingHashMapLong` | put/get/remove/putIfAbsent/replace/remove(k,v), keys 1–2 | PASS | PASS | FAIL | TOOL-GAP (L1) |
| `FindingNbhmlGetMessagePassingTest` | `org.cliffc.high_scale_lib.NonBlockingHashMapLong` | put/get | not run | PASS | FAIL | BUG-JMM-WEAK (F2, `long` variant) |
| `FindingNbhmlZeroKeyTest` | `org.cliffc.high_scale_lib.NonBlockingHashMapLong` | putIfAbsent(0, v)/get(0) | FAIL | FAIL | FAIL | BUG-SC (F3, known) |
| `NonBlockingSetIntTest` | `org.cliffc.high_scale_lib.NonBlockingSetInt` | add/remove/contains of 1, 63, 100 | FAIL | TIMEOUT | FAIL | BUG-SC (F4); the `jmm` failure is TOOL-GAP (L2) |
| `FindingNbsiResurrectTest` | `org.cliffc.high_scale_lib.NonBlockingSetInt` | add/remove/contains | FAIL | FAIL | FAIL | BUG-SC (F4, known in JCTools); the `jmm` outcome is JMM-SPEC-ONLY (S2) |
| `FindingNbsiSizeStaleTest` | `org.cliffc.high_scale_lib.NonBlockingSetInt` | add/size | FAIL | FAIL | FAIL | BUG-SC (F1, through `size()`) |
| `FindingCounterStaleSumTest` | `org.cliffc.high_scale_lib.Counter` | add/get | FAIL | FAIL | FAIL | BUG-SC (F1) |

## Findings

### F1. `Counter.get()` caches a sum that misses a concurrent `add`, also for the adding thread and permanently — BUG-SC
- Test: `tests/FindingCounterStaleSumTest.kt` and `tests/FindingNbsiSizeStaleTest.kt`, logs:
  `out/logs/FindingCounterStaleSumTest.{classic,sc,jmm}.log`, `out/logs/FindingNbsiSizeStaleTest.{classic,sc,jmm}.log`.
- Scenario and observed results (classic):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(): 0 | add(): void |
  |          | get(): 0 |
  | *after:* get(): 0 | |

  For the set (`FindingNbsiSizeStaleTest.classic.log`): `size(): 0 | add(1): true, size(): 0`; after `size(): 0`.
  Expected for Thread 2's `get()` and the final `get()`: 1.
- Explanation: `ConcurrentAutoTable.CAT.sum` (`ConcurrentAutoTable.java:199–208`) returns `_sum_cache` (volatile,
  line 200) when it is not `Long.MIN_VALUE`; otherwise it reads the stripes `t[i]` (plain, lines 204–205) and stores
  the sum in `_sum_cache` (line 206). `add_if_mask` CASes a stripe (line 155) and then clears the cache only if it
  holds a sum: `if( _sum_cache != Long.MIN_VALUE ) _sum_cache = Long.MIN_VALUE;` (lines 156–157). A `get` that reads
  the stripes before the `add`'s CAS and stores its sum after the `add`'s check leaves a cached sum without the add,
  and only the next `add` clears it. It is a plain interleaving (all three checkers fail); no memory-model effect.
  `NonBlockingSetInt.size()` and, by code reading, `NonBlockingHashMap.size()` (line 279 → `CHM.size`, line 714) and
  `NonBlockingHashMapLong.size()` (line 248) return the same cached sum.
- Contract: `ConcurrentAutoTable.get` Javadoc (lines 55–57) and `Counter.get` (lines 27–29): "the value is only
  approximate, but it includes all counts made by the current thread"; `ConcurrentAutoTable` class Javadoc
  (lines 32–34): "Concurrent updates will not be lost"; `NonBlockingSetInt.size()` (lines 126–128): "Updates due to
  the calling thread are immediately visible to calling thread." Thread 2's own `get` misses its own add, and the
  wrong value stays after all threads stop.
- Hardware: an interleaving bug, so any JVM on any CPU; no jcstress needed (not SB).
- Upstream: not reported in stephenc/high-scale-lib. The sum cache is absent from the later copies of the class
  (JCTools' `ConcurrentAutoTable` since its import, H2O, cliffclick/aa), so it is gone there, but 1.1.4 still has it.
- Confidence: high (all three checkers, a one-switch interleaving, contract quoted).

### F2. `NonBlockingHashMap.get` can see the second of two `put`s and miss the first — BUG-JMM-WEAK
- Test: `tests/FindingNbhmGetMessagePassingTest.kt` (and `tests/FindingNbhmlGetMessagePassingTest.kt` for
  `NonBlockingHashMapLong`), logs: `out/logs/FindingNbhmGetMessagePassingTest.jmm.log` (FAIL),
  `.sc.log` and `.classic.log` (PASS); `out/logs/FindingNbhmlGetMessagePassingTest.jmm.log` (FAIL), `.sc.log` (PASS).
- Scenario and observed results (jmm, both maps):

  | Thread 1 | Thread 2 |
  |---|---|
  | put(1, 1): null | get(2): 2 |
  | put(2, 2): null | get(1): null |

- Explanation: `put` claims the key slot and then sets the value, each with an `Unsafe.compareAndSwapObject`
  (volatile CAS; `NonBlockingHashMap.java:576` and `:671`, helpers at 175–180). `get_impl` reads the key and the
  value with plain array loads (`key(kvs,idx)`/`val(kvs,idx)`, lines 512–513, helpers 173–174) and only then the
  volatile `chm._newkvs` (line 525), which `put` does not write. The volatile read orders only what follows it, so
  nothing orders `get(2)`'s plain loads before `get(1)`'s: message passing with plain reader loads. The `jmm` graph:
  T1 reads key 2 from T0's CAS, value 2 from T0's CAS, `_newkvs` null, key 1 from T0's CAS, and value 1 = null
  from the initial state. `NonBlockingHashMapLong.get_impl` has the same shape (`_keys[idx]` line 509, `_vals[idx]`
  line 510 plain, `_newchm` volatile at 521).
  herd7: `herd/NbhmGetMp.java.litmus` JAM21 Sometimes; Arm model for C2's code (`LDR`, `LDR`, `LDAR` per get; writer
  `CASAL` or `LDAXR/STLXR`) `herd/NbhmGetMp-casal.litmus` Sometimes, `herd/NbhmGetMp-llsc.litmus` Sometimes; C1's code
  (`DMB ISHLD` after the volatile load) `herd/NbhmGetMp-c1.litmus` Never; x86-TSO `herd/NbhmGetMp.x86-litmus` Never.
- Contract: class Javadoc (lines 16–18) "It provides identical correctness properties as ConcurrentHashMap" and
  (lines 38–39) "Retrievals reflect the results of the most recently completed update operations holding upon their
  onset"; the `java.util.concurrent.ConcurrentMap` Javadoc: "actions in a thread prior to placing an object into a
  ConcurrentMap as a key or value happen-before actions subsequent to the access or removal of that object from the
  ConcurrentMap in another thread". `put(1, 1)` precedes placing value 2, `get(1)` follows reading it.
- Hardware: not reproducible on x86 (TSO keeps loads in order; herd Never), so no jcstress. Allowed by the Arm model
  only for C2-compiled `get`; not run on Arm hardware.
- Upstream: not found in stephenc/high-scale-lib or JCTools issues. JCTools' `NonBlockingHashMap.get_impl` still
  reads K and V before the volatile `_newkvs` (code reading, not tested). `NonBlockingIdentityHashMap` and
  `NonBlockingHashtable` in 1.1.4 carry the same `get_impl` (code reading).
- Confidence: high that JAM21 and the Arm model allow it for this code; medium-low that it is observable on real
  AArch64 hardware (needs C2, the right slot placement and an out-of-order load). An Arm jcstress run would raise it.

### F3. `NonBlockingHashMapLong.putIfAbsent(0, v)` from two threads: both return `null` — BUG-SC (known)
- Test: `tests/FindingNbhmlZeroKeyTest.kt`, logs: `out/logs/FindingNbhmlZeroKeyTest.{classic,sc,jmm}.log` (all FAIL).
- Scenario and observed results (classic):

  | Thread 1 | Thread 2 |
  |---|---|
  | putIfAbsent(1): null | putIfAbsent(2): null |
  | *after:* get(): 1 | |

  (`putIfAbsent(v)` is `map.putIfAbsent(0L, v)`, `get()` is `map.get(0L)`.)
- Explanation: key 0 lives in the field `_val_1` (`NonBlockingHashMapLong.java:128`). `putIfMatch` reads it plainly
  (line 307), checks the expected value (308–311), tries one CAS whose result is ignored (line 312) and returns the
  value it read (line 313). Two threads that both read `TOMBSTONE` both return `null`; one CAS fails silently.
  The table path retries a failed CAS (`CHM.putIfMatch`, lines 625–659). Same defect for `put(0,…)`, `remove(0, v)`,
  `replace(0, …)` (code reading).
- Contract: `putIfAbsent` Javadoc (lines 273–279): "Atomically, do a put if-and-only-if the key is not mapped.
  Useful to ensure that only a single mapping for the key exists, even if many threads are trying to create the
  mapping in parallel."
- Hardware: interleaving bug; any JVM.
- Upstream: known — stephenc/high-scale-lib#5 ("NonBlockingHashMapLong#putIfAbsent() is non-atomic for key 0",
  2014, closed without a fix; 1.1.4 still has it). Fixed in JCTools by commit 8b7fb37eb4 ("Retry the CAS on the zero
  key value in NonBlockingHashMapLong", JCTools#434).
- Confidence: high.

### F4. `NonBlockingSetInt`: an element removed during a resize comes back — BUG-SC (known in JCTools)
- Test: `tests/FindingNbsiResurrectTest.kt` (also found by the random `tests/NonBlockingSetIntTest.kt` with element
  63), logs: `out/logs/FindingNbsiResurrectTest.classic.log`, `.sc.log` (FAIL with this outcome),
  `out/logs/NonBlockingSetIntTest.classic.log`.
- Scenario and observed results (classic):

  | Thread 1 | Thread 2 |
  |---|---|
  | *before:* add(1): true | |
  | add(100): true | remove(1): true |
  | *after:* contains(1): true | |

- Explanation: `add(100)` is out of range, installs a larger vector (`CAS_new`, `NonBlockingSetInt.java:490`) and
  helps to copy (357). In `help_copy_impl` (lines 547–573) the copier freezes the old word (CAS, line 551), reads the
  new word (plain, line 560), and if it is 0 CASes it from 0 to the old bits (line 565, one-shot). Thread 1 is
  switched out between line 560 and line 565. Thread 2's `remove(1)` finds the old word frozen (395–396), helps
  (398): copies the word itself (565), marks the old word done (572–573), copies the rest, promotes the new vector
  (`CAS_nbsi`, 515–518), then clears bit 1 in the new word (CAS, line 400) and returns `true`. Thread 1's CAS from 0
  now succeeds and writes bit 1 back: 0 means both "not copied yet" and "copied, then emptied".
- Contract: class Javadoc (line 16) "All operations are non-blocking and multi-threaded safe", and the `java.util.Set`
  contract of `remove`/`contains` (the class extends `AbstractSet<Integer>`): after a completed `remove(1)` and no
  `add(1)` the set does not contain 1. (The `remove` Javadoc at line 121 says "@return true if i was added to the
  set", a copy-paste slip.)
- Hardware: interleaving bug; any JVM.
- Upstream: not reported in stephenc/high-scale-lib; JCTools#445 ("NonBlockingSetInt: removed elements come back
  after a resize", open since 2026-12-01) reports the same defect in JCTools' copy.
- Confidence: high.

### S1. `NonBlockingHashMap`: `putIfAbsent(2, 2)` returns 2 and the next `get(2)` returns `null` — JMM-SPEC-ONLY
- Test: `tests/NonBlockingHashMapTest.kt`, log: `out/logs/NonBlockingHashMapTest.jmm.log` (sc and classic PASS).
- Observed (jmm): `put(2, 2): null | putIfAbsent(2, 2): 2, get(2): null`.
- Explanation: Thread 2 reads value slot 65 = 2 (plain, `putIfMatch` → `val()` line 174, written by Thread 1's CAS
  at 671), reads `_newkvs` (volatile, line 603), and in `get` reads slot 65 again = `null` (plain, line 513): two
  plain reads of one location going backwards, with a volatile read of another location between them.
  herd7: `herd/NbhmValueReadBackwards.java.litmus` JAM21 Sometimes, `herd/NbhmValueReadBackwards.litmus` Arm Never
  (read-read coherence). Addendum B1.2: allowed by JAM21, by no hardware.

### S2. `NonBlockingSetInt`: `remove(1)` returns `false` on the promoted vector — JMM-SPEC-ONLY
- Test: `tests/FindingNbsiResurrectTest.kt`, log: `out/logs/FindingNbsiResurrectTest.jmm.log`.
- Observed (jmm): `add(1): true` before; `add(100): true | remove(1): false`; after `contains(1): true`.
- Explanation: Thread 1 copies word 0 into the new vector (CAS, line 565) and promotes it (`CAS_nbsi`, line 518).
  Thread 2's `remove(1)` reads `_nbsi` (plain field, line 59, read at line 123) and gets the new vector, then reads its
  word 0 (plain, line 395) and gets the initial 0, so it returns `false` (line 399). The word read is
  address-dependent on the `_nbsi` read. herd7: `herd/NbsiPromotedWordStale.java.litmus` JAM21 Sometimes,
  `herd/NbsiPromotedWordStale.litmus` (Arm, with the address dependency) Never. Allowed by JAM21 only.

### L1. `NonBlockingHashMapLong`: a thread reads back its own older CAS value — LINCHECK-FALSE-POSITIVE (model)
- Test: `tests/NonBlockingHashMapLongTest.kt`, log: `out/logs/NonBlockingHashMapLongTest.jmm.log` (sc, classic PASS).
- Observed (jmm): before `put(1, 2): null`; `putIfAbsent(1, 2): 1, removeIfEquals(1, 1): false | replace(1, 1): 2`.
- Explanation: Thread 1 CASes value slot `Object[]#6[1]` from `null` to 2 (T0:82, `CAS_val`,
  `NonBlockingHashMapLong.java:457`), Thread 2 CASes it from 2 to 1 (T1:47). Thread 1 reads 1 (T0:135, plain, line
  559), then reads its own older 2 (T0:171, line 559): a read going back to the thread's own write. herd7:
  `herd/NbhmlValueReadBackwards.java.litmus` JAM21 Never, `herd/NbhmlValueReadBackwards.litmus` Arm Never.
  Addendum B1.2/B1.3; tool issue L10.

### L2. `NonBlockingSetInt`: `add(63)` throws `NullPointerException` — LINCHECK-FALSE-POSITIVE (model)
- Test: `tests/NonBlockingSetIntTest.kt`, log: `out/logs/NonBlockingSetIntTest.jmm.log`.
- Observed (jmm): `add(100): true | add(63): NullPointerException` (the report shows the parameter indices,
  `add(2)` and `add(1)`), thrown at `NonBlockingSetInt.java:373`.
- Explanation: Thread 2 reads the old vector's `_new` as the new vector (plain, line 536), then runs the
  `getAndAdd` on `_copyIdx` (line 505) and the volatile `_copyDone.get()` (line 515), and then reads the same `_new`
  as `null` (plain, line 523). `_new` is written only once, by `CAS_new` from `null` (lines 282–283), so the second
  read goes backwards across an acquire RMW. herd7: `herd/NbsiNewReadBackwards.java.litmus` JAM21 Never,
  `herd/NbsiNewReadBackwards.litmus` Arm Never; the message-passing variant `herd/NbsiNpeMp.java.litmus` JAM21 Never,
  `herd/NbsiNpeMp-newtop.litmus` and `-oldtop.litmus` Arm Never, while the controls without the RMW
  (`NbsiNpeMpControl.java.litmus`, `NbsiNpeMp-newtop-control.litmus`) are Sometimes. Addendum B1.3; tool issue L10.

## Tool gaps and limitations met
- **L10, no per-location coherence** (addendum B1.2/B1.3): the two false failures L1 and L2 above. S1 and S2 come
  from the same permissiveness, but JAM21 allows them, so they are spec-only, not checker errors.
- **L26, slow CAS retry loops**: `NonBlockingSetIntTest.sc` TIMEOUT at 120 s (random scenarios that resize the set).
  The minimized `FindingNbsiResurrectTest.sc` finishes (FAIL, 41 s).
- `classic` of `FindingNbhmlGetMessagePassingTest` was not run (`hunt-run-class` stops after an `sc` PASS); the
  `NonBlockingHashMap` twin passes `classic`.

## Notes
- Kotlin overload ambiguities (`remove(int)` vs `remove(Object)`, `put(long, …)` vs `put(Long, …)`) were avoided by
  calling the set through a `MutableSet<Int>` view and `NonBlockingHashMapLong` through a `ConcurrentMap<Long, Int>`
  view; the primitive `NonBlockingSetInt.add/remove/contains(int)` are what these views reach.
- `NonBlockingSetIntTest` maps its parameter 0/1/2 to elements 1/63/100, so its reports show `add(1)` for
  `add(63)` and `add(2)` for `add(100)`.
- The hash-code-1 pitfall (GUIDE-RUN2 §6) did not apply: in the `jmm` graph of `FindingNbhmGetMessagePassingTest`,
  key 1 sits at array indices 22/23, which is slot 10, the slot `NonBlockingHashMap.hash` gives for hash code 1;
  `put` and `get` used the same slot, and `classic` and `sc` pass with keys 1–3.
- Under the checker `System.identityHashCode` is constant, so every thread uses stripe 0 of `ConcurrentAutoTable`;
  F1 does not depend on stripes.
- The first run did not test any copy of these structures (`data/findings.json` and `data/rejected-candidates.json`
  have JCTools queues only), so there is no first-run finding to look for here.
- Budget: 15 of 18 `hunt-*` calls, 4 of 4 structures, no jcstress run (no SB candidate; F2 needs load-load
  reordering, which x86 does not do).
