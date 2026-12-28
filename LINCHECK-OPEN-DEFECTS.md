# Lincheck defects that are not fixed yet

Status at [JetBrains/lincheck@64b0c39d](https://github.com/JetBrains/lincheck/commit/64b0c39de2c1c72b0ccf19fb3d4bb8567aeac391)
(branch `lincheck-4.0-prep`), 2026-11-26; L31 to L37, met in the second run, added 2026-12-08.
The first two runs met 37 defects of Lincheck; 12 are fixed (their commits are listed in `REPORT.md`).
This document covers the other 25: 6 partly fixed and 19 open,
each with its symptom, its root cause in Lincheck's code, how to reproduce it with the kit, and what a fix needs.
The third run (2026-12-12) met 31 more, L38 to L68, all open; they are described more briefly in the last part,
[*Defects met in the third run*](#defects-met-in-the-third-run-2026-12-12), with the new cases of the catalogued ones.

How it was written: by reading the Lincheck sources at 64b0c39d, the logs of the study (`repos/<slug>/logs/`,
Lincheck 017abd2f with the study's patch) and the logs of the re-run on 64b0c39d of 2026-11-25
(`review/rerun-64b0c39d.md`; logs in `review/rerun-64b0c39d-logs/<slug>/`). Nothing was run again for this document.
Code references are relative to the root of JetBrains/lincheck at 64b0c39d; kit paths are relative to the root of this
branch. Each section says which parts of the analysis were verified in the code and which are hypotheses.

Reproduction: run `./setup.sh` first (it builds Lincheck 64b0c39d and the harness); `python3 scripts/run_findings.py --repo <slug>`
fetches and compiles a repository that has findings, otherwise `bin/hunt-fetch repos/<slug> $(cat repos/<slug>/coordinates.txt)`
and `bin/hunt-compile repos/<slug>`; then `bin/hunt-run repos/<slug> <TestClass> <classic|sc|jmm>` writes
`repos/<slug>/out/logs/<TestClass>.<method>.log`. `HUNT_JAVA_HOME` selects the JDK (`data/repositories.json`, field `jdk`)
and `HUNT_JVM_ARGS` passes JVM flags (`data/findings.json`, field `jvm_args`).

| Id | Kind | Defect | Status at 64b0c39d | Root cause in one line |
|---|---|---|---|---|
| [L10](#l10) | model | A read does not make its source write visible to later events; fences do not order plain accesses | open | Happens-before has only program order and release→acquire edges, and plain writes get no coherence from reads-from: no JAM21-style visibility order is built. |
| [L11](#l11) | model | Volatile accesses do not order the weaker accesses around them | open | Volatile accesses are ordered only among themselves (an acyclicity check over volatile events) and that order never feeds back into happens-before. |
| [L13](#l13) | tool | Reflective field writes and `MethodHandle` writes are not modelled | partly fixed | Only `Field.get*`/`Field.set*` are special-cased in `processMethodEffects`; `MethodHandle` setters and getters are not. |
| [L14](#l14) | tool | Blocking `take`/`put` of JDK blocking queues do not terminate | open | Not determined; the lock internals (`AbstractQueuedSynchronizer`) are explored event by event, which points to the cost described under L26. |
| [L15](#l15) | tool | Objects allocated in code the checker does not instrument change identity on replay | partly fixed | An object allocated where the checker does not see it gets a fresh number on every replay, so the replay check fails; the fix registers array clones only. |
| [L16](#l16) | tool | Objects the checker has not registered: `Enum.values()[i]`, objects captured by a lambda created before the execution, JDK class initialisers running in tested code | partly fixed | Lazy registration fixed field and array accesses, but objects created before tracking starts (lambdas of the test instance) still change identity; `get(..)!!` remains for atomics and monitors. |
| [L18](#l18) | tool | Value type mismatches (a `long` written into a `byte[]`, `VarHandle.set(longField, int)`) | partly fixed | A multi-byte `Unsafe` access to a `byte[]` becomes a location of the access type on a single byte; the write then fails in `Array.set`. |
| [L19](#l19) | tool | `suspend` operations and `startCoroutine` under the experimental strategy | open | Lincheck's coroutine runner allocates fresh continuations in an ignored section; they are external objects that change identity on replay. |
| [L20](#l20) | tool | Static state survives from one explored execution to the next | open | Initial values are cached in labels that outlive an execution, and `SnapshotTracker` restores only state that instrumented code touched. |
| [L21](#l21) | false-negative | Field stores before the super-constructor call, `Arrays.copyOf`, and `Reference.referent` are invisible | open | Initial values come from real memory at the first tracked access, so untracked stores before it (before `super()`, inside `Arrays.copyOf`, `Reference.referent`) are folded into them. |
| [L22](#l22) | tool | An `AtomicInteger` subclass that declares its own `get(int)` | partly fixed | The atomic's location now resolves `get()` by arity, but the call is still matched by name only, so a subclass's `get(int)` is answered with the atomic's value. |
| [L23](#l23) | false-negative | Results are verified against the causal order of operations, not the real-time order | open | The experimental strategy overwrites the actors' real-time clocks with causal ones, so the verifier checks causal, not real-time, precedence. |
| [L24](#l24) | false-negative | Classic strategy: no switch point inside the function-update methods of atomics; loop bound | open | The classic strategy creates no switch point at the function-update methods of atomics and does not instrument their bodies; a loop in the initial part ends the exploration. |
| [L25](#l25) | tool | JDK 21: capturing lambdas inside JDK classes; a named `Thread` subclass joined in tested code; exceptions built by the JDK inside tested code | partly fixed | `readFieldSafely` now returns a failure, but `ObjectFieldMemoryLocation.read` still calls `getOrThrow()`; exceptions built by the JDK are not covered. |
| [L26](#l26) | performance | Lock-based code and CAS retry loops are slow under the experimental strategy | open | Every execution replays its prefix and every read branches over all writes it can read from, including the CAS and volatile accesses inside locks. |
| [L27](#l27) | report | Reports: plain accesses labelled `Volatile` under SC, no line numbers, no exploration statistics on a pass | open | Under sequential consistency every access is rewritten to `VOLATILE` in the label the graph printer shows; missing line numbers are a hypothesis (retransformed classes). |
| [L29](#l29) | report | Collecting the trace of a failing execution of the experimental checker can fail with replay errors | open | The failing execution is replayed again to collect its trace, and any divergence of that replay replaces the trace with an internal error. |
| [L30](#l30) | tool | An out-of-bounds index on an atomic array crashes the experimental checker | open | The out-of-bounds guard of L07 covers plain arrays only; for an atomic array the checker reads the cell's initial value through the array's own `get(int)`, which throws. |
| [L31](#l31) | tool | A value-based `hashCode()` of 1 becomes 0 for objects created during the run | open | New objects get the identity hash 1, and `hashCodeDeterministic` takes `hashCode() == identityHashCode()` for an identity-based hash and returns the stub value 0. |
| [L32](#l32) | tool | A finite loop of more than 50 iterations is reported as a hang | open | The default `loopBound = 50` cuts any longer loop as a livelock, and the report does not name the bound. |
| [L33](#l33) | tool | A class first used inside an execution is instrumented there, and a large one is reported as a hang | open | On a static call into a class not yet instrumented, the lazy strategy retransforms it inside the running thread; the time counts against the 30 s invocation timeout, and Kotlin's `ArraysKt` takes longer. |
| [L34](#l34) | tool | Under the experimental checker a timed park waits for an unpark: `parkNanos` is reported as a deadlock | open | The instrumentation drops the timeout, and the event-structure parking tracker ignores `allowSpuriousWakeUp`, so only an unpark ends a park. |
| [L35](#l35) | tool | Under the experimental checker a `@Validate` function of a scenario without a post part runs concurrently with the parallel part | open | The join of the parallel threads is added only when a post part begins; the validation part gets no join. |
| [L36](#l36) | tool | Under the experimental checker a call whose return type the caller cannot access throws `IllegalAccessError` | open | The instrumentation casts an intercepted call's result back to the declared return type, which may be a class the calling code cannot name. |
| [L37](#l37) | tool | Code that reads `IdentityHashMap.NULL_KEY` crashes every checker at the end of the invocation | open | The snapshot tracker keeps static values as keys of its own `IdentityHashMap`, where the sentinel `NULL_KEY` stands for `null`; iterating the keys gives `null` back, and Kotlin's null check throws. |

<a id="l10"></a>

## L10 — A read does not make its source write visible to later events; fences do not order plain accesses

**Kind:** model · **Status at 64b0c39d:** open · **Seen in:** cassandra, skywalking, disruptor, hystrix, jdk (LongAdder); groovy, high-scale-lib, micrometer, aws-sdk (second run)

### Symptom
Under `MemoryModel.RelaxedJava` the checker accepts four shapes that JAM21 forbids and that no hardware produces for HotSpot's code.
A plain race that a later event observes indirectly then shows up as a failure of the tested code:

- **Relayed visibility** (`T0: v = 1` — `T1: r1 = v; p = 1` (volatile) — `T2: r2 = p; r3 = v`, outcome `1, 1, 0`).
  Cassandra `Accumulator.get(0)` returns `null` below `size()` (`repos/cassandra/logs/FindingAccumulatorNullElementTest.jmm.log`).
  Thread 1 stores `values[0]` plainly (`T0:18`). Thread 2 reads it plainly (`T1:24`) and publishes slot 0 with its CAS (`T1:29`).
  The reader sees `presentCount = 1` from that CAS (`T2:6`), then `null` (`T2:10`, `rf: T-1:0`, `hb: T-1:0, T0:15, T1:29`).
  Probe: `repos/_model/logs/WrcProbeTest.plainJmm.log`, `.releaseAcquireJmm.log`: `weak outcome allowed = true` (`.opaqueJmm.log`: `false`).
- **Write after read**: a post-join read returns a write that a thread had read and overwritten.
  Probe `repos/_model/logs/CorwProbeTest.jmm.log` gives `values={(1, 2), (1, 1), (0, 1)}`; under `sc` there is no `(1, 1)`.
  SkyWalking's `Buffer` delivers an element twice, or as `null`, because the final `obtain` sees the producer's slot store
  after the consumer has read it and cleared it.
  `repos/skywalking/logs/AgentBufferHandoffLitmusTest.jmm.log` has 10 outcomes, against 2 in `.sc.log`.
  Not all of them come from this defect: `consumer=[null]` needs two plain reads to disagree, which JAM21 allows.
- **Two writers each read back only the other's value**, and **two plain reads separated by an acquire fence go backwards**:
  Disruptor `Sequence` (`repos/disruptor/logs/SequenceLitmusTest.jmm.log`, lines 234 and 239).
- **A CAS reads the default of a volatile field of an object reached through a racy plain read**,
  although the constructor's volatile write comes before the publication: a `LongAdder` add is lost.
  JDK: `repos/jdk/logs/FindingLongAdderLostAddTest.jmm.log`, where `T1:41` reads 0 and the coherence is `T0:30 -> T1:46 -> T0:31`.
  Hystrix: `repos/hystrix/logs/com.netflix.hystrix.util.LongAdderSeededCellTest.jmm.log`, line 364 (`T0:72 -> T1:30 -> T0:73`).
  These two also need the volatile-access edges of L11.

All are `jmm` FAIL / `sc` PASS; the logs come from the study's run on Lincheck `017abd2f` plus patch, and the 64b0c39d re-run did not repeat these tests.

### Root cause
`ES` = `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure`.
Verified by reading the code at 64b0c39d:

1. **Happens-before ignores plain and opaque reads-from.** It contains program order and release→acquire edges only.
   The clock in `ES/Event.kt:320-339` merges a dependency's clock only if the event is an acquire.
   It then takes the source's `releaseEvent`: a release/volatile write, or the last release fence before the source (`ES/Event.kt:100-106`, `ES/EventLabel.kt:777-801`).
   An acquire fence only merges the clocks of release-shaped sources of earlier reads (`ES/Event.kt:326-337`).
2. **Plain writes get no coherence from reads-from.**
   `FullCoherenceOrder` (`ES/consistency/CoherenceOrder.kt:330-344`, query at `:384-394`) orders plain writes only by `hb_loc` and the atomic coherence order (`H + H?;(A + U;A?);H?`).
   No rule like `corw` (`rf;po`) or `cowr` (`vo;rf⁻¹`) adds an edge.
   The `rf;hb` and `rf;hb;rf⁻¹` edges of `ES/consistency/WritesBeforeOrder.kt:150-177` are dropped unless both writes are at least opaque (`mustBeOrdered`, `:179-183`).
   The read-read case also needs one opaque read (`:166-171`).
3. **The final check is happens-before consistency only.**
   `FullCoherenceOrder.checkConsistency` (`CoherenceOrder.kt:506-526`) rejects `eco ; hb` cycles.
   `ExtendedCoherenceOrder` never relates two plain reads (`CoherenceOrder.kt:574-578`).
   So two plain reads with an acquire fence between them are as unordered as without it.

JAM21's visibility order is `vo = (into | rf)+ | po-loc`, with `into = svo | spush | ra | volint`.
It contains every `rf` edge, whatever the mode, and orders plain accesses around fences and release/acquire accesses.
`coww`/`cowr`/`corw` are derived from it.
The checker has none of this for plain accesses, so it follows the letter of JLS §17.4 and is weaker than JAM21.
That this exact mechanism is behind each report above is a reading of the logs, not a debugged trace.

### Reproduction
From the kit root, after `./setup.sh`, with `bin/hunt-fetch repos/<slug> $(cat repos/<slug>/coordinates.txt)` where a `coordinates.txt` exists, then `bin/hunt-compile repos/<slug>`:

- `bin/hunt-run repos/_model WrcProbeTest plainJmm` and `bin/hunt-run repos/_model CorwProbeTest jmm` print `allowed = true`.
- `bin/hunt-run repos/cassandra FindingAccumulatorNullElementTest jmm` → FAIL (`sc`, `classic` → PASS).
  `AccumulatorNullElementLitmusTest jmm` reports `null` in 56 of 400 executions.
- `bin/hunt-run repos/disruptor SequenceLitmusTest jmm` prints `SUMMARY monotonicReads goes backwards: [(1, 0), (0, -1)]` and
  `writeReadCoherence each sees only the other: true`.
- `bin/hunt-run repos/skywalking AgentBufferHandoffLitmusTest jmm`, `bin/hunt-run repos/jdk FindingLongAdderLostAddTest jmm`, and
  `bin/hunt-run repos/hystrix com.netflix.hystrix.util.LongAdderSeededCellTest jmm` → FAIL.
- Lincheck's own `PlainAccessMemoryModelTest.TestPlainReadsSeparatedByAcquireFence`
  (`lincheck/src/jvm/test-jdk11/org/jetbrains/lincheck_test/strategy/eventstructure/litmus/PlainAccessMemoryModelTest.kt:45-61`)
  asserts that the backward outcome `1 to 0` is allowed.

Litmus tests: `bin/hunt-herd` runs JAM21 for `*.java.litmus` and the Arm model for `*.litmus`.
For x86, run `HERDLIB=herd/herdtools7-7.58/herd/libdir herd7 -model x86tso-mixed.cat <file>.x86-litmus`.
The verdicts below were recorded when the files were written. They were not run again for this document.

| `lincheck-dev/litmus/` | JAM21 | Arm | x86 |
|---|---|---|---|
| `RelayedVisibilityVolatileFlag`, `RelayedVisibilityReleaseAcquireFlag` | Never | Never | Never |
| `WriteAfterRead`, `WritersReadBack`, `FencedWritersReadBack` | Never | Never | Never |
| `PlainReadsSeparatedByAcquireFence`, `CasAfterPlainPublicationBehindCas` | Never | Never | Never |
| controls: `RelayedVisibilityPlainFlag`, `CasAfterPlainPublication` | Sometimes | Sometimes | Never |
| control: `PlainReadsWithoutFence` | Sometimes | Never | Never |

Per-repository files, all Never: `repos/cassandra/herd/AccumulatorGet{.java,-casal,-llsc}.litmus`;
`repos/disruptor/herd/SequenceGetGoesBackwards.java.litmus`, `SequenceWriteReadCoherence.java.litmus`;
`repos/jdk/herd/StripedCellLostAdd.java.litmus`, `StripedCellPublication-arm.litmus` (`repos/jdk/logs/herd.txt`); `repos/hystrix/herd/CellPublishCas.java.litmus`;
`repos/_model/herd/Wrc{Plain,ReleaseAcquire}.java.litmus`, `WrcArm.litmus`, `CorwPlain.java.litmus`.

### What a fix needs
Add one more consistency condition for `RelaxedJava` next to the existing checks in `JmmConsistencyChecker.findInconsistency` (`ES/consistency/JmmConsistencyChecker.kt:97-122`).
It builds a relation `vo' ⊆ vo` (`(into | rf)+ | po-loc`), derives `coww`/`cowr`/`corw` (and `coinit`) from it, and rejects cycles together with the existing coherence.
Because `vo'` is contained in JAM21's `vo`, the filter can only reject what JAM21 rejects.

- **Simply adding `rf` to happens-before is unsound.** Happens-before already contains all of `po`, but JAM21's `vo` contains only `po-loc` plus the `into` edges.
  So `(po | rf)+` would forbid unsafe publication through a plain field, which JAM21 and the Arm model allow.
  The controls `RelayedVisibilityPlainFlag`, `CasAfterPlainPublication` and `repos/hystrix/herd/CellPublishCasNoBusyRead.java.litmus` must stay Sometimes.
- Plain read-read coherence must stay unenforced without a fence (JAM21 allows `PlainReadsWithoutFence`; `repos/akka/herd/CorrPlain.java.litmus`).
- JAM21 is stronger than hardware in places (store buffering behind volatile read-backs).
  Every new rule should be checked against JAM21, the Arm model and x86-TSO, and only outcomes all three forbid should be rejected.
- `TestPlainReadsSeparatedByAcquireFence` has to change; the filter runs on every explored execution, so its cost needs measuring.
- A candidate fix of this shape made the Cassandra and both `LongAdder` reports disappear in the study.
  The two SkyWalking `Buffer` tests still failed with it; that was not analysed.

<a id="l11"></a>

## L11 — Volatile accesses do not order the weaker accesses around them

**Kind:** model · **Status at 64b0c39d:** open · **Seen in:** jdk (ConcurrentHashMap), hystrix; conversant, ehcache, micrometer (second run)

### Symptom
A volatile write or CAS followed by another volatile access of the same thread is a full fence in JAM21, where `[V];po;[V]` is a push (`volint`).
It is also a full fence in HotSpot's code: on x86 a locked instruction, and on Arm `STLR`/`STLXR`/`CASAL` followed by `LDAR`.
Lincheck's relaxed model orders volatile accesses only among themselves, so the release, acquire and plain accesses on either side of the pair stay free.

- **`java.util.concurrent.ConcurrentHashMap`**: a `remove` of a bin head and a value replacement in another bin do not see each other.
  The log is `repos/jdk/logs/FindingHashMapStaleBinTest.jmm.log`: FAIL, while `.sc.log` passes.
  Thread 1 clears the bin with a release store (`T0:142`, `setTabAt`), CASes `baseCount`, reads `table` (volatile), and then reads the old `val` (`T0:174`, `read=…(2)`).
  Thread 2 writes `val` (`T1:33`, volatile), reads `table` (volatile), and then reads the old bin head in acquire mode (`T1:48`, `read=Node#5`).
  Each misses the other's write, a store-buffering outcome across the volatile pairs.
- **`LongAdder`**: a CAS reads the default 0 of a freshly attached `Cell`, so an add is lost.
  Hystrix: `repos/hystrix/logs/com.netflix.hystrix.util.LongAdderSeededCellTest.jmm.log`, coherence `T0:72 -> T1:30 -> T0:73` at line 364.
  JDK: `repos/jdk/logs/FindingLongAdderLostAddTest.jmm.log`.
  This shape also needs L10: the cell is published through a plain slot.
- Lincheck's own `MixedAccessMemoryModelTests.VolatileFenceWithReadbacks` only prints a `LITMUS_WITNESS … observed=…` line (`lincheck/src/jvm/test-jdk11/org/jetbrains/lincheck_test/strategy/eventstructure/litmus/MixedAccessMemoryModelTests.kt:104-128`, printer at `:130-133`).
  It is this shape with a shared volatile flag, where even JLS §17.4.4 forbids the witness: a volatile write synchronizes-with every later read of that variable in the synchronization order.

Libraries built on these JDK classes inherit the failures.
The logs come from the study's run on Lincheck `017abd2f` plus patch.
The 64b0c39d re-run did not repeat these tests.

### Root cause
`ES` = `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure`.
Verified by reading the code at 64b0c39d:

- The only extra order on volatile accesses under `RelaxedJava` is the PSC relation `SequentialConsistencyMixedAccessRelation`.
  Its KDoc is at `ES/consistency/SequentialConsistencyMixedAccessRelation.kt:21-59`.
  `CoherenceOrder.checkVolatilePscOrder` checks it for acyclicity over volatile events only (`ES/consistency/CoherenceOrder.kt:209-224`).
  `invoke` returns `false` unless both ends are volatile accesses or `fullFence()` (`SequentialConsistencyMixedAccessRelation.kt:90-98`, `isVolatileEvent` at `:324-328`).
  So release stores, acquire loads and plain accesses are never endpoints of a PSC edge.
  Only an explicit volatile fence gets the `[Fvol];hb;(co+rb+hb_loc);[Vol]` edges that reach across them (`:109-157`).
- The PSC is never turned back into happens-before.
  Happens-before merges only the clock of the write a read actually reads from (`ES/Event.kt:320-324`).
  So `sw` to every later read in the synchronization order (JLS §17.4.4) is missing, and so is the JAM21 total order on pushes.
- In the ConcurrentHashMap graph the forbidden cycle is `BIN(rel) →po CAS(cnt) →po VAL(read) →rb VAL(write) →po TBL(read) →po BIN(acq) →rb BIN(rel)`.
  It passes through two non-volatile endpoints, so the PSC acyclicity check cannot see it.
  JAM21 forbids the execution because pushes are totally ordered (`pushto`), and that needs no reads-from edge between the threads.
  A rule that only propagates visibility along reads-from, such as the fix that L10 needs, therefore cannot reject it.
  The link from the code to this log is a reading, not a debugged trace.

### Reproduction
From the kit root, after `./setup.sh`:
- `bin/hunt-compile repos/jdk; bin/hunt-run repos/jdk FindingHashMapStaleBinTest jmm` → FAIL (`sc` → PASS).
- `bin/hunt-fetch repos/hystrix $(cat repos/hystrix/coordinates.txt); bin/hunt-compile repos/hystrix`.
  Then `bin/hunt-run repos/hystrix com.netflix.hystrix.util.LongAdderSeededCellTest jmm` → FAIL.
- `bin/hunt-herd repos/jdk/herd/ChmBinRemoveVsValWrite.java.litmus repos/jdk/herd/ChmBinRemoveVsValWrite-llsc.litmus` gives Never for both.
  `ChmBinRemoveVsValWrite{CounterOnly,NoCounter,TableOnly}.java.litmus` give Sometimes (`repos/jdk/logs/herd.txt`).
  So the `baseCount` CAS and both volatile reads of `table` are needed.

The litmus tests in `lincheck-dev/litmus/` are run with `bin/hunt-herd`.
For x86, run `HERDLIB=herd/herdtools7-7.58/herd/libdir herd7 -model x86tso-mixed.cat <file>.x86-litmus`.
The verdicts below were recorded when the files were written. They were not run again for this document.

| test | JAM21 | Arm | x86 | checker must |
|---|---|---|---|---|
| `VolatileFenceUsedReads`, `MpQuasiFenceUsedReads` | Never | Never | Never | reject |
| `ReleaseStoreCasVolatileReads` (the CHM shape), `CasThenVolatileReadBothSides` | Never | Never | Never | reject |
| `VolatileFence`, `MpQuasiFence` (volatile read unused, elided by HotSpot) | Never | Sometimes | Never | allow |
| `StoreBufferingReleaseVolatileRead` (two volatile reads in a row) | Never | Sometimes | Sometimes | allow |
| `ReleaseStoreVolatileReads` (the CHM shape without the CAS) | Sometimes | Sometimes | Sometimes | allow |
| `VolatileWriteThenPlainRead`, `CasThenPlainReadBothSides` | Sometimes | Sometimes | Never | allow |

### What a fix needs
- **The edges.** A volatile write or RMW followed in program order by a volatile access should act like a volatile fence placed between the two.
  The existing fence edges (`SequentialConsistencyMixedAccessRelation.kt:109-157`) would then order the weaker accesses around the pair.
  The pushes, or at least the part of `pushto` that every valid order contains, must also be ordered.
  For ConcurrentHashMap the forced part may not be enough, and a case split over the order of pushes may be needed.
  This has not been settled.
- **Not for two volatile reads.** JAM21 treats them as a push, x86 and Arm do not, and there the checker is right.
- **Ordering every write-then-read pair is unsound.**
  The kit's Arm files assume that HotSpot emits nothing for a volatile load whose value is unused.
  So for `VolatileFence` / `MpQuasiFence` (the Arm files omit the `LDAR`) the outcome is real on Arm.
  Lincheck asserts it with `assertSometimes` in `JmtMemoryModelTests.Test_sb_quasi_fence` (`JmtMemoryModelTests.kt:616-619`, same directory, comment: "JCstress observes this outcome on arm") and in `Test_mp_quasi_fence` (`:348`).
  A sound rule has to know whether the read's value is used.
- **Liveness is not tracked today.**
  The instrumentation has no per-method "value used" information.
  It would need a new liveness analysis next to the existing type and access-path analyzers (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformerChain.kt:38-66`).
  The result would have to be carried down to `ReadAccessLabel` (`ES/EventLabel.kt:616`).
  A wrong analysis would hide real executions, which is worse than these false reports.
- **A CAS does not avoid the question.**
  `CasThenVolatileReadBothSides` (Never) turns into `CasThenPlainReadBothSides` (Sometimes on Arm, with LL/SC) when the volatile read disappears.
  So a CAS followed by a volatile read needs the same liveness information.
  Whether some sub-case is safe without it was not checked with herd7, for example when the second access is itself a write or an RMW.

<a id="l13"></a>

## L13 — Reflective field writes and `MethodHandle` writes are not modelled

**Kind:** tool · **Status at 64b0c39d:** partly fixed ([9baa689e](https://github.com/JetBrains/lincheck/commit/9baa689e4ac76294ab4889452dd7d1912d2ba864)) · **Seen in:** API probe only

### Symptom
A field write made through `java.lang.reflect.Field.set*` or through a setter `MethodHandle` does not show up in the model.
When a thread writes the field this way and another thread reads it with an ordinary `getfield`,
the read can only see the value the checker recorded before the write.
The checker reports no error, so its verdict is wrong without any warning.

The study (Lincheck 017abd2f) caught this with the API probe `ApiCoverageTest.reflectionFieldSet`
(`repos/_api/tests/ApiCoverageTest.kt:86`).
In that probe a helper thread runs `f.setInt(c, 9)`, then it is joined, and then `c.plain` is read.
The only correct outcome is `9`, but the checker reported
`SC outcomes expected:<[9]> but was:<[0]>` (`repos/_api/logs/ApiCoverageTest.reflectionFieldSet.log`).
The API probes were not run again on 64b0c39d, so there is no re-run log for this defect.
The kit has no probe for `MethodHandle` setters.

### Root cause
Verified by reading the code:
- The instrumentation handles `putfield`/`putstatic`, `Unsafe`, `VarHandle` and `Atomic*FieldUpdater` accesses.
  A call through reflection or a `MethodHandle` appears to the checker only as a method call.
- 9baa689e adds `Field` accessors as a special case.
  `isFieldReflectiveSet`/`isFieldReflectiveGet` (`common/src/main/org/jetbrains/lincheck/util/MethodDescriptor.kt:68`)
  recognise `Field.get*`/`Field.set*`.
  `beforeReflectiveFieldAccess` and `processReflectiveFieldAccess`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1681`, `:1716`)
  then turn the call into a modelled read or write of that field's location.
  The hook for this is `processMethodEffects` (`ManagedStrategy.kt:1673`) and the before-call hook (`ManagedStrategy.kt:1803`).
  Its regression tests are `ReflectiveFieldAccessTest` and `ReflectiveFieldWriteTests`
  (`lincheck/src/jvm/test/org/jetbrains/lincheck_test/strategy/eventstructure/`).
- `processMethodEffects` (`ManagedStrategy.kt:1647-1676`) has no case for `MethodHandle`.
  `MethodHandle.invoke*` calls are tracked only as calls (`common/src/main/org/jetbrains/lincheck/util/Libs.kt:402-418`).
  The effect of a handle from `Lookup.findSetter`, `findStaticSetter`, `unreflectSetter`
  (or the matching getters) is never turned into a memory event.

Hypothesis, not checked: the store a setter handle performs runs inside JDK-generated `LambdaForm` code,
which the checker does not see.
If so, the write is invisible in the same way the reflective write was before 9baa689e.

### Reproduction
For the part that is fixed, from the kit root after `./setup.sh`:
```
bin/hunt-compile repos/_api
bin/hunt-run repos/_api ApiCoverageTest reflectionFieldSet
```
On 017abd2f this ends with `HUNT_RESULT ... status=FAIL` after `SC outcomes expected:<[9]> but was:<[0]>`
(`repos/_api/logs/ApiCoverageTest.reflectionFieldSet.log`).
On 64b0c39d it is expected to pass, but this was not run.
The kit has no reproducer for the remaining `MethodHandle` case.
One could be added to `repos/_api/tests/ApiCoverageTest.kt` in the style of line 86.
In the writer, replace `f.setInt(c, 9)` with
`MethodHandles.lookup().findSetter(Cell::class.java, "plain", Int::class.javaPrimitiveType).invoke(c, 9)`.
Expected outcome `9`; the defect would show as `0`.

### What a fix needs
- Model the field-access handles in `processMethodEffects`, in the same way as the `Field.get*`/`Field.set*` special case.
  These are the handles from `findGetter`/`findSetter`/`findStaticGetter`/`findStaticSetter`/`unreflectGetter`/`unreflectSetter`.
  To find the target field, use `MethodHandles.reflectAs(Field::class.java, handle)` or `Lookup.revealDirect`
  (this needs a lookup with access to the field).
- Add a litmus test that runs a setter handle in one thread and a plain read in another.

<a id="l14"></a>

## L14 — Blocking `take`/`put` of JDK blocking queues do not terminate

**Kind:** tool · **Status at 64b0c39d:** open (not re-run; see below) · **Seen in:** probe only

### Symptom
A litmus-style program has one thread call `put(1)` and the main thread call `take()` on a JDK blocking queue.
Under the experimental (event-structure) checker this program gives no result within the 120 s budget:
no verdict, no failure, no statistics.
The probes are `ApiCoverageTest.linkedBlockingQueue` and `ApiCoverageTest.arrayBlockingQueue` (`repos/_api/tests/ApiCoverageTest.kt:104-105`).
Each probe explores the program under `sc` and then under `jmm`, with up to 2000 executions per model, and expects the single outcome `1`.
In the study (017abd2f) both runs ended with `status=TIMEOUT millis=120000`
(`repos/_api/logs/ApiCoverageTest.linkedBlockingQueue.log`, `repos/_api/logs/ApiCoverageTest.arrayBlockingQueue.log`).
The logs contain nothing beyond the usual `Failed to get object field offset for field arg$1` warnings.
So it is not known whether the time went to the `sc` part or to the `jmm` part.

The same probe file passes on programs that use the primitives these queues are built on.
In the study:
- `reentrantLock` passed in 14.4 s;
- `condition` (a `ReentrantLock`, `Condition.await` in a loop, `signalAll`) passed in 45.7 s;
- `semaphore` passed in 11.8 s;
- `parkUnpark` passed in 6.7 s.

The `_api` probes were not part of the re-run on 64b0c39d.

### Root cause
Not determined.
The study did not investigate the cause, and no run with exploration statistics exists.
What the code shows (verified by reading):
- Both queues are in `java.util.concurrent`, so they are instrumented, and they are analyzed as normal code
  (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:480`;
  `common/src/main/org/jetbrains/lincheck/util/AnalysisSections.kt:301-310`, with `analyzeStdLib = true` by default).
- Their locks run through `AbstractQueuedSynchronizer`, which is a `SILENT` section (`AnalysisSections.kt:305`).
  Silent sections still record every access (`AnalysisSections.kt:58-66`).
  So every CAS and volatile access inside the lock, `await` and `signal` becomes an event with its own reads-from choices.
  The event structure has no lock-level model for `ReentrantLock`.
  Only monitors (`synchronized`, `wait`/`notify`) get their own mutex events
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:930-1050`).
  Park and unpark also get their own events.
- `LinkedBlockingQueue.put` takes `putLock`, updates the `AtomicInteger count`, and then takes `takeLock` to signal `notEmpty`.
  `take` waits on `notEmpty` under `takeLock`.
  So this probe holds two locks and a condition, against one lock and one condition in the `condition` probe, which already needs 46 s.

There are two hypotheses, and the data cannot tell them apart:
- (a) The exploration is finite but far larger than the budget. This would be the same cost as L26.
- (b) The exploration does not terminate. For example, a wait loop could be re-explored without bound.

A third possibility is a hang inside the checker itself.
It is less likely, because an invocation that hangs in the tested code should end with the runner's invocation timeout and a failure.

### Reproduction
From the kit root, after `./setup.sh`, compile the probe directory and run the two probes (JDK 17):
```
bin/hunt-compile repos/_api
bin/hunt-run repos/_api ApiCoverageTest linkedBlockingQueue 120
bin/hunt-run repos/_api ApiCoverageTest arrayBlockingQueue 120
```
Expected on 64b0c39d, if the defect is still there: `HUNT_RESULT ... status=TIMEOUT`.
To tell (a) from (b), run the probes again with `HUNT_JVM_ARGS=-Dlincheck.logLevel=INFO`.
With INFO, `Strategy.runIteration` logs the number of invocations and the event-structure statistics when it ends
(`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/Strategy.kt:141`; `EventStructureStrategy.kt:182-185`).
Also lower the `invocations` argument of `explore` in the probe and look at whether the run time grows with it.
For comparison, run `ApiCoverageTest condition`.

### What a fix needs
- First a diagnosis: run statistics with a small invocation budget, and a split between `sc` and `jmm`.
- If the cause is (a), the fix is the L26 one:
  model `AbstractQueuedSynchronizer`-based locks and conditions at the API level, as monitors already are, instead of exploring their internal CAS loops.
- If the cause is (b), find the loop that the exploration revisits and bound it.

<a id="l15"></a>

## L15 — Objects allocated in code the checker does not instrument change identity on replay

**Kind:** tool · **Status at 64b0c39d:** partly fixed ([6a7ce7c9](https://github.com/JetBrains/lincheck/commit/6a7ce7c9c104c552c4f0b0c25b53b600c5eb9fc4)) · **Seen in:** resilience4j, spring, guava; httpcore5, commons-pool, aws-sdk (second run)

### Symptom
Under the experimental (event-structure) checker (`sc`, `jmm`), checked code writes an object into a tracked field.
If the checker never saw that object being allocated, the next replay of the execution fails and Lincheck reports an internal error
("Wow! You've caught a bug in Lincheck"):
`Expected to replay event with label [..] Write(X@n::f, A) but got Write(X@n::f, B)`.
After that come further replay errors and `Check failed.` messages, and the test gets no verdict.
The `classic` strategy passes the same tests.

The re-run on 64b0c39d still fails for these objects:
- `Duration.ofSeconds`: `ToolGapJdkAllocatedValueTest.sc` fails with
  `[0, 7] Write(DurationBox@5::duration, 6) but got Write(DurationBox@5::duration, 8)`.
- `ByteBuffer.wrap`: `ToolGapOpaqueAllocationTest.sc` fails with `Write(ToolGapOpaqueAllocationTest@4::buffer, 6) but got ...buffer, 9)`.
- `ZonedDateTime.now()` in Resilience4j's bulkhead events:
  `FindingBulkheadEventFlagTest.jmm` fails with `Write(BulkheadOnCallPermittedEvent@24::creationTime, 25) but got ...creationTime, 39)`.

The study (017abd2f) failed in the same way, plus `array.clone()` (`ToolGapClonedArrayValueTest.sc`).
On 64b0c39d the array-clone case passes.

### Root cause
Verified by reading the code:
- Only `afterObjectConstructor` registers an object as `NEW`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1513-1518`).
  It is called after an instrumented `NEW`, and from `processMethodEffects` for a short fixed list of methods
  (`Arrays.copyOf`/`copyOfRange`, `Array.newInstance`, `clone`; `ManagedStrategy.kt:1657-1670`).
- In the event-structure tracker, a `NEW` object gets an allocation event.
  On replay, that event gives the object back its earlier number
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureObjectTracker.kt:104-121`,
  `.../eventstructure/EventStructure.kt:1353-1365`).
- Any other object is first registered when it is used, through `registerObjectIfAbsent` → `registerExternalObject`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ObjectTracker.kt:165-166`, `:517-535`).
  For a value written to a field, that use goes through `registerValueIfAbsent` (`EventStructureObjectTracker.kt:149-153`).
  The object then gets the next number from `objectCounter` (`ObjectTracker.kt:524`).
  The counter is not reset between invocations (`EventStructure.kt:1357-1361`; `reset` keeps external entries,
  `EventStructureObjectTracker.kt:138-140`).
  An external entry is attached to the init event, not to an allocation event (`EventStructureObjectTracker.kt:89-99`).
- So an object that is created afresh in every invocation outside an observed `NEW` gets a new number each time (6, then 8).
  The written value is part of the write label, and the replay check `check(event.label == label)` fails
  (`EventStructure.kt:1050-1051`).
- 6a7ce7c9 made `isCloneMethod` match the synthetic `clone` of array types as well
  (`common/src/main/org/jetbrains/lincheck/util/MethodDescriptor.kt:60-61`).
  As a result, an array clone is now registered as an allocation.
  Its regression tests are `ArrayCloneReplayTest` and `ArrayCloneRepresentationTest`.
  The same commit replaced the `get(obj)!!` lookups with lazy registration (L16).
  This avoids the crash, but the replay still breaks, because the object is registered as external, without an allocation event.

Not determined: why these JDK allocations are not seen as `NEW`.
It could be that the JDK classes are not instrumented, or that they are instrumented lazily, too late.
`Collectors$CollectorImpl.<init>` is instrumented in the neo4j log, so this is not true of the whole JDK.

### Reproduction
From the kit root, after `./setup.sh`:
```
python3 scripts/run_findings.py --repo resilience4j     # fetches and compiles
bin/hunt-run repos/resilience4j ToolGapJdkAllocatedValueTest sc
bin/hunt-run repos/spring ToolGapOpaqueAllocationTest sc            # after run_findings.py --repo spring
bin/hunt-run repos/resilience4j FindingBulkheadEventFlagTest jmm
```
Defect line: `[ERROR] Expected to replay event with label [0, 7] Write(DurationBox@5::duration, 6) but got Write(DurationBox@5::duration, 8)`,
followed by `HUNT_RESULT ... status=FAIL`.
Re-run logs:
- `review/rerun-64b0c39d-logs/resilience4j/ToolGapJdkAllocatedValueTest.sc.log`
- `review/rerun-64b0c39d-logs/spring/ToolGapOpaqueAllocationTest.sc.log`
- `review/rerun-64b0c39d-logs/resilience4j/FindingBulkheadEventFlagTest.jmm.log`
- passing case: `review/rerun-64b0c39d-logs/resilience4j/ToolGapClonedArrayValueTest.sc.log`

Study logs:
- `repos/resilience4j/logs/ToolGapJdkAllocatedValueTest.sc.log`
- `repos/resilience4j/logs/ToolGapClonedArrayValueTest.sc.log`
- `repos/spring/logs/ToolGapOpaqueAllocationTest.sc.log`
- `repos/resilience4j/logs/FindingBulkheadEventFlagTest.jmm.log`

### What a fix needs
An object that is first seen during an invocation should get a number that is stable across replays.
This number cannot come from a global counter.
One option: when a thread first meets an object that is not registered, record an allocation-like event in that thread.
On replay, take the number from that event, as is done for `NEW` objects.
Another option: make the uninstrumented factories visible (instrument them, or treat their results as allocations).
That does not scale to every JDK factory method.
Regression tests: `Duration.ofSeconds`, `ByteBuffer.wrap`, `Arrays.asList`.

<a id="l16"></a>

## L16 — Objects the checker has not registered: `Enum.values()[i]`, objects captured by a lambda created before the execution, JDK class initialisers running in tested code

**Kind:** tool · **Status at 64b0c39d:** partly fixed ([6a7ce7c9](https://github.com/JetBrains/lincheck/commit/6a7ce7c9c104c552c4f0b0c25b53b600c5eb9fc4)) · **Seen in:** resilience4j, guava, spring, caffeine; clhm, spectator, vavr, commons-pool, lucene, aws-sdk (second run)

### Symptom
In the study (017abd2f), the experimental checker crashed with `NullPointerException` at
`getFieldAccessMemoryLocation`/`getArrayAccessMemoryLocation` (`MemoryLocation.kt:61`/`:69` of that build), followed by
"Expected to replay event …" errors.
This happened when tested code touched an object the object tracker had never registered.
Examples:
- `Color.values()[i]` (`repos/resilience4j/logs/ToolGapEnumValuesTest.sc.log`)
- `java.time.ZoneId.<clinit>` running inside an operation (`repos/resilience4j/logs/FindingBulkheadEventFlagTest.scWithoutWarmUp.log`)
- a lambda created in the test constructor that captures the test instance
  (`repos/spring/logs/ToolGapLambdaCaptureTest.sc.log`, `repos/guava/logs/SequentialExecutorTest.sc.log`)

Re-run on 64b0c39d:
- `ToolGapEnumValuesTest.sc` passes.
- The lambda case no longer crashes with an NPE, but its replay still breaks.
  `ToolGapLambdaCaptureTest.sc` fails with
  `[0, 7] Read^req(ToolGapLambdaCaptureTest@4::calls) but got Read^req(ToolGapLambdaCaptureTest@8::calls)`.
  Guava's `SequentialExecutorTest` (`sc`, `jmm`; its constructor creates `Executor { pending.add(it) }`) fails with
  `Read^req(SequentialExecutorTest@4::pending) but got Read^req(SequentialExecutorTest@46::pending)`.
  `[WARN] Failed to get object field offset for field arg$1` comes before both errors.

The re-run attributes Scala's `LazyListTest` (`sc`, `jmm`) to L15/L16 (L15: replay after JDK allocations).
Its failure, `Read^req(CountingElement@5::evaluations) but got Read^req(scala.collection.immutable.LazyList$::MODULE$)`,
was not analysed further.

### Root cause
Verified by reading the code:
- 6a7ce7c9 replaced the `get(obj)!!` lookups with `registerObjectIfAbsent`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/MemoryLocation.kt:61`, `:68`).
  So an object the tracker has never seen is now registered as external on its first field or array access.
  Its regression tests are in `lincheck/src/jvm/test/org/jetbrains/lincheck_test/strategy/eventstructure/UnregisteredObjectsTest.kt`.
- `testLambdaCapturedBeforeExecution` in that file covers a lambda whose holder is created **once**, outside the checked block.
  That holder is the same external object in every invocation.
  The test instance, however, is created anew for every invocation by `testClass.newDefaultInstance()`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/runner/ExecutionScenarioRunner.kt:199-200`, called at `:307` before `setEventTracker()`).
  It is registered as `NEW` only afterwards (`.../eventstructure/EventStructureStrategy.kt:490-500`).
  The lambda its constructor creates never passes `afterInvokeDynamicObjectCreation` (`ManagedStrategy.kt:1520-1533`).
  The lambda's class is hidden, so `Unsafe.objectFieldOffset` refuses its captured field `arg$1`.
  This is where the warning comes from (`common/src/main/org/jetbrains/lincheck/util/UnsafeHolder.kt:316-323`).
- Other lookups still have `!!`: `getAtomicAccessMemoryLocation` for `Atomic*` objects (`MemoryLocation.kt:88`,
  `objID = get(info.obj)!!.objectNumber`).
  Caffeine's T3 hit this site in the study: a ticker lambda over an `AtomicLong` (`repos/caffeine/RESULT.md`).
  It was not run again.
  `getObjectNumber` (`ObjectTracker.kt:247-248`) has the same `!!` and is used for monitors (`EventStructureStrategy.kt:922`, `:931`, …).
- No regression test covers a JDK class initialiser that runs inside checked code.

Hypothesis, consistent with both logs but not checked:
- An allocation label caches the initial values of the allocated object's fields
  (`.../eventstructure/EventLabel.kt:271-276`).
  On replay, the test instance's allocation event is reused, so the read of `task` returns the lambda of the first invocation.
  External objects keep strong references (`EventStructureObjectTracker.kt:89-99`, `:138-140`).
- That lambda captured the first invocation's test instance.
  This instance is no longer registered: in the study this caused the NPE, and now it is registered again as a new external object (`@8`).

### Reproduction
From the kit root, after `./setup.sh`:
```
python3 scripts/run_findings.py --repo spring     # fetches and compiles
bin/hunt-run repos/spring ToolGapLambdaCaptureTest sc
bin/hunt-fetch repos/guava $(cat repos/guava/coordinates.txt) && bin/hunt-compile repos/guava   # guava has no findings
bin/hunt-run repos/guava SequentialExecutorTest sc
```
Defect line: `[ERROR] Expected to replay event with label [0, 7] Read^req(ToolGapLambdaCaptureTest@4::calls) but got Read^req(ToolGapLambdaCaptureTest@8::calls)`.

Re-run logs:
- `review/rerun-64b0c39d-logs/spring/ToolGapLambdaCaptureTest.sc.log`
- `review/rerun-64b0c39d-logs/guava/SequentialExecutorTest.sc.log`, `.../SequentialExecutorTest.jmm.log`
- `review/rerun-64b0c39d-logs/scala/LazyListTest.sc.log`, `.../LazyListTest.jmm.log`
- passing case: `review/rerun-64b0c39d-logs/resilience4j/ToolGapEnumValuesTest.sc.log`

Study logs: those listed under Symptom.

### What a fix needs
- Make state that the test constructor creates outside the analysis stable across invocations.
  Two options: run the constructor with object tracking on, or invalidate the cached initial values of the test instance in each invocation.
- Replace the remaining `get(..)!!` lookups (`MemoryLocation.kt:88`, `ObjectTracker.kt:248`) with lazy registration.
- Add regression tests for a lambda created in the test constructor, and for a JDK `<clinit>` that runs inside an operation.

<a id="l18"></a>

## L18 — Value type mismatches (a `long` written into a `byte[]`, `VarHandle.set(longField, int)`)

**Kind:** tool · **Status at 64b0c39d:** partly fixed ([887a7b44](https://github.com/JetBrains/lincheck/commit/887a7b44ec6fbaf5ed814d4c5e62548a72542994)) · **Seen in:** agrona, caffeine

### Symptom
The study (017abd2f) hit two type mismatches inside the experimental checker.
- Agrona's `AtomicCounter` over an `UnsafeBuffer(byte[])`: `AtomicCounterTest` fails `sc` and `jmm` with
  `ClassCastException: class java.lang.Byte cannot be cast to class java.lang.Long` (`repos/agrona/RESULT.md`).
  `classic` passes (`repos/agrona/logs/AtomicCounterTest.classic.log`).
  The study's `sc`/`jmm` logs of this test are not in the kit.
- Caffeine: `VarHandle.set` on a `long` field with an `int` argument fails with
  `ClassCastException: class java.lang.Integer cannot be cast to class java.lang.Long` in `getOrRegisterValueID`
  (`repos/caffeine/RESULT.md`, reproducer `repos/caffeine/tests/ToolGapVarHandleIntToLongTest.kt`, not run).

On 64b0c39d, `AtomicCounterTest` still fails `sc` and `jmm`, now with a different exception:
`[ERROR] argument type mismatch` / `java.lang.IllegalArgumentException` at `java.lang.reflect.Array.set`.
The call path is `ArrayElementMemoryLocation.write(MemoryLocation.kt:310)` ← `EventStructureMemoryTracker.addReadResponse`.
It is reached from `org.agrona.UnsafeApi.getAndAddLong` in `AtomicCounter.increment`/`getAndAdd`
(30 such `[ERROR]` entries per log, then "Wow! You've caught a bug in Lincheck").

### Root cause
Verified by reading the code:
- An `Unsafe` access on an array is mapped to one array element: `index = (offset - arrayBaseOffset) / arrayIndexScale`
  (`common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:300-312`).
  The type of the access comes from the method name (`getAndAddLong` → `LONG`, `AtomicMethods.kt:757-768`;
  used at `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/MemoryLocation.kt:148-153`).
  For a `byte[]`, the scale is 1, so an 8-byte `long` access becomes an `ArrayElementMemoryLocation`
  of type `LONG` on a single `byte` element.
- 887a7b44 widens narrower boxed values in `getOrRegisterValueID`
  (`.../eventstructure/EventStructureObjectTracker.kt:171-191`).
  `LONG` now also accepts `Int`/`Short`/`Byte`/`Char`.
  This fixes `VarHandle.set(longField, int)` (test `lincheck/src/jvm/test-jdk11/org/jetbrains/lincheck_test/strategy/eventstructure/VarHandleWideningTest.kt`).
  As a side effect, reading the initial `Byte` of a `byte[]` element as a `LONG` no longer throws.
- The failure therefore moved to the write.
  An RMW writes its new value back to memory (`.../eventstructure/EventStructureStrategy.kt:742`).
  It does so via `ArrayElementMemoryLocation.write`, which calls `ReflectArray.set(array, index, value)` with a `java.lang.Long`
  on a `byte[]` (`MemoryLocation.kt:308-311`), and `Array.set` rejects that.
- Even without the exception, the model would be wrong.
  An 8-byte access covers 8 elements, and the model has no notion of mixed-size or overlapping locations.
  So a `getLong` at offset 0 and a `getByte` at offset 3 are treated as unrelated locations.
  Off-heap accesses (`Unsafe` with a `null` base and an absolute address) end in
  `error("Failed to determine unsafe object access location")` (`AtomicMethods.kt:344`).
  Agrona's `AtomicBuffer` structures use both kinds of access.

### Reproduction
From the kit root, after `./setup.sh`:
```
python3 scripts/run_findings.py --repo agrona     # fetches and compiles
HUNT_JVM_ARGS="--add-opens java.base/jdk.internal.misc=ALL-UNNAMED -XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote" \
  bin/hunt-run repos/agrona AtomicCounterTest sc     # likewise: jmm
```
These are the `jvm_args` of the agrona findings in `data/findings.json` (F13, F71).
The re-run log does not record which JVM arguments were used.
Defect lines: `[ERROR] argument type mismatch`, then `at java.base/java.lang.reflect.Array.set(Native Method)`
and `at org.jetbrains.lincheck.strategy.managed.ArrayElementMemoryLocation.write(MemoryLocation.kt:310)`.
Each run ends with `HUNT_RESULT class=AtomicCounterTest method=sc status=FAIL`.

Re-run logs: `review/rerun-64b0c39d-logs/agrona/AtomicCounterTest.sc.log` and
`review/rerun-64b0c39d-logs/agrona/AtomicCounterTest.jmm.log`.
Study log: `repos/agrona/logs/AtomicCounterTest.classic.log` (`classic`, PASS).

### What a fix needs
- Model `Unsafe` accesses whose width differs from the array's element width.
  Either treat the bytes `[offset, offset + width)` as one location and keep track of overlaps, or reject such accesses with a clear "not supported" error.
  Silently mapping them to one element is the current behaviour.
- At least, do not pass a value of the access type to `Array.set` on an array whose component type differs.
- Add a regression test: `Unsafe.getAndAddLong` on a `byte[]`, racing with a `getLong` at the same offset.

<a id="l19"></a>

## L19 — `suspend` operations and `startCoroutine` under the experimental strategy

**Kind:** tool · **Status at 64b0c39d:** open · **Seen in:** coroutines

### Symptom
In `ChannelRendezvousTest` (kotlinx.coroutines 1.11.0, `Channel(RENDEZVOUS)`), the custom scenarios use the `suspend` operations `send` and `receive`.
Under `sc` and `jmm`, the first of these scenarios (`send(1)` ‖ `receive()`) ends in an internal error:
```
[ERROR] Expected to replay event with label [0, 44] Write(CancellableContinuationImpl@14::delegate, 15)
        but got Write(CancellableContinuationImpl@14::delegate, 47)
  at ...EventStructure.addEvent(EventStructure.kt:1051) ... at kotlinx.coroutines.CancellableContinuationImpl.<init>(CancellableContinuationImpl.kt:31)
  at ...BufferedChannel.sendOnNoWaiterSuspend(BufferedChannel.kt:3189) ... at ChannelRendezvousTest.send(ChannelRendezvousTest.kt:247)
```
Then come more replay errors, a `Check failed.` in `EventStructure.tryReplayEvent`, and "Wow! You've caught a bug in Lincheck".
The same test passes under `classic`.
The six litmus blocks of the same test do not use Lincheck's suspending operations, and they pass under `sc` and `jmm`.

Runs:
- Re-run on 64b0c39d: `review/rerun-64b0c39d-logs/coroutines/ChannelRendezvousTest.sc.log` and `ChannelRendezvousTest.jmm.log`. Both fail; under `jmm` the label is `[0, 46]`, with the same values 15 and 47.
- Study: `repos/coroutines/logs/ChannelRendezvousTest.{sc,jmm,classic}.log`.

The study also hit a second form of the defect.
A coroutine started with `startCoroutine` inside checked code, in the first version of `StateFlowCollectorTest`, failed with a `NullPointerException` in `getFieldAccessMemoryLocation` under `sc` and `jmm`.
Under `classic` it passed (`repos/coroutines/logs/StateFlowCollectorTest.classic.run1-startCoroutine.log`).
The sources of that run are in `repos/coroutines/logs/StateFlowCollectorTest.kt.run1-startCoroutine.txt` and `HuntSupport.kt.run1-startCoroutine.txt`.
The `sc`/`jmm` logs of that version were not kept, and this form was not re-run on 64b0c39d.

### Root cause
Verified by reading the code:
- The event structure identifies an object by its number.
  An object that the checker saw being allocated keeps its number on replay, through its allocation event.
  Any other object is registered as `EXTERNAL` the first time it is used, with the next value of `objectCounter`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ObjectTracker.kt:165-166`, `:520-535`).
  The counter is not reset between executions (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureObjectTracker.kt:138-140`).
  The object written is part of a write's label, and replay compares labels (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructure.kt:1050-1051`).
- Lincheck's own coroutine runner intercepts continuations in an ignored section.
  It allocates a fresh `Continuation` on every call (`lincheck/src/jvm/main/org/jetbrains/lincheck/runner/ExecutionScenarioRunner.kt:146-169`).
  `kotlin.coroutines.jvm.internal.*`, where `ContinuationImpl.intercepted()` caches that object, is not instrumented
  (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:513`).
- Calls into `kotlin.coroutines.intrinsics.IntrinsicsKt` are wrapped in an ignored section
  (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/MethodCallTransformer.kt:58-62`,
  `jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationUtils.kt:625-628`).
  That is where `startCoroutine` → `createCoroutineUnintercepted` creates the coroutine object.

Hypothesis, consistent with the log but not traced in a debugger:
- `CancellableContinuationImpl.delegate` receives `uCont.intercepted()`.
  This is the runner's continuation, created in an ignored section, so it is a new external object in every execution.
  It is object 15 in the recorded execution and object 47 on replay.
  This is the same mechanism as L15 (objects allocated outside instrumented code), triggered by Lincheck's own runner.
- For `startCoroutine`, the coroutine object is likewise never allocated in view of the checker.
  The study's `NullPointerException` came from the old `get(obj)!!` lookup.
  Since 6a7ce7c9 that lookup registers the object lazily (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/MemoryLocation.kt:59-61`).
  So on 64b0c39d this form presumably turns into the same replay mismatch. This was not run.

The suspension itself is modelled (coroutine suspend/resume events, `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:622-660`).
What breaks is the identity of the objects that the coroutine machinery creates outside the checker's view.

### Reproduction
From the kit root, after `./setup.sh` (JDK 17). The kit's `repos/coroutines/lib-first/` puts kotlinx.coroutines 1.11.0 ahead of Lincheck's own copy.
```
bin/hunt-fetch repos/coroutines $(cat repos/coroutines/coordinates.txt)
bin/hunt-compile repos/coroutines
bin/hunt-run repos/coroutines ChannelRendezvousTest sc
bin/hunt-run repos/coroutines ChannelRendezvousTest jmm
bin/hunt-run repos/coroutines ChannelRendezvousTest classic   # passes
```
The `sc` run shows the `Expected to replay event ... Write(CancellableContinuationImpl@14::delegate, 15) but got ... 47` error above.
It ends with `HUNT_PART ... linearizability of send, receive, tryReceive, close (sampled): FAIL` and `HUNT_RESULT ... status=FAIL`.

To check the `startCoroutine` form, put the run-1 sources back and run `jmm`:
copy `logs/StateFlowCollectorTest.kt.run1-startCoroutine.txt` over `tests/StateFlowCollectorTest.kt`,
and `logs/HuntSupport.kt.run1-startCoroutine.txt` over `tests/HuntSupport.kt`.
Restore both files afterwards.

### What a fix needs
- Give the objects that the runner and the coroutine intrinsics create a stable identity across executions.
  One option is to register them as allocations: the intercepted continuation in `ExecutionScenarioRunner`, and the coroutine created by `createCoroutineUnintercepted`.
  The other is to keep them out of the compared write labels.
- The general fix for objects created in uninstrumented code (L15) would cover both.

<a id="l20"></a>

## L20 — Static state survives from one explored execution to the next

**Kind:** tool · **Status at 64b0c39d:** open (related: initial values of static fields are now preserved across tracked writes, 1f9b230f) · **Seen in:** tomcat, druid, skywalking, hikaricp; twitter-util, clhm, prometheus, hbase, micrometer, aws-sdk (second run)

### Symptom
The experimental (event-structure) checker runs every execution on the real heap and then replays its prefix to explore the next one.
State that one execution leaves behind, and that the checker does not restore, is seen by the next execution.
The replayed events then differ from the recorded ones.
The test gets no verdict.
It fails with internal errors: `Check failed.` in `EventStructure` or a `NullPointerException`, then `Expected to replay event …`, then "Wow! You've caught a bug in Lincheck".
The `classic` strategy runs the same tests.

Cases in the study (017abd2f):
- tomcat, `StringCacheResetTest.{sc,jmm}`, a static cache.
  `Check failed` at `EventStructure.addResponseEvents` while replaying the read of the static `StringCache.ccCache`
  (`repos/tomcat/logs/StringCacheResetTest.sc.log`).
  On 64b0c39d both runs report invalid results instead, and no checker error
  (`review/rerun-64b0c39d-logs/tomcat/StringCacheResetTest.sc.log`, `…jmm.log`).
  This is consistent with 1f9b230f, which caches the initial value of a static field.
- hikaricp, `FindingStaleCloseStatementLeakTest.{sc,jmm}`, `ThreadLocal` values.
  In the second invocation, `ConcurrentBag.borrow` gets from `threadLocalList.get()` the list that the same worker thread created in the first invocation.
  The run fails with a `NullPointerException`, then `Expected to replay event with label [1, 25] Read^req(ConcurrentBag@13::useWeakThreadLocals) but got …`
  (`repos/hikaricp/logs/FindingStaleCloseStatementLeakTest.sc.log`). Not re-run.
- druid (the static `LongExprEval.TRUE`) and skywalking (the enum singleton `ConsumerPoolFactory.INSTANCE`).
  The tests avoided these objects (`repos/druid/RESULT.md`, `repos/skywalking/RESULT.md`), so no log shows the failure.

The re-run summary attributes two more `Check failed` logs to L20. Reading them gives a different picture:
- `review/rerun-64b0c39d-logs/guava/FuturesLitmusTest.jmm.log`:
  `Check failed` at `EventStructure.addObjectAllocationEvent` (`check(event.label is ObjectAllocationLabel)`, `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructure.kt:1356`).
  The replay meets an allocation of `Arrays$ArrayList` (`listOf(in0, in1)`) that the recorded execution did not have.
  The allocation is reported from `AbstractCollection.<init>`. The likely cause is lazy instrumentation, described below.
- `review/rerun-64b0c39d-logs/hdrhistogram/FindingAutoResizeStaleHighestTrackableTest.{sc,jmm}.log`: not L20.
  The first error is `InvocationTargetException` … `ArrayIndexOutOfBoundsException: Index 3 out of bounds for length 3` in `ArrayElementMemoryLocation.read`.
  The checker reads the initial value of an `AtomicLongArray` cell at an index that the program accesses on purpose, to make `ConcurrentHistogram` resize.
  The `Check failed` follows from that error.
  This is the atomic-array counterpart of the out-of-bounds case that cba944e0 fixed only for plain array reads and writes
  (`isArrayIndexInBounds`, `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1312`, `:1463`, `:2508`).
  The case should be filed separately.

The second run (on 64b0c39d) met three more sources of such state:
- `ThreadLocal` values, as in hikaricp. twitter-util's `Local.save` finds on a reused worker thread the `ContextRef`
  that an earlier execution created:
  `Expected to replay event with label [0, 38] Read^req(com.twitter.util.Local$Context$::MODULE$) but got Read^req(ContextRef@43::ctx)`
  (`repos/twitter-util/logs/AsyncSemaphoreTest.sc.log:15`).
  clhm keeps its counter hash in a static `ThreadLocal`; its tests pinned the hash to avoid the defect.
- The lazy-instrumentation case of guava. prometheus fails with the same `Check failed` for an `Arrays$ArrayList`
  allocation (`repos/prometheus/logs/FindingCounterClearRaceTest.sc.log:19`); micrometer fails with
  `Expected to replay event with label [1, 1364] Alloc(UnmodifiableRandomAccessList@109) but got Write(ArrayList@108::a, 106)`
  (`repos/micrometer/logs/FindingCompositeAddLostChildTest.sc.log:16`).
  Under eager instrumentation (`-Dlincheck.instrumentAllClasses=true`) the prometheus test replays that allocation
  and fails at the next one, a capturing lambda (`ManagedStrategy.afterInvokeDynamicObjectCreation`,
  `repos/prometheus/verify-logs/FindingCounterClearRaceTest.sc.log:20-26`): eager instrumentation alone does not
  remove the divergence.
- State that the garbage collector changes. hbase's `WeakObjectPool` polls a `ReferenceQueue` that the reference
  handler fills between executions, and the replay takes the other branch:
  `Expected to replay event with label [0, 156] Read^req(WeakObjectPool@6::purgeLock) but got Read^req(WeakObjectPool@6::referenceCache)`
  (`repos/hbase/logs/KeyLockerTest.sc.log:15`).

### Root cause
Verified by reading the code:
- The event structure reads initial values lazily from real memory and caches them in labels that outlive one execution.
  For a static field the value is cached in the init label (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventLabel.kt:240-242`, since 1f9b230f).
  For a field of an object it is cached in the object's allocation label (`EventLabel.kt:273-276`), read through `memoryInitializer`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:61-65`, `:710-718`).
- Between executions, only `SnapshotTracker` restores memory (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:225-232`; `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/Strategy.kt:131-134`).
  It records a static field, and the fields of objects reachable from one, only when instrumented code accesses them
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/SnapshotTracker.kt:49-60`).
  It follows the object graph eagerly only for `java.util.*` values (`SnapshotTracker.kt:204-211`).
- Nothing restores the following:
  - `ThreadLocal` values. `java.lang.ThreadLocal` is not instrumented (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:472-483`),
    and the runner's worker threads are pre-spawned and reused (`lincheck/src/jvm/main/org/jetbrains/lincheck/runner/ActiveThreadPoolExecutor.kt:28`).
  - State that uninstrumented code changes.

  Some objects are created before the execution starts: static values, and objects built in the test-class constructor.
  They are registered as external, with strong references, and survive every reset
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureObjectTracker.kt:89-99`, `:138-140`).
  The test instance is new in every invocation (`lincheck/src/jvm/main/org/jetbrains/lincheck/runner/ExecutionScenarioRunner.kt:199-211`).
  But on replay it is matched to the recorded allocation event, whose cached initial values name the first invocation's objects
  (`EventStructureStrategy.kt:491-500`, `EventLabel.kt:273-276`).
  So later executions work on those objects, and their real, unrestored state.
  The hikaricp log matches this reading.

The cause of the guava case is a hypothesis. It is consistent with the stack trace, but not traced.
Under the experimental strategy, classes that are already loaded are instrumented lazily, on first request during a run
(`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/LincheckInstrumentation.kt:121-124`, `:420-434`, `:666-687`).
A class that ran uninstrumented in the recorded execution runs instrumented on replay, and its new events do not match.
The study met the same effect in `repos/scala/RESULT.md` (G3, `LazyListTest`).

### Reproduction
From the kit root, after `./setup.sh`:
```
python3 scripts/run_findings.py --repo hikaricp       # fetches and compiles
bin/hunt-run repos/hikaricp FindingStaleCloseStatementLeakTest sc     # study: NPE, then "Expected to replay event"
bin/hunt-fetch repos/guava $(cat repos/guava/coordinates.txt); bin/hunt-compile repos/guava
bin/hunt-run repos/guava FuturesLitmusTest jmm     # re-run: "Check failed" in addObjectAllocationEvent (inCompletionOrder)
```
For the lazy-instrumentation hypothesis, run the guava test again with `HUNT_JVM_ARGS=-Dlincheck.instrumentAllClasses=true`.
This flag selects eager instrumentation (`LincheckInstrumentation.kt:427`, `:840`).
Note that under eager instrumentation the scala test met another error, G4.

### What a fix needs
- Make every execution start from the same state. Two options:
  - snapshot and restore everything the execution can reach, including `ThreadLocal` maps of the worker threads and state written by uninstrumented code;
  - or run each execution on fresh worker threads, with a fresh test instance, and with initial values re-read per execution instead of cached from the first.
- Instrument eagerly, or at least never change the instrumentation of a class in the middle of an exploration.

<a id="l21"></a>

## L21 — Field stores before the super-constructor call, `Arrays.copyOf`, and `Reference.referent` are invisible

**Kind:** false-negative · **Status at 64b0c39d:** open · **Seen in:** scala, rxjava, spring; concurrency-limits (second run)

### Symptom
Some stores happen in real memory but are never recorded as write events.
In the model, the value of such a store becomes the location's *initial* value.
A racing reader therefore can never see the default value (`null`, `0`) before the store, and unsafe publication through these stores is not found under `jmm`.
No error is reported; the test just passes.
- rxjava: `ToolGapArraysCopyOfTest` (`repos/rxjava/tests/ToolGapArraysCopyOfTest.kt`) publishes a copied array through a plain field.
  With an explicit allocation and `System.arraycopy`, `jmm` finds the racy outcome: `jmmExplicitCopy` PASS, `values={1=2, null=1}`.
  With `Arrays.copyOf` it does not: `jmmArraysCopyOf` FAIL, `values={1=2}`, "TOOL GAP: null is missing".
  A growing `ArrayList` does not either: `jmmArrayListGrow` FAIL, `values={1=4}`.
  All three explorations were exhaustive (`repos/rxjava/logs/ToolGapArraysCopyOfTest.*.log`).
- scala: `FindingEnumerationValuesTest.jmm` passes (`repos/scala/logs/FindingEnumerationValuesTest.jmm.log`).
  The JLS allows a reader to see `ValueSet.nnIds == null` there: `repos/scala/RESULT.md` C1, cross-checked with herd7 under JAM21.
  scalac stores `nnIds` before the call of `AbstractSet.<init>`.
- spring: `ConcurrentReferenceHashMap` rebuilds entries from new soft references, which a reader reads without a lock.
  The referent's write and read are invisible.
  The candidate C2 of `repos/spring/RESULT.md` could not be checked, so `tests/FindingReferenceMapPublicationTest.kt` was never run.
  guava saw the same with `Reference.referent` (`repos/guava/RESULT.md`, tool gaps).
- concurrency-limits (second run) shows the other side, a false failure.
  `Arrays.sort` writes into an array that already has tracked writes; its stores are not events, so later reads
  return the values of the tracked writes, from before the sort.
  `ImmutablePercentileSampleWindow.getTrackedRttNanos` copies the samples, sorts the copy and reads one index:
  the checker returns 3 ms where the sorted array holds 2 ms, and `sc` and `jmm` fail a test that `classic` passes
  (`repos/concurrency-limits/logs/PercentileWindowLostSampleTest.sc.log:496-513`).

None of these tests is in the re-run on 64b0c39d.
The code paths below are unchanged at 64b0c39d.

### Root cause
Verified by reading the code:
- The experimental checker takes initial values from real memory, at the first tracked access.
  `addWriteEvent` forces the evaluation "before possibly overwriting it"
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:710-718`).
  The value is read by `memoryInitializer` (`EventStructureStrategy.kt:61-65`) and cached in the allocation label
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventLabel.kt:273-276`).
  Any untracked store that precedes the first tracked access is therefore folded into the initial value.
- **Stores before `super()`.**
  A `putfield` on an uninitialized `this` is instrumented with the placeholder owner `Injections.UNINITIALIZED_THIS`
  (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/SharedMemoryAccessTransformer.kt:214`, `:248-258`).
  The object tracker refuses to track that owner (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ObjectTracker.kt:545-546`).
  So `beforeWriteField` returns before creating an event (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1414-1417`).
  scalac stores constructor parameters this way, and javac stores `this$0` of inner classes this way.
- **`Arrays.copyOf`.** `java.util.Arrays` is not instrumented
  (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:748`, `common/src/main/org/jetbrains/lincheck/util/Libs.kt:206-207`).
  The copy loop inside it is not visible.
  After the call returns, `processMethodEffects` registers the result as a new object (`ManagedStrategy.kt:1657-1670`).
  At that point the copied elements are already in memory, and they become the array's initial values.
  `ArrayList.grow` is `elementData = Arrays.copyOf(...)`.
  Contrast: a `System.arraycopy` call in instrumented code is intercepted as writes (`ManagedStrategy.kt:1626-1640`).
  The same holds for the other methods of `Arrays` that write into an array, such as `sort` and `fill`.
- **`Reference.referent`.** Of `java.*`, the experimental profile transforms only `java.lang.Thread`, `java.lang.Throwable` and `java.util.*`
  (`TransformationProfile.kt:472-483`).
  So the constructor of `java.lang.ref.Reference` and its `get()` run uninstrumented.
  `get()` is not an atomic-API method either (`common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:108-117`).
  The referent is neither written nor read in the model.
  Clearing by the GC is not modelled at all.

### Reproduction
From the kit root, after `./setup.sh` (JDK 17):
```
python3 scripts/run_findings.py --repo rxjava       # fetches and compiles
bin/hunt-run repos/rxjava ToolGapArraysCopyOfTest jmmExplicitCopy   # PASS: {1, null} found
bin/hunt-run repos/rxjava ToolGapArraysCopyOfTest jmmArraysCopyOf   # FAIL: "TOOL GAP: null is missing: [1]"
bin/hunt-run repos/rxjava ToolGapArraysCopyOfTest jmmArrayListGrow  # FAIL: same
bin/hunt-fetch repos/scala $(cat repos/scala/coordinates.txt); bin/hunt-compile repos/scala
bin/hunt-run repos/scala FindingEnumerationValuesTest jmm           # PASS; expected FAIL once stores before super() are seen
```
While the defect is there, the two `jmm…` methods of `ToolGapArraysCopyOfTest` fail, by design of the test.

A direct test for stores before `super()` needs a class compiled by javac or scalac.
For example, a Java inner class whose `this$0` is read by a racing thread after a plain publication.
The expected outcome set under `jmm` includes `this$0 == null`; the checker gives only non-null.

A test for `Reference` would publish a `new WeakReference(x)` through a plain field and read `ref.get()` in another thread.
`jmm` should allow `null`; the checker cannot produce it.

### What a fix needs
- Record stores to `UNINITIALIZED_THIS` as writes once the object is registered.
  For example, buffer them and emit them after the `super()` call returns.
  For an object whose constructors are all instrumented, the initial value of a field could then be its default value, not the value in memory.
  For objects built in uninstrumented code this would be wrong: their stores are not modelled.
- Model `Arrays.copyOf`/`copyOfRange` (and `clone`) as an allocation with default contents, followed by element writes, as `System.arraycopy` already is.
- Model `Reference` as an object with a plain `referent` field: constructor write, `get()` read.
  Optionally model clearing as an extra write.

<a id="l22"></a>

## L22 — An `AtomicInteger` subclass that declares its own `get(int)`

**Kind:** tool · **Status at 64b0c39d:** partly fixed ([112e3f0d](https://github.com/JetBrains/lincheck/commit/112e3f0dd85637e247da9bd02a461ce2febd4094)) · **Seen in:** rxjava; jetty (second run)

### Symptom
In the study the experimental checker crashed with “wrong number of arguments” on RxJava's `VolatileSizeArrayList`,
which extends `AtomicInteger` (the size) and declares `get(int index)` (an element of the list).
After 112e3f0d the crash is gone, but the result is silently wrong: in the re-run on 64b0c39d
(`review/rerun-64b0c39d-logs/rxjava/VolatileSizeArrayListTest.sc.log`) the minimized scenario is one thread that runs
`add(2)` and then `first()`, and `first()` returns 1. The trace shows `VolatileSizeArrayList#1.get(0): 1`:
the list's element 0 is 2, the atomic's value (the size) is 1.
The checker reports an invalid result of the tested code that no execution can produce.

### Root cause
Verified by reading the code at 64b0c39d:
- 112e3f0d fixed the *memory location* of an atomic: `AtomicPrimitiveMemoryLocation` now resolves the getter as
  `first { it.name == "get" && it.parameterCount == 0 }`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/MemoryLocation.kt:353`), so modelling a real
  `get()` no longer invokes the subclass's `get(int)`. That was the crash.
- The *call* is still recognised by its name only. `beforeMethodCall` asks
  `getAtomicMethodDescriptor(receiver, className, methodName)`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1792`), which for any receiver
  that `isAtomic` — `receiver is AtomicInteger`, subclasses included
  (`common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:482-491`) — returns `atomicMethods[methodName]`
  (`AtomicMethods.kt:108-110`), without looking at the method's descriptor or declaring class.
  So `get(int)` of the subclass is modelled as the atomic read `AtomicInteger.get()`, and its result is replaced by
  the atomic's value.
- The regression test of 112e3f0d
  (`lincheck/src/jvm/test/org/jetbrains/lincheck_test/strategy/eventstructure/AtomicIntegerSubclassOverloadTest.kt`)
  declares an `IndexedAtomicInteger` with `get(index: Int)` but only calls `get()` and `getAndSet`, so it does not see this.
- The same name-only lookup applies to the other atomic classes, atomic arrays, field updaters, `VarHandle` and
  `Unsafe` (`AtomicMethods.kt:110-115`); a subclass method that shares a name with a modelled method of a different
  signature is misread the same way (hypothesis for the classes other than `AtomicInteger` and `AtomicLong`; not tested).
- The second run met it with `AtomicLong` (added 2026-12-08):
  Jetty's `AtomicBiInteger extends AtomicLong` declares `compareAndSet(long encoded, int hi, int lo)`.
  The experimental checker models the call as `AtomicLong.compareAndSet(expect, update)`:
  `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/MemoryTracker.kt:105-109` takes the first two
  arguments as the expected and the new value, so `hi` is written and `lo` is dropped,
  and the subclass's body never runs
  (the call is one atomic step, `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ShadowStack.kt:122-123`).
  The library-free test `repos/jetty/tests/ToolGapAtomicSubclassCasTest.kt` gives `cas(): true, get(): 0` in a single
  thread under `sc` and `jmm` (`repos/jetty/verify-logs/ToolGapAtomicSubclassCasTest.sc.log`); `classic` passes.

### Reproduction
```bash
bin/hunt-fetch   repos/rxjava $(cat repos/rxjava/coordinates.txt)    # or: python3 scripts/run_findings.py --repo rxjava
bin/hunt-compile repos/rxjava
bin/hunt-run     repos/rxjava VolatileSizeArrayListTest sc
grep -n "first(): 1\|get(0): 1" repos/rxjava/out/logs/VolatileSizeArrayListTest.sc.log
```
Expected with the defect: an `Invalid execution results` report whose scenario is `add(2)` followed by `first(): 1`
in one thread. A smaller probe is a class `class C : AtomicInteger(0) { operator fun get(i: Int) = i + 100 }` with
`C()[1]` under the experimental checker: it should return 101; by the root cause above it returns the atomic's
value, 0 (this probe was not run). The study's run of `VolatileSizeArrayListTest` crashed with “wrong number of
arguments” (`repos/rxjava/RESULT.md`, defect L2 of the agent's notes); its log is not in the kit.

### What a fix needs
Match a call against the modelled atomic API by name *and* descriptor (or declaring class) in `getAtomicMethodDescriptor`,
and treat any other method of a subclass as an ordinary call whose body is analysed. A regression test should call
`get(int)` of such a subclass.

<a id="l23"></a>

## L23 — Results are verified against the causal order of operations, not the real-time order

**Kind:** false-negative · **Status at 64b0c39d:** open · **Seen in:** cassandra, rxjava

### Symptom
Linearizability requires that if operation A completes before operation B starts, A comes before B in the sequential witness.
The `classic` strategy enforces this. The experimental strategy (`sc`, `jmm`) does not.
It lets the verifier move B before A unless B causally depends on A, through a read of A's write, a lock, or a thread join.
A history that is wrong only because of real-time order therefore passes `sc`.
- rxjava, `SpscArrayQueueIsEmptyLogProbeTest`: the same 30 random scenarios run under both strategies, with logging.
  Iteration 6 is: initial `isEmpty()`; then `offer(0); offer(0)` ‖ `poll(); isEmpty()`; then a final `poll()`.
  `classic` fails on it (`repos/rxjava/logs/SpscArrayQueueIsEmptyLogProbeTest.classic.log`).
  In the failing interleaving, thread 2 runs `poll(): 0` and `isEmpty(): false` while thread 1 is inside its first `offer(0)`.
  `classic` then minimizes the scenario to `offer(0)` ‖ `poll(), isEmpty()`.
  The results of iteration 6 have a sequential witness only if thread 1's second `offer(0)` is placed before `isEmpty()`.
  That `offer(0)` started after `isEmpty()` had returned, so real time forbids the witness. Causal order does not.
  `sc` runs the same iteration 6 and passes all 30 scenarios (`repos/rxjava/logs/SpscArrayQueueIsEmptyLogProbeTest.sc.log`, `status=PASS`).
  The probe's header comment also states the observation: classic fails, sc/jmm pass on the random scenarios.
- cassandra: the first version of the F2 test passed `sc` and failed `classic` on `get(0): -1`.
  That history is wrong only because `add(2)` had completed before `get(0)` started (`repos/cassandra/RESULT.md`, tool gaps).
  That test version no longer exists.

Not in the re-run on 64b0c39d. The code below is unchanged.

### Root cause
Verified by reading the code:
- `LinearizabilityVerifier` permits a transition only if, for every thread, the actors executed so far cover the actor's `clockOnStart`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/datastructures/verifier/LinearizabilityVerifier.kt:69-77`, `hblegal`).
- In the runner, `clockOnStart` is real time.
  At actor start, each thread reads the other threads' completed-actor counters
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/runner/TestThreadExecution.java:43-47`).
  Model checking always uses clocks (`lincheck/src/jvm/main/org/jetbrains/lincheck/LincheckSettings.kt:975`).
- The experimental strategy overwrites these clocks after every completed execution
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:169-171`).
  `patchResultsClock` (`EventStructureStrategy.kt:333-378`) sets each actor's clock to the causality clock of its aggregated actor event
  (`toHBClock`, `lincheck/src/jvm/main/org/jetbrains/lincheck/util/VectorClock.kt:194-205`).
  The causality clock is the join of program order and the events' dependencies
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/Event.kt:312-318`; actor aggregation in `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventAggregation.kt:113-165`).
  The code calls itself a stopgap:
  > a hack to reset happens-before clocks computed by scheduler, because these clocks can be not in sync with with happens-before relation constructed by the event structure
  > TODO: refactor this --- we need a more robust solution
- Consequence: an actor that only reads initial values, or values unrelated to another thread, has no causal predecessor in that thread.
  The verifier may linearize it before operations that really completed earlier, or after operations that really started later.
  A failure under `sc`/`jmm` is still a failure in real time, so this cannot cause false alarms.
  But a pass under `sc` is weaker than a pass under `classic`.

### Reproduction
From the kit root, after `./setup.sh` (JDK 17):
```
python3 scripts/run_findings.py --repo rxjava       # fetches and compiles
bin/hunt-run repos/rxjava SpscArrayQueueIsEmptyLogProbeTest classic   # FAIL at "= Iteration 6 / 30 ="
bin/hunt-run repos/rxjava SpscArrayQueueIsEmptyLogProbeTest sc        # PASS, iteration 6 included
```
A minimal test that would show the miss, not in the kit: a broken register.
`set(v)` writes field `written`, and `get()` returns field `visible`, which nothing writes.
Check it against the sequential specification of a correct register, with the custom scenario `set(1)` ‖ `get()`.
`classic` must fail: in the interleaving where `set(1)` completes before `get()` starts, `get()` returns 0.
`sc` passes, because `get()` reads only an initial value, so it has no causal predecessor and can be linearized first.

### What a fix needs
- Keep a real-time order for the experimental strategy instead of discarding it.
  Under `sc`, the order in which the run executed the events gives it.
  Under `jmm`, one has to define what "completed before" means. One candidate is the order in which the strategy scheduled the actors' start and end events.
- Pass both relations to the verifier: real-time precedence for linearizability, causality for the memory model.
- Until then, document that `sc`/`jmm` check the causal variant of linearizability.

<a id="l24"></a>

## L24 — Classic strategy: no switch point inside the function-update methods of atomics; loop bound

**Kind:** false-negative · **Status at 64b0c39d:** open · **Seen in:** resilience4j, kafka, clojure, hystrix, sentinel; ratis, airlift, prometheus, opentelemetry, mongodb (second run)

Two independent blind spots of the `classic` model-checking strategy.

### Symptom
**(a) Function-update methods of JDK atomics.** `ToolGapClassicUpdateAndGetTest` (`repos/resilience4j/tests/ToolGapTests.kt:17-42`) has a lost update:
`ref.get()` followed by `ref.updateAndGet { p }`.
- `classic` passes it (`repos/resilience4j/logs/ToolGapClassicUpdateAndGetTest.classic.log`, `status=PASS`).
- `sc` finds `get(): a=0 b=7` in the study and on 64b0c39d
  (`repos/resilience4j/logs/ToolGapClassicUpdateAndGetTest.sc.log`; `review/rerun-64b0c39d-logs/resilience4j/ToolGapClassicUpdateAndGetTest.sc.log`).
- The control, `ToolGapClassicSetControlTest`, is the same code with `ref.set(p)`. `classic` fails it
  (`repos/resilience4j/logs/ToolGapClassicSetControlTest.classic.log`).

Kafka shows the same pattern: `WakeupTriggerTest` (`AtomicReference.getAndUpdate`) passes `classic` and fails `sc`/`jmm`
(`repos/kafka/logs/WakeupTriggerTest.{classic,sc,jmm}.log`; `sc` again in `review/rerun-64b0c39d-logs/kafka/WakeupTriggerTest.sc.log`).
According to the study, this is also why `classic` passes the lost-update finding in resilience4j's `AtomicRateLimiter`, finding F38.

**(b) Loop bound.**
- sentinel, `RuleManagerRegexCacheTest`: `sc`/`jmm` fail (`repos/sentinel/RESULT.md`, T1), while `classic` reports PASS after exactly one invocation.
  The debug log (`repos/sentinel/logs/RuleManagerRegexCacheTest.classic.debug.log`) shows six `[DEBUG] No threads are available to switch` (lines 87-111), then `[INFO] Iteration finished: 1 invocations run` (line 114).
  The same two operations without an initial part, `FindingRuleManagerRegexCacheNpeTest`, fail under `classic`.
- clojure, `RangeTest`: `classic` passes (`repos/clojure/logs/RangeTest.classic.log`).
  With only `loopIterationsBeforeThreadSwitch = 40` added, `FindingRangeTruncatedTest` fails (`repos/clojure/logs/FindingRangeTruncatedTest.classic.log`).
- hystrix, `RollingNumberCumulativeSumRollTest`: `classic` passes in 26 s (`repos/hystrix/logs/com.netflix.hystrix.util.RollingNumberCumulativeSumRollTest.classic.log`).
  With the bound raised to 40, the `…NoYieldTest` variant fails (`repos/hystrix/RESULT.md`).

None of the `classic` runs is part of the re-run on 64b0c39d.

### Root cause
**(a)** Verified by reading the code.
- A model-checking switch point at a method call is created only for `ATOMIC` sections (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1878-1880`).
  A call on a JDK atomic is `ATOMIC` only if its name is in the atomic-method tables (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ShadowStack.kt:122-124`).
  The tables do not contain `getAndUpdate`, `updateAndGet`, `getAndAccumulate` or `accumulateAndGet` (`common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:770-808`).
  So these calls get `NORMAL` (`common/src/main/org/jetbrains/lincheck/util/AnalysisSections.kt:303`, `:309`).
- The classic transformation profile does not instrument the atomics at all
  (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:364-365`).
  So the `get`/`compareAndSet` calls inside the method body are not seen either.
  The update is one step with no switch point before it, unless the update lambda itself touches shared memory.
- 97734d6a fixed this for the experimental strategy only (`TransformationProfile.kt:544-553`, `:626-627`).
  It tracks the calls inside the method bodies. The classic profile was left unchanged.
- **Is it by design?** Not shown in the code.
  The comment states only that the atomics are not instrumented: `` // Instrument `java.util.concurrent` classes, except atomics. `` (`TransformationProfile.kt:364`).
  The method-level modelling is deliberate: "The JDK atomics are modelled at the level of their method calls, so their code is not analyzed" (`:544`).
  But the next line says "The function-update methods are not modelled" (`:545`).
  That records the gap; it does not justify it.
  `treatAsAtomic()` (`lincheck/src/jvm/main/org/jetbrains/lincheck/datastructures/ManagedStrategyGuarantee.kt:69-77`) is not involved: it is opt-in, and the default guarantee list is empty (`lincheck/src/jvm/main/org/jetbrains/lincheck/LincheckSettings.kt:726`).
  The label "by design" in the re-run summary is not supported.

**(b)** Verified by reading the code, not by a run on 64b0c39d.
- At every 10th iteration of a loop, `computeLoopDecision` returns `SWITCH_THREAD`, in every part of the scenario (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/LoopDetector.kt:259-269`; default in `LincheckSettings.kt:841`).
  `processLoopDetectorDecision` then calls `switchCurrentThread` (`ManagedStrategy.kt:2182-2194`), which calls `Interleaving.chooseThread`.
- In the first invocation there is no predefined choice. In that case `chooseThread` sets `shouldAddNewSwitchPoints = false`
  and logs "No threads are available to switch" (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/modelchecking/ModelCheckingStrategy.kt:382-393`).
- Switch points in the initial part are not recorded anyway (`ModelCheckingStrategy.kt:93`).
  After that flag is cleared, the parallel part adds none either (`:412-418`).
  So the root of the interleaving tree stays without choices and is "fully explored" (`:183`).
- `nextInvocation()` returns false (`:75-79`), and `runIteration` returns without a failure: PASS (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/Strategy.kt:125`).
- In the parallel part, the same flag stops new switch points after a forced loop switch.
  The rest of that invocation runs on a fixed random choice.
  This is a plausible explanation of the clojure and hystrix misses, but it was not traced.

### Reproduction
From the kit root, after `./setup.sh` (JDK 17):
```
python3 scripts/run_findings.py --repo resilience4j
bin/hunt-run repos/resilience4j ToolGapClassicUpdateAndGetTest classic   # PASS (the miss)
bin/hunt-run repos/resilience4j ToolGapClassicUpdateAndGetTest sc        # FAIL: get(): a=0 b=7
bin/hunt-run repos/resilience4j ToolGapClassicSetControlTest classic     # FAIL (control)
python3 scripts/run_findings.py --repo sentinel
HUNT_JVM_ARGS=-Dlincheck.logLevel=DEBUG bin/hunt-run repos/sentinel RuleManagerRegexCacheTest classic
#   PASS, with "No threads are available to switch" and "Iteration finished: 1 invocations run"
python3 scripts/run_findings.py --repo clojure
bin/hunt-run repos/clojure RangeTest classic                 # PASS
bin/hunt-run repos/clojure FindingRangeTruncatedTest classic # FAIL with loopIterationsBeforeThreadSwitch = 40
```

### What a fix needs
- (a) Instrument the bodies of the function-update methods in the classic profile too, as 97734d6a does for the experimental one.
  Or give these calls an atomic descriptor, so that they get a switch point.
- (b) Do not consult the interleaving for loop-forced switches when no switch is possible, in the initial and post parts.
  More generally, do not turn off switch-point recording after a forced switch that did not switch.
  A PASS after a single invocation should at least be reported.

<a id="l25"></a>

## L25 — JDK 21: capturing lambdas inside JDK classes; a named `Thread` subclass joined in tested code; exceptions built by the JDK inside tested code

**Kind:** tool · **Status at 64b0c39d:** partly fixed ([2ac2ccf9](https://github.com/JetBrains/lincheck/commit/2ac2ccf979cd46f5fa261e16b1afde7382c2c9f3)) · **Seen in:** neo4j, ktor; ehcache (second run)

### Symptom
The study (017abd2f) hit three internal errors of the experimental checker:
- neo4j on JDK 21: `InaccessibleObjectException: Unable to make field private final java.util.stream.MatchOps$MatchKind
  java.util.stream.MatchOps$$Lambda/….arg$1 accessible`, raised when the object graph was walked through `readFieldSafely`.
  In the same log, `Cannot get object offset of field supplier` for `Collectors$CollectorImpl`
  (`repos/neo4j/logs/FindingReadOnlyCheckerLostUpdateTest.sc.log`, lines 8-9 and 39-40; `repos/neo4j/RESULT.md`, T1/T2).
- ktor: a thread of a named `Thread` subclass, joined through a variable of that type, led to an NPE in
  `EventStructureStrategy.onThreadStart` and a hang.
  Exceptions built by the JDK inside checked code (`List.of`'s `IndexOutOfBoundsException`, `Thread.getStackTrace`,
  the monitor of a `Throwable`) led to NPEs and `Check failed` in `addObjectAllocationEvent` (`repos/ktor/RESULT.md`,
  "Tool gaps").
  The logs it cites are not in the kit.

On 64b0c39d (JDK 21), `FindingReadOnlyCheckerLostUpdateTest` still fails `sc` and `jmm`, now for another field:
```
[WARN] Failed to get object field offset for field characteristics
[ERROR] Unable to make field private final java.util.function.Supplier java.util.stream.Collectors$CollectorImpl.supplier
        accessible: module java.base does not "opens java.util.stream" to unnamed module
  at ...UnsafeHolderKt.readFieldSafely(UnsafeHolder.kt:417)
  at ...ObjectFieldMemoryLocation.read(MemoryLocation.kt:233)
  at ...EventStructureStrategy.memoryInitializer$lambda$1(EventStructureStrategy.kt:63)
  ...
  at java.base/java.util.stream.Collectors$CollectorImpl.<init>(Collectors.java:197)
```
Line 417 is beyond the end of `UnsafeHolder.kt` (337 lines).
It is a line number Kotlin generated for the code of `withAccessible`, inlined into `readFieldSafely`.
The `classic` run of the same test does not hit this error; it reports the real finding F25.
The ktor cases were not re-run.

### Root cause
Verified by reading the code:
- 2ac2ccf9 moved the `try` in `readFieldSafely` so that it also covers `setAccessible(true)`
  (`common/src/main/org/jetbrains/lincheck/util/UnsafeHolder.kt:62-86`).
  A JDK-internal hidden lambda class now gives `Result.failure` instead of an exception.
  The test is `common/src/test-jdk15/org/jetbrains/lincheck/util/UnsafeHolderTest.kt`.
  Callers that walk the object graph ignore the failure (`common/src/main/org/jetbrains/lincheck/util/ObjectGraph.kt:166`).
- The same commit makes `isThreadJoinCall` accept `Thread` subclasses as call-site owners
  (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/ThreadTransformers.kt:195-202`).
  The test is `lincheck/src/jvm/test/org/jetbrains/lincheck_test/strategy/eventstructure/ThreadSubclassJoinTest.kt`.
- `ObjectFieldMemoryLocation.read` turns that failure back into an exception with `.getOrThrow()`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/MemoryLocation.kt:233`).
  The event structure calls it to load the initial value of a field on its first write
  (`.../eventstructure/EventStructureStrategy.kt:62-66`, from `ObjectAllocationLabel.getInitialValue`).
  It has to fall back to reflection when `Unsafe.objectFieldOffset` refuses the field.
  That happens for hidden and record classes (`UnsafeHolder.kt:300-303`; the warning in the log).
  For a class of `java.base`, the reflective fallback is then denied by the module system.
- `ObjectFieldMemoryLocation.write` (`MemoryLocation.kt:236-239`) uses only `writeFieldViaUnsafe`, which has no fallback.
- Nothing was changed for exceptions built by the JDK.
  `getObjectNumber` (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ObjectTracker.kt:247-248`) still uses `get(obj)!!`.
  It is used for monitors (`EventStructureStrategy.kt:922` and later).
  The allocation-replay checks in `EventStructure.addObjectAllocationEvent` (`.../eventstructure/EventStructure.kt:1355-1362`) are unchanged.

Not checked against the JDK source: that `Collectors.CollectorImpl` is a `record` in JDK 21.
This is inferred from the warning and from `repos/neo4j/RESULT.md` (T1).

### Reproduction
From the kit root, after `./setup.sh`:
```
HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 python3 scripts/run_findings.py --repo neo4j   # fetches and compiles; neo4j uses JDK 21
HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 bin/hunt-run repos/neo4j FindingReadOnlyCheckerLostUpdateTest sc   # likewise: jmm
```
`run_findings.py` sets `HUNT_JAVA_HOME` from the finding's `jdk` itself.
Defect line: `java.lang.reflect.InaccessibleObjectException: Unable to make field private final java.util.function.Supplier
java.util.stream.Collectors$CollectorImpl.supplier accessible`, followed by `HUNT_RESULT ... status=FAIL`.

Re-run logs: `review/rerun-64b0c39d-logs/neo4j/FindingReadOnlyCheckerLostUpdateTest.sc.log` and
`review/rerun-64b0c39d-logs/neo4j/FindingReadOnlyCheckerLostUpdateTest.jmm.log`.
Study logs: `repos/neo4j/logs/FindingReadOnlyCheckerLostUpdateTest.sc.log` and `.jmm.log`.

### What a fix needs
- For fields that can be reached neither through `Unsafe` nor through reflection (records and hidden classes of JDK modules),
  read and write the initial value some other way.
  Options: a privileged `MethodHandles.Lookup` (`privateLookupIn` with a suitable `--add-opens`), or treat such fields as opaque.
  `getOrThrow()` must not crash the run.
- Add regression tests for JDK-built exceptions in checked code, e.g. `List.of(..).get(outOfRange)` and
  `Thread.currentThread().stackTrace`.
- Make monitor lookup register unknown objects lazily (`ObjectTracker.kt:248`).

<a id="l26"></a>

## L26 — Lock-based code and CAS retry loops are slow under the experimental strategy

**Kind:** performance · **Status at 64b0c39d:** open · **Seen in:** nine repositories in the first run (skywalking, resilience4j, spring, guava, caffeine, disruptor, dubbo, druid, elasticsearch); 18 in the second (cache2k, micronaut, clhm, ignite, jackson-databind, concurrent-trees, ehcache, armeria, servicetalk, prometheus, vavr, opentelemetry, ratis, parseq, commons-pool, mongodb, lucene, aws-sdk)

### Symptom
`sc` and `jmm` runs of structures built on `ReentrantLock`/`StampedLock`, or on CAS retry and spin loops, do not finish budgets that `classic` completes in seconds.
A timed-out run prints only the scenarios it started, with no statistics.

Re-run on 64b0c39d, 300 s per run:
- caffeine, `ExpireAfterWriteCacheTest.{sc,jmm}` (`BoundedLocalCache`, eviction lock): `TIMEOUT` while on scenario 3 of 13.
  The `classic` run of the study passed in 58.6 s (`repos/caffeine/logs/ExpireAfterWriteCacheTest.classic.log`).
  Logs: `review/rerun-64b0c39d-logs/caffeine/ExpireAfterWriteCacheTest.sc.log`, `…jmm.log`.
- caffeine, `ExpiredEntryOverwriteTest.{sc,jmm}`: one custom scenario, `put, advance` then `put` ‖ `get`. `TIMEOUT`, still on scenario 1/1
  (`review/rerun-64b0c39d-logs/caffeine/ExpiredEntryOverwriteTest.{sc,jmm}.log`).
  In the study the `jmm` runs of both caffeine tests ended early with a false failure (L05). That defect is fixed now, so these runs now time out.
- resilience4j, `LockFreeSlidingTimeWindowMetricsTest.sc` (CAS loops): `TIMEOUT` on scenario 15 of 15
  (`review/rerun-64b0c39d-logs/resilience4j/LockFreeSlidingTimeWindowMetricsTest.sc.log`).
  Its `classic` run in the study found the finding in 40.7 s (`repos/resilience4j/logs/LockFreeSlidingTimeWindowMetricsTest.classic.log`).

In the study (017abd2f):
- skywalking: two racing `AtomicRangeInteger.getAndIncrement` calls needed 502 executions of up to 1,585 events.
  Random scenarios over an `ArrayBlockingQueue` timed out, where `classic` passed in 15-17 s (`repos/skywalking/RESULT.md`).
- druid, `ConcurrentAwaitableCounterTest`: `classic` reports the deadlock in 2.2 s.
  `sc` and `jmm` pass after 92.6 s and 153.5 s with a budget of 10,000 executions
  (`repos/druid/logs/ConcurrentAwaitableCounterTest.{classic,sc,jmm}.log`).
  The litmus form of the same program finds the deadlock at invocation 97 (`repos/druid/logs/ConcurrentAwaitableCounterLitmusTest.sc.log`).
  So a slow exploration can also turn into a missed bug.

### Root cause
Verified by reading the code:
- Every explored execution re-runs the program from the start and replays its prefix against the recorded events
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:153-180`, `lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructure.kt:166-200`).
  Each read creates a backtracking point for every write it can read from (`EventStructure.kt:1089-1095`).
  The cost is therefore the number of executions times their length, and both grow with every extra shared access.
- Lock internals are explored as memory accesses.
  `AbstractQueuedSynchronizer` is a `SILENT` section (`common/src/main/org/jetbrains/lincheck/util/AnalysisSections.kt:305`), and silent sections still record every event (`AnalysisSections.kt:58-66`).
  For `classic` this means no switch points inside the lock (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:413`).
  The event structure, however, gets every CAS, volatile read and park inside `lock`/`unlock` as an event with reads-from alternatives.
  Only monitors (`synchronized`) are modelled as lock events (`EventStructureStrategy.kt:930-1050`).
  `StampedLock` is not silent at all.
- CAS retry and spin loops: each failed iteration adds a read with new reads-from choices.
  A loop is cut only by the loop detector: a scheduling hint every 10 iterations, "stuck" at 50
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/LincheckSettings.kt:841`, `:846`; `EventStructureStrategy.kt:668-687`).
  The strategy runs threads in a fixed order and switches only when forced (`EventStructureStrategy.kt:385-446`).
  So a spinning thread runs until the loop detector intervenes.
- The search is depth-first and backtracks to the latest unvisited point first (`EventStructure.kt:166-174`, `:215-223`).
  With a budget smaller than the state space, it varies only the end of the execution.
  This explains how druid's deadlock was missed in 10,000 executions, though that explanation was not traced in a run.

Not established: how much of the caffeine and resilience4j time goes to locks, and how much to loops.
None of these runs printed statistics.

### Reproduction
From the kit root, after `./setup.sh` (JDK 17):
```
python3 scripts/run_findings.py --repo caffeine
bin/hunt-run repos/caffeine ExpiredEntryOverwriteTest sc 300        # TIMEOUT
bin/hunt-run repos/caffeine ExpireAfterWriteCacheTest classic 300   # PASS in about 60 s in the study
python3 scripts/run_findings.py --repo resilience4j
bin/hunt-run repos/resilience4j LockFreeSlidingTimeWindowMetricsTest sc 300       # TIMEOUT
bin/hunt-run repos/resilience4j LockFreeSlidingTimeWindowMetricsTest classic 300  # FAIL (finding F69) in about 40 s
```
For druid, use JDK 21: `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`, after `python3 scripts/run_findings.py --repo druid`.
Compare `bin/hunt-run repos/druid ConcurrentAwaitableCounterTest classic` (FAIL) with `… sc` (PASS in the study).
Add `HUNT_JVM_ARGS=-Dlincheck.logLevel=INFO` to see the event-structure statistics when a run ends (`EventStructureStrategy.kt:182-185`).

### What a fix needs
- Model `java.util.concurrent.locks` (AQS-based locks, conditions, `StampedLock`) at the API level, like monitors: lock, unlock, wait and signal events instead of their CAS loops.
- Reduce the work per retry: treat a failed CAS or spin iteration that reads the same value again as redundant, instead of exploring it up to the loop bound.
- Report progress and statistics on timeout or budget exhaustion, so that a slow run can be told from a stuck one.

<a id="l27"></a>

## L27 — Reports: plain accesses labelled `Volatile` under SC, no line numbers, no exploration statistics on a pass

**Kind:** report · **Status at 64b0c39d:** open (related: event-structure failures are now rendered as execution traces with reads-from labels, ca4ad782) · **Seen in:** reactor, spring, rxjava, quasar

### Symptom
Three report problems that slow down triage. None of them changes a verdict.
1. **`Volatile` under SC.** Under `Model.SC`, the execution graph prints every access as `Volatile`: plain fields, `final` fields, lazy sets.
   - reactor: the plain write of `SinkManyBestEffort.error` is `Write Volatile` in the `sc` log and `Write Plain` in the `jmm` log
     (`repos/reactor/logs/FindingSinkBestEffortErrorReplayTest.sc.log:94` against `….jmm.log:94`).
   - On 64b0c39d the same holds, for example `T0:6: Write Volatile CharChunk#2.AbstractChunk.hashCode`, a plain `int`
     (`review/rerun-64b0c39d-logs/tomcat/StringCacheResetTest.sc.log`).
   - Another example on 64b0c39d: `T0:12: Write Volatile Pair2#4.a final` (`review/rerun-64b0c39d-logs/resilience4j/ToolGapClassicUpdateAndGetTest.sc.log`).
2. **No line numbers.** In the study, exception stack traces in `sc`/`jmm` reports had no source positions and no helpful NPE message.
   Example: `java.lang.NullPointerException: null` / `at reactor.core.publisher.SinkManyUnicastNoBackpressure.tryEmitNext(Unknown Source)`
   (`repos/reactor/logs/FindingSinkUnicastCancelNpeTest.sc.log:20-24`).
   The `classic` report of the same test gives `SinkManyUnicastNoBackpressure.java:127` and `Cannot invoke "…onNext(Object)" because "<local41>" is null`
   (`repos/reactor/logs/FindingSinkUnicastCancelNpeTest.classic.log:45-48`).
   In two re-run reports on 64b0c39d, the exception traces of `jmm`/`sc` do have line numbers
   (`review/rerun-64b0c39d-logs/pulsar/FindingBitSetGetDuringGrowTest.jmm.log:56-60`, `review/rerun-64b0c39d-logs/tomcat/StringCacheResetTest.sc.log:112-117`).
   The reactor `sc` case was not re-run, so this part is not confirmed on 64b0c39d.
3. **No statistics on a pass.** A passing run prints nothing about how many executions were explored, or whether the exploration was exhausted.
   This was reported for rxjava, quasar, sentinel, druid and coroutines (`repos/*/RESULT.md`, tool gaps).
   The study's harness prints statistics only for its litmus runner (`explore`).

### Root cause
Verified by reading the code:
1. Under `SequentialConsistency`, `EventStructure.memoryOrderOverride` rewrites every access to `VOLATILE`
   (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructure.kt:1595-1606`, used at `:1393`, `:1410`).
   The rewrite is deliberate: it makes happens-before equal causality.
   But the rewritten value is stored in the label, and the graph printer prints the label's `memoryOrdering`
   (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/ExecutionPrinting.kt:105`).
   The program's own access mode is no longer available there.
2. Hypothesis, not verified: the frames have no file name and line number, and the NPE has no helpful message.
   Both happen in HotSpot when a frame's method version no longer matches, that is, when the class was retransformed after the exception was thrown.
   Both model-checking modes instrument loaded classes lazily, during the run (`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/LincheckInstrumentation.kt:121-124`, `:666-687`).
   It is not known why only the event-structure reports were affected.
   The re-run logs above show source positions, so the effect may depend on timing.
3. Statistics exist but are logged at `INFO`: `Iteration finished: N invocations run` (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/Strategy.kt:141`)
   and the event-structure statistics (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:182-185`).
   The default log level is `WARN` (`common/src/main/org/jetbrains/lincheck/util/Logger.kt:134`).
   `runIteration` returns `null` (a pass) both when the exploration is exhausted and when the budget runs out (`Strategy.kt:121-143`).
   The result does not say which of the two happened.
   This also hides the one-invocation PASS of L24 (b).

### Reproduction
From the kit root, after `./setup.sh` (JDK 17):
```
python3 scripts/run_findings.py --repo reactor
bin/hunt-run repos/reactor FindingSinkBestEffortErrorReplayTest sc    # "Write Volatile SinkManyBestEffort#7.error"
bin/hunt-run repos/reactor FindingSinkBestEffortErrorReplayTest jmm   # "Write Plain SinkManyBestEffort#7.error"
bin/hunt-run repos/reactor FindingSinkUnicastCancelNpeTest sc         # check the "Exception stack traces:" section
bin/hunt-run repos/reactor FindingSinkUnicastCancelNpeTest classic
```
For item 3, run any passing test with and without `HUNT_JVM_ARGS=-Dlincheck.logLevel=INFO`.
For example `bin/hunt-run repos/rxjava SpscArrayQueueIsEmptyLogProbeTest sc` after `python3 scripts/run_findings.py --repo rxjava`.
Without the flag the log has only `HUNT_RESULT ... status=PASS`.

### What a fix needs
1. Keep the program's access mode in the label, separately from the effective one, and print the program's mode. Or print both, for example `Plain (as Volatile under SC)`.
2. Confirm the cause on 64b0c39d. If it is retransformation, materialize the stack trace when the exception is recorded,
   for example by calling `getStackTrace()` before any further transformation.
3. Print a short summary on a pass at the default level: invocations run, and whether the exploration was exhausted.

<a id="l29"></a>

## L29 — Collecting the trace of a failing execution of the experimental checker can fail with replay errors

**Kind:** report · **Status at 64b0c39d:** open · **Seen in:** zio (re-run of F18 on Lincheck 64b0c39d); cache2k, spectator (second run)

### Symptom
The experimental checker (`jmm`) finds the invalid result of finding F18 (ZIO `BoundedHub`):
`slide(): void | pollUpTo1(): [null]`.
The trace of that execution, however, is not printed. Instead the report shows:
```
java.lang.IllegalStateException: Non-determinism found. Probably caused by non-deterministic code (WeakHashMap, Object.hashCode, etc).
== Reporting the first execution without execution trace ==
= Invalid execution results =  ...  | slide(): void    | pollUpTo1(): [null] |
== Reporting the second execution ==
Wow! You've caught a bug in Lincheck.
java.lang.IllegalStateException: Expected to replay event with label [1, 189] Read^rsp(JavaClassValue@36::$outer, 35)
    but got Freeze(AnyRefArray@74::classTag)
```
Before this, four `[ERROR] Expected to replay event …` entries were logged.
The first is `[1, 188] Read^req(JavaClassValue@36::$outer) but got Write(AnyRefArray@74::classTag, 64)`,
at `zio.Chunk$Arr.<init>` ← `zio.Chunk$.fromArray` ← `zio.ChunkBuilder$$anon$1.result` ← `BoundedHubPow2$$anon$1.pollUpTo`.
The later ones expect reads of `scala.reflect.ClassTag$::scala$reflect$ClassTag$$ObjectTYPE`.
The run still ends as `FAIL`, as recorded, so the finding is still reproduced.
The user, though, gets an internal-error report and no trace.

The study (017abd2f) could not show this.
There, `EventStructureStrategy.tryCollectTrace` returned `null to result`, so trace collection was disabled
(removed in [ca4ad782](https://github.com/JetBrains/lincheck/commit/ca4ad782db243d5c2e93305a3b0b65433f893fbb)).
The study log `repos/zio/logs/FindingBoundedHubSlidePollUpTo1Test.jmm.log` shows the invalid result followed by an execution graph, without a trace.

### Root cause
Verified by reading the code:
- Since ca4ad782, the event-structure strategy uses the generic `ManagedStrategy.tryCollectTrace`.
  It replays the failing execution once more, with `collectTrace = true`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:285-340`;
  `initializeReplay` in `.../eventstructure/EventStructureStrategy.kt:187-190` also resets the event-structure replay).
- Each event of that replay must match the recorded one (`.../eventstructure/EventStructure.kt:1050-1051`, `:1353-1365`).
  If it does not, the error is logged and the results may differ.
  `tryCollectTrace` then fails its `check(sameResultTypes && sameResults)` with "Non-determinism found" (`ManagedStrategy.kt:329-337`).
- Anything that makes the code run differently on the extra replay therefore costs the user the trace.
  This covers L15/L16 objects (numbered differently) and state kept by uninstrumented code between invocations (L20).

Hypothesis, not checked:
- The recorded execution evaluated Scala's `ClassTag` cache.
  That cache is a `java.lang.ClassValue` (`JavaClassValue` reads `$outer` in its `computeValue`).
  The trace-collecting replay found the value already cached in the JDK's per-class map, skipped `computeValue`, and went straight to
  `Write(AnyRefArray::classTag)`.
- `ClassValue`'s storage is JDK state that Lincheck neither records nor restores between invocations.
- Whether the failure is deterministic was not checked: it was seen in one re-run.

### Reproduction
From the kit root, after `./setup.sh`:
```
python3 scripts/run_findings.py F18      # fetches and compiles zio, runs both F18 reproducers
bin/hunt-run repos/zio FindingBoundedHubSlidePollUpTo1Test jmm
```
Defect lines: `Non-determinism found. …`, then `== Reporting the second execution ==`, `Wow! You've caught a bug in Lincheck.`
and `Expected to replay event with label [1, 189] Read^rsp(JavaClassValue@36::$outer, 35) but got Freeze(AnyRefArray@74::classTag)`.
The last line is `HUNT_RESULT class=FindingBoundedHubSlidePollUpTo1Test method=jmm status=FAIL`.

Re-run log: `review/rerun-64b0c39d-logs/zio/FindingBoundedHubSlidePollUpTo1Test.jmm.log`.
Study log: `repos/zio/logs/FindingBoundedHubSlidePollUpTo1Test.jmm.log`.
The sibling reproducer `FindingBoundedHubSlidePollTest.jmm` printed its failure as before (`review/rerun-64b0c39d.md`).

### What a fix needs
- When trace collection meets a replay error, still report the original failure as the primary result, flagged as "trace unavailable",
  rather than as a Lincheck internal error.
- The real fix is L15/L16/L20: execution identity has to survive replay.
  Some JDK caches may also need restoring between invocations; `ClassValue` is the candidate here.
- Add a regression test: a failing scenario whose operation calls `scala.reflect.ClassTag` (or a plain `ClassValue`) for the first time.
  The trace of its failure must be printed.

<a id="l30"></a>

## L30 — An out-of-bounds index on an atomic array crashes the experimental checker

**Kind:** tool · **Status at 64b0c39d:** open · **Seen in:** hdrhistogram (re-run on Lincheck 64b0c39d)

### Symptom
HdrHistogram's `ConcurrentHistogram` records a value outside its range on purpose: `AtomicLongArray.get` throws
`ArrayIndexOutOfBoundsException`, the histogram catches it and resizes.
Under the experimental checker (`sc` and `jmm`) the run ends in an internal error instead of the program's behaviour:
`review/rerun-64b0c39d-logs/hdrhistogram/FindingAutoResizeStaleHighestTrackableTest.sc.log` (and `.jmm.log`) shows
`ArrayIndexOutOfBoundsException: Index 3 out of bounds for length 3` from `AtomicLongArray.get` inside the checker's
`ArrayElementMemoryLocation.read`, followed by `IllegalStateException: Check failed.`
The classic checker reproduces finding F56 on the same test (`repos/hdrhistogram/logs/FindingAutoResizeStaleHighestTrackableTest.classic.log`).

### Root cause
Verified by reading the code at 64b0c39d and the stack trace of the log above:
- The out-of-bounds fix of L07 (cba944e0) guards the hooks of *plain* array reads and writes:
  `beforeReadArrayElement` and the write hook return early when `isArrayIndexInBounds` fails
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1312`, `:1463`, definition `:2508`).
  These are the only call sites of `isArrayIndexInBounds`.
- Accesses to the cells of `AtomicLongArray` (and the other atomic arrays) are modelled as atomic method calls,
  and the event-structure strategy creates their events without that check.
  To build the event it asks for the initial value of the cell: `ObjectAllocationLabel.getInitialValue`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventLabel.kt:275`) calls the memory
  initializer, which reads the cell with `ArrayElementMemoryLocation.read`; for an atomic array that is a reflective call
  of the array's own `get(int)` (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/MemoryLocation.kt:300-306`).
  At index 3 of a 3-cell array that call throws inside the checker, before the program's own call does.
- The `Check failed` that ends the run is a consequence of the aborted event (an inconsistent state of the
  exploration), not a separate defect.

### Reproduction
```bash
python3 scripts/run_findings.py --repo hdrhistogram       # fetches and compiles hdrhistogram
bin/hunt-run repos/hdrhistogram FindingAutoResizeStaleHighestTrackableTest sc
grep -n "out of bounds\|Check failed" repos/hdrhistogram/out/logs/FindingAutoResizeStaleHighestTrackableTest.sc.log
```
Expected with the defect: the two lines above; without it, `sc` reports the results of the scenario, as `classic` does.

### What a fix needs
The same rule as for plain arrays on the atomic-array path: when the index is out of bounds, create no event and let
the program's own call throw. Equivalently, `ArrayElementMemoryLocation` must not read a cell whose index is out of
bounds when it computes an initial value.

<a id="l31"></a>

## L31 — A value-based `hashCode()` of 1 becomes 0 for objects created during the run

**Kind:** tool · **Status at 64b0c39d:** open · **Seen in:** xodus, clhm (second run)

### Symptom
A test of Xodus' `PersistentHashMap` failed under all three checkers in a sequential run: `get(1)` returned `null`
after `put(1, 1)` (`repos/xodus/logs/FindingHashMapLostUpdateTest.classic.log`). The map wraps the key in an `Entry`
whose `hashCode()` is the key; the entry created for `put` hashed to 0, the `Integer` 1 of the lookup to 1, so the two
went to different places of the tree. The library-free test `repos/xodus/tests/ToolGapHashCodeOneTest.kt`
(`data class Key(val v: Int)`, operation `hash(v) = Key(v).hashCode()`) returns `hash(1): 0` and `hash(2): 2` under
`classic`, `sc` and `jmm` (`repos/xodus/verify-logs/ToolGapHashCodeOneTest.{classic,sc,jmm}.log`).

### Root cause
Verified by reading the code at 64b0c39d:
- Every object created in analysed code gets the identity hash code 1. `BaseObjectTracker` has
  `shouldOverwriteNewObjectsIdentityHashCode = true` (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ObjectTracker.kt:442-443`);
  `registerNewObject` (`:510-515`) calls `overwriteIdentityHashCode` (`:630-634`), which writes
  `DETERMINISTIC_IDENTITY_HASHCODE = 1` (`:672`) into the object header with `Unsafe.putInt`. Both strategies use this
  tracker. Boxed primitives and `String` are not tracked and keep their hash.
- Every `hashCode()` call in analysed code goes to `Injections.hashCodeDeterministic`
  (`bootstrap/src/sun/nio/ch/lincheck/Injections.java:1056-1068`). It decides that a class does not override
  `hashCode()` when `obj.hashCode() == System.identityHashCode(obj)` — a comment calls it "a dirty hack" — and then
  returns `identityHashCodeDeterministic(obj)`, which returns 0 for every object (`:1074-1078`).
- With random identity hashes the guess is almost never wrong. With every new object's identity hash fixed at 1, it is
  wrong for every new object whose own `hashCode()` is 1: a key 1 wrapped in an object, an empty `List`, a set `{1}`.

### Reproduction
```bash
bin/hunt-fetch   repos/xodus $(cat repos/xodus/coordinates.txt)
bin/hunt-compile repos/xodus
bin/hunt-run     repos/xodus ToolGapHashCodeOneTest classic    # FAIL with hash(1): 0
```
Expected with the defect: `hash(1): 0` under every checker; without it, the test passes.

### What a fix needs
Either let `identityHashCodeDeterministic` return the identity hash the tracker wrote (1 for new objects), so a
misclassified value is still the right one, or decide "identity-based" by whether the class overrides
`Object.hashCode()` instead of by comparing values.

<a id="l32"></a>

## L32 — A finite loop of more than 50 iterations is reported as a hang

**Kind:** tool · **Status at 64b0c39d:** open · **Seen in:** jackson-databind, cache2k, clhm, micrometer (second run); tomcat (first run, T4 in
its `RESULT.md`)

### Symptom
Jackson's `LRUMap.clear()` walks every slot of its read buffers (`PrivateMaxEntriesMap.java:585`):
`min(4, ceilingNextPowerOfTwo(NCPU)) × READ_BUFFER_SIZE` slots (lines 141, 156, 220), 64 on the 8-CPU machine of the
second run.
All three checkers report `= The execution has hung =` and `clear(): <hung>`
(`repos/jackson-databind/verify-logs/no-cpu-flag/FindingLRUMapClearTest.jmm.log:18`, `:24`).
`SerializerCacheTest` ends the same way inside `ConcurrentHashMap.Traverser.advance`:
`All unfinished threads are in livelock due to non-terminating loops`
(`repos/jackson-databind/logs/SerializerCacheTest.classic.log:38`).
In the first run Tomcat's `HashMap.clear()` of 256 slots gave the same report (`repos/tomcat/RESULT.md`, T4).

### Root cause
Verified by reading the code at 64b0c39d:
`loopBound`, "Loop-iteration bound after which execution is considered stuck", defaults to `DEFAULT_LOOP_BOUND = 50`
(`lincheck/src/jvm/main/org/jetbrains/lincheck/LincheckSettings.kt:767-772`, `:846`).
A loop that runs longer is cut and the thread is taken as livelocked, whatever the loop's own bound.
The report says "non-terminating loops" and does not name the setting.
The bound is deliberate; the defect is the false failure it produces for ordinary finite loops, with a report that
does not point to the setting.

### Reproduction
```bash
python3 scripts/run_findings.py --repo jackson-databind      # fetches and compiles jackson-databind
bin/hunt-run repos/jackson-databind FindingLRUMapClearTest jmm  # without HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1
```
Expected with the defect on a machine with more than 2 CPUs (64 slots; 32 with 2 CPUs): `clear(): <hung>`.
`repos/jackson-databind/tests/VerifyLRUMapClearLoopBoundTest.kt` raises `loopBound` and reports the map's real
behaviour.

### What a fix needs
Report a cut loop as such ("loop bound 50 reached at …; raise `loopDetection { loopBound }`") instead of as a
livelock, or tell a loop whose iteration count is bounded from a spin loop that waits for another thread.

<a id="l33"></a>

## L33 — A class first used inside an execution is instrumented there, and a large one is reported as a hang

**Kind:** tool · **Status at 64b0c39d:** open · **Seen in:** okio, cache2k (second run)

### Symptom
Okio's `PipeTest` under `jmm` ends with `= The execution has hung, see the thread dump =` and
`write(2): <hung> | fold(): <hung>`, for a pipe of 16 bytes that is written 2 bytes and never waits
(`repos/okio/logs/PipeTest.jmm.log:61`, `:67`).
The writer's stack is inside `InstrumentationImpl.retransformClasses`, called from `Injections.beforeMethodCall` at
`okio.Segment.writeTo(Segment.kt:169)`, a call of Kotlin's `copyInto` (`:84-87` of the same log), and the log warns
`Unable to transform kotlin/collections/ArraysKt___ArraysKt, proceeding without instrumentation` (`:17`).
The classic checker passes the same scenarios (`repos/okio/logs/rerun/PipeTest.classic.log`).
In cache2k a test whose post part called `listOf(3, 4).filter { … }` ended the same way, inside the
retransformation of `kotlin.collections.CollectionsKt`
(`repos/cache2k/logs/first-version/org.cache2k.core.FindingEvictionCapacityExceededTest.jmm.log`; `T2` in its
`RESULT.md`).

### Root cause
Verified by reading the code at 64b0c39d:
outside trace recording and live debugging, the agent instruments lazily unless `lincheck.instrumentAllClasses` is set
(`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/LincheckInstrumentation.kt:414-430`, `:840`).
On a static method call from tested code, `ManagedStrategy` calls `ensureClassHierarchyIsTransformed` for the owner
class (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1859-1862`), which
retransforms the class and its hierarchy in the calling thread (`LincheckInstrumentation.kt:680-686`).
That work runs inside the invocation, and the invocation's time limit, `DEFAULT_INVOCATION_TIMEOUT_MS = 30_000`
(`lincheck/src/jvm/main/org/jetbrains/lincheck/LincheckSettings.kt:943`), covers it.
Kotlin's facade classes `ArraysKt___ArraysKt` and `CollectionsKt` are large; their retransformation outlasts the
limit, the run is reported as a `TimeoutFailure` with the thread dump (`Reporter.kt:646-650`), and the stopped
transformation leaves the warning above.

### Reproduction
```bash
python3 scripts/run_findings.py --repo okio       # fetches and compiles okio
bin/hunt-run repos/okio PipeTest jmm              # `write(2): <hung>` inside retransformClasses
```
The hang depends on which classes earlier executions of the same JVM have already instrumented.

### What a fix needs
Instrument the classes a test reaches before the timed part of an invocation, or stop the invocation clock while the
agent transforms classes; and report a timeout spent inside the transformer as such, not as a hang of the program.

<a id="l34"></a>

## L34 — Under the experimental checker a timed park waits for an unpark: `parkNanos` is reported as a deadlock

**Kind:** tool · **Status at 64b0c39d:** open · **Seen in:** commons-lang (second run)

### Symptom
Commons Lang's `AtomicSafeInitializer.get()` waits for the initializing thread with `LockSupport.parkNanos(1_000_000L)`
in a loop and retries its guard CAS after each park (`AtomicSafeInitializer.java:130-145`).
On a JVM the waiting thread wakes after 1 ms; under `sc` and `jmm` it never does:
`getRetry(): <hung>` with `All unfinished threads are in deadlock` (`repos/commons-lang/logs/AtomicSafeInitializerTest.sc.log`).
`classic` passes the same scenarios.
The verifier's library-free reproducer, two threads that each call `parkNanos(1 ms)`, fails the same way under `sc`
(`repos/commons-lang/verify-logs/ToolGapTimedParkTest.sc.log:36`) and passes under `classic`.

### Root cause
Verified by reading the code at 64b0c39d:
`ParkingTransformer` replaces `Unsafe.park(isAbsolute, time)` by `Injections.park` and drops both arguments
(`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/ParkingTransformer.kt:46-47`), so the strategy
cannot tell `parkNanos` from `park`.
`ManagedStrategy.park` leaves the park only on an unpark or a spurious wake-up granted by the parking tracker
(`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1093-1114`).
The classic strategy's tracker allows spurious wake-ups, so every park returns at once, which covers the timeout too
(`ModelCheckingStrategy.kt:73`, `:746-748`).
The event-structure tracker ignores the flag — "allowSpuriusWakeup has been added and not sure how to use that" —
and waits until the park request can be paired with an unpark
(`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:1128-1135`).

### Reproduction
```bash
python3 scripts/run_findings.py --repo commons-lang      # fetches and compiles commons-lang
bin/hunt-run repos/commons-lang ToolGapTimedParkTest sc  # "All unfinished threads are in deadlock"
```

### What a fix needs
Keep the timeout of `parkNanos`/`parkUntil` and let a timed park end without an unpark (as a spurious wake-up, which
`LockSupport` allows for every park), in the event-structure tracker as in the classic one.

<a id="l35"></a>

## L35 — Under the experimental checker a `@Validate` function of a scenario without a post part runs concurrently with the parallel part

**Kind:** tool · **Status at 64b0c39d:** open · **Seen in:** parseq, lucene (second run)

### Symptom
ParSeq's `BaseTaskStateTest` checks the final state with a `@Validate` function.
For a custom scenario without a `post { … }` part, `sc` and `jmm` report
`= Validation function consistentFinalState has failed =` with `IllegalStateException: run task not done with its value`
(`repos/parseq/logs/toolgap-validate-without-post/BaseTaskStateTest.sc.log:25`, `:36`), while `classic` passes
all 10 scenarios.
The execution graph shows the validation function reading the task's latch state from the initial value, although the
thread that finished the task had ended: its frontier never includes that thread's finish event.
With a post part in every scenario the test passes `jmm` and `classic`.

### Root cause
Verified by reading the code at 64b0c39d:
`ExecutionScenarioRunner.runInvocation` calls `beforePart(POST)` only when the scenario has a post part, then runs the
validation function on thread 0 after `beforePart(VALIDATION)`
(`lincheck/src/jvm/main/org/jetbrains/lincheck/runner/ExecutionScenarioRunner.kt:328-341`).
`EventStructureStrategy.beforePart` adds the join of the forked threads only for `ExecutionPart.POST`; `VALIDATION`
falls into `else -> {}`
(`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/eventstructure/EventStructureStrategy.kt:475-480`).
Without a post part, nothing orders the parallel threads before the validation function.

### Reproduction
The first version of `repos/parseq/tests/BaseTaskStateTest.kt` (its second custom scenario had no post part) is kept
only as its logs; the current test has a post part in every scenario. Any custom scenario whose `@Validate` function
reads state written by the parallel part, with no post part, shows it under `sc`.

### What a fix needs
Add the join event before the validation part when no post part ran (or whenever the threads have not been joined yet).

<a id="l36"></a>

## L36 — Under the experimental checker a call whose return type the caller cannot access throws `IllegalAccessError`

**Kind:** tool · **Status at 64b0c39d:** open · **Seen in:** prometheus, ehcache (second run)

### Symptom
Code that calls a public method whose declared return type is a package-private class of another package — legal in
Java, since the caller never names the type — throws under `sc` and `jmm`:
`java.lang.IllegalAccessError: failed to access class io.prometheus.metrics.core.metrics.StatefulMetric$Builder from class
ToolGapPackagePrivateReturnTypeTest` (`repos/prometheus/verify-logs/ToolGapPackagePrivateReturnTypeTest.sc.log:62`);
the same test passes under `classic`.
Ehcache's cache construction fails the same way inside the library: `failed to access class
org.ehcache.shadow.org.terracotta.statistics.StatisticBuilder$AbstractStatisticBuilder from class
org.ehcache.core.EhcacheBase` (`repos/ehcache/logs/CacheLifecycleTest.sc.log:60`), so no `Ehcache` can be built
inside an sc/jmm run.

### Root cause
Verified by reading the code at 64b0c39d:
the method-call instrumentation takes the return type from the call's descriptor
(`jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/MethodCallTransformer.kt:92`); when the result
is intercepted after the call, it passes the result through `Injections.afterMethodCallReturnOrIntercepted`, which
returns `Object`, and casts it back with ASM's `unbox(returnType)` (`:297-303`), a `CHECKCAST` to the declared
type.
The calling class may not access that type, and the verifier's access check fails at run time.
Interception after the call is switched on only in the profile of the experimental checker
(`interceptMethodCallResultsAfterInvocation = true`, `jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/TransformationProfile.kt:596`).

### Reproduction
```bash
python3 scripts/run_findings.py --repo prometheus                      # fetches and compiles prometheus
bin/hunt-run repos/prometheus ToolGapPackagePrivateReturnTypeTest sc   # IllegalAccessError; classic passes
```

### What a fix needs
Cast to the nearest supertype of the return type that the calling class can access (or to `Object` when the value is
only stored or passed on), instead of the declared type.

<a id="l37"></a>

## L37 — Code that reads `IdentityHashMap.NULL_KEY` crashes every checker at the end of the invocation

**Kind:** tool · **Status at 64b0c39d:** open · **Seen in:** micrometer (second run)

### Symptom
A test whose operations use a `null` key of a `java.util.IdentityHashMap`, or iterate the keys or entries of one,
fails under `classic`, `sc` and `jmm` before any verdict, with a `NullPointerException` without a message:
`at org.jetbrains.lincheck.strategy.managed.SnapshotTracker.restoreValues(SnapshotTracker.kt:118)`
(`repos/micrometer/verify-logs/ToolGapIdentityHashMapNullKeyTest.classic.log:11-12`).
Micrometer's `CompositeMeterRegistry` iterates such maps on every registry change, so none of its paths could be
tested without a workaround (`repos/micrometer/logs/toolgap-identityhashmap-nullkey/FindingCompositeAddLostChildTest.classic.log:16-17`).

### Root cause
Verified by reading the code at 64b0c39d (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/SnapshotTracker.kt`):
`IdentityHashMap` stores the static sentinel `NULL_KEY` in place of a `null` key; `maskNull` reads the field for a
`null` key and `unmaskNull` reads it on every key or entry it returns.
The snapshot tracker records an instrumented read of a static field and keeps the value it read as a key of its own
map, `trackedObjects`, which is itself an `IdentityHashMap<Any, MutableList<MemoryNode>>` (`:37`;
`trackedObjects.putIfAbsent(childNode.initialValue, …)`, `:150`, and for array cells `:178`).
For that map the sentinel is the `null` key.
At the end of every invocation `restoreValues()` runs `trackedObjects.keys.forEach { restoreValues(it, visitedObjects) }`
(`:116-119`, called through `ManagedStrategy.kt:230`): the key iterator gives `null` back, and the compiled lambda's
`Intrinsics.checkNotNull` throws.

### Reproduction
```bash
python3 scripts/run_findings.py --repo micrometer                           # fetches and compiles micrometer
bin/hunt-run repos/micrometer ToolGapIdentityHashMapNullKeyTest classic     # NullPointerException in SnapshotTracker
```
The test uses no Micrometer code: `map.put(null, v)` ∥ `map.get(null)` on an `IdentityHashMap` of the test instance.
Running `IdentityHashMap.maskNull` and `unmaskNull` as ignored sections avoids the crash
(`ignoreIdentityHashMapNullKey()` in `repos/micrometer/tests/Support.kt`); both only compare their argument with
the static final sentinel.

### What a fix needs
Keep the tracked objects in a map that cannot mistake a user object for its own sentinel (wrap the keys in an
identity wrapper, or skip `IdentityHashMap.NULL_KEY`), with regression tests for a `null` key and for an iteration
over an `IdentityHashMap`'s keys.

<!-- third run: begin -->

## Defects met in the third run (2026-12-12)

The third run (the 100 most-starred GitHub repositories with JVM code, 87 of them tested anew) ran on the
experimental Lincheck build.
It met 31 defects that were not catalogued (L38 onwards, all open) and new cases of 9 catalogued ones.
The sections below are written from the verifiers' reports (`repos/<slug>/VERIFY.md`) and the reduced
reproducers; observations describe the checker used during that run, and the grouping by root cause is
explained in [`review/lincheck-issues-run3.md`](review/lincheck-issues-run3.md).
Reproduce a case with `bin/hunt-compile repos/<slug>` (after fetching the repository's jars, see
`repos/<slug>/fetch-commands.txt`) and `bin/hunt-run repos/<slug> <TestClass> <classic|sc|jmm>`.

| Id | Kind | Defect | Seen in | Root cause in one line |
|---|---|---|---|---|
| [L38](#l38) | tool | An identity-based `hashCode()` is 0 in analysed code, but real outside it | penpot, easyexcel, librepods, mindustry, eventbus, gson (third run) | `hashCodeDeterministic` returns `identityHashCodeDeterministic` whenever `hashCode()` equals the identity hash (`Injections.java:1058-1075`), and that is a stub returning 0 (`:1110-1114`); the model-checking profiles rewrite every `hashCode()` and `System.identityHashCode` call in analysed code (`ConstantHashCodeTransformer.kt:42-53`, `TransformationProfile.kt:470`). |
| [L39](#l39) | tool | A method with unreachable code makes the instrumentation give up on its whole class | penpot, metabase, logseq, leakcanary (third run) | `toBasicBlockGraph` takes block leaders only from the edges of reachable code (`BasicBlockControlFlowGraph.kt:282-305`), so the filler after an unconditional jump joins the jump's block; `validateEdgeInvariants` rejects it (`:206-216`) and `doTransform` returns the original bytes (`LincheckClassFileTransformer.kt:181-183`). |
| [L40](#l40) | tool | Classes of a retransformation batch that fails stay uninstrumented, but are recorded as instrumented | okhttp, seal (third run) | The batch is retried class by class (`LincheckInstrumentation.kt:474-481`), but the transformer instruments only classes whose lazy request is still pending, and the failed batch has consumed them (`LincheckClassFileTransformer.kt:121-128`); the classes were added to `instrumentedClasses` before the JVM accepted the bytes (`:144`), so they are never requested again (`LincheckInstrumentation.kt:688`, `:709`). |
| [L41](#l41) | tool | A non-local `return` out of an inlined function with `try/finally` makes the instrumented class fail verification | magisk, okhttp, seal (third run) | The faulting transformation is not located; the inline-call tracking, which instruments jumps out of an inlined body (`InlineMethodCallTransformer.kt:122-138`), is the likely place. |
| [L42](#l42) | tool | A timed `Object.wait(t)` or `Thread.join(t)` returns at once without releasing the monitor | gkd, spark (third run) | The timed `wait` becomes `Injections.waitWithTimeout` (`MonitorTransformers.kt:264-316`), and `ManagedStrategy.wait` returns before the monitor model is involved: |
| [L43](#l43) | tool | `kotlin.*` outside collections, ranges, random and coroutines is not instrumented, though `lazy {}` synchronises there | kotlin (third run) | `TransformationProfile.kt:394-406` (and `:523-531` for the experimental checker) instruments of `kotlin.*` only `collections`, `ranges`, `random`, `coroutines` and `ThreadsKt`, on the assumption that the rest needs no analysis; `java.lang.Throwable` is instrumented for its `synchronized` methods (`:367-369`), the stdlib's `LazyJVM` is not. |
| [L44](#l44) | tool | Classic checker: a class reached only through instance fields of an object that exists before the run is never instrumented | metabase, logseq, nacos (third run) | Lazy instrumentation transforms a class on an allocation (`ManagedStrategy.kt:1547`), on a static call (`:2224-2226`), and on a static field read only the class of the value read (`:1371-1372`); the traversal of the test instance skips static fields (`LincheckInstrumentation.kt:781-783`), so nothing follows the instance fields of an object found through a static field. |
| [L45](#l45) | tool | Under the experimental checker the initial value of a field of an object created before the run can name another object | easyexcel, spring-cloud-alibaba, vhr, openapi-generator, ghidra (third run) | Initialization and allocation labels cache the number of a field's initial value for all later explorations (`EventLabel.kt:240-241`, `:271-276`, filled at `EventStructure.kt:1078-1081`, `:1419-1421`), and for an object that was discovered rather than registered that number is bound anew in every exploration (`EventStructureObjectTracker.kt:100-111`, `:131-142`). |
| [L46](#l46) | tool | Under the experimental checker a wait can be woken by a notify its own thread issued before waiting | canal, termux (third run) | A wait request synchronises with any notify of its monitor (`EventSynchronization.kt:380-385`), including one earlier in its own thread; every notify is treated as a broadcast (`EventStructure.kt:1546-1556`), and `Condition.signal` is modelled as one (`ManagedStrategy.kt:1942-1943`). |
| [L47](#l47) | tool | Under the experimental checker a clock read in uninstrumented JDK code breaks the replay | spotube, spring-cloud-alibaba, selenium, komi-store (third run) | Only calls of `System.nanoTime`/`currentTimeMillis` made by instrumented code are replaced (`DeterministicTimeMethodDescriptor.kt:15-22`), and of `java.*` only `java.util`, `Thread` and `Throwable` are instrumented (`TransformationProfile.kt:364-374`), so `java.time` and `java.text` read the real clock. |
| [L48](#l48) | tool | Under the experimental checker `Thread.interrupt()` does not wake a parked or waiting thread | apktool (third run) | `unblockInterruptedThreads` (`ManagedStrategy.kt:556-575`) is called only from the classic strategy's `onSwitchPoint` (`ModelCheckingStrategy.kt:98`), not from the experimental one (`EventStructureStrategy.kt:417-419`), whose `interruptWait` and `interruptPark` are `TODO("Not yet implemented")` (`:1054-1056`, `:1248-1250`). |
| [L49](#l49) | tool | A test thread that outlives the invocation timeout crashes the checker with a `ConcurrentModificationException` | okhttp, zxing, leakcanary, jeecgboot, apollo (third run) | On a timeout the runner returns without stopping the test threads (`ExecutionScenarioRunner.kt:346-347`); `runInvocation` restores the snapshot in a `finally` block (`ManagedStrategy.kt:247-251`; the comment at `:252-254` says the threads can still use the strategy), iterating node lists (`SnapshotTracker.kt:132`, `:237-238`) that the test thread keeps appending to (`:189`); the experimental checker then checks consistency (`EventStructureStrategy.kt:181`), iterating `relations` (`WritesBeforeOrder.kt:99`) that the thread's event additions clear (`:89-93`). |
| [L50](#l50) | tool | A `hashCode()` that calls `super.hashCode()` recurses until `StackOverflowError` | glide, canal (third run) | `ConstantHashCodeTransformer` rewrites every `hashCode()I` call, whatever its opcode, into `Injections.hashCodeDeterministic` (`ConstantHashCodeTransformer.kt:42-47`), which calls `obj.hashCode()` virtually (`Injections.java:1058-1059`): |
| [L51](#l51) | tool | A byte-array view `VarHandle` crashes every checker | selenium (third run) | The class is recognised as a `VarHandle` (`AtomicMethods.kt:648-667`), but the access-info extraction has no branch for it (`AtomicMethods.kt:457`), reached from `ManagedStrategy.kt:1708` in every strategy. |
| [L52](#l52) | tool | Every `java.security.Principal` method is taken for a file operation | vhr (third run) | The file-operation descriptors match `receiver is Principal` with every public method of `java.security.Principal` (`DeterministicFileMethodDescriptor.kt:128`, `JavaStandardLibrary.kt:180-182`); the set was evidently meant for `java.nio.file.attribute.UserPrincipal`. |
| [L53](#l53) | tool | A class that Lincheck cannot find by name crashes the checkers at its first static field read | penpot, logseq (third run) | The snapshot tracker resolves the accessing class by name (`ManagedStrategy.kt:1309`, `:1681-1682`, `SnapshotTracker.kt:67-71`, `:279-281`) with `ClassCache.forName`, which is `Class.forName` with Lincheck's loader (`Reflection.kt:32-33`); `ensureClassHierarchyIsTransformed(className)` does the same (`LincheckInstrumentation.kt:672-677`). |
| [L54](#l54) | tool | Under the experimental checker an atomicfu runtime object crashes the checker | animeko (third run) | `isAtomicFU` classifies their calls as accesses of an atomic object (`AtomicMethods.kt:520-528`, `:544-549`), but `getAtomicType` knows only the `java.util.concurrent.atomic` classes (`:554-560`), and `getAtomicType(receiver)!!` throws (`MemoryLocation.kt:151`). |
| [L55](#l55) | tool | Under the experimental checker a thread start can fail with an internal `NullPointerException` | micrometer (second run); metabase, spark, seata, eladmin (third run) | `threadMap[event.threadId]!!` finds no entry for the starting thread (`Execution.kt:196-200`, from `EventStructure.addThreadStartEvent`, `EventStructure.kt:1364-1372`). |
| [L56](#l56) | tool | A blocking operation of the sequential specification hangs the result verification | nacos (third run) | The specification runs in the checker's thread with no timeout (`LTS.kt:85-92`); blocking is modelled only for `suspend` operations (`LTS.kt:41-45`). |
| [L57](#l57) | tool | Classic checker: a thread can block on the JVM monitor of a synchronized method whose holder the checker has suspended | canal (third run) | Trigger not isolated. |
| [L58](#l58) | tool | A method whose instrumented code exceeds 64 KB leaves its whole class uninstrumented | penpot, metabase, logseq, retrofit (third run) | The exception comes from `writer.toByteArray()` (`LincheckClassFileTransformer.kt:170`), and `doTransform` returns the original bytes of the whole class (`:181-183`) instead of leaving only that method uninstrumented. |
| [L59](#l59) | tool | Lazy instrumentation loads enclosing classes the program never loads | glide (third run) | `ensureClassHierarchyIsTransformed` calls `clazz.enclosingClass` for every class of the test instance's object graph (`LincheckInstrumentation.kt:735`, reached from `:795`). |
| [L60](#l60) | report | The scenario minimizer moves operations of the parallel threads into the init and post parts, which run on another thread | conductor (third run) | `ExecutionScenarioMinimization.kt:53-98` moves first and last operations into the init and post parts, which run in thread 0 (`:105-106`), and a single remaining thread is merged with them (`:162-166`). |
| [L61](#l61) | report | The classic trace drops the events of the middle calls of a folded chain of same-named calls | hutool (third run) | `foldRecursion` keeps the head's children (minus the next call) and the tail's children (`lincheck_trace/Utils.kt:397-425`) and never visits the calls in between that `detectRecursionChain` found (`:439-458`). |
| [L62](#l62) | report | A launched coroutine that stays suspended hides the other threads from the classic trace | animeko (third run) | `traceToTree` keeps suspended calls open (`lincheck_trace/TraceNodes.kt:278-284`), so the thread's later events, section delimiters included, nest under them; `splitIntoSections` then finds only the init delimiter and builds that section with empty columns for the other threads (`TraceReporter.kt:93-150`, `:143`). |
| [L63](#l63) | report | A timeout of the lambda entry point is reported without its thread dump | gkd (third run) | For a general-purpose (lambda) scenario the report prints the title, the trace if any and the graph, and returns (`Reporter.kt:361-376`) before the branch that prints a `TimeoutFailure`'s thread dump (`:381`); the dump would hold only Lincheck's test threads anyway (`Runner.kt:107-109`). |
| [L64](#l64) | report | The `sc` interleaving table can contradict the coherence order of the execution | mihon (third run) | Seen once, not reduced, cause not located; no reproducer. |
| [L65](#l65) | performance | The experimental checker instruments the whole object graph of every value it reads, inside the execution | penpot, metabase (third run) | `interceptReadResult` calls `ensureObjectIsTransformed` on every read value (`EventStructureStrategy.kt:972-976`), which traverses the value's whole graph and retransforms the classes found (`LincheckInstrumentation.kt:757-763`, `:774-798`). |
| [L66](#l66) | performance | The first read of a static `java.util` collection snapshots its whole graph in quadratic time | zxing (third run) | `java.util` objects are tracked eagerly with their reachable graph (`SnapshotTracker.kt:83-87`, `:219-226`), and every array cell is checked against all nodes already tracked for its array (`:184`). |
| [L67](#l67) | false-negative | Classic checker: the await-loop analysis takes a scanning loop for a busy-wait | mall (third run) | `findCleanBackEdge` collects only the locals loaded in the header block (`LoopTransformer.kt:561-571`) for `headerGuard` (`:612`), so a body that updates another counter looks free of side effects, and `onAwaitLoopPath` returns `SWITCH_THREAD` (`LoopDetector.kt:196-199`). |
| [L68](#l68) | false-negative | The experimental checker can report "exploration exhausted" without an execution it finds with the threads swapped | mall (third run) | Cause not determined, not reduced: |

### Catalogued defects met again

| Id | Seen in the third run | What is new |
|---|---|---|
| [L15](#l15) | seata (third run) | Left open by the experimental change: a `ConcurrentHashMap` that uninstrumented `sun.security` code creates in `MessageDigest.getInstance` (`CryptoAlgorithmConstraints`) gets another number in a later exploration ("Expected to replay event … ConcurrentHashMap@11::table but got … ConcurrentHashMap@28::table") when the same code takes a monitor; collecting the trace then crashes (L29). Reproducer: repos/seata/tests/ToolGapDigestTraceReplayTest.kt |
| [L19](#l19) | v2rayng, magisk, revanced-manager, nekobox (third run) | Left open by the experimental changes, which covers `createCoroutine` and the runner's continuations: a kotlinx.coroutines `launch` through a dispatcher and `runBlocking` still diverge on replay under `sc`/`jmm` ("Expected to replay event … CombinedContext@30::element but got … CombinedContext@69::element"), on one thread too. The coroutine and its context are created inside `IntrinsicsKt` calls, which run in an ignored section (`TransformationUtils.kt:625-628`, `MethodCallTransformer.kt:59-63`); possibly the same cause as L45. Reproducers: repos/v2rayng/tests/ToolGapCoroutineHandoffTest.kt, repos/magisk/tests/ToolGapRunBlockingMinTest.kt |
| [L20](#l20) | p3c, eventbus, androidutilcode, seal, nekobox (third run) | New sites in the third run: JDK 17 reflection inflation (the 16th `Method.invoke` of a method generates an accessor class, so an execution and its replay run different code: "Check failed", "Expected to replay event …"; repos/androidutilcode/tests/ToolGapReflectionInflationMinTest.kt; workaround `-Dsun.reflect.inflationThreshold=2147483647`); static caches filled by the verifier's own sequential run of the test class between a failing execution and its replay (eventbus: only the trace is lost); a static kotlinx.coroutines `Mutex` left inconsistent by the snapshot restore under `classic` (nekobox, repos/nekobox/tests/ToolGapStaticMutexRestoreTest.kt, not yet verified). |
| [L21](#l21) | fastjson (third run) | Left open by the experimental change: of `java.util.Arrays` only `copyOf`/`copyOfRange`, `sort`/`parallelSort`/`parallelPrefix`, `setAll` and `fill` are modelled (`ManagedStrategy.kt:1795-1800`, `:2159-2162`, `MethodDescriptor.kt:60-61`), the class itself is not instrumented (`TransformationProfile.kt:762-765`), so `Arrays.binarySearch` reads physical memory under `sc`/`jmm` and outcomes that need it to see a racing write are never explored. Reproducer: repos/fastjson/tests/ToolGapBinarySearchMinTest.kt |
| [L23](#l23) | apollo (third run) | Left open by the experimental change (the remainder recorded with it): real-time precedence comes from one witness order per explored execution (`EventStructureStrategy.kt:386-389`), and explorations differ only in reads-from choices, so two interleavings that differ only in the coherence order of unobserved writes count as one: `sc` passes a real-time violation that `classic` fails. Reproducer: repos/apollo/tests/ToolGapScRealTimeOrderTest.kt |
| [L24](#l24) | shizuku, mall, floci, signal, flink, seata, lsposed, gson (third run) | Part (b) is left open by the experimental change: `classic` still forces a switch at every 10th iteration of any loop whenever another thread can run (`LoopDetector.kt:259-269`, `ManagedStrategy.kt:2582-2586`), so a thread never finishes a scan of 10 or more iterations (a `HashMap` bucket walk) while another waits: races are missed and "Cannot reproduce the interleaving" warnings appear. Workaround: `loopIterationsBeforeThreadSwitch` raised to 100 with `loopBound` above it. Reproducer: repos/shizuku/tests/ToolGapLoopSwitchTest.kt |
| [L26](#l26) | 36 repositories in the third run (ghidra, mall, dbeaver, spotube, metabase, jeecgboot, okhttp, gkd, spark, retrofit, ruoyi-vue-pro, halo, keycloak, glide, floci, seal, librepods, p3c, hutool, mindustry, leakcanary, apollo, signal, canal, chat2db, openapi-generator, bazel, mihon, lsposed, libgdx, eventbus, iosched, selenium, gson, komi-store, conductor); also thingsboard, eladmin, opik (not yet verified) | Regression of the experimental change: a contended `ReentrantLock.tryLock` blocks under `sc`/`jmm` instead of returning `false`: when the state reads as free, the lock model takes the monitor and waits for it (`ManagedStrategy.kt:1905-1912`, `acquire` at `:1892-1895`), so a holder that does not unlock makes the run report a hang (conductor, repos/conductor/tests/ToolGapUntimedTryLockLitmusTest.kt). The false "The execution has hung" reports of slow lock-heavy code (apollo, jeecgboot, halo, selenium, p3c) come from the lock model: every non-reentrant lock acquisition copies the execution and runs a full consistency check (`EventStructure.kt:1156-1159`, `:1297-1306`). |
| [L29](#l29) | libgdx, androidutilcode, seal, seata (third run) | Two parts left open by the experimental change: (1) when the replay completes with other results, the fallback prints those unchecked results first, under "= Invalid execution results =" and "The following interleaving leads to the error", before the real failure (`ManagedStrategy.kt:351-358`; `failureForReporting` wraps any completed result as `IncorrectResultsFailure`, `:372-375`; repos/libgdx/tests/ToolGapReplayMislabelTest.kt); (2) an internal error inside the replay is not caught: it escapes into the program's threads or hangs the run (reflection inflation, L20: androidutilcode, seal), or ends in a `NullPointerException` at `CoherenceOrder.kt:86-87` (seata, L15), and the failure found is not reported. |
| [L32](#l32) | selenium, libgdx, openapi-generator (third run) | Left open by the experimental change, which lifts the bound only for a loop that runs alone (`ManagedStrategy.kt:2524-2528`; under `sc`/`jmm` only outside the parallel part): a 64-slot scan or a `ConcurrentHashMap` resize in the parallel part is still cut at 50 under `sc`/`jmm` (libgdx, openapi-generator); under `classic` a waiter's lock loop, whose parks all wake spuriously, keeps its iteration count across switches while the holder runs loops of its own, and crosses 50. Reproducer: repos/selenium/tests/ToolGapLockedLoopHangTest.kt |

### Limitations, not defects

- **File operations (`java.nio.file`) are not supported in analysed code** (gkd, chat2db (third run)). Documented (`docs/topics/lincheck-model-checking.md:238-241`): file I/O would make executions differ, and the checkers throw "File operations are not supported in Lincheck" on purpose (`DeterministicFileMethodDescriptor.kt:49-53`). Side issues: the error is wrapped as "You've caught a bug in Lincheck", which misleads, and the matched set wrongly includes `java.security.Principal` (L52). Workaround: an ignored section around the file code.
- **The clock is a constant: time does not pass in the run, and a time read in the test constructor is later than every time read in it** (keycloak, v2rayng (third run)). Documented (`lincheck-model-checking.md:226-232`, upstream lincheck#390): `System.nanoTime`/`currentTimeMillis` return 1337 in analysed code (`DeterministicTimeMethodDescriptor.kt:21`), which "might not correctly simulate timeouts, elapsed-time comparisons". Hence kotlinx.coroutines' `DefaultExecutor` never reaches its keep-alive deadline (`withTimeoutOrNull` hangs every checker, v2rayng), and a start time read in the constructor makes an elapsed time negative (keycloak). The keycloak verifier rated the latter a new defect: it is sharper than the documented caveat, and a constant clock started at the real time of the run would remove it. Workaround: read clocks only inside operations, or inject a fake clock.
- **JDK classes outside `java.util` are not instrumented: a race inside them is one atomic step** (zxing (third run)). Deliberate scope (`TransformationProfile.kt:361-373`: "It is fine to inject the Lincheck analysis only into the `java.util.*` ones"): a race inside a shared `CharsetEncoder` (`java.nio.charset`, `sun.nio.cs`) passes every checker. The verifier rated it not genuine. The same scope rule becomes a defect where it breaks the replay (L47) or hides synchronisation (`kotlin.*`, L43).

## L38 — An identity-based `hashCode()` is 0 in analysed code, but real outside it

Kind: tool. Status: open. Seen in: penpot, easyexcel, librepods, mindustry, eventbus, gson (third run).

### Symptom
A hash table filled before the run, or by code the checker does not analyse, misses its own keys inside the run: `Class` keys, enum constants and plain objects hash to 0 there (EventBus's subscriber map, Mindustry's packet ids, the JDK's per-class annotation cache behind `getAnnotation`, Clojure's protocol caches). All three checkers, even in a one-thread scenario: wrong results, or a silently different initial state.

### Root cause and reproduction
`hashCodeDeterministic` returns `identityHashCodeDeterministic` whenever `hashCode()` equals the identity hash (`Injections.java:1058-1075`), and that is a stub returning 0 (`:1110-1114`); the model-checking profiles rewrite every `hashCode()` and `System.identityHashCode` call in analysed code (`ConstantHashCodeTransformer.kt:42-53`, `TransformationProfile.kt:470`). Same function as L31 (the experimental change), another trigger: objects hashed before the run. Reproducers: repos/penpot/tests/ToolGapIdentityHashTest.kt, repos/easyexcel/tests/ToolGapPreRunIdentityHashTest.kt, repos/mindustry/tests/ToolGapClassKeyHashTest.kt, repos/gson/tests/ToolGapAnnotationCacheTest.kt. The damage can outlive the test: a JDK cache first built inside the run keeps its 0-hashed entries, and after the run the plain JVM still gets `null` for the annotation of such a class (gson).

## L39 — A method with unreachable code makes the instrumentation give up on its whole class

Kind: tool. Status: open. Seen in: penpot, metabase, logseq, leakcanary (third run).

### Symptom
Classes compiled with an unreachable `nop … athrow` filler (Clojure-compiled code, libraries built with old Kotlin compilers such as okio 2.2.2) are left uninstrumented ("Jump edge must be produced by the last opcode of the source block"): their accesses and monitors are invisible to all three checkers, which miss races in them, report false hangs, or report results no execution can produce.

### Root cause and reproduction
`toBasicBlockGraph` takes block leaders only from the edges of reachable code (`BasicBlockControlFlowGraph.kt:282-305`), so the filler after an unconditional jump joins the jump's block; `validateEdgeInvariants` rejects it (`:206-216`) and `doTransform` returns the original bytes (`LincheckClassFileTransformer.kt:181-183`). Reproducer: repos/penpot/tests/ToolGapDeadCodeTest.kt

## L40 — Classes of a retransformation batch that fails stay uninstrumented, but are recorded as instrumented

Kind: tool. Status: open. Seen in: okhttp, seal (third run).

### Symptom
When one class of a batch fails verification, the classes retried with it stay uninstrumented for the rest of the run: races in them are invisible and the checker reports "exploration exhausted" (a false pass). The log says "Failed to retransform classes in batch". All checkers.

### Root cause and reproduction
The batch is retried class by class (`LincheckInstrumentation.kt:474-481`), but the transformer instruments only classes whose lazy request is still pending, and the failed batch has consumed them (`LincheckClassFileTransformer.kt:121-128`); the classes were added to `instrumentedClasses` before the JVM accepted the bytes (`:144`), so they are never requested again (`LincheckInstrumentation.kt:688`, `:709`). Triggered here by L41. Reproducer: repos/okhttp/tests/ToolGapBatchRetransformTest.kt

## L41 — A non-local `return` out of an inlined function with `try/finally` makes the instrumented class fail verification

Kind: tool. Status: open. Seen in: magisk, okhttp, seal (third run).

### Symptom
`VerifyError` ("Bad local variable type … Type top … is not assignable to reference type") for methods that return from inside an inlined `useLines`, okhttp's `withLock` or Compose's `sync {}` after a call: the class runs uninstrumented under all three checkers (in magisk `sc`/`jmm` then reported outcomes no execution can produce), and through L40 so do the classes retransformed with it.

### Root cause and reproduction
The faulting transformation is not located; the inline-call tracking, which instruments jumps out of an inlined body (`InlineMethodCallTransformer.kt:122-138`), is the likely place. L17 had the same effect with another trigger. Reproducers: repos/okhttp/tests/ToolGapWithLockReturnTest.kt (`RwWithLockReturnCall`), repos/magisk/tests/ToolGapVerifyErrorMinTest.kt (`VeUseLinesReturn`)

## L42 — A timed `Object.wait(t)` or `Thread.join(t)` returns at once without releasing the monitor

Kind: tool. Status: open. Seen in: gkd, spark (third run).

### Symptom
All three checkers report a `while (!cond) lock.wait(t)` loop as a livelock, and never let another thread enter the monitor during the wait, so outcomes real threads give are missed; a timed `join` returns at once and then blocks natively under `classic`, and throws "Check failed" into the tested code under `sc`/`jmm`.

### Root cause and reproduction
The timed `wait` becomes `Injections.waitWithTimeout` (`MonitorTransformers.kt:264-316`), and `ManagedStrategy.wait` returns before the monitor model is involved: `if (withTimeout) return // timeouts occur instantly` (`ManagedStrategy.kt:1226`, before `waitOnMonitor` at `:1232`); the timed join likewise (`:755`), and the event structure's join expects the joined thread to have finished (`EventStructure.kt:1397-1399`). Not L34 (a timed park). Reproducers: repos/gkd/tests/ToolGapTimedWaitMonitorTest.kt, repos/spark/tests/ToolGapTimedWaitMinTest.kt

## L43 — `kotlin.*` outside collections, ranges, random and coroutines is not instrumented, though `lazy {}` synchronises there

Kind: tool. Status: open. Seen in: kotlin (third run).

### Symptom
The monitor of `lazy {}` is invisible, so `classic` hangs when it suspends the initialising thread inside it; the CAS and volatile read of `lazy(PUBLICATION)` make no events, so `sc` replays an impossible execution ("Check failed" at `EventStructure.addObjectAllocationEvent`) and `jmm` reads a final field of the published object as its default. False hangs and false failures on correct code.

### Root cause and reproduction
`TransformationProfile.kt:394-406` (and `:523-531` for the experimental checker) instruments of `kotlin.*` only `collections`, `ranges`, `random`, `coroutines` and `ThreadsKt`, on the assumption that the rest needs no analysis; `java.lang.Throwable` is instrumented for its `synchronized` methods (`:367-369`), the stdlib's `LazyJVM` is not. Reproducer: repos/kotlin/tests/ToolGapLazyTest.kt

## L44 — Classic checker: a class reached only through instance fields of an object that exists before the run is never instrumented

Kind: tool. Status: open. Seen in: metabase, logseq, nacos (third run).

### Symptom
Under `classic` such a class runs uninstrumented: its monitor or `ReentrantLock` blocks for real while the checker has suspended the holder (false hang: a lock in a companion object, a Clojure function behind `Var.root`), and its accesses are no switch points, so races in it are missed (a counter behind a static holder).

### Root cause and reproduction
Lazy instrumentation transforms a class on an allocation (`ManagedStrategy.kt:1547`), on a static call (`:2224-2226`), and on a static field read only the class of the value read (`:1371-1372`); the traversal of the test instance skips static fields (`LincheckInstrumentation.kt:781-783`), so nothing follows the instance fields of an object found through a static field. The experimental checker transforms the whole graph of every value it reads (L65) and is not affected. Reproducers: repos/metabase/tests/ToolGapLazyMonitorTest.kt, repos/logseq/tests/ToolGapClassicUninstrumentedFieldTest.kt, repos/nacos/tests/ToolGapOutsideLockTest.kt

## L45 — Under the experimental checker the initial value of a field of an object created before the run can name another object

Kind: tool. Status: open. Seen in: easyexcel, spring-cloud-alibaba, vhr, openapi-generator, ghidra (third run).

### Symptom
`sc` and `jmm` read a static or final field of a pre-run object as another object of the current execution, or as `null`: `Locale.getDefault()` returns an object of the test (`ClassCastException`, `NullPointerException` in `Locale.initDefault`; every `SimpleDateFormat` and spring-test servlet mock reads it), and the key of a `HashMap` node built before the run reads as an unknown object, so lookups miss. False failures; `classic` passes.

### Root cause and reproduction
Initialization and allocation labels cache the number of a field's initial value for all later explorations (`EventLabel.kt:240-241`, `:271-276`, filled at `EventStructure.kt:1078-1081`, `:1419-1421`), and for an object that was discovered rather than registered that number is bound anew in every exploration (`EventStructureObjectTracker.kt:100-111`, `:131-142`). Related: L15, L16 (the experimental change, the experimental change); the kotlinx.coroutines replay errors left by L19's fix may have the same cause (v2rayng verifier's hypothesis, not traced). Reproducers: repos/easyexcel/tests/ToolGapStaticPreRunObjectTest.kt, repos/vhr/tests/ToolGapLocaleDefaultTest.kt, repos/openapi-generator/tests/ToolGapMustacheHashMapTemplatesTest.kt

## L46 — Under the experimental checker a wait can be woken by a notify its own thread issued before waiting

Kind: tool. Status: open. Seen in: canal, termux (third run).

### Symptom
A thread that signals and then waits (a ping-pong handshake, a queue that notifies on write and can then wait) never blocks: `jmm` reports a livelock while the signalled thread is never scheduled, and `sc` rejects every such execution and ends with `exhausted=true` and 0 completed executions, so nothing is checked. `Condition` and `wait`/`notify` alike; `classic` passes.

### Root cause and reproduction
A wait request synchronises with any notify of its monitor (`EventSynchronization.kt:380-385`), including one earlier in its own thread; every notify is treated as a broadcast (`EventStructure.kt:1546-1556`), and `Condition.signal` is modelled as one (`ManagedStrategy.kt:1942-1943`). Reproducers: repos/canal/tests/ToolGapConditionSelfSignalTest.kt, repos/termux/tests/ToolGapByteQueueSelfNotifyTest.kt

## L47 — Under the experimental checker a clock read in uninstrumented JDK code breaks the replay

Kind: tool. Status: open. Seen in: spotube, spring-cloud-alibaba, selenium, komi-store (third run).

### Symptom
`Instant.now()`, `Clock.systemUTC()`, kotlin's `Clock.System.now()` and the clock read inside `SimpleDateFormat` return the real time, which differs on the next execution: "Expected to replay event … Write(…, <time>) but got … <later time>", then "Check failed", a hang report, or a lost trace. `sc` and `jmm`; `classic` passes.

### Root cause and reproduction
Only calls of `System.nanoTime`/`currentTimeMillis` made by instrumented code are replaced (`DeterministicTimeMethodDescriptor.kt:15-22`), and of `java.*` only `java.util`, `Thread` and `Throwable` are instrumented (`TransformationProfile.kt:364-374`), so `java.time` and `java.text` read the real clock. Reproducers: repos/spotube/tests/ToolGapClockSourceTest.kt, repos/spring-cloud-alibaba/tests/ToolGapClockReplayMinTest.kt

## L48 — Under the experimental checker `Thread.interrupt()` does not wake a parked or waiting thread

Kind: tool. Status: open. Seen in: apktool (third run).

### Symptom
`sc` and `jmm` report "All unfinished threads are in deadlock" for a thread interrupted in `LockSupport.park()` or `Condition.await()`, so no JDK thread pool can be shut down (`shutdownNow` interrupts the idle workers); `classic` passes.

### Root cause and reproduction
`unblockInterruptedThreads` (`ManagedStrategy.kt:556-575`) is called only from the classic strategy's `onSwitchPoint` (`ModelCheckingStrategy.kt:98`), not from the experimental one (`EventStructureStrategy.kt:417-419`), whose `interruptWait` and `interruptPark` are `TODO("Not yet implemented")` (`:1054-1056`, `:1248-1250`). Reproducer: repos/apktool/tests/ToolGapInterruptParkMinTest.kt

## L49 — A test thread that outlives the invocation timeout crashes the checker with a `ConcurrentModificationException`

Kind: tool. Status: open. Seen in: okhttp, zxing, leakcanary, jeecgboot, apollo (third run).

### Symptom
Instead of a timeout report, the checkers fail with their own `ConcurrentModificationException`: in `SnapshotTracker.restoreValues` when the memory snapshot is restored (all three), or in `WritesBeforeOrder.compute` during the experimental checker's consistency check. Seen after slow first invocations (L66) and slow lock-heavy executions (L26).

### Root cause and reproduction
On a timeout the runner returns without stopping the test threads (`ExecutionScenarioRunner.kt:346-347`); `runInvocation` restores the snapshot in a `finally` block (`ManagedStrategy.kt:247-251`; the comment at `:252-254` says the threads can still use the strategy), iterating node lists (`SnapshotTracker.kt:132`, `:237-238`) that the test thread keeps appending to (`:189`); the experimental checker then checks consistency (`EventStructureStrategy.kt:181`), iterating `relations` (`WritesBeforeOrder.kt:99`) that the thread's event additions clear (`:89-93`). Reproducer: repos/zxing/tests/ToolGapTimeoutSnapshotRestoreTest.kt (the `WritesBeforeOrder` variant is not reduced)

## L50 — A `hashCode()` that calls `super.hashCode()` recurses until `StackOverflowError`

Kind: tool. Status: open. Seen in: glide, canal (third run).

### Symptom
All three checkers crash ("Wow! You've caught a bug in Lincheck") on any class whose `hashCode()` calls `super.hashCode()` (Glide's options and keys, canal's `EntryPosition`).

### Root cause and reproduction
`ConstantHashCodeTransformer` rewrites every `hashCode()I` call, whatever its opcode, into `Injections.hashCodeDeterministic` (`ConstantHashCodeTransformer.kt:42-47`), which calls `obj.hashCode()` virtually (`Injections.java:1058-1059`): the `invokespecial` of `super.hashCode()` becomes a call of the override itself. Reproducer: repos/glide/tests/ToolGapSuperHashCodeTest.kt

## L51 — A byte-array view `VarHandle` crashes every checker

Kind: tool. Status: open. Seen in: selenium (third run).

### Symptom
Any access through `MethodHandles.byteArrayViewVarHandle` fails with "Unsupported VarHandle type" under all three checkers, even single-threaded; Netty 4.2 writes its heap buffers this way.

### Root cause and reproduction
The class is recognised as a `VarHandle` (`AtomicMethods.kt:648-667`), but the access-info extraction has no branch for it (`AtomicMethods.kt:457`), reached from `ManagedStrategy.kt:1708` in every strategy. Reproducer: repos/selenium/tests/ToolGapByteArrayViewVarHandleMinTest.kt

## L52 — Every `java.security.Principal` method is taken for a file operation

Kind: tool. Status: open. Seen in: vhr (third run).

### Symptom
`getName()`, `toString()` and `equals()` of any `Principal` (Spring Security's `Authentication.getName()`) throw "File operations are not supported in Lincheck" under all three checkers.

### Root cause and reproduction
The file-operation descriptors match `receiver is Principal` with every public method of `java.security.Principal` (`DeterministicFileMethodDescriptor.kt:128`, `JavaStandardLibrary.kt:180-182`); the set was evidently meant for `java.nio.file.attribute.UserPrincipal`. Reproducer: repos/vhr/tests/ToolGapPrincipalGetNameTest.kt

## L53 — A class that Lincheck cannot find by name crashes the checkers at its first static field read

Kind: tool. Status: open. Seen in: penpot, logseq (third run).

### Symptom
Classes defined by a child class loader (Clojure's `DynamicClassLoader` for `eval` and code compiled at run time, any custom loader) make the checker throw `ClassNotFoundException` ("You've caught a bug in Lincheck"), under all three checkers. Clojure code has to be AOT-compiled to be tested.

### Root cause and reproduction
The snapshot tracker resolves the accessing class by name (`ManagedStrategy.kt:1309`, `:1681-1682`, `SnapshotTracker.kt:67-71`, `:279-281`) with `ClassCache.forName`, which is `Class.forName` with Lincheck's loader (`Reflection.kt:32-33`); `ensureClassHierarchyIsTransformed(className)` does the same (`LincheckInstrumentation.kt:672-677`). Reproducer: repos/penpot/tests/ToolGapChildLoaderStaticReadTest.kt

## L54 — Under the experimental checker an atomicfu runtime object crashes the checker

Kind: tool. Status: open. Seen in: animeko (third run).

### Symptom
`kotlinx.atomicfu.AtomicRef`/`AtomicInt`/`AtomicLong`/`AtomicBoolean` objects, which `atomic(...)` creates when the atomicfu compiler plugin is not applied, make `sc` and `jmm` throw `NullPointerException` and report "You've caught a bug in Lincheck", a hang or impossible results; `classic` passes.

### Root cause and reproduction
`isAtomicFU` classifies their calls as accesses of an atomic object (`AtomicMethods.kt:520-528`, `:544-549`), but `getAtomicType` knows only the `java.util.concurrent.atomic` classes (`:554-560`), and `getAtomicType(receiver)!!` throws (`MemoryLocation.kt:151`). Reproducer: repos/animeko/tests/ToolGapAtomicfuRuntimeTest.kt

## L55 — Under the experimental checker a thread start can fail with an internal `NullPointerException`

Kind: tool. Status: open. Seen in: micrometer (second run); metabase, spark, seata, eladmin (third run).

### Symptom
`sc` throws `NullPointerException` in `ExecutionImpl.add` when the second test thread starts; the thread never runs and the invocation is reported as "The execution has hung": a false failure.

### Root cause and reproduction
`threadMap[event.threadId]!!` finds no entry for the starting thread (`Execution.kt:196-200`, from `EventStructure.addThreadStartEvent`, `EventStructure.kt:1364-1372`). Trigger not found; not deterministic: a slow thread start under a short invocation timeout gives the hang without the exception. Attempted reproducer: repos/metabase/tests/ToolGapThreadStartNpeTest.kt (does not show the exception); seen in repos/spark/tests/FindingBlockInfoRemovedBlockReadLockTest.kt (sc)

## L56 — A blocking operation of the sequential specification hangs the result verification

Kind: tool. Status: open. Seen in: nacos (third run).

### Symptom
When the test class is its own sequential specification and an operation blocks with `Object.wait()` (not a `suspend` function), the verifier may call it before the operation that releases it and waits forever in Lincheck's own thread: a found failure is never reported, and all three checkers time out without a message.

### Root cause and reproduction
The specification runs in the checker's thread with no timeout (`LTS.kt:85-92`); blocking is modelled only for `suspend` operations (`LTS.kt:41-45`). With a non-blocking `sequentialSpecification` the failure is reported in 3 s. Reproducer: repos/nacos/tests/ToolGapWaitSpecHangTest.kt

## L57 — Classic checker: a thread can block on the JVM monitor of a synchronized method whose holder the checker has suspended

Kind: tool. Status: open. Seen in: canal (third run).

### Symptom
`classic` reports "The execution has hung" for two calls of a synchronized method that cannot block: the waiter is blocked in the JVM at the method's entry, the holder is suspended by the scheduler inside it.

### Root cause and reproduction
Trigger not isolated. The JVM monitor of a synchronized method is released at its entry only in analysed code (`MonitorTransformers.kt:121-129`); a plain object of the same shape passes, canal's `MemoryMetaManager` (a Guava `LocalCache` lookup per call, an exception built with `String.format` thrown out of the method) hangs. Nothing is allocated before the run, so it is not L44. Reproducer: repos/canal/tests/ToolGapSyncMethodHangTest.kt (`memoryMetaManager`)

## L58 — A method whose instrumented code exceeds 64 KB leaves its whole class uninstrumented

Kind: tool. Status: open. Seen in: penpot, metabase, logseq, retrofit (third run).

### Symptom
`MethodTooLargeException` ("Unable to transform …, proceeding without instrumentation"): the other methods of the class lose their instrumentation too (`clojure.lang.AFn` in every run, Retrofit's `RequestFactory$Builder` under `sc`/`jmm`). No false result was seen, but shared accesses of such a class are invisible.

### Root cause and reproduction
The exception comes from `writer.toByteArray()` (`LincheckClassFileTransformer.kt:170`), and `doTransform` returns the original bytes of the whole class (`:181-183`) instead of leaving only that method uninstrumented. Reproducer: repos/retrofit/tests/ToolGapMethodTooLargeTest.kt

## L59 — Lazy instrumentation loads enclosing classes the program never loads

Kind: tool. Status: open. Seen in: glide (third run).

### Symptom
A test that reaches an object of a nested class fails with `NoClassDefFoundError` when the enclosing class has a supertype missing from the classpath (Android libraries tested with stubs); shown under `classic`, the code path is shared. Harmless on a complete classpath.

### Root cause and reproduction
`ensureClassHierarchyIsTransformed` calls `clazz.enclosingClass` for every class of the test instance's object graph (`LincheckInstrumentation.kt:735`, reached from `:795`). Reproducer: repos/glide/tests/ToolGapEnclosingClassTest.kt

## L60 — The scenario minimizer moves operations of the parallel threads into the init and post parts, which run on another thread

Kind: report. Status: open. Seen in: conductor (third run).

### Symptom
For operations whose behaviour depends on the calling thread (owned or re-entrant locks, thread ids, `ThreadLocal`s) the minimized scenario fails for that reason alone and is reported instead of the original failure: a false report, under all checkers.

### Root cause and reproduction
`ExecutionScenarioMinimization.kt:53-98` moves first and last operations into the init and post parts, which run in thread 0 (`:105-106`), and a single remaining thread is merged with them (`:162-166`). Workaround: `minimizeFailedScenario = false`. Reproducer: repos/conductor/tests/ToolGapMinimizerThreadIdentityTest.kt

## L61 — The classic trace drops the events of the middle calls of a folded chain of same-named calls

Kind: report. Status: open. Seen in: hutool (third run).

### Symptom
When three or more nested calls of the same method are folded into "[recursive call x N times]", every event of the middle calls disappears, thread switches included, so the printed interleaving cannot produce the printed results. Verdicts are unaffected.

### Root cause and reproduction
`foldRecursion` keeps the head's children (minus the next call) and the tail's children (`lincheck_trace/Utils.kt:397-425`) and never visits the calls in between that `detectRecursionChain` found (`:439-458`). Reproducer: repos/hutool/tests/ToolGapRecursiveTraceTest.kt

## L62 — A launched coroutine that stays suspended hides the other threads from the classic trace

Kind: report. Status: open. Seen in: animeko (third run).

### Symptom
If an operation launches a coroutine (`launch(UNDISPATCHED)`) that stays suspended, the classic report shows no event of the other threads in the interleaving and the detailed trace. Verdicts are unaffected.

### Root cause and reproduction
`traceToTree` keeps suspended calls open (`lincheck_trace/TraceNodes.kt:278-284`), so the thread's later events, section delimiters included, nest under them; `splitIntoSections` then finds only the init delimiter and builds that section with empty columns for the other threads (`TraceReporter.kt:93-150`, `:143`). Reproducer: repos/animeko/tests/ToolGapSuspendedLaunchTraceTest.kt

## L63 — A timeout of the lambda entry point is reported without its thread dump

Kind: report. Status: open. Seen in: gkd (third run).

### Symptom
`Lincheck.runConcurrentTest` reports an invocation timeout as "Concurrent test has hung" with no trace and no thread dump, so a slow execution (L26) cannot be told from a real hang.

### Root cause and reproduction
For a general-purpose (lambda) scenario the report prints the title, the trace if any and the graph, and returns (`Reporter.kt:361-376`) before the branch that prints a `TimeoutFailure`'s thread dump (`:381`); the dump would hold only Lincheck's test threads anyway (`Runner.kt:107-109`). Seen with repos/gkd/tests/ToolGapDrainTimeoutTest.kt (sc)

## L64 — The `sc` interleaving table can contradict the coherence order of the execution

Kind: report. Status: open. Seen in: mihon (third run).

### Symptom
An `sc` report printed a `getAndSet` returning the old value after another thread's store of `null`, an order no execution has; the graph's coherence order puts the `getAndSet` first. Only the printed table is wrong.

### Root cause and reproduction
Seen once, not reduced, cause not located; no reproducer. Log: repos/mihon/out/logs/FindingInstallerCancelClobberTest.sc.log

## L65 — The experimental checker instruments the whole object graph of every value it reads, inside the execution

Kind: performance. Status: open. Seen in: penpot, metabase (third run).

### Symptom
`sc`/`jmm` walk every object reachable from each value read and retransform its classes during the execution: reading one Clojure `Var` pulls in the Clojure runtime, a 20-fold slowdown, and the transformer runs out of heap (`OutOfMemoryError` at the default 900 MB), after which classes stay uninstrumented.

### Root cause and reproduction
`interceptReadResult` calls `ensureObjectIsTransformed` on every read value (`EventStructureStrategy.kt:972-976`), which traverses the value's whole graph and retransforms the classes found (`LincheckInstrumentation.kt:757-763`, `:774-798`). Related to L33 (fixed by the experimental change for static calls). Reproducer: repos/penpot/tests/ToolGapReadValueTraversalTest.kt

## L66 — The first read of a static `java.util` collection snapshots its whole graph in quadratic time

Kind: performance. Status: open. Seen in: zxing (third run).

### Symptom
A first invocation that reads a large static JDK table (the encoder tables behind ZXing's `ECIEncoderSet`) spends minutes in the snapshot tracker and exceeds the invocation timeout under every checker; the timeout then ends in L49's crash.

### Root cause and reproduction
`java.util` objects are tracked eagerly with their reachable graph (`SnapshotTracker.kt:83-87`, `:219-226`), and every array cell is checked against all nodes already tracked for its array (`:184`). Profile: repos/zxing/tests/common/ToolGapEciFirstInvocationProfileTest.kt

## L67 — Classic checker: the await-loop analysis takes a scanning loop for a busy-wait

Kind: false-negative. Status: open. Seen in: mall (third run).

### Symptom
A bounded scan whose counter is first loaded after the loop's first block (`StringTokenizer.skipDelimiters`) gets a forced thread switch on every pass, and `classic` reports "exploration exhausted" without reaching interleavings with one switch: missed bugs.

### Root cause and reproduction
`findCleanBackEdge` collects only the locals loaded in the header block (`LoopTransformer.kt:561-571`) for `headerGuard` (`:612`), so a body that updates another counter looks free of side effects, and `onAwaitLoopPath` returns `SWITCH_THREAD` (`LoopDetector.kt:196-199`). Workaround: `loopDetection { awaitLoopsAnalysisEnabled = false }`. Reproducer: repos/mall/tests/ToolGapAwaitLoopTest.kt

## L68 — The experimental checker can report "exploration exhausted" without an execution it finds with the threads swapped

Kind: false-negative. Status: open. Seen in: mall (third run).

### Symptom
`sc` ended with "exploration exhausted" after 67 and 73 executions and no failure, on a scenario whose violation it finds when the two threads are numbered the other way round (and `classic` finds too).

### Root cause and reproduction
Cause not determined, not reduced: the same shape on instance fields is found. Candidates: the static field (L20), the `ConcurrentHashMap` inside the reload, the size of the code. Reproducer: repos/mall/tests/FindingRulesLostReloadTest.kt with its two `thread { }` blocks swapped

<!-- third run: end -->
