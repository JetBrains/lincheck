# Verification — NationalSecurityAgency/ghidra @89a3e1f6f0cf3749f0e894f9dd4cce771955dde7 (run 3)

Verifier's re-check of the testing agent's three candidates and its two tool gaps.
The tested files (`java-src/ghidra/async/AsyncReference.java`, `java-src/ghidra/util/datastruct/{CopyOnWriteWeakSet,
WeakSet,WeakDataStructureFactory}.java`) are byte-identical to the pinned commit (`cmp` against raw GitHub),
which is still the head of `master` (GitHub API `commits/master` returns `89a3e1f6`, 2026-12-11),
and identical in the latest release `Ghidra_12.2_build` (2026-10-22).
JDK sources read: `WeakHashMap.java`, `ArrayList.java`, `ReferenceQueue.java` of `openjdk/jdk17u` (master);
HotSpot: `aarch64.ad`, `macroAssembler_aarch64.cpp`, `c1_MacroAssembler_aarch64.cpp`, `templateTable_aarch64.cpp`,
`parse1.cpp`, `c1_GraphBuilder.cpp` of `openjdk/jdk17u` (GET, kept in `/tmp`, not in the repo).
JDK 17. 9 `hunt-*` calls (7 `hunt-run`, 1 `hunt-compile`, 1 `hunt-run` of a tool-gap reproducer), no jcstress;
herd7 runs are free. New logs are in `out/verify-logs/`; the agent's logs are untouched.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `CopyOnWriteWeakSet`: `contains(x)` finds an element a concurrent `add(x)` just published, then `size()` returns 0 (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, medium) | source of the set and of `WeakHashMap.put/size/getEntry` (JDK 17); `classic` PASS, `sc` PASS, `jmm` FAIL re-run with the same histogram; enumeration of the 13 `jmm` executions (the coherent execution is among the 3 bad ones); herd7 re-run (JAM21 Sometimes, Arm Sometimes in every HotSpot tier, x86 Never); G1 barriers and interpreter returns checked; contract from the factory, the Javadoc and the 2022 commit that made the readers lock-free; upstream |
| F2 `AsyncReference`: two concurrent `addChangeListener` calls lose one listener (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source; `classic` re-run (FAIL, same trace); contract, plus the class's own cross-thread use (cleaner thread); in-repo users; upstream |
| F3 `AsyncReference.addChangeListener` throws `NullPointerException` next to a concurrent `removeChangeListener` (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, high), **corrected: C2-compiled code only** | source; `classic` PASS, `sc` PASS (exhausted), `jmm` FAIL re-run; herd7 re-run; HotSpot lock code read: C1's recursive lock issues `DMB ISH` (new `herd/AsyncRefListenersPublish-c1.litmus`: Never), C2 does not (new `-c2lock.litmus`: Sometimes); explanation and Arm litmus comment corrected |
| Tool gap 1: top-level Kotlin set initialised inside an explored execution answers `contains` wrongly in a later `explore()` pass (agent: consistent with L20) | **Genuine** (the observed lookup cannot fail on a JVM), **not reproduced** by a minimal reproducer; closest catalogued defect L20 (open), not a regression of a fixed defect | first-run log read; `tests/ToolGapStaticSetTest.kt` written and run under `jmm`: PASS |
| Tool gap 2: `sc`/`jmm` TIMEOUT on random scenario 4 of `ThreadSafeListenerStorageTest` (agent: L26) | **Genuine**, L26 (open, performance) | logs read (`classic` PASS on the same scenarios); not re-run |

## F1. `CopyOnWriteWeakSet`: `contains(x)` finds an element a concurrent `add(x)` just published, then `size()` returns 0

**Source.** `WeakSet.java:36`: `protected WeakHashMap<T, T> weakHashStorage;`, neither volatile nor final.
`CopyOnWriteWeakSet.add` (`synchronized`, lines 56–62) copies the map (line 58), calls `containsKey` (59) and
`put` (60), and stores the copy with a plain store (61). `contains` (95–97) and `size` (90–92) read the field
without the monitor. JDK 17 `WeakHashMap.put` (453–474): `tab[i] = new Entry<>(…)` (470) and `++size` (471), both
plain; `getEntry` reads the table through `getTable()` (433, 356) and the slot (435); `size()` returns 0 when it reads
`size == 0` (366–367), else reads `size` again (369). The agent's explanation is correct.

**Why HotSpot can do it on Arm.** The copy constructor `WeakHashMap(Map)` (253–258) runs `WeakHashMap(int, float)`,
which writes the final fields `loadFactor` (220) and `queue` (179), so the table store (219) is followed by a
constructor-exit barrier in every tier (`parse1.cpp:1000-1004`, `c1_GraphBuilder.cpp:1486-1490`,
`templateTable_aarch64.cpp:2202-2206`). The last allocation in `add` is the `Entry` (its constructor also writes the
final `hash`). After it come exactly three stores: the slot (470), `size` (471), `weakHashStorage` (61), with no
barrier in any tier: `put` returns through `areturn` (no interpreter `_return` barrier), and G1's post-write barrier
of the slot store exits early for a young card and that of the field store comes after it.
The reader's loads are ordered by address dependencies. So the size store may become visible after the
publication. `herd/CowSetSizePublish.litmus` (Arm) **Sometimes**, `herd/CowSetSizePublish.java.litmus` (JAM21)
**Sometimes**, `herd/CowSetSizePublish.x86-litmus` **Never** (all re-run). I checked the Arm file against
`herd/README.md` and addendum §B1: the `DMB ISHST` of the last allocation is there, and no barrier is missing.

**Checker artefacts.** Two threads only (no relayed visibility). The *printed* `jmm` execution is a read-read
incoherence: `size()` reads `size` 1 at line 366 and 0 at line 369 (`out/verify-logs/FindingCowWeakSetSizeTest.jmm.log`,
events T2:18 and T2:22), a JAM21-only shape (`herd/CowSetSizeCoRR.litmus` Arm Never). But the outcome also has a
coherent execution, and the checker explores it. I enumerated the reader's read choices: `contains` true needs the
new map, its table and the new slot; then `size()` gives 0 by reading the old map back (incoherent), by reading the
new map's `size` as 0 once (coherent), or by reading 1 then 0 (incoherent), and 1 by reading 1 twice. That is
`true/0`×3 and `true/1`×1, and with the 8 `false` and 1 NPE paths exactly the 13 executions and the histogram of
the run (`true/1=1, true/0=3, false/1=2, false/0=6, NullPointerException=1`). The failing reads are inside
`java.util.WeakHashMap`, but it is not a concurrent JDK class (addendum §B1.4 is about classes whose own
volatile/CAS ordering the checker under-models): all its fields here are plain and unsafely published by Ghidra.
`refersTo` is native, so the checker reads the real referent; that can only hide executions, not add any.
The NPE outcome (table read as `null`) is impossible on HotSpot (`herd/CowSetTablePublish.litmus` Never) and is not
part of the candidate. No object under test is created outside the execution; the key `2` is a cached `Integer`,
read only through its final `value`.

**Evidence independent of the relaxed model.** `classic` PASS (5000 invocations, no outcome outside
{`false/0`, `true/1`, `false/1`}) and `sc` PASS (3 executions, exhausted); herd7 JAM21 and Arm Sometimes.

**Contract.** No sentence says "thread-safe", but the class exists for multi-threaded reads:
`WeakDataStructureFactory.java:21` "Factory for creating containers to use in various threading environments";
`:31` (the other set) "Use when all access are on a single thread, such as the Swing thread."; `:50` "Use when
iterations outweigh mutations."; `CopyOnWriteWeakSet.java:36-39` "if this structure is only ever used from a single
thread, like the Swing thread, then you do not need the overhead of this class"; `WeakSet.java:110` (size) "Return the
number of objects contained within this data structure". Upstream commit `ee388818b2` ("GP-361 - WeakSet fixes",
2022-11-22) removed `synchronized` from `iterator`, `values`, `isEmpty`, `size` and `contains` and changed `add`,
`remove` and `addAll` from "store the copy, then fill it" to "fill a local copy, then store it": the maintainers want
lock-free readers to see a complete map. The missing `volatile` defeats exactly that. In-repo cross-thread use:
`HeadlessTimedTaskMonitor` iterates the set on its `java.util.Timer` thread (lines 42–46, 117–123) and other threads
add listeners (line 128) (fetched at the commit). The observed outcome (an element is present and the size is 0
with the element strongly reachable) matches no sequential order. This is a size inconsistent with the same
snapshot's contents, not a weakly consistent counter (cf. run 2's F167, xodus, accepted as medium).

**Severity: medium.** The reproducer shows a query method (`size()`; `isEmpty()` and an iterator's start share the
read) wrong for a moment. Not shown: whether an iteration can lose an element that is present (a concurrent
`remove` of another element stores the last copied slot after the last allocation, so the same race may hide it);
that would be a lost notification.

**Hardware.** Arm/POWER only; x86-TSO forbids it without a compiler reordering. Not reproducible with jcstress on
this machine.

**Upstream.** Not found: GitHub issue search `CopyOnWriteWeakSet` and `weakHashStorage`: 0 results. Unchanged on
`master` and in `Ghidra_12.2_build`. Fix: declare `weakHashStorage` volatile (as `CopyOnWriteArrayList` does).

**Explanation and story.** Corrected in place: the brief no longer says "many threads"; the iteration paragraph now
says what the stale size does to an iterator and that it was not run; a `### Why this is a bug` section gives the
contract and the GP-361 history; the last paragraph says which execution Lincheck prints. `stories/F1.json` was
already right (`--check-story`: 0 problems).

## F2. `AsyncReference`: two concurrent `addChangeListener` calls lose one listener

**Source.** `AsyncReference.java:276-282`: `copy = new ArrayList<>(listeners)` (277) and `copy.add(listener)` (278)
run before `synchronized (this)` (279); the store `listeners = copy` (280) is under the monitor.
`removeChangeListener` is `synchronized` for its whole body (289–295); `set` reads the list under the monitor (218)
and calls the listeners after releasing it (223). The agent's explanation is correct.

**Evidence.** `classic` re-run: FAIL in 8 s (`out/verify-logs/FindingAsyncReferenceLostListenerTest.classic.log`),
same interleaving as the agent's: thread 2 reads `listeners`, copies it, adds listener 1, enters the monitor and is
switched out; thread 1 reads the same list, copies it and blocks on the monitor; thread 2 stores `[listener1]`;
thread 1 stores `[listener0]`; `set(2)` returns `[0]`. The sequential specification allows only `[0, 1]` or
`[1, 0]`. No checker artefact: it is a plain interleaving of `synchronized` code and an unlocked read, under the
mature checker. `sc` and `jmm` FAIL too (agent's logs).

**Contract.** `AsyncReference.java:30` "An observable reference useful for asynchronous computations";
`:40-43` "The first is to listen for all changes. This follows the listener pattern. When the value changes, i.e.,
is set to a value different than the current value, all change listener are invoked". Every other method takes the
monitor; `set` calls the listeners "without the lock" (217). The class itself calls its listener methods from
several threads: `DebouncedAsyncReference.State` registers with `from.addChangeListener(this)` (409) and removes
itself in `run()` (426), which is registered with `AsyncUtils.CLEANER` (437), a `java.lang.ref.Cleaner`
(`AsyncUtils.java:28`) that runs it on its own thread. In-repo clients: `DebuggerTraceManagerServicePlugin`
(`addSaveTracesByDefaultChangeListener`, line 1282) and `JdiEventHandler.addStateListener` (line 84) (fetched at
the commit). No explicit "thread-safe" sentence.

**Severity: high.** An update is lost: a registration that returned normally is dropped, and that listener misses
every later change (compare run 1's F84, Tomcat, high). The same race lets a slower `addChangeListener` undo a
concurrent `removeChangeListener` (for example the cleaner's), which resurrects a removed listener (code reading,
not run).

**Upstream.** Not found: issue search `AsyncReference` finds only the unrelated #2591, `addChangeListener` 0.
Unchanged on `master` (last change `14d04325`, 2025-03-25, a move into `Generic`) and in `Ghidra_12.2_build`.
Fix: move lines 277–278 into the `synchronized` block.

**Explanation and story.** Correct; I added the cleaner-thread use to the contract paragraph of
`explanations/F2.md` and removed a `stale` mark from step 3 of `stories/F2.json` (that read is not stale: no newer
write exists yet). `--check-story`: 0 problems.

## F3. `AsyncReference.addChangeListener` throws `NullPointerException` next to a concurrent `removeChangeListener`

**Source.** `removeChangeListener` (holding the monitor) runs `new ArrayList<>(listeners)` (290). For an empty list
the JDK 17 constructor (`ArrayList.java:180-192`) stores `elementData = EMPTY_ELEMENTDATA` (190); `copy.remove`
stores nothing for an absent listener; the nested `synchronized (this)` (292) is re-entrant; `listeners = copy`
(293) is a plain store. `addChangeListener` reads `listeners` without the monitor (277) and copies it:
`toArray()` reads `elementData` (`ArrayList.java:369`), and `Arrays.copyOf(null, 0)` throws. The `jmm` graph
(re-run) shows exactly this: T0 reads `listeners` from T1's store at line 293 and `elementData` from the allocation
(`null`).

**Checker artefacts.** Two threads, no relayed visibility, no read-back of an own write, no failing read in a
concurrent JDK class (`ArrayList` is not one), no unmodelled fence, the list is created inside the execution.

**Why HotSpot can do it, and where the agent was wrong.** The agent wrote "C1/C2". I read the lock code of JDK 17
on AArch64:
- C1: the nested `synchronized (this)` runs `C1_MacroAssembler::lock_object` (`c1_MacroAssembler_aarch64.cpp:90-122`);
  its `cmpxchgptr` fails on the mark word that the outer lock already holds, and a failing `cmpxchgptr` issues
  `membar(AnyAny)` = `DMB ISH` (`macroAssembler_aarch64.cpp:2516-2521` with LSE, `:2539-2540` without). That full
  barrier sits between the `elementData` store and the `listeners` store: new `herd/AsyncRefListenersPublish-c1.litmus`
  **Never**.
- Interpreter: a `DMB ISHST` at every `return` of a void method, the `ArrayList` constructor included
  (`templateTable_aarch64.cpp:2202-2206`), and the same failing-CAS barrier in its lock code
  (`interp_masm_aarch64.cpp:781`, `cmpxchg_obj_header` → `cmpxchgptr`):
  `herd/AsyncRefListenersPublish-interp.litmus` **Never**.
- C2: no constructor-exit barrier (`ArrayList` writes no final field; `parse1.cpp:1000-1004`); the nested lock is
  either eliminated (`EliminateNestedLocks`) or its `fast_lock` makes a failing `cmpxchg` with no barrier
  (`aarch64.ad:3840-3861`), which on Arm is a load with acquire semantics only; `membar_acquire_lock` is elided on
  AArch64 (`aarch64.ad:8585`). `herd/AsyncRefListenersPublish.litmus` (lock eliminated) **Sometimes**, new
  `herd/AsyncRefListenersPublish-c2lock.litmus` (failing `CASAL`) **Sometimes**.

JAM21: `herd/AsyncRefListenersPublish.java.litmus` **Sometimes**; x86-TSO: **Never**. The comment of
`herd/AsyncRefListenersPublish.litmus` now says C2 only.

**Evidence independent of the relaxed model.** `classic` PASS (5000 invocations) and `sc` PASS (4 executions,
exhausted), re-run; JAM21 and the Arm model (C2 code) Sometimes.

**Contract.** As F2: registering a listener must not throw, and the cleaner thread calls `removeChangeListener`
while any other thread may call `addChangeListener`. The outcome (an exception from `addChangeListener`) matches no
sequential order.

**Severity: high.** A core operation throws and the listener is not registered. It needs a C2-compiled
`removeChangeListener` on a weakly ordered CPU and a reader in a window of a few instructions.

**Upstream.** As F2. Same root cause as F2 (line 277 reads `listeners` outside the monitor); the same one-line move
fixes both. Making `listeners` volatile would fix F3 only.

**Explanation and story.** Corrected: the brief, the "why" section and the last paragraph now say C2, with the
reason C1 and the interpreter are safe; step 4 mentions the re-entrant lock; the cleaner-thread use was added.
`stories/F3.json`: step 3 mentions the re-entrant lock, the outcome mentions C2. `--check-story`: 0 problems.

## Tool gaps

**1. Static set initialised inside an explored execution** (agent: consistent with L20). In the agent's first-run
log (`out/logs/first-run/FindingCowWeakSetSizeTest.jmm.log`, third `explore()` pass) the test helper's
`cowAllowed.contains("false/0")` returned `false` for the top-level `setOf("false/0", "true/1", "false/1")`: the
graph reads the bucket's node with the right hash and a key shown as `Object#18`, and `String.equals` gives `false`.
On a JVM that lookup cannot fail, so the failure is the checker's. The file class, and the set, were initialised
inside the first explored execution, of a pass that restarted one execution (`#Restarted = 1`).
I reduced it to `tests/ToolGapStaticSetTest.kt` (no library code: a top-level set of all four outcomes of a
store-buffering block, initialised in pass 1, looked up in passes 2 and 3): `jmm` **PASS**
(`out/verify-logs/ToolGapStaticSetTest.jmm.log`, every pass 4 executions, no failed lookup). So the defect is real
but not reproduced in isolation; the trigger probably needs more (the restart, or the ghidra classes initialised in
the same execution). Closest catalogued defects: L20 (static state across executions, open) or L16 (objects created
by class initialisers inside tested code, partly fixed). Not a regression of a defect `GUIDE-RUN3.md` §1 lists as
fixed. The agent's current test compares strings directly and is not affected.

**2. `sc`/`jmm` TIMEOUT** on random scenario 4 of `ThreadSafeListenerStorageTest` (agent: L26). The logs show both
checkers finishing the custom scenario and random scenarios 2–3 and timing out in scenario 4; `classic` passes all
scenarios. Lock-heavy code copying a `HashSet` per mutation: L26 (open). Not re-run. The structure keeps the
verdict NO-FINDING (partial).

## Not examined

The agent's "observations from reading" (`CopyOnWrite.AbstractCowMap.computeIfAbsent`, `AsyncLazyMap.putFuture`,
`AsyncLazyValue.request`, `CachingPool.disposeCachedItems`) are not candidates and were not verified.

## Runs made by the verifier

All with `HUNT_LOG_DIR=repos/ghidra/out/verify-logs`, checker timeout 120 s.

| # | Call | Result |
|---|---|---|
| 1 | `hunt-run FindingAsyncReferenceLostListenerTest classic` | FAIL, 8170 ms, `set(2): [0]` |
| 2 | `hunt-run FindingAsyncReferenceNpeTest jmm` | FAIL, 7286 ms, `addListener(0): NullPointerException` |
| 3 | `hunt-run FindingCowWeakSetSizeTest jmm` | FAIL, 14607 ms, 13 executions, `true/0`×3 |
| 4 | `hunt-run FindingAsyncReferenceNpeTest classic` | PASS, 19280 ms, 5000 invocations |
| 5 | `hunt-run FindingAsyncReferenceNpeTest sc` | PASS, 6521 ms, 4 executions, exhausted |
| 6 | `hunt-run FindingCowWeakSetSizeTest sc` | PASS, 5780 ms, 3 executions, exhausted |
| 7 | `hunt-run FindingCowWeakSetSizeTest classic` | PASS, 27016 ms, 5000 invocations |
| 8 | `hunt-compile` (adds `tests/ToolGapStaticSetTest.kt`) | compiled 7 files |
| 9 | `hunt-run ToolGapStaticSetTest jmm` | PASS, 8954 ms |

herd7 (free): all ten agent files re-run with the agent's results; two new files
(`AsyncRefListenersPublish-c1.litmus` Never, `AsyncRefListenersPublish-c2lock.litmus` Sometimes).
