# penpot/penpot — verification

Verifier of the third run, for `github:penpot/penpot@31c139b49f349699cb838968c8504f0f6813a360` (Clojure backend and
shared code, JDK 17). Brief: `selection/verify-run3.md`. Lincheck: the kit's build, the third-run Lincheck build (`lincheck-libs/LINCHECK_COMMIT`); Lincheck line numbers below are of
that commit.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `app.jobs/should-write?`: two concurrent heartbeats both pass the throttle (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `should-write?` and `Atom.swap` read; contract quoted; `classic` re-run on the AOT classes: FAIL with the same interleaving; upstream searched (not found, `develop` identical). |
| F2 `ObjectsMap.hasheq` NullPointerException under `jmm` (JMM-SPEC-ONLY) | **SPEC-ONLY** | Source of `hasheq` read; the agent's `jmm` graph checked (`rf` new then old on one plain field); both litmus tests re-run: JAM21 Sometimes, AArch64 Never. |
| G1 classes from Clojure's `DynamicClassLoader` crash the checkers | genuine, new | Reduced to `tests/ToolGapChildLoaderStaticReadTest.kt` (Clojure `eval` and a plain child class loader); both crash with `ClassNotFoundException` under `classic`. |
| G2 dead-code filler makes Lincheck's CFG analysis reject a class | genuine, new | Reduced to `tests/ToolGapDeadCodeTest.kt` (ASM-generated classes): the dead-code class runs uninstrumented and a lost update is missed; the control finds it. |
| G3 constant identity hash codes defeat Clojure's protocol cache | genuine, new (root cause) | Reduced to `tests/ToolGapIdentityHashTest.kt`: a `HashMap` filled before the run misses its key in a one-thread scenario. The protocol-cache variant passed in the small setting. |
| G4 OutOfMemoryError while retransforming classes inside an execution | genuine, new | Reduced to `tests/ToolGapReadValueTraversalTest.kt`: one read of a Clojure `Var` under `sc` takes 53.5 s and throws an OutOfMemoryError in the transformer. |
| G5 `clojure.lang.AFn` cannot be instrumented | genuine (minor), new; the claimed effect is wrong | `ToolGapDeadCodeTest.afn`: a race inside a function called through `AFn.applyTo` is still found. |

## F1. Two concurrent heartbeats of the same job both pass the one-per-interval throttle

**Source.** `should-write?` is `backend/src/app/jobs.clj:845-871` (the copy in `tests/resources/penpot-forms/app/jobs.clj`
is the upstream file; the harness compiles lines 822-872 at their own line numbers). Read in order:

- line 852: `(let [decision (volatile! false)]` — a fresh flag per call;
- line 853: `(swap! state-ref (fn [m] ...))`; `swap!` is `(.swap atom f)` (`clojure/core.clj:2373`), i.e.
  `Atom.swap(IFn)` (`clojure/lang/Atom.java:33-45`): `v = deref()` (36), `newv = f.invoke(v)` (37),
  `if (state.compareAndSet(v, newv)) return newv` (39-43), otherwise loop and call `f` again;
- lines 863-867: `last-inst (get m job-id)`; if it exists and `(< (- (inst-ms now) (inst-ms last-inst)) (inst-ms interval))`,
  the function returns `m` — the flag is not touched;
- lines 868-870: otherwise `(vreset! decision true)` and `(assoc m job-id now)`;
- line 871: `@decision`.

Nothing resets the flag when a retry takes the skip branch. A first attempt on `{}` sets it, the other caller's
compare-and-set makes this one fail, the retry sees an entry 0 ms old and skips, and the stale `true` is returned.
The agent's explanation is correct; no line needed correcting.

**Contract.** `jobs.clj:846-847`: "Throttle gate: true when the last recorded write for `job-id` is older than `interval`
(or when there is none)." `jobs.clj:848-850` even claims the pattern is safe: "Uses a volatile inside swap! to
communicate the decision — the volatile is dereferenced after the swap completes, which is safe." Clojure's `swap!`
(`clojure/core.clj:2367-2369`): "Note that f may be called multiple times, and thus should be free of side effects."
The registry is a global atom (`heartbeats`, line 835) shared by every caller, so concurrent use is evident. A
concurrent caller exists: the management route `report-job-progress` (`backend/src/app/rpc/management/jobs.clj:79-96`,
fetched at the pinned commit) calls `jobs/heartbeat` for an external worker's job id with `::jobs/force? true`, which
skips the progress gate but not the heartbeat gate (`jobs.clj:988`); the worker retries reports (lines 86-92). This
caller analysis is by reading.

**Checker artefacts.** None: the failure is an interleaving under the classic checker, with the flag read by the thread
that wrote it; no relayed visibility, no JDK-internal read, no unmodelled API. The code under test runs from AOT classes
with unreachable instructions stripped (`tests/PenpotAot.kt`, tool gap G2); stripping removes only code no path reaches.

**Evidence.** `classic` re-run (`out/verify-logs/FindingJobsThrottleDoubleWriteTest.classic.log`): FAIL in 22 s with

```
| shouldWrite(): true  | shouldWrite(): true |
| shouldWrite(): false |                     |
```

Thread 2's first `Atom.swap` iteration reads `PersistentArrayMap#1` (`{}`), its update function returns `{job now}`;
switch; Thread 1 runs whole (`compareAndSet(#1, #3): true`); Thread 2's `compareAndSet(#1, #2): false`, iteration 2
returns `#3` unchanged (`Numbers.minus(...) = 0`, `inst-ms(Duration) = 1000`, `lt(0, 1000): true`), `compareAndSet(#3, #3): true`,
`deref(Volatile#1): true`. Same result as the agent's run. `sc`/`jmm` not re-run: the agent's runs hung (G3, G4).

**Upstream.** Not found: penpot/penpot issues and PRs searched for `"should-write"`, `heartbeat throttle`, `swap! volatile`;
`compare/31c139b4...develop` is `identical`; `jobs.clj` last changed in `2b67de0e29` (2026-11-25).

**Severity.** high by the rubric: the gate's only operation returns a wrong result, two writes pass in one interval.
The consequence downstream is mild — one extra `UPDATE job SET modified_at` (`jobs.clj:888-903`) or one extra progress
event (`jobs.clj:997`) per race, nothing corrupted. The agent rated it low; flagged for the lead.

**Explanation and story.** `explanations/F1.md` and `stories/F1.json` reviewed against the source and the log: every line
number checked (845-871, 852, 853, 863, 864-867, 869-871, 846-850, 824-825, 988, 997; `Atom.java` 33-45, 36, 39;
`core.clj` 2368-2369), values match the log (0 ms, 1000 ms). No change needed. `--check-story`: 7 steps, 0 problems.

## F2. `ObjectsMap.hasheq` can throw a NullPointerException under the JMM

**Source.** `common/src/app/common/types/objects_map.cljc:338-342` declares `^:unsynchronized-mutable hash`, a plain
field; `hashCode` is `hasheq` (345-346); `hasheq` (379-382) is `(when-not hash (set! hash (Murmur3/hashUnordered this))) hash`:
a plain read (380), a plain write (381), a second plain read (382, which the Clojure compiler maps to line 381).

**Graph.** `out/logs/ObjectsMapTest.jmm.log`, scenario 3 (`hash ‖ hash`, post `hash`): Thread 2's first read
`T1:6 Read^rsp Plain ObjectsMap#2.hash read=Integer#25(-1234344236)` takes `rf: T0:137` (Thread 1's write); its second
read `T1:10 ... read=null` takes `rf: T0:3` (the constructor's value, earlier in coherence order). Two plain reads of one
location by one thread going backwards — addendum B1.2: allowed by JAM21, by no hardware.

**herd7, re-run.** `herd/ObjectsMapHashCache.java.litmus` (JAM21): Sometimes; `herd/ObjectsMapHashCacheArm.litmus` (AArch64,
one store against two loads of the same location): Never. HotSpot's compilers keep the two loads coherent (commoned, or
the thread's own store forwarded). Classic PASS, `sc` PASS with only 25 executions (not evidence either way).

**Verdict.** SPEC-ONLY. No contract was needed for the verdict; none explicit exists (`Object.hashCode` consistency,
the ns docstring "the hash-code is calculated properly from each value", `objects_map.cljc:15-16`). Not re-run (not a
`BUG-*` candidate). Upstream: not found.

## Tool gaps

None of G1-G5 is in `data/lincheck-issues.json`; no JetBrains/lincheck issue found (searched for `"Jump edge must be
produced"`, `MethodTooLargeException`, `ClassNotFoundException SnapshotTracker`, `clojure`, `identityHashCode`).
Each reproducer prints `TOOLGAP check=… outcome=…` lines; its `@Test` method fails when the gap shows as a false result.

### G1 — a class not findable by name from Lincheck's class loader crashes the checkers (genuine, new)

`tests/ToolGapChildLoaderStaticReadTest.kt`, `out/verify-logs/ToolGapChildLoaderStaticReadTest.classic.log`: both variants
end in "Wow! You've caught a bug in Lincheck" with `ClassNotFoundException` — `clojure.core$eval134$fn__135` (a fn compiled
by `eval`, defined by `clojure.lang.DynamicClassLoader`) and `toolgap.HiddenStaticRead` (no Clojure: a renamed copy of a
Kotlin object defined by a plain child `ClassLoader`, whose `getAsInt` reads its own static field). What Lincheck does
wrong: for every field read, `ManagedStrategy.beforeReadField` (`ManagedStrategy.kt:1309`) passes the accessing class's
*name* to `SnapshotTracker.trackField` (`SnapshotTracker.kt:67-73`), and `getDeclaringClass` (`:279-281`) resolves it with
`ClassCache.forName` = `Class.forName(name)` from Lincheck's own loader (`Reflection.kt:32-33`). The string overload of
`LincheckInstrumentation.ensureClassHierarchyIsTransformed` (`LincheckInstrumentation.kt:672-678`) does the same. Shown
under `classic`; the path is shared by all strategies. Every Clojure project tested from sources needs AOT compilation
(`tests/PenpotAot.kt`); any application that defines classes at run time (scripting, plugins, OSGi) hits it.

### G2 — unreachable code makes the CFG analysis reject the whole class (genuine, new)

`tests/ToolGapDeadCodeTest.kt` method `classic`, `out/verify-logs/ToolGapDeadCodeTest.classic.log`. Two classes generated
with ASM (`ClassWriter.COMPUTE_FRAMES`), each `accept(cell) { cell.v = cell.v + 1 }`, one with `goto L; iconst_0; pop; L:`
in front (ASM writes `nop; athrow` for the dead bytes, exactly the filler of Clojure's classes). Control `toolgap.IncLive`:
FAIL, `inc ‖ inc` then `get(): 1` (lost update found). `toolgap.IncDeadCode`: "[WARN] Unable to transform
toolgap/IncDeadCode … Jump edge must be produced by the last opcode of the source block: source=B0, target=B1, last=4,
jumpIdx=0", then PASS with "exploration exhausted" after 6 invocations: the race is missed. What Lincheck does wrong:
`toBasicBlockGraph` (`BasicBlockControlFlowGraph.kt:282-302`) takes leaders only from the edges of reachable code, so
the unreachable filler after an unconditional `goto` joins the goto's block; `validateEdgeInvariants` (`:206-214`) throws,
and `LincheckClassFileTransformer.doTransform` (`:149-184`) catches it and returns the original bytes for the whole class.
Effect seen by the agent before stripping: impossible `sc`/`jmm` results and a `classic` hang (`out/logs/unstripped/ObjectsMapTest.*.log`);
in every `sc`/`jmm` run here 147-168 `clojure.core` classes stay uninstrumented.

### G3 — identity hash codes are 0 in analysed code, real outside (genuine, new; root cause of the agent's G3)

`tests/ToolGapIdentityHashTest.kt`, `out/verify-logs/ToolGapIdentityHashTest.classic.log`. A `java.util.HashMap` filled in a
static initialiser with a plain `Object` key (chosen so that its bucket is not 0) answers `get(): null` instead of `"v"`
in a one-thread scenario; the trace shows `hash(Object#1): 0 at HashMap.getNode(HashMap.java:568)` and
`Array<Node>#1[0] ➜ null`. What Lincheck does wrong: in analysed code every `hashCode()` goes to
`Injections.hashCodeDeterministic` (`Injections.java:1058-1075`), which returns `identityHashCodeDeterministic` — a stub
returning 0 (`:1110-1114`) — when the hash equals the identity hash; the model-checking profiles intercept hash codes and
instrument `java.util.*` (`TransformationProfile.kt:372, 470, 496, 619`). Objects hashed before the run (warm-up, class
initialisers, Clojure's protocol caches keyed by `Class`, static maps with enum keys) are looked up with hash 0 during the
run. Same function as the fixed L31, a different trigger.
The Clojure variant (`ToolGapProtocolCacheTest`: does a call of `clojure.core/inst-ms*` inside the run replace the
protocol's `MethodImplCache` that was built before it?) passed (3 invocations); the dispatch classes were probably not
instrumented in that small setting (lazy instrumentation), so the protocol effect is not shown in isolation. The agent's
logs support it: the F1 `classic` trace finds the `Inst` protocol cache already map-based (`valAt(Instant.class)` at
`APersistentMap.get`), and the `sc` hang dump is inside `-cache-protocol-fn` → `expand-method-impl-cache` → `maybe-min-hash`.
That hang is G3 together with G4 (the hung thread is inside Lincheck's `beforeReadField`, after OutOfMemoryErrors) and
the experimental checker's slowness (L26), not G3 alone.

### G4 — every read value's object graph is retransformed inside the execution (genuine, new)

`tests/ToolGapReadValueTraversalTest.kt`, `out/verify-logs/ToolGapReadValueTraversalTest.sc.log`. One operation reads a static
field: with a small object, `classic` 6.4 s and `sc` 2.3 s; with a Clojure `Var` (`clojure.core/inc`), `classic` 1.9 s, but
`sc` 53.5 s for its 2 executions, with "[ERROR] Java heap space" in `LincheckClassFileTransformer.doTransform` called from
`LincheckInstrumentation.ensureObjectIsTransformed` (`LincheckInstrumentation.kt:762`) ← `EventStructureMemoryTracker.interceptReadResult`
(`EventStructureStrategy.kt:972-976`) at the read, and 147 classes "Unable to transform" (G2). All four runs end PASS (the
method asserts only a non-PASS result); the evidence is the log. What Lincheck does wrong: the experimental strategy walks
every object reachable from each read value (a `Var` reaches its namespace, all referred `Var`s and their functions —
the whole Clojure runtime) and retransforms the classes it meets, inside the execution. Same family as L33 (instrumentation
work inside an execution, fixed for static-call owners), different path. The test file's header comment was updated
after the run (comment lines only, so the log's line numbers are 5 lower than the file's).

### G5 — `clojure.lang.AFn` is left uninstrumented (genuine, minor, new; the claimed false negative does not happen)

`tests/ToolGapDeadCodeTest.kt` method `afn`, `out/verify-logs/ToolGapDeadCodeTest.afn.log`: "Unable to transform clojure/lang/AFn …
MethodTooLargeException: Method too large: clojure/lang/AFn.applyToHelper", yet the racy increment inside a Kotlin `AFn`
subclass called through the inherited `AFn.applyTo` → `applyToHelper` FAILS `classic` with the lost update (`inc ‖ inc`, `get(): 1`).
`AFn` declares no fields and no monitors: only its frames are missing from traces. What Lincheck does wrong: `doTransform`
drops the whole class when one instrumented method exceeds 64 KB, instead of leaving that method alone — the defect the
retrofit verifier reported as new (`RequestFactory$Builder`). The first attempt (G5 part of
`out/verify-logs/ToolGapDeadCodeTest.classic.log`) "hung" because `clojure.lang.RT` was initialised inside the analysed code
(the test had not loaded Clojure first): a test artefact, fixed by the warm-up in `afn`/`classic`, not evidence.

## Runs

Nine of the ten `hunt-*` calls; no jcstress (F1 is an interleaving bug). `hunt-herd` (free) re-run on both F2 litmus files.

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` of the four `ToolGap*.kt` files (explicit files: `out/classes` kept) | compiled |
| 2 | `hunt-run FindingJobsThrottleDoubleWriteTest classic` | CRASH: `Penpot` refused to run, the namespaces were loaded from source (see note) |
| 3 | same, after making the AOT classes newer than the sources | FAIL (F1 reproduced) |
| 4 | `hunt-run ToolGapChildLoaderStaticReadTest classic` | FAIL: G1 in both variants |
| 5 | `hunt-run ToolGapDeadCodeTest classic` | FAIL: G2 (control FAIL-RESULTS, dead code PASS); G5 part a hang (test artefact) |
| 6 | `hunt-run ToolGapIdentityHashTest classic` | FAIL: G3 HashMap variant; protocol variant PASS |
| 7 | `hunt-run ToolGapReadValueTraversalTest sc` | PASS, with the OutOfMemoryError and the 53.5 s in the log (G4) |
| 8 | `hunt-compile` of `ToolGapDeadCodeTest.kt` (Clojure warm-up, method `afn`) | compiled |
| 9 | `hunt-run ToolGapDeadCodeTest afn` | PASS: the race through `AFn.applyTo` is found (G5's claimed effect refuted) |

Logs are in `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.

**Note on reproducing.** `hunt-compile` copies `tests/resources/` into `out/classes` on every call, also when it compiles
single files. The fresh `.clj`/`.cljc` copies are then newer than the AOT classes, Clojure compiles the namespaces from
source at run time (into its `DynamicClassLoader`, G1), and `PenpotSupport` stops with "… is not AOT-compiled: run
PenpotAot.aot". After every compile, run `bin/hunt-run repos/penpot PenpotAot aot 300` again (the verifier instead made the
AOT classes newer with `touch`, which changes no byte of them).
