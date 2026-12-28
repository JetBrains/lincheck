# Verification — apache/groovy (org.apache.groovy:groovy:5.1.4, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ConcurrentReaderHashMap.get` returns `null` for a present key while a `put` rehashes (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, high) | Source lines 188-203, 238, 284-290, 401-418, 491-501, 554-617 read; contract lines 51-59; `jmm` FAIL / `sc` PASS / `classic` PASS re-run; printed witness read (an L10 artefact) and the direct execution re-derived from the source; both agent litmus files checked against the code and re-run (JAM21 Sometimes, Arm Sometimes); verifier's Arm control with `DMB ISHST` between the two stores: Never; x86-TSO: Never; HotSpot jdk17u allocation and G1 barrier code read; master unchanged |
| F2 `putAll` copies nothing below the resize threshold, so the copy constructor builds an empty map (BUG-SC) | **REAL-BUG** (BUG-SINGLE-THREAD, critical) | Source lines 343-352, 757-784; a plain single-threaded JUnit test without Lincheck FAILS, and so does a Lincheck scenario with one thread; commit `d0fdb43810` read on GitHub; the loop with braces is on master, `GROOVY_3_0_0`, `GROOVY_4_0_0`, `GROOVY_6_0_1`; `GROOVY_2_5_23` has the old form |
| Lead (not a candidate): `AbstractExtensionMethodCache` keeps a `WeakHashMap` in a `StampedCommonCache` | not tested | Source shape confirmed (see the last section) |

## F1. `ConcurrentReaderHashMap.get()` returns `null` for a present key while a `put()` of another key rehashes the table

**Source.** All lines are in `sources/org/codehaus/groovy/runtime/metaclass/ConcurrentReaderHashMap.java`.

- `table` is a plain field: `protected transient Entry[] table;` (line 238).
  `Entry` has `final` `hash`, `key`, `next` and a `volatile` `value` (lines 1053-1056).
- Scenario: capacity 4, so threshold `(int)(4 * 0.75) = 3` (lines 316-319). `hash` (lines 284-290) gives 254, 381 and
  508 for the keys 2, 3, 4: old slots 2, 1, 0 (mask 3), new slots 6, 5, 4 (mask 7); the log shows the same slots.
- Writer, `put(4, 4)`: under `synchronized(this)` (line 491) it stores the new entry in slot 0 (lines 497-498);
  `++count >= threshold` calls `rehash()` (line 499).
  `rehash` allocates `newTable` (line 566) and walks the old slots 0..3 in order.
  Every bin holds one entry, so each move is the plain store `newTable[idx] = e` (line 590): keys 4, 3, 2 to slots 4, 5, 6.
  The store of key 2 is the last one; the cloning branch with `new Entry` (lines 606-610) is not taken.
  Then comes the plain store `table = newTable` (line 615), and only after it `recordModification(newTable)`
  (line 616), i.e. `synchronized(barrierLock) { lastWrite = x; }` (lines 188-192).
- Reader, `get(2)`: plain read of `table` (line 401), plain read of `tab[index]` (line 403). On `null` it calls
  `getTableForReading()` (line 412), which reads `table` inside `synchronized(barrierLock)` (lines 199-203). Then it
  re-reads the slot, after the monitor exit, in `first == tab[index]` (line 413), and returns `null` (line 414).
- So the miss re-check of Lea's original is there, and it runs in the failing path. It only helps when the reader's
  `barrierLock` section comes after the writer's (line 616). When the reader's section comes first, its lock
  acquisition synchronizes with the writer's previous release, from `put(3, 3)`'s `recordModification` (line 500).
  Then nothing orders the store at line 590 before the store at line 615 for the reader. It can read the new
  `table` (401 and 201) and the default `null` in slot 6 (403 and 413).
- The agent's explanation is right.

**Escaping allocations and HotSpot's barriers.** `put(4, 4)` allocates the entry for key 4 (line 497) and
`new Entry[8]` (line 566). Both escape, and both come before the slot stores.
In openjdk/jdk17u's AArch64 port (GET):
- the interpreter's `anewarray` ends with `membar(StoreStore)` (`templateTable_aarch64.cpp:3614`);
- the interpreter's `_return` of a `void` method issues one (`:2206`), but there is no call between lines 590 and
  615;
- G1's post-write barrier for a store into `newTable` stops at the young-card check before its `StoreLoad`
  (`g1BarrierSetAssembler_aarch64.cpp:231-236`).
So HotSpot's code is `DMB ISHST; STR slot; STR table`, then the `barrierLock` CAS. That is the agent's AArch64 file.

**Checker artefacts.** The printed witness (agent's log, and the same shape in my re-run) is not a real execution.
The reader's 50 `barrierLock` sections all come before the writer's. The first one takes the lock from `T0:66`,
`put(3, 3)`'s unlock, and the writer's lock `T0:129` takes it from the reader's last unlock.
Slot 6 of the new array is read as follows:
- `null` at line 403 (`rf: T0:101`, the `Alloc`);
- then 49 times `Entry#4` at line 413 (`rf: T0:122`, the store at line 590) followed by `null` at line 418
  (`rf: T0:101`);
- finally `null` at line 413.
That is read-read incoherence; the last read after an acquire goes backwards (L10, addendum B1.2).
The outcome does not need it, though. In the direct execution both slot reads see the initial `null`, both `table`
reads see line 615's store, and all reads are coherent. It needs only the writer's two plain stores to be seen out
of order. Other artefacts:
- no third thread (no relayed visibility);
- no failing read inside a JDK class;
- no unmodelled fence and no `StampedLock`;
- the map is created per invocation, and the keys are 2..4.

**Evidence without Lincheck's memory model.**
- `sc` PASS, `jmm` FAIL, `classic` PASS (re-runs below).
- The agent's `herd/ReaderMapRehash.java.litmus` (JAM21) and `herd/ReaderMapRehash.litmus` (AArch64) encode the
  direct execution correctly. Writer: `DMB ISHST` for the allocation, `STR` slot, `STR` table, `CASAL`/`STLR` for
  `barrierLock`. Reader: `LDR` table, address-dependent `LDR` slot, `CASAL`, `LDR` table, `STLR`, dependent `LDR` slot.
  The unlocks are `STLR` where C2 emits `CASL`. Both are release writes that come after the two stores in question,
  so neither orders those stores.
  Re-run: JAM21 **Sometimes**, Arm **Sometimes**.
- Verifier's control `herd/VerifyReaderMapRehash-control-dmbst.litmus` (the agent's Arm file with a `DMB ISHST`
  between the two stores) is **Never**: the outcome hinges on exactly the missing store-store order.
- `herd/VerifyReaderMapRehash.x86-litmus` (the message-passing core, plain `MOV`s; the locked instructions can only
  add order), x86-TSO: **Never**. Not observable on x86 and not run on Arm hardware.
- `herd/VerifyReaderMapRehash-casl.litmus` (the same with C2's `CASL` unlock and the `lastWrite` store) gave no
  result in time (run 8); it is not used.

**Contract.** Class Javadoc, lines 51-59: "Because retrieval operations can ordinarily overlap with writing operations
(i.e., put, remove, and their derivatives), retrievals can only be guaranteed to return the results of the most
recently *completed* operations holding upon their onset. [...] However, the retrieval operations do always return
consistent results -- either those holding before any single modification or after it, but never a nonsense result."
`put(2, 2)` completed before `get(2)` started, and `put(4, 4)` does not remove key 2.
The class extends `AbstractMap` (line 140); `get`'s Javadoc (lines 377-382) returns `null` only "if the key is not
mapped to any value in this table". Lines 130-132 ("A slightly faster implementation of this class will be possible
once planned Java Memory Model revisions are in place") show that the design predates JSR-133, but they allow nothing.

**Upstream.** Not found.
- Apache JIRA text search for `ConcurrentReaderHashMap`: GROOVY-1968, -2308, -2875, -1964, -3623, -1918 (2007-2009),
  none about this.
- GitHub issue/PR search: only #1792 (typos).
- Master has the same code (`table` plain at line 245, `get` lines 416-428, rehash lines 610 and 635-636).
- No other class in the 5.1.4 sources refers to `ConcurrentReaderHashMap`: it is public API without an internal user.

**Severity.** High: a core operation (`get`) returns a wrong result (`null` for a present key).

**Explanation and story.** `explanations/F1.md` checked line by line against the source and the log. I rewrote the
brief, which said the checker "finds this", to say what the evidence is, and added the x86 and control results.
`stories/F1.json` is correct and passes `--check-story`.

## F2. `ConcurrentReaderHashMap.putAll` copies nothing when the argument is smaller than the resize threshold

**Source.** `putAll` (lines 766-784) returns at once for `n == 0` (line 768). Then
`while (n >= threshold) { rehash(); for (...) put(key, value); }` (lines 774-783) puts the mappings only inside the
loop. The loop is meant to grow the table (comment, lines 771-773). For `n` below the threshold (24 for a new map:
32 slots × 0.75, lines 210, 232, 319) nothing is copied.
The copy constructor (lines 348-352) uses capacity `max((int)(n / 0.75) + 1, 16)`, a power of two of at least 16
whose threshold `3·cap/4` is always greater than `n`, and then calls `putAll`. So it always builds an empty map.
The agent's explanation is right.

**Contract.** `putAll` Javadoc, line 758: "Copies all the mappings from the specified map to this one."
Constructor Javadoc, line 344: "Constructs a new map with the same mappings as the given map."
The class extends `AbstractMap` (line 140), so the `java.util.Map.putAll` contract applies as well.

**Evidence without concurrency.** `tests/VerifyReaderMapPutAllSequentialTest.kt`:
- `plain` is ordinary JUnit code on one thread, without Lincheck. Result: FAIL
  (`out/verify-logs/VerifyReaderMapPutAllSequentialTest.plain.log`):
  - `putAll({2=2, 3=3})` into a new map, then `get(2)=null`, `get(3)=null`, `size=0`; `java.util.HashMap`: `size=2`;
  - `new ConcurrentReaderHashMap({2=2, 3=3})`: `size=0`, `get(2)=null`;
  - control, 3 mappings into capacity 4 (threshold 3, so the loop body runs): `size=3`, `get(2)=2`.
- `classic` is a Lincheck scenario with a single thread (`putAll(2, 3); get(2); get(3)` against `java.util.HashMap`).
  Result: FAIL with `get(2): null`, `get(3): null`; the trace shows `threshold ➜ 24` at line 774.

**Checker artefacts.** None: the plain run shows it without Lincheck.

**Upstream.** Not found in JIRA or GitHub issues/PRs.
- Introduced by `d0fdb438104ef2bbb737ac87c02c84157c54703c` (Pascal Schumacher, 2019-12-26,
  "ConcurrentReaderHashMap#putAll: Make content of while statement match indentation."). Its diff adds `{` after
  `while (n >= threshold)` and a `}` after the `for` loop, so the copy loop moves into the `while` body.
- Present in `GROOVY_3_0_0` (line 766), `GROOVY_4_0_0` (line 774), 5.1.4 and `GROOVY_6_0_1` (line 798), and on
  master (line 798).
- `GROOVY_2_5_23` has `while (n >= threshold) rehash();` with the copy loop after it (lines 768-776).

**Severity.** Critical: data is lost. Every mapping passed to `putAll` below the threshold, and every mapping of
the copy constructor's argument, is silently missing from the map.
The agent's class BUG-SC becomes BUG-SINGLE-THREAD.

**Explanation and story.** `explanations/F2.md` checked; I changed the last sentence of the brief to say that a plain
single-threaded run shows the bug. `stories/F2.json` is correct and passes `--check-story`.

## Lead not tested: `AbstractExtensionMethodCache` and `WeakHashMap` in a `StampedCommonCache`

The source confirms the shape the agent describes:
- `AbstractExtensionMethodCache.java:51`:
  `cache = new StampedCommonCache<>(new WeakHashMap<>())`, used by `get(ClassLoader)` through `getAndPut`
  (lines 56-58);
- `CommonCache(Map)` keeps the map as it is (`CommonCache.java:117-119`), and `get` is `map.get(key)` (lines 125-126);
- `StampedCommonCache.getAndPut` calls `commonCache.get(key)` inside an optimistic read, with no lock
  (`StampedCommonCache.java:123-125`), and so do all read operations (`doWithReadLock`, lines 284-285), with a
  fallback to the shared read lock (lines 288-292);
- jdk17u's `WeakHashMap.get` (line 400) calls `getTable()`, which calls `expungeStaleEntries()` (lines 354-355). That
  method unlinks entries from the table under `synchronized (queue)` (lines 322-324) only, which does not exclude a
  writer holding the `StampedLock`'s write lock.
So after a class-loader key has been collected, a lock-free `get` can modify the table while another thread's `put`
runs under the write lock. It needs the GC, so Lincheck cannot test it deterministically. It stays a lead.

## Runs

| # | Call | Result |
|---|---|---|
| 1 | `bin/hunt-herd herd/ReaderMapRehash.java.litmus herd/ReaderMapRehash.litmus` (agent's files) | JAM21 Sometimes (4/61), Arm Sometimes (4/204) |
| 2 | `bin/hunt-compile repos/groovy` | 8 files compiled |
| 3 | `hunt-run VerifyReaderMapPutAllSequentialTest plain` | FAIL (`verify-logs/VerifyReaderMapPutAllSequentialTest.plain.log`) |
| 4 | `hunt-run VerifyReaderMapPutAllSequentialTest classic` | FAIL |
| 5 | `hunt-run FindingReaderMapRehashTest jmm` | FAIL, `get(2): null` |
| 6 | `hunt-run FindingReaderMapRehashTest sc` | PASS |
| 7 | `hunt-run FindingReaderMapRehashTest classic` | PASS |
| 8 | `bin/hunt-herd herd/VerifyReaderMapRehash-casl.litmus herd/VerifyReaderMapRehash-control-dmbst.litmus` | no result: ended without output (exit 144) after about 22 minutes; not used |
| 9 | `bin/hunt-herd herd/VerifyReaderMapRehash-control-dmbst.litmus` | Arm Never (0/144) |
| 10 | `herd7 -model x86tso-mixed.cat herd/VerifyReaderMapRehash.x86-litmus` | x86-TSO Never (0/3) |

Six `hunt-*` JVM calls (compile and five runs); herd is free. Re-run logs are in `out/verify-logs/`.
Run 8 outlived the shell tool's 600-second limit, and the tool moved it to the background. It is herd only, with no
JVM slot, and I did not stop it; it ended without output (exit 144). The verdict does not rely on it.
While it ran, I replaced its control file with the lighter one of run 9 (the agent's Arm file plus one barrier) and
ran that one separately. `herd/VerifyReaderMapRehash-casl.litmus` stays as a file without a result.
