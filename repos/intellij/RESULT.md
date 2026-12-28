# JetBrains/intellij-community — sources of `master` at c181c0d211ffb72f336f54d51deb5b4ed26e9ade (no Maven artifact)

Scout pass: 10 `hunt-*` calls (all used), 3 structures, no jcstress.
The platform artifacts are not on Maven Central, so the sources were downloaded from GitHub at the commit above
(2026-11-18) and built with `hunt-javac`:
16 upstream Java files, byte-identical (`java-src/`, checked with `cmp` against the copies in `upstream/`),
2 upstream Kotlin files, byte-identical (`tests/upstream-kotlin/`, compiled together with the tests because
`hunt-javac` handles Java only), and 11 stub files (see Notes). JDK 17.

## Scope

All targets named in the brief exist at this commit; I read them and the neighbouring utility classes first
(`platform/util`, `platform/util/concurrency`, `platform/util/base`, `platform/util-ex`, `platform/ijent`).
Very little of this code touches shared memory without a volatile, atomic or locked access, so only one of the
three structures is a relaxed-memory target; the other two were chosen as the platform's own (not ported)
concurrent designs.

Tested (3 structures):

1. **Bit sets** — `com.intellij.util.containers.ConcurrentBitSetImpl` ("Thread-safe version of the
   {@code java.util.BitSet}"; writers `synchronized`, words written with `VarHandle.setVolatile`, readers lock-free
   through the volatile `array` field and `VarHandle.getVolatile`) and `ConcurrentThreeStateBitSetImpl` built on it
   (`get` is two unlocked bit reads). → F1.
2. **`com.intellij.openapi.util.AtomicClearableLazyValue`** — the thread-safe flavour of `ClearableLazyValue`
   (`ClearableLazyValue.createAtomic`): `getValue()`/`drop()` are synchronized, `isCached()` is
   "Not synchronized on purpose to avoid freezes" and reads the **non-volatile** field `ClearableLazyValue.myValue`.
   The only plain racy access I found in a class that claims thread safety and can be compiled alone. → F2.
3. **`com.intellij.util.containers.LockFreeCopyOnWriteArrayList`** — "This class implements a [List] which is
   thread-safe to modify and iterate."; a volatile array replaced by `compareAndSet` (through `VarHandleWrapperImpl`).
   Volatile/CAS only, so it cannot differ between `sc` and `jmm`; tested once for linearizability, plus its
   sequential `List` contract. → F3.

Read, not tested:

- `EventDispatcher` — racy lazy initialisation of a `java.lang.reflect.Proxy` through a plain field ("benign race").
  It is the one place where relaxed memory can matter for real, but the checker cannot see inside the JDK proxy;
  recorded as candidate C1 from the source and herd7 only.
- `ConcurrentIntObjectHashMap`, `ConcurrentLongObjectHashMap`, `ConcurrentLongIntHashMap`, `ConcurrentLongLongHashMap`,
  `com.intellij.concurrency.ConcurrentHashMap`: ports of Doug Lea's `ConcurrentHashMap` (120–260 KB each); the table,
  node, counter and tree-bin fields are volatile as in the original, and table slots are accessed with volatile
  get/set/CAS (in the last class with `getAcquire`/`setRelease`, `ConcurrentHashMap.java:737`, `:746`, like the JDK).
  Category 4 of GUIDE §3a, and the JDK original is covered by the `jdk` agent.
- `ConcurrentFactoryMap` (delegates to `java.util.concurrent.ConcurrentHashMap`), `AtomicFieldUpdater` (a thin
  `VarHandle` wrapper: `compareAndSet`, `getVolatile`, `setVolatile`), `ConcurrentList` (an interface),
  `ConcurrentPackedBitsArrayImpl` (compiled, not tested: one `getWord` per read, one locked `changeWord` per write).
- `ConcurrentBitSetImpl.cardinality()` (`:231`) and `toIntArray()` (`:279`) read the words with plain array reads;
  left out because the class Javadoc says the aggregate methods "reflect transient states".
- `AtomicNotNullLazyValue`, `AtomicNullableLazyValue`, `VolatileNullableLazyValue`, `LazyInitializer`,
  `SynchronizedClearableLazy`, `RecursionPreventingSafePublicationLazy`, `ResettableLazy`: volatile or
  `AtomicReference` state, nothing plain. `NotNullLazyValue.lazy`, `ClearableLazyValue`, `NullableLazyValue`
  ("Non-thread safe version of nullable lazy value"): plain fields, but no thread-safety promise — out of scope.
- `ConcurrentRefHashMap` and the other weak/soft maps (GC-dependent), the page cache and `util/storages`
  (off-heap), `platform/ijent` `StripedList`/`IjentStatCounter` (statistics, "weakly consistent" by its own comment),
  `MRUFileNameCache` (a racy array of final-field entries; needs VFS/telemetry classes).

## Results

Random-scenario classes: 8 random scenarios, 2 threads × 2 operations, 1 before, 1 after, at most 1000 executions each,
plus the custom scenarios named below. `Finding…` classes: custom scenarios only, unless stated.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingThreeStateBitSetGetClearTest | com.intellij.util.containers.ConcurrentThreeStateBitSetImpl | custom: `set(0,true)`; `clear()` ‖ `get(0)` | FAIL | FAIL | FAIL | BUG-SC candidate (F1) |
| FindingThreeStateBitSetTornGetTest | com.intellij.util.containers.ConcurrentThreeStateBitSetImpl | custom: `set(0,true)`; `set(0,null)`,`set(0,false)` ‖ `get(0)`,`get(0)` (8 random scenarios of set/get/compareAndSet follow it and were not reached) | FAIL | FAIL | FAIL | BUG-SC candidate (F1, second scenario) |
| ConcurrentBitSetTest | com.intellij.util.containers.ConcurrentBitSetImpl | set(i), clear(i), get(i), clear(); 1 custom + 8 random | not run | not run | PASS | NO-FINDING |
| FindingAtomicClearableLazyIsCachedTest | com.intellij.openapi.util.AtomicClearableLazyValue | custom: `getValue()` ‖ `isCached()`,`isCached()` | PASS | PASS | FAIL | JMM-SPEC-ONLY candidate (F2) |
| AtomicClearableLazyValueTest | com.intellij.openapi.util.AtomicClearableLazyValue | getValue, isCached, drop; 8 random | not run | PASS | FAIL | JMM-SPEC-ONLY candidate (F2) |
| com.intellij.util.containers.LockFreeCowListTest | com.intellij.util.containers.LockFreeCopyOnWriteArrayList | add, add(0,e), addIfAbsent, remove(Object), contains, indexOf, size, snapshot (= toString), clear; 2 custom + 8 random | not run | not run | PASS | NO-FINDING |
| com.intellij.util.containers.FindingLockFreeCowListRemoveTest | com.intellij.util.containers.LockFreeCopyOnWriteArrayList against `java.util.ArrayList` as the specification | custom: `add(1)`,`add(2)`,`add(1)`; `remove(1)` ‖ `snapshot()`; `snapshot()` (= toString) | FAIL | FAIL | FAIL | BUG-SC candidate, sequential (F3) |
| — (no test) | com.intellij.util.EventDispatcher | — | not run | not run | not run | candidate C1, source and herd7 only |

Every FAIL above is an "Invalid execution results" report of Lincheck; no run ended in an internal error, a crash or a
timeout. All 16 test runs took 1.8–3.4 s each.

## Findings

All entries are *candidates* for the lead to re-verify.

### F1. `ConcurrentThreeStateBitSet.get` tears the (status, value) pair: it returns `false` for an index that only ever held `true` — BUG-SC (candidate)
- Tests: `tests/FindingThreeStateBitSetGetClearTest.kt`, `tests/FindingThreeStateBitSetTornGetTest.kt`;
  logs: `out/logs/FindingThreeStateBitSetGetClearTest.{classic,sc,jmm}.log`,
  `out/logs/FindingThreeStateBitSetTornGetTest.{classic,sc,jmm}.log`.
- Scenario 1 and observed results (all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | setTrue(): void | |
  | clear(): void | get(): false |

  Sequentially `get` returns `true` (before the clear) or `null` (after it); `false` was never stored.
- Scenario 2 (no `clear`; 0 = `null`, 1 = `false`, 2 = `true`; all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | set(2): void | |
  | set(0): void | get(): false |
  | set(1): void | get(): null |

  `false` is stored after `null`, yet the reader sees `false` and then `null`: not linearizable.
- Explanation (file:line in `ConcurrentThreeStateBitSetImpl.kt` and `ConcurrentBitSetImpl.java`).
  An index `i` is kept as two bits of the underlying `ConcurrentBitSet`: status bit `2i`, value bit `2i+1`.
  `get` (`ConcurrentThreeStateBitSetImpl.kt:37-40`) takes no lock and calls the bit set twice —
  `val status = bitSet[statusBit(bitIndex)]` (`:38`), then `bitSet[valueBit(bitIndex)]` (`:39`).
  Each call is `ConcurrentBitSetImpl.getWord` (`ConcurrentBitSetImpl.java:149-154`): a **volatile** read of the field
  `array` (`:152`) and a **volatile** (`VarHandle.getVolatile`) read of one word (`:153` → `:95`).
  `clear` (`kt:27-31`) → `ConcurrentBitSetImpl.clear()` (`java:134-139`) replaces the array with a **volatile** write,
  `array = new int[32]` (`:137`), under both monitors.
  `set` (`kt:7-17`) writes the value bit and then the status bit in two separate locked `changeWord` calls
  (`VarHandle.setVolatile`, `java:85`); `set(i, null)` clears only the status bit (`kt:10`).
  So the reader can combine the status bit of one state with the value bit of another.
  Graph of `FindingThreeStateBitSetGetClearTest.jmm.log`: `T1:8` reads `array` = `int[]#5`, `T1:12` reads
  `int[]#5[0]` = 3 (status 1); `T0:54` writes `array` = `int[]#9` (the clear); `T1:16` reads `array` = `int[]#9`,
  `T1:20` reads `int[]#9[0]` = 0 → `false`.
  Every racing access is volatile or locked: this is a plain interleaving bug, not a relaxed-memory one
  (`sc` and `classic` fail the same way).
  Both bits of an index are in the same `int` word, so a single `getWord` would return a consistent pair (not tested).
- Contract. `ConcurrentThreeStateBitSet.kt:6-9`: "Concurrent bit set with support for null values based on
  {@link com.intellij.util.containers.ConcurrentBitSet}"; `get` (`:28-35`): "Returns the value of the bit with the
  specified index."; `clear` (`:39-41`): "Set all values of set to null".
  `ConcurrentBitSet.java:12`: "Thread-safe version of the {@code java.util.BitSet}"; its only caveat (`:16-19`) is
  about "aggregate status methods including {@code cardinality}, {@code nextClearBit}, {@code nextSetBit}".
  The documentation does not use the word "linearizable"; scenario 1 does not need it — `false` is a value the index
  never held and no operation was storing. Scenario 2 is a violation only if `get` is read as atomic.
- Effect upstream. The only user is `CachingProjectIndexableFilesFilter`
  (`platform/indexing-impl/backend/src/com/intellij/util/indexing/projectFilter/CachingProjectIndexableFilesFilter.kt`):
  `containsFileId` returns any non-null result of `get` (`_fileIds[fileId]?.let { return it }`, `:26`) and
  `resetFileIds()` is `fileIds.clear()` (`:65-67`, called from `FilesFilterScanningHandler.scanningStarted` on a full
  update). A torn read makes `containsFileId` answer "not indexable" for an indexable file.
  Exposure is small: this filter is chosen only with registry `persistent.index.files.filter.enabled=false` and
  `caching.index.files.filter.enabled=true` (`ProjectIndexableFilesFilterHolder.kt:75-77`); the defaults at this commit
  are `true` and `false` (`platform/util/resources/misc/registry.properties:1982-1984`), and the holder hands the filter
  out only when no scan is in progress (`:87-92`), so a reader must have obtained it before the scan started.
- Hardware: not attempted (scout mode). No relaxed memory is needed; the `classic` checker runs on real memory.
- Upstream: the class dates from commit ff7cb971c2 (2023-11-29, "Implement ConcurrentThreeStateBitSet"); `get` is
  unchanged since (checked in the three later commits of the file). GitHub code search finds no test for the class
  and no other user. YouTrack was not searched.
- Verified: three checkers on two scenarios, trace explained line by line, contract quoted, upstream user read.
  Not verified: a run on real threads; whether a reader can really hold the filter across `resetFileIds()`.
- Confidence: high that the behaviour is real; low that it is observed in a default installation.

### F2. `AtomicClearableLazyValue.isCached()` reads a non-volatile field without the monitor: `true`, then `false`, with no `drop()` — JMM-SPEC-ONLY (candidate)
- Tests: `tests/AtomicClearableLazyValueTest.kt` (classes `FindingAtomicClearableLazyIsCachedTest` and
  `AtomicClearableLazyValueTest`); logs: `out/logs/FindingAtomicClearableLazyIsCachedTest.{jmm,sc,classic}.log`,
  `out/logs/AtomicClearableLazyValueTest.{jmm,sc}.log`; herd7: `herd/LazyIsCachedCorr.java.litmus`,
  `herd/LazyIsCachedCorr.litmus`.
- Scenario and observed results (`jmm` only; the random-scenario class was minimized by Lincheck to the same one):

  | Thread 1 | Thread 2 |
  |---|---|
  | getValue(): 1 | isCached(): true |
  | | isCached(): false |

- Explanation. `ClearableLazyValue.myValue` is a **plain** field (`ClearableLazyValue.java:30`).
  `AtomicClearableLazyValue.getValue()` is synchronized and stores it with a plain write under the monitor
  (`ClearableLazyValue.java:45`; graph event `T0:17: Write Plain …myValue write=Integer#4(1)` between `Lock`/`Unlock`).
  `AtomicClearableLazyValue.isCached()` (`AtomicClearableLazyValue.java:15-19`) is deliberately not synchronized and
  does a **plain** read (`ClearableLazyValue.java:52`): `T1:6` reads the written value (`rf: T0:17`), `T1:12` reads
  `null` from the initial state (`rf: T-1:0`).
  The reader takes no lock, so nothing orders the write before either read; two plain reads of one field may see the
  writes out of order (read-read incoherence). `sc` passes for both classes, `classic` passes for the finding class.
- Contract. There is none for this method beyond its Javadoc, "Not synchronized on purpose to avoid freezes."
  The class Javadoc is only "Use {@link com.intellij.util.concurrency.SynchronizedClearableLazy} instead."
  **The documentation does not promise what the test assumes** (that `isCached()` is atomic with respect to
  `getValue()`/`drop()`, or monotonic while nobody drops). What is wrong in the code is narrower: the field read
  outside the monitor is not volatile, so the JMM also allows `isCached()` to keep returning a stale answer
  (for example in a loop that waits for the value; not tested).
- herd7: JAM21 `Sometimes` (`LazyIsCachedCorr.java.litmus`); AArch64 `Never` for two plain loads against one plain
  store (`LazyIsCachedCorr.litmus`) — the outcome needs the JIT to reorder or reuse the two loads.
  By the hunt's precedent for read-read incoherence on a plain field this is JMM-SPEC-ONLY; under the wording of
  GUIDE §6 it could be BUG-JMM-WEAK if a contract were violated, which it is not.
- Hardware: not attempted (no jcstress in scout mode; not observable without compiler help).
- Upstream: commit 5da7442d58 (2022-01-17, "add missing isCached override") made `isCached` synchronized;
  da5b8a1041 (2022-03-01, "add missing isCached override 2", "EA-459981 - F: AtomicClearableLazyValue.isCached")
  removed `synchronized` again and added the comment; the field stayed non-volatile.
  GitHub code search (not exhaustive) shows no remaining caller of `ClearableLazyValue.createAtomic` and no subclass
  of `AtomicClearableLazyValue` inside the repository; it is public API, superseded by `SynchronizedClearableLazy`,
  which keeps the value in an `AtomicReference`.
- Verified: `jmm` FAIL / `sc` PASS on two classes, `classic` PASS on the minimized one, explained from the source,
  both herd7 models. Not verified: any real JVM showing it.
- Confidence: high that the JMM allows it; low that it matters in practice.

### F3. `LockFreeCopyOnWriteArrayList.remove(Object)` removes the last occurrence, not the first — BUG-SC, sequential (candidate)
- Test: `tests/FindingLockFreeCowListRemoveTest.kt`;
  logs: `out/logs/com.intellij.util.containers.FindingLockFreeCowListRemoveTest.{classic,sc,jmm}.log`.
- Scenario and observed results (specification: `java.util.ArrayList`; all three checkers):

  | Thread 1 | Thread 2 |
  |---|---|
  | add(1): true | |
  | add(2): true | |
  | add(1): true | |
  | remove(1): true | snapshot(): [1, 2, 1] |
  | snapshot(): [1, 2] | |

  `java.util.ArrayList` (and `CopyOnWriteArrayList`) end with `[2, 1]`. No concurrency is involved: the second thread
  only reads.
- Explanation. `remove(Object)` (`LockFreeCopyOnWriteArrayList.java:406-408`) builds the new array in
  `createArrayRemove(elements, o)` (`:411-437`), whose loop runs from the end, `for (i = newLen; i != 0; --i)`
  (`:422`), and stops at the first match it meets, i.e. the one with the highest index.
  The loop has been written this way since the first commit of the class (18c487bff1, 2013-01-15).
- Contract. The method's own Javadoc (`:392-404`): "Removes the first occurrence of the specified element from this
  list, if it is present. … More formally, removes the element with the lowest index <tt>i</tt> such that …";
  the same words as `java.util.List.remove(Object)`.
- Two more deviations from the `List` contract, seen with plain sequential calls and no checker
  (`SEQ-PROBE` lines of the same logs, printed after the Lincheck run):
  - `addAll(emptyList())` returns `true` (`:627-630` ignores the result of `changeAndReplace`); Javadoc `:622`:
    "@return <tt>true</tt> if this list changed as a result of the call". `CopyOnWriteArrayList` returns `false`.
  - `remove(int)` on an empty list throws `java.lang.NegativeArraySizeException` (`new Object[len - 1]`, `:381`),
    although the method is declared `throws IndexOutOfBoundsException` (`:366`) as `List.remove(int)` specifies.
    `CopyOnWriteArrayList` throws `ArrayIndexOutOfBoundsException`.
- Hardware: not applicable (sequential).
- Upstream: no test of the removal order found (GitHub code search; `ContainerUtilCollectionsTest` does not cover it).
  Whether the reverse search is intended (listeners are often removed in reverse order of registration) is not
  documented anywhere I looked; YouTrack was not searched.
- Verified: three checkers against the `ArrayList` specification, the sequential probe, source lines, quoted Javadoc.
- Confidence: high that the behaviour is as described; it only matters for lists with equal elements.

### C1. `EventDispatcher.getMulticaster()` publishes a `java.lang.reflect.Proxy` through a data race — BUG-JMM-WEAK candidate, NOT run under the checker
- No test. Evidence: source reading and herd7 (`herd/EventDispatcherProxyPublish*.litmus`).
- Code (`platform/util/src/com/intellij/util/EventDispatcher.java`): `private T myMulticaster;` (`:28`, **plain**);
  `getMulticaster()` (`:109-116`) reads it (`:110`, plain) and, when it is `null`, creates and stores the multicaster
  (`:113`, plain) under the comment "// benign race" (`:112`).
  The multicaster is `ReflectionUtil.proxy(...)` (`:80`) = `Proxy.newProxyInstance(...)`
  (`ReflectionUtil.java:611-613`), and a proxy keeps its handler in `protected InvocationHandler h;` — a **non-final**
  field (`java/lang/reflect/Proxy.java:317` in openjdk/jdk17u, assigned in the constructor at `:337`).
- Suspected execution: thread W creates the proxy (plain store of `h`) and stores it into `myMulticaster` (plain
  store); thread R reads `myMulticaster` (plain load), gets the proxy and calls a listener method on it, which loads
  `h` (plain load) and sees the default `null` → `NullPointerException` in the caller of
  `getMulticaster().someEvent(...)`. Classic unsafe publication (message passing without synchronization);
  the race is benign only for objects whose fields are final.
- herd7: JAM21 `Sometimes` (`EventDispatcherProxyPublish.java.litmus`); AArch64 `Sometimes` for
  `STR h; STR ref` ‖ `LDR ref; LDR [ref]` (`EventDispatcherProxyPublish.litmus`), `Never` when a full barrier
  separates the two stores (`…Dmb.litmus`; whether the reflective constructor call executes one on a given JDK was
  not checked); `Never` under JAM21 if the field were volatile (`…Volatile.java.litmus`).
  On x86 the hardware keeps the two stores in order (TSO), so it would also need the JIT to reorder them.
- Contract: `EventDispatcher` has no class Javadoc and promises no thread safety in words; the claim that is not
  met is the code comment "benign race". The lazy creation dates from commit 1ec406b357 (2018-10-12,
  "optimization: do not create proxy until it's really needed"); before it the field was `final` and set in the
  constructor.
- Why it was not run: the proxy is allocated, and `h` is written and read, inside uninstrumented JDK code
  (`java.lang.reflect.Proxy` and the generated proxy class), so the checker cannot produce the `null` handler.
- Confidence: high that the JMM and the Arm model allow it; low that it is ever observed (the two stores are far
  apart, and it can only happen on the first concurrent calls of one dispatcher).

## Tool gaps and limitations met
- No new checker failure: none of the 16 test runs ended in an internal error, a crash or a timeout.
  `VarHandle` accesses made through an intermediate wrapper object (`VarHandleWrapperImpl.compareAndSet`),
  `VarHandle` array-element `getVolatile`/`setVolatile` on `int[]`, `Arrays.copyOf` results published by CAS,
  `System.arraycopy`, Kotlin and Java monitors, and capturing lambdas created inside operations were all modelled
  (see the graph in `…FindingLockFreeCowListRemoveTest.jmm.log`).
- Not testable: `EventDispatcher` (C1) — a `java.lang.reflect.Proxy` is created and its handler field is accessed
  inside JDK code the checker does not instrument.
- Operations left out because of known pitfalls: index-based list operations that can run out of bounds under a
  concurrent removal (out-of-bounds array access), `sort`/`removeIf`/`toIntArray` (array `clone()`).
- A PASS log carries no exploration statistics: `ConcurrentBitSetTest` and `LockFreeCowListTest` passed `jmm` in
  2.6 s and 3.1 s (JVM start included); whether each of their scenarios was exhausted is not known.
- Suspected, from reading the checker's source only, NOT run: objects reachable from the test instance are
  registered as "external" at their first access, and the allocation event of the test instance is replayed with its
  cached initial field values (`EventLabel.kt:271-276`, `EventStructure.kt:1326-1338`), so later invocations of a
  scenario appear to operate on the library objects of the first invocation, whose real memory still holds the
  writes of earlier invocations. Reads in instrumented code come from the model, but uninstrumented code that reads
  such an object directly (`Arrays.copyOf` of an array reachable from the test instance, as in the reallocating
  branch of `ConcurrentBitSetImpl.changeWord`) would copy stale contents. For this reason `ConcurrentBitSetTest`
  stays inside the initial array; the reallocating branch (`ConcurrentBitSetImpl.java:80-88`) is untested.

## Notes
- The 10 calls: `hunt-javac` (41 classes, first attempt); `hunt-compile` (8 files, first attempt);
  `hunt-run-class` for FindingThreeStateBitSetGetClearTest, FindingAtomicClearableLazyIsCachedTest,
  LockFreeCowListTest, ConcurrentBitSetTest, FindingLockFreeCowListRemoveTest, FindingThreeStateBitSetTornGetTest;
  `hunt-run … FindingAtomicClearableLazyIsCachedTest classic`; `hunt-run-class` for AtomicClearableLazyValueTest.
  `hunt-herd` (6 litmus files) is not counted.
- Upstream files compiled unmodified — from `platform/util/src`: `LockFreeCopyOnWriteArrayList`, `ConcurrentList`,
  `VarHandleWrapper`, `VarHandleWrapperUnsafe`, `Unsafe` (all `com.intellij.util.containers`), `ClearableLazyValue`,
  `AtomicClearableLazyValue` (`com.intellij.openapi.util`); from `platform/util/concurrency/src`:
  `ConcurrentBitSet`, `ConcurrentBitSetImpl`, `ConcurrentPackedBitsArray`, `ConcurrentPackedBitsArrayImpl`,
  `ConcurrentThreeStateBitSet.kt`, `ConcurrentThreeStateBitSetImpl.kt`, `com.intellij.concurrency.VarHandleWrapperImpl`;
  from `platform/util/base/src`: `ArrayFactory`, `Function`; from `platform/util-rt/src`: `ArrayUtilRt`,
  `ReviseWhenPortedToJDK`.
- Stubs (each file starts with a `STUB` comment): `ArrayUtil`, `Functions`, `ReflectionUtil`, `ContainerUtil`
  (only the methods the structures call, bodies copied from upstream), `RecursionGuard`/`RecursionManager`
  (`markStack()` returns a stamp whose `mayCacheNow()` is always true — upstream it is false only after recursion
  prevention on the same thread, which the tests never trigger), `it.unimi.dsi.fastutil.ints.IntArrayList` (used only
  by `ConcurrentBitSet.readFrom`, not exercised) and four `org.jetbrains.annotations` types (the annotations jar on
  the Lincheck classpath, 23.0.0, has no `ApiStatus.Obsolete`).
- At run time the `VarHandle` flavour of `VarHandleWrapper` was in use (`VarHandleWrapperImpl`, visible in the logs),
  as upstream on JDK 9+; the `Unsafe` flavour was compiled but never initialised.
- `LockFreeCopyOnWriteArrayList` is package-private, so its two test classes are in package
  `com.intellij.util.containers` and call the constructor directly instead of `ContainerUtil.createLockFreeCopyOnWriteList()`.
- `CountingLazyValue` (the test's subclass of `AtomicClearableLazyValue`) counts computations in a plain field that
  is touched only inside `compute()`, i.e. under the lazy value's monitor.
- `upstream/` holds the files I downloaded for reading, with their repository paths
  (and `upstream/_openjdk-jdk17u/java/lang/reflect/Proxy.java` for C1); nothing there is compiled.
- No WRONG-TEST: no test was changed after its first run.
