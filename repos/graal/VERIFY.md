# Verification — oracle/graal (`org.graalvm.truffle:truffle-api:25.6.5.1`, `org.graalvm.sdk:collections:25.6.5.1`)

Checked on 2026-12-12 against the agent's `RESULT.md`, `findings.json`, the tests, `out/logs/`, `herd/`, `explanations/`,
`stories/` and the sources jars in `sources/`.
25.6.5.1 is still the newest release on Maven Central (`maven-metadata.xml`: `<release>25.6.5.1</release>`).
`AbstractTruffleString.java` and `AssumedValue.java` on `master` are identical to the tested sources (diffed after a GET of
`raw.githubusercontent.com/oracle/graal/master/...`).
9 `hunt-*` calls (1 compile, 8 runs); herd7 runs are free.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 lazily materialized `TruffleString` (lazy `fromLong`/`concat`) shows zero bytes to a second thread | **REAL-BUG** (BUG-JMM-WEAK, high) | Source of `materializeLazy`, `LazyLong`, `setData`, `longToString`, `writeToByteArray`, `ReadByteNode`; re-ran `jmm` FAIL (lazy long and lazy concat), `sc` PASS (exhausted), `classic` PASS; herd: scout's 3 files re-run, 4 new controls; HotSpot interpreter `_return` barrier and Graal's barrier placement read in their sources; contract (`isImmutable` Javadoc, `MutableTruffleString`, guide); upstream issues and `master`. |
| F2 `AssumedValue` is not "effectively volatile" | **REAL-BUG** (BUG-JMM-WEAK, high; contract from code comments) | Source of `AssumedValue`, `AbstractAssumption`, `DefaultAssumption`, upstream `OptimizedAssumption`; re-ran `jmm` FAIL, `sc` PASS, `classic` PASS; new control `FindingAssumedValuePublicationFixedTest` (`value` volatile) `jmm` PASS; herd: scout's 2 files re-run, 6 new variants/controls (interpreter, `SWPAL`, new-assumption reader, volatile value, StoreStore); upstream issues, history of the comment (commit `a7050c2853`), `master`. |
| Other structures (`LockFreePrefixTree`, `SeqLockPrefixTree`) | not re-checked | NO-FINDING, no candidate; nothing in the logs or inventory looked like a hidden bug. |
| Tool gaps | none | The agent reported none; none of my runs showed a crash, a `VerifyError` or a failed batch retransformation. |

## F1. A lazily materialized `TruffleString` can show zero bytes to a second thread

**Source (confirmed).** `AbstractTruffleString.data` is a plain `Object` field (`AbstractTruffleString.java:93`);
`LazyLong.bytes` is a plain `byte[]` field (`:1485`).
`materializeLazy` (`:1374-1390`, annotated `@TruffleBoundary`) for a `LazyLong` reads `bytes` (`:1385`), and if it is
null calls `NumberConversion.longToString` (`NumberConversion.java:262-266`: `new byte[length]` at `:263`, then
`writeLongToBytesIntl` → `writeDigitPairToByteArray` (`:487-491`) → `TStringOps.writeToByteArray`, plain `array[i] = (byte) value`
at `TStringOps.java:89`), stores the array with `LazyLong.setBytes` (plain, `AbstractTruffleString.java:1495`) and returns
`lazyLong.bytes` re-read plainly (`:1388`). For a `LazyConcat` it allocates in `flatten` (`:1404`), copies (`copy`, `:1456-1479`
→ `TStringOps.arraycopyWithStride`), stores with `setData` (plain, `:296`) and re-reads `data` (`:1380`).
`ReadByteNode.doRead` loads `a.data()` (`TruffleString.java:3750`), calls `materializeLazy` (`:3761`) unless it is a
`byte[]`, and reads the byte with `Unsafe.getByte` (`TStringOps.readS0`, `TStringOps.java:97` → `TStringUnsafe.java:198`).
No fence, `VarHandle` or `Unsafe` ordering anywhere on this path; the comments at `:1377-1378` and `:1383-1384` call the
write "racy" and intend to "de-duplicate simultaneously generated arrays".
The graphs (scout's and mine) match: lazy long — T1 reads `bytes` = `byte[]#7` from T0's write at `:1495`
(`rf T0:54`), then `byte[]#7[1]` from the allocation (`rf T0:43`) = 0; lazy concat — T1 writes its own array at `:296`,
re-reads `data` at `:1380`, gets T0's `byte[]#11` (`rf T0:400`) and reads `[39]` = 0 from its allocation (`rf T0:45`).

**The code that really runs.** The writer side (`materializeLazy` and everything it calls) is a `@TruffleBoundary`, so it is
never partially evaluated: it always runs as host Java on HotSpot. The reader can be anywhere, Truffle-compiled code
included (`readByte` inlined: plain load of `data`, then a load whose address depends on it).

| Mode of the writer | What orders the digit stores before the publishing store | herd7 (AArch64) |
|---|---|---|
| HotSpot template interpreter | `TemplateTable::_return` issues `membar(StoreStore)` at every `return` bytecode (jdk17u `templateTable_aarch64.cpp:2202-2206`, read); `writeToByteArray`, `writeDigitPairToByteArray`, `writeLongToBytesIntl` (and `copy`/inner `flatten` for concat) are `void` | `TruffleStringLazyPublish-interpreter.litmus`: **Never** |
| C1 / C2 / Graal as the host JIT, or mixed (digit code compiled, `setBytes` interpreted) | nothing: the allocation barrier (C2 `MemBarStoreStore`, Graal `FenceKind.ALLOCATION_INIT` in `AllocationSnippets.java:332-335`, master) precedes the digit stores; constructor barriers (Graal `FinalFieldBarrierNode`, `BytecodeParser.java:1671-1673, 2818-2824`, master) do not apply to a static method; G1's post barrier comes after the reference store | `TruffleStringLazyPublish.litmus`: **Sometimes**; `-allocbarrier.litmus` (zeroing + `DMB ISHST` + digit + publish): **Sometimes** |
| Truffle-compiled (partial evaluation) | not applicable to the writer (boundary); a PE reader adds no ordering that matters, its byte load is address-dependent | — |

Controls: `-allocbarrier-garbage.litmus` (can the reader see pre-allocation garbage?) **Never**, so the litmus does
model the allocation barrier and the outcome is about the digits only; `-release.litmus` (publishing store as
`DMB ISH; STR`, i.e. `setRelease`) **Never**; `-release.java.litmus` (JAM21, release/acquire) **Never**;
`TruffleStringLazyPublish.java.litmus` (JAM21, plain) **Sometimes**. No assumption or deoptimization is involved in F1.
Hot string code is JIT-compiled (in GraalJS every number-to-string goes through `FromLongNode` with `lazy = true`,
`Strings.fromLong`, and `concat` uses `JSConfig.LazyStrings`), so the compiled row is the normal one.

**Contract (implicit, accepted).** `AbstractTruffleString.java:248`: "Returns `true` if this string is immutable, i.e. an
instance of `TruffleString`." `TruffleString.java:107`: "Represents a primitive String type, which can be reused across
languages." Only the mutable variant disclaims thread safety: `MutableTruffleString.java:62` "This class is not
thread-safe", and `truffle/docs/TruffleStrings.md:562` "`MutableTruffleString` is *not thread-safe*". The comments at
`AbstractTruffleString.java:1377-1378, 1383-1384` show that concurrent materialization of one string by several threads
is an expected case that the authors believe harmless. An immutable string whose bytes read as 0 and later as `'2'` breaks
that. Do strings cross threads? Sharing needs a string that two threads hold before it is materialized: shared AST
constants under a shared engine, values handed between threads by multi-threaded languages or host code. The authors'
own comment is the strongest evidence that this happens. Thread handoffs that go through a lock (e.g. a GraalJS context's
enter/leave) give happens-before and are safe.

**Checker artefacts.** None: two threads, plain message passing (no relayed visibility, no read-back of an older own
write, no CAS next to the racing plain accesses, the failing read is in library code, no unmodelled fence on the path).
The string is created in the test constructor per invocation; the concat test's two halves are static but only read.

**Evidence.** Mine: `verify-logs/FindingTruffleStringLazyLongTest.jmm.log` FAIL (`readByte(1): 50 ‖ readByte(1): 0`,
post `52`), `.sc.log` PASS (13 invocations, exhausted), `.classic.log` PASS (5000 invocations);
`verify-logs/TruffleStringLazyConcatTest.jmm.log` FAIL (`readByte(39): 84 ‖ readByte(39): 0`). Same as the scout's logs.
herd7: JAM21 Sometimes, Arm Sometimes for compiled code, Never for the interpreter (as above). Not reproducible on x86.

**Upstream.** Not found: `gh api search/issues` on oracle/graal (issues and PRs) for `materializeLazy`, `LazyConcat`,
`LazyLong`, `TruffleString race`, `TruffleString thread` (one unrelated crash report, #12468). Unchanged on `master`.

**Severity: high.** The reproducer shows a core read (`readByte`) returning a byte the string never contains. Not rated
critical on what the reproducer shows; but anything derived from the bad read and cached in the string (its hash code
for a lazy concat, a transcoded copy) would keep the wrong content.

## F2. `AssumedValue` is not "effectively volatile": a reader can get the published object without its prepared state

**Source (confirmed).** `AssumedValue.java:67` `@CompilationFinal private T value;` (plain),
`:68` `@CompilationFinal private volatile Assumption assumption;`.
`get()` (`:93-112`) reads the volatile `assumption` (`:94`); only in compiled code with a PE-constant assumption does it
call `isValid()` (`:95-109`); then it returns the plain `value` (`:111`).
`set()` (`:119-126`, `@TruffleBoundary`) writes `value = newValue` first (`:121`), creates a new assumption (`:123`),
swaps it with `ASSUMPTION_UPDATER.getAndSet` (`:124`) and invalidates the old one (`:125`).
`AbstractAssumption.isValid` is `protected volatile boolean` (`AbstractAssumption.java:48`); `DefaultAssumption.isValid()`
and the runtime's `OptimizedAssumption.isValid()` (upstream `OptimizedAssumption.java:308-309`) return it, and
`OptimizedAssumption.invalidate()` runs a `synchronized` `invalidateImpl` that notifies the dependent compiled code
(`:153-227`). In the interpreter `get()` does not call `isValid()` at all, so the only volatile access is the read at `:94`.
The order still allows the outcome: the volatile read synchronises only with the `getAndSet` at `:124`, which comes after
`value = newValue`. A reader that takes the **old** assumption and the **new** value (possible even under SC) has no
happens-before edge to the writer, so the caller's earlier `box.x = 42` need not be visible.
Graph (scout's and mine): T1 reads `assumption` = the initial `DefaultAssumption#4` (`rf T0:4`), `value` = `Box#2`
(`rf T0:15`, the write at `:121`), `Box#2.x` = 0 (`rf T0:3`), although `x = 42` (`T0:10`) precedes `T0:15` in T0.

**The code that really runs.**
- Writer: `set` is a `@TruffleBoundary`, so it is host Java in every case. The caller's store can come from any tier.
  Between it and `value = newValue` there is no barrier in C1/C2/Graal code (plain stores; the allocation of the new
  assumption at `:123` comes after `:121`). In the template interpreter there is none either: `putfield` of a plain
  field and `invokevirtual` emit no barrier, and `value = newValue` is the first statement of `set`. A barrier appears
  only if the caller allocates the object or returns from an interpreted `void` method (or a compiled constructor that
  writes a final field) in between.
- Reader: in the interpreter, in host-compiled code (C1/C2/Graal) and in Truffle-compiled code where the
  `AssumedValue` is not a PE constant, `get()` is a volatile load (`LDAR`, or `DMB ISH; LDR; DMB ISHLD` in the
  interpreter, `templateTable_aarch64.cpp:2424, 2564`) followed by a plain load of `value`. Where the `AssumedValue` is a
  PE constant (the intended use), PE folds `value` at compile time and registers the assumption, so there is no run-time
  load of `value` to race.
- Deoptimization: invalidation (handshake/safepoint through `OptimizedAssumption.invalidateImpl`) happens at `:125`,
  after the `getAndSet`. It discards compiled code that folded the *old* value (which then returned the old value, a
  sequentially valid result). It cannot reach back to order the loads of a reader that took the old assumption and the
  new value before `:125`. With the fallback runtime used in the test, `invalidate` is a single volatile write.

| Litmus | Model | Result |
|---|---|---|
| `AssumedValuePublish.java.litmus` (plain x, plain value, volatile assumption) | JAM21 | **Sometimes** |
| `AssumedValuePublish.litmus` (writer `STR; STR; STLR`, reader `LDAR; LDR; dep LDR`) | Arm, C2/Graal | **Sometimes** |
| `AssumedValuePublish-swpal.litmus` (getAndSet as `SWPAL`, LSE) | Arm | **Sometimes** |
| `AssumedValuePublish-interpreter.litmus` (interpreter mapping on both sides) | Arm | **Sometimes** |
| `AssumedValuePublish-newAssumption.litmus` (reader that sees the new assumption) | Arm | **Never** |
| `AssumedValuePublish-volatileValue.litmus` / `.java.litmus` (`value` volatile) | Arm / JAM21 | **Never** / **Never** |
| `AssumedValuePublish-storestore.litmus` (`DMB ISHST` between the two stores) | Arm | **Never** |

**Contract (code comments, accepted with that caveat).** `AssumedValue.java:66`: "value behaves as volatile by
piggybacking on Assumption semantics". `:100-103`: "Note that it's important that we always do a volatile read of the
assumption variable. That acts as a memory barrier, preventing the value read from floating above in the case where the
value is not constant folded and in the interpreter code. That makes the value field effectively volatile, making this
class thread-safe." Javadoc of `set` (`:115`): "Set a new value, which will be picked up the next time `get` is called."
The class Javadoc (`:53-58`) says nothing about threads. A volatile field gives exactly the happens-before edge that is
missing, so the outcome contradicts the stated design. The comment was written with the change that made `get()` skip
`assumption.check()` in the interpreter (upstream commit `a7050c2853`, 2020); it reasons only about the reader side.
The class is used across threads: GraalJS's `CompileRegexNode` (graaljs `master`, lines 88-97) caches a compiled regex
in an `AssumedValue` from a `@Cached` node without holding the AST lock (`get()`, compile, `set()`). Earlier runs
accepted the same kind of contract ("we piggyback off ... to get volatile write semantics" in a code comment).

**Checker artefacts.** None. Two threads; the reader's plain loads follow its own volatile load (JAM21 orders them, and
the outcome does not need them reordered); `AtomicReferenceFieldUpdater.getAndSet` is modelled (shown as a volatile
read+write in the graph); the box and the `AssumedValue` are created per invocation. Control:
`FindingAssumedValuePublicationFixedTest` (verbatim copy, only `value` made `@Volatile`) passes `jmm`
(4 invocations, exhausted), so the failure comes from the plain field alone.

**Evidence.** Mine: `verify-logs/FindingAssumedValuePublicationTest.jmm.log` FAIL (`publish() ‖ observe(): 0`, post
`observe(): 42`), `.sc.log` PASS (4 invocations, exhausted), `.classic.log` PASS (184 invocations, exhausted);
`verify-logs/FindingAssumedValuePublicationFixedTest.jmm.log` PASS. herd7 as in the table. Not reproducible on x86.

**Upstream.** Not found: issues and PRs on oracle/graal for `AssumedValue` and `AssumedValue volatile` (only PR #2722,
unrelated). The last change to the file is `a7df2be10d` (2025-09-01, `inCompiledCode()` guard); unchanged on `master`.

**Severity: high.** The reproducer shows `get()` handing out an object whose prepared state is not visible: the
publisher's update is lost for that reader. Practical exposure is narrower than the reproducer: on HotSpot, an object freshly
constructed right before `set` is usually covered by the allocation/constructor barriers. The race needs state written
after construction (mutate, then publish), and a reader outside PE-constant compiled code.

## Runs made

`HUNT_LOG_DIR=repos/graal/out/verify-logs`, checker timeout 120 s, JDK 17:

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/graal tests/FindingAssumedValuePublicationFixedTest.kt` | compiled |
| 2 | `FindingTruffleStringLazyLongTest jmm` | FAIL |
| 3 | `FindingTruffleStringLazyLongTest sc` | PASS (13 inv., exhausted) |
| 4 | `FindingTruffleStringLazyLongTest classic` | PASS (5000 inv.) |
| 5 | `FindingAssumedValuePublicationTest jmm` | FAIL |
| 6 | `FindingAssumedValuePublicationTest sc` | PASS (4 inv., exhausted) |
| 7 | `FindingAssumedValuePublicationTest classic` | PASS (184 inv., exhausted) |
| 8 | `FindingAssumedValuePublicationFixedTest jmm` (control) | PASS (4 inv., exhausted) |
| 9 | `TruffleStringLazyConcatTest jmm` | FAIL |

New files: `tests/FindingAssumedValuePublicationFixedTest.kt`; `herd/TruffleStringLazyPublish-{allocbarrier,allocbarrier-garbage,release}.litmus`,
`herd/TruffleStringLazyPublish-release.java.litmus`, `herd/AssumedValuePublish-{swpal,interpreter,newAssumption,volatileValue,storestore}.litmus`,
`herd/AssumedValuePublish-volatileValue.java.litmus`.
Edited: `explanations/F1.md` (modes of execution, `isImmutable` contract, no claim that the docs mention threads),
`explanations/F2.md` (modes of execution, the comments are not Javadoc, control), `stories/F2.json` (dropped the
"stale" mark on the read of the old assumption, which no newer write precedes); both stories pass `--check-story`.
