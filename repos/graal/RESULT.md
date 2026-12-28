# oracle/graal — org.graalvm.sdk:collections:25.6.5.1, org.graalvm.truffle:truffle-api:25.6.5.1 (and org.graalvm.polyglot:polyglot:25.6.5.1 for reading)

JDK 17: the class files of all three jars are version 61. 25.6.5.1 is the newest release on Maven Central
(published 2026-11-24). The files of both findings are identical in the pinned upstream commit
`cb5e6e35f7025d8f3bf004aaf2079bd5be7f1dae` and on `master` (12 Dec 2026), checked with `raw.githubusercontent.com`:
`AbstractTruffleString.java` and `AssumedValue.java`.
17 of the 18 `hunt-*` calls were used (1 fetch, 4 compiles, 9 `hunt-run-class` runs, 3 explicit `classic` runs). No jcstress
run: both candidates need store-store reordering, which x86 does not do.

## Scope
oracle/graal is the GraalVM monorepo: the Graal compiler, Native Image, Truffle and the languages built on it. Most of
it is not published as libraries. The brief points to the two modules that are: the GraalVM SDK collections and the
Truffle API. `truffle-api` 25.6.5.1 also contains the polyglot engine (`com.oracle.truffle.polyglot`), the host
interop layer, the object model and the polyglot-isolate glue.

Survey: the §2 grep over the three sources jars (1,043 files), then the relaxed-access grep (`lazySet|setRelease|
getAcquire|getOpaque|VarHandle|FieldUpdater`) and a grep for comments about races (`racy|benign|piggyback|
intentionally not volatile|double-checked`). Generated `*Gen`/`*Factory` classes were skipped. They rank first by
count, but only because of names that match the pattern: `TruffleStringFactory.java` has 1,537 matching lines,
mostly the type `InlinedConditionProfile` (2,297 occurrences) and `UnsafeAccessedField` (112).

Four structures, in the order of `GUIDE.md` §3a:

- **`TruffleString` lazy materialization** (category 2: publication of a freshly filled array through a plain field).
  A string from `FromLongNode` or `ConcatNode` with `lazy = true` computes its bytes on first use. It stores the new
  `byte[]` in the plain field `LazyLong.bytes` or `AbstractTruffleString.data`. The authors call the race intended
  (`AbstractTruffleString.java:1377-1378`, `1383-1384`). Tested with `readByte` from two threads: lazy `fromLong` (the
  finding test) and lazy `concat` (a second witness of the same code).
- **`com.oracle.truffle.api.utilities.AssumedValue`** (category 2: plain field said to behave as volatile). The value is
  a plain field. `set` writes it before the `getAndSet` of the volatile assumption. Tested with message passing: an
  object prepared and then published with `set`.
- **`org.graalvm.collections.LockFreePrefixTree`** (category 4, the brief's first hint). A lock-free trie on
  `AtomicReferenceArray` and a field updater: linear children arrays, then a hash table that grows by freezing. Tested
  three ways. Random scenarios over `at(k).incValue()`/`value()` and a two-level path. The linear-to-hash conversion by
  two threads. The freezing hash-table growth by two threads (all keys hash to slot 0 of a 16-slot table, so the twelfth needs more than
  `MAX_HASH_SKIPS` = 10 skips).
  Allocator: `HeapAllocator`.
- **`org.graalvm.collections.SeqLockPrefixTree`** (category 3: seqlock). Lock-free lookups under a seqlock, with plain
  array slots behind volatile array references and a `synchronized` slow path. Tested with random scenarios and a
  reader racing the writer's array growth.

Threading contracts:
- `LockFreePool`: "Both operations are lock-free and linearizable -- this data structure is intended for use by multiple
  threads" (`LockFreePool.java:56-57`).
- `LockFreePrefixTree`: "Thread-safe and lock-free prefix-tree implementation" (`LockFreePrefixTree.java:56`).
- `SeqLockPrefixTree`: "Thread-safe prefix-tree implementation" (`SeqLockPrefixTree.java:50`).
- `AssumedValue` and `TruffleString`: see the findings.

Left out: see the inventory. In short:
- Most of the polyglot engine, instrumentation, debugger, sandbox and logging code needs a running polyglot engine and
  a language. That cannot be replaced by a small fake.
- `EconomicMap`/`EconomicSet` are documented as "not synchronized" (`EconomicMap.java:63-64`).
- `MutableTruffleString` is documented as "not thread-safe" (`MutableTruffleString.java:62`).
- The object model (`DynamicObject`, `Shape`) did not fit the budget of four structures.

The Truffle runtime is the fallback `DefaultTruffleRuntime`: `TruffleWarmUp` in
`tests/FindingTruffleStringLazyLongTest.kt` sets `truffle.UseFallbackRuntime=true`. It also initializes the Truffle
classes before Lincheck runs. No stubs: everything runs from the published jars.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.oracle.truffle.api.strings.TruffleString` / `AbstractTruffleString` (lazy `LazyLong`, `LazyConcat`) | lazy init | plain field `LazyLong.bytes` / `data`, racy materialization "to de-duplicate" | `tests/FindingTruffleStringLazyLongTest.kt`, `tests/TruffleStringLazyConcatTest.kt` |
| `com.oracle.truffle.api.utilities.AssumedValue` | other | plain `value` + `getAndSet` of a volatile `Assumption` | `tests/FindingAssumedValuePublicationTest.kt` |
| `org.graalvm.collections.LockFreePrefixTree` | map | CAS on `AtomicReferenceArray` slots, `AtomicReferenceFieldUpdater` on `children`, freezing growth | `tests/LockFreePrefixTreeTest.kt`, `tests/LockFreePrefixTreeGrowTest.kt`, `tests/LockFreePrefixTreeFreezeTest.kt` |
| `org.graalvm.collections.SeqLockPrefixTree` | map | seqlock (volatile `long`), volatile array references with plain slots, `synchronized` writer | `tests/SeqLockPrefixTreeTest.kt`, `tests/SeqLockPrefixTreeGrowTest.kt` |
| `org.graalvm.collections.LockFreePool` | pool | Treiber stack, CAS on `AtomicReference`, final node fields | no: CAS only, a fresh node per `add` (no ABA, no plain state); budget |
| `org.graalvm.collections.LockFreePrefixTree.ObjectPoolingAllocator` | pool | `LockFreePool`s + `Atomic*` miss counters + housekeeping thread with `wait(timeout)` | no: starts a thread with a timed wait in its constructor (pitfall of `GUIDE-RUN3.md` §6) |
| `com.oracle.truffle.api.utilities.CyclicAssumption` | other | `getAndSet` of a volatile field, then invalidation of the old assumption | no: all accesses volatile/atomic, and only the thread that swapped an assumption out invalidates it |
| `com.oracle.truffle.api.impl.DefaultAssumption` (`AbstractAssumption`) | other | one volatile `boolean` | no: a single volatile flag |
| `com.oracle.truffle.api.strings.TruffleString` transcoding cache ring (`cacheInsert`, `next`) | cache | plain `next` field, CAS through `NEXT_UPDATER` (`TruffleString.java:297-333`), plain reads while walking the ring | no: budget. The reader reaches every field through an address dependency on the CAS-published entry |
| `com.oracle.truffle.api.strings.AbstractTruffleString.hashCode` | lazy init | plain `int` cache (lines 131, 394) | no: idempotent `int`, the `java.lang.String` idiom |
| `com.oracle.truffle.api.strings.AbstractTruffleString.NativePointer` | lazy init | plain `byte[] bytes` + `volatile boolean byteArrayIsValid` (lines 1513-1514), a copy of native memory | no: native memory, not modelled |
| `com.oracle.truffle.api.object.DynamicObject` / `Shape` (shared shapes) | state machine | plain `shape` field, `VarHandle.storeStoreFence()` before `setShape` (`DynamicObjectSupport.java:56-62`), extension arrays via `Unsafe` | no: budget; needs a full object-model setup (layout, shapes, generated libraries) |
| `com.oracle.truffle.api.object.TrieTransitionMap`, `Shape` transitions/leaf assumptions | map | CAS on volatile references to persistent tries (`TrieTransitionMap.java:58-140`, `Shape.java:884, 1453`) | no: copy-on-write CAS only; budget |
| `com.oracle.truffle.api.object.Location` (final assumptions) | lazy init | CAS through a `VarHandle` (`Location.java:888, 915`) | no: CAS only |
| `com.oracle.truffle.api.nodes.RootNode` (lazy lock) | lazy init | `ReentrantLock` created on demand, CAS through `LOCK_UPDATER` (lines 135-139) | no: CAS-published lock, nothing plain |
| `com.oracle.truffle.api.impl.ThreadLocalHandshake` | scheduler | synchronized `WeakHashMap` of safepoints, AQS-style latch (lines 88, 136, 251) | no: needs the engine's threads and safepoint machinery; weak references |
| `com.oracle.truffle.polyglot.PolyglotContextImpl`, `PolyglotEngineImpl`, `PolyglotThreadLocalActions` | state machine | `synchronized`, volatile state, condition waits | no: needs a running polyglot engine and a language |
| `com.oracle.truffle.polyglot.WeakAssumedValue` | other | CAS on a volatile profile holding a `TruffleWeakReference` | no: GC-dependent |
| `com.oracle.truffle.polyglot.isolate.SymbolTable` (`Source`, `Symbol`, `Sink`) | registry | plain `pending` flag "intentionally not volatile" (lines 94-102), CAS `active` counter, `synchronized` sink with volatile array | no: the source and the sink live in different isolates (separate native-image heaps); the flag protocol crosses JNI/C-entry-point transitions that Lincheck cannot model |
| `com.oracle.truffle.api.debug.Breakpoint`, `DebuggerSession`, `SteppingStrategy` | state machine | `synchronized`, volatile fields | no: needs the debugger instrument and an engine |
| `com.oracle.truffle.api.instrumentation.InstrumentationHandler`, `EventBinding` | listeners | `synchronized`, `CopyOnWriteList`, volatile flags, `AtomicReference.getAndSet` | no: needs an engine |
| `com.oracle.truffle.api.TruffleLogger` | other | `synchronized (childrenLock)`, volatile level caches | no: needs an engine and log handlers |
| `com.oracle.truffle.api.profiles.*` (`CountingConditionProfile`, `LoopConditionProfile`, ...) | counter | plain `@CompilationFinal` counters, racy | no: profiles are approximate by design |
| `com.oracle.truffle.api.bytecode.debug.HistogramInstructionTracer` | counter | `AtomicLong[]` counters, volatile per-thread cache | no: statistics |
| `com.oracle.truffle.api.memory.ByteArraySupport` (`UnsafeByteArraySupport`) | other | `byte[]` accessed as wider types through `Unsafe`, volatile/atomic variants | no: wider-type array access is not modelled (`GUIDE.md` §5) |
| `org.graalvm.collections.EconomicMap` / `EconomicSet` (`EconomicMapImpl`) | map | none (plain arrays) | no: "The implementation is not synchronized" (`EconomicMap.java:63`) |
| `com.oracle.truffle.api.strings.MutableTruffleString` | other | plain writes into the backing `byte[]` | no: "This class is not thread-safe" (`MutableTruffleString.java:62`) |
| `com.oracle.truffle.sandbox.SandboxCheckerScheduler` and its checkers (`SandboxTimeLimitChecker`, ...) | scheduler | `ReentrantLock` + `Condition`, volatile flags, executor threads | no: needs an engine and real time |

## Results
Checker timeout 120 s per method. `hunt-run-class` runs `jmm` first, `sc` only if `jmm` does not pass, `classic` only if
`sc` does not pass. The `classic` runs of the finding tests were requested explicitly (`GUIDE-RUN2.md` §2).
Invocation counts are from the logs.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingTruffleStringLazyLongTest | com.oracle.truffle.api.strings.TruffleString (lazy `fromLong`) | readByte(1) ‖ readByte(1); post readByte(0) | PASS (5000 inv.) | PASS (13 inv., exhausted) | FAIL | BUG-JMM-WEAK (F1) |
| TruffleStringLazyConcatTest | com.oracle.truffle.api.strings.TruffleString (lazy `concat`) | readByte(39) ‖ readByte(39); post readByte(0) | PASS (3000 inv.) | PASS (14 inv., exhausted) | FAIL | BUG-JMM-WEAK (F1) |
| FindingAssumedValuePublicationTest | com.oracle.truffle.api.utilities.AssumedValue | publish() ‖ observe(); post observe() | PASS (184 inv., exhausted) | PASS (4 inv., exhausted) | FAIL | BUG-JMM-WEAK (F2) |
| LockFreePrefixTreeTest | org.graalvm.collections.LockFreePrefixTree | inc, get, incPath (keys 2-5), 6 random scenarios | not run | not run | PASS (782 inv., 6/6 exhausted) | NO-FINDING |
| LockFreePrefixTreeGrowTest | org.graalvm.collections.LockFreePrefixTree | 8 inserts; inc(10), get(9) ‖ inc(11), inc(10) (linear → hash) | not run | not run | PASS (52 inv., exhausted) | NO-FINDING |
| LockFreePrefixTreeFreezeTest | org.graalvm.collections.LockFreePrefixTree | 11 colliding inserts; inc(216), get(30) ‖ inc(232), inc(216) (freezing growth) | not run (passed in v1, see Notes) | not run | PASS (200 inv., not exhausted) | NO-FINDING |
| LockFreePrefixTreeTest (v1, logs `LockFreePrefixTreeTest-v1.*`) | org.graalvm.collections.LockFreePrefixTree | freezing scenario + 8 random scenarios × 1000 | PASS (9000 inv.) | TIMEOUT (in the freezing scenario) | TIMEOUT (same) | NO-FINDING (classic) |
| SeqLockPrefixTreeTest | org.graalvm.collections.SeqLockPrefixTree | inc, get (keys 2-5), 6 random scenarios + growth scenario | PASS (3500 inv.) | TIMEOUT (scenarios 1-5 passed) | TIMEOUT (in scenario 1) | NO-FINDING (classic, partial sc) |
| SeqLockPrefixTreeGrowTest | org.graalvm.collections.SeqLockPrefixTree | inc(2..4); inc(5) ‖ get(2), get(5); post get(5) | not run | not run | PASS (80 inv., exhausted) | NO-FINDING |

## Findings

### F1. A lazily materialized `TruffleString` can show zero bytes to a second thread — BUG-JMM-WEAK
- Tests: `tests/FindingTruffleStringLazyLongTest.kt` (lazy `fromLong`) and `tests/TruffleStringLazyConcatTest.kt`
  (lazy `concat`). Logs: `out/logs/FindingTruffleStringLazyLongTest.{jmm,sc,classic}.log` and
  `out/logs/TruffleStringLazyConcatTest.{jmm,sc,classic}.log`. Write-up: `explanations/F1.md`, `stories/F1.json`.
- Scenario and results (`jmm`; `sc` and `classic` pass). The string is `fromLong(42, UTF_8, lazy = true)`:

  | Thread 1 | Thread 2 |
  |---|---|
  | readByte(1): 50 | readByte(1): 0 |
  | *after:* readByte(0): 52 | |

  Lazy `concat` of `"abcdefghijklmnopqrst"` and `"ABCDEFGHIJKLMNOPQRST"` (40 bytes, the lazy minimum of
  `TStringConstants.LAZY_CONCAT_MIN_LENGTH`): `readByte(39): 84 ‖ readByte(39): 0`, post `readByte(0): 97`.
  The string never contains a 0 byte.
- Explanation:
  - `readByte` gets the bytes from `materializeLazy` (`TruffleString.java:3761`, `AbstractTruffleString.java:1375-1390`).
  - For a `LazyLong`, `materializeLazy` reads the plain field `bytes` (line 1385). If it is null, it calls
    `NumberConversion.longToString`, which allocates a `byte[]` (line 263) and fills it with plain stores
    (`TStringOps.java:89`). `setBytes` then stores the array with a plain store (`AbstractTruffleString.java:1495`).
    `materializeLazy` returns `lazyLong.bytes`, re-read with a plain load (line 1388). The byte is read with
    `Unsafe.getByte` (`TStringUnsafe.java:198`).
  - The jmm graph shows thread 2's reads of `bytes` taking thread 1's write `T0:54` (line 1495). Its read of
    `byte[]#7[1]` takes `T0:43`, the array's allocation, so it reads the default 0. Thread 2's happens-before frontier
    contains nothing of thread 1 after the fork.
  - The lazy `concat` run has the same shape on the plain field `data`. `flatten` allocates the array (line 1404),
    copies with `Unsafe.putByte` (`TStringUnsafe.java:226`) and `setData` stores the array (line 296). Thread 2 flattened
    its own copy, re-read `data` at line 1380 ("we deliberately read it from the TString object again after the race to
    de-duplicate"), got thread 1's array (`rf T0:400`) and read the allocation's 0 from it.
  - Pattern: unsafe publication of an array whose contents were written after its allocation, through a plain field.
- Model check:
  - `herd/TruffleStringLazyPublish.java.litmus` (JAM21): **Sometimes**.
  - `herd/TruffleStringLazyPublish.litmus` (AArch64 as compiled code runs it: digit store, then publishing store, no
    barrier; the reader goes through an address dependency): **Sometimes**.
  - `herd/TruffleStringLazyPublish-interpreter.litmus` (with the `DMB ISHST` that the template interpreter issues at
    every `void` return, jdk17u `templateTable_aarch64.cpp:2202-2206`, here after `writeLongToBytesIntl`): **Never**.
  - So the outcome needs JIT-compiled code on Arm. C1/C2 put a barrier only at the end of a constructor that wrote a
    final field (addendum B1). The array is allocated before the digits are written, so the allocation barrier does not
    order the digit stores either. TruffleString operations are hot, so they are compiled.
- Contract: no sentence says "thread-safe" for `TruffleString`. The evidence:
  - The mutable variant is documented as "not thread-safe" (`MutableTruffleString.java:62`; `truffle/docs/TruffleStrings.md`,
    "`MutableTruffleString` is *not thread-safe*").
  - `TruffleString` is the immutable, interop-capable "primitive String type, which can be reused across languages"
    (class Javadoc).
  - The comments in `materializeLazy` (lines 1377-1378, 1383-1384) show that the authors expect threads to materialize
    the same string at once and consider it harmless.
  - A string whose bytes change from 0 to their value is not immutable.
- Hardware: not reproducible on x86 (TSO keeps the two stores in order). The Arm model allows it for compiled code (above).
  No Arm machine was available.
- Upstream: not found (GitHub issue search for `materializeLazy`, `LazyConcat`, `TruffleString race/thread`). The code is
  unchanged on `master`.
- Confidence: high that the Java code allows it (checker plus JAM21). Medium-high that it can happen on Arm, which rests
  on herd7 for C2/Graal code, not on an observed run. Medium for the contract, which is implicit. A `volatile` (or
  release/acquire) access to `data`/`bytes`, or a `VarHandle.storeStoreFence()` before the publishing store plus
  dependency-ordered reads, would close it.

### F2. `AssumedValue` is not "effectively volatile": a reader can get the published object without its prepared state — BUG-JMM-WEAK
- Test: `tests/FindingAssumedValuePublicationTest.kt`; logs `out/logs/FindingAssumedValuePublicationTest.{jmm,sc,classic}.log`.
  Write-up: `explanations/F2.md`, `stories/F2.json`.
- Scenario and results (`jmm`; `sc` and `classic` pass). `publish()` is `box.x = 42; value.set(box)` on an existing
  `Box(0)`. `observe()` is `value.get()?.x ?: -1`:

  | Thread 1 | Thread 2 |
  |---|---|
  | publish(): void | observe(): 0 |
  | *after:* observe(): 42 | |

  Sequentially `observe()` returns -1 (before `set`) or 42 (after). 0 means the reader got `box` but not its state.
- Explanation:
  - `set` writes the plain field first, `value = newValue` (`AssumedValue.java:121`), and then swaps the volatile
    assumption with `getAndSet` (line 124).
  - `get` reads the volatile assumption (line 94) and returns the plain `value` (line 111).
  - In the graph, thread 2 reads the old assumption (`rf T0:4`, the `AssumedValue`'s initial state) and `value = Box#2` from the plain write
    `T0:15` (line 121). It then reads `Box#2.x = 0` from the initial state (`rf T0:3`), although `x = 42` (`T0:10`) is
    before `T0:15` in thread 1.
  - The volatile read only helps a reader that sees the *new* assumption. A reader that sees the new value with the old
    assumption has no happens-before edge to the writer.
  - Pattern: message passing through a plain field (store-store reordering on the writer, load ordering on the reader is
    given by the address dependency).
- Model check:
  - `herd/AssumedValuePublish.java.litmus` (JAM21): **Sometimes**.
  - `herd/AssumedValuePublish.litmus` (AArch64: two plain stores, the assumption store as `STLR`; reader `LDAR`, `LDR`,
    address-dependent `LDR`): **Sometimes**.
  - The interpreter barrier does not help here, because no `void` method returns between the client's store and
    `value = newValue`, which is the first statement of `set`.
- Contract:
  - "value behaves as volatile by piggybacking on Assumption semantics" (`AssumedValue.java:66`).
  - "That makes the value field effectively volatile, making this class thread-safe." (`AssumedValue.java:103`).
  - Javadoc of `set`: "Set a new value, which will be picked up the next time `get` is called" (line 115).
  - A volatile field gives exactly the happens-before edge that is missing. The first two statements are code comments,
    not Javadoc.
- Hardware: not reproducible on x86. The Arm model allows it.
- Upstream: not found (issue search for `AssumedValue`: one unrelated hit, #2722). The code is unchanged on `master`.
- Confidence: high that the Java code allows it and that Arm allows the instruction sequence. Medium for the contract,
  which is a code comment. Making `value` volatile, or writing it with `setRelease` and reading it with `getAcquire`, would
  fix it at no cost to compiled code, where the value is constant-folded.

## Tool gaps and limitations met
- No new tool gap. No crash, no false failure, no `VerifyError`, no failed batch retransformation in any log.
- **Timeouts from slow exploration** (known L26, partly fixed; not a hang):
  - `SeqLockPrefixTreeTest`: `jmm` did not finish its first scenario in 120 s (5 inserts before the parallel part,
    `synchronized` slow path). `sc` passed scenarios 1-5 and timed out in the sixth.
  - `LockFreePrefixTreeTest` v1: both experimental checkers timed out in the freezing scenario at 1000 invocations.
  - The reduced classes (`SeqLockPrefixTreeGrowTest`, `LockFreePrefixTreeGrowTest`, `LockFreePrefixTreeFreezeTest` with
    200 invocations) finish within the limit. `LockFreePrefixTreeFreezeTest`'s `jmm` pass is not exhaustive (200
    invocations, not exhausted).

## Notes
- `LockFreePrefixTreeTest` was run twice:
  - First version: 8 random scenarios × 1000 invocations plus the freezing scenario. Its logs were renamed to
    `out/logs/LockFreePrefixTreeTest-v1.{jmm,sc,classic}.log` so that the second run would not overwrite them.
  - Then the freezing scenario moved to `LockFreePrefixTreeFreezeTest`, and the random part shrank to 6 × 500.
  - The `classic` PASS of the freezing scenario is in the v1 classic log (scenario 1 of 9, 1000 invocations). The
    freezing scenario of `LockFreePrefixTreeFreezeTest` is the same, except that it runs alone and with 200 invocations.
- Analysis behind the NO-FINDINGs:
  - `LockFreePrefixTree` uses only volatile/CAS accesses (`AtomicReferenceArray`, field updater). The plain `key` field
    is written before the node is published by a CAS (lines 132-140), so `sc` and `jmm` cannot differ.
  - `SeqLockPrefixTree`'s lock-free lookup can read a torn snapshot under the JMM, but every outcome of `findChild` is
    either a correct child or `null`. `null` falls back to the `synchronized` `tryAddChild`, which re-checks (lines
    159-160, 224-233). Children never change once inserted, each slot of an array is written once (empty to key and child),
    and growth copies into fresh arrays, so a lookup can miss but never returns a wrong node. That is consistent with the passes.
- Keys start at 2 everywhere (`GUIDE-RUN2.md` §6, hash code 1). The trie keys use the trie's own hash, not `hashCode()`.
- The earlier runs' findings (`data/findings.json`) cover no vendored copy here. Neither jar contains a JCTools, Agrona,
  Disruptor or ConcurrentLinkedHashMap copy.
- `upstream-dl/` held the downloaded TruffleStrings guide, the jdk17u `templateTable_aarch64.cpp` and the upstream copies
  used for the comparison. It was deleted at the end.
