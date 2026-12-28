# Verification — metabase/metabase (`github:metabase/metabase@94ab3cde`, Clojure AOT-compiled, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `base-type-hierarchy` returns nil (callers' `isa?` throws) or keeps a stale hierarchy when a strategy registration or a global `derive` races with it (BUG-SC) | **REAL-BUG** (BUG-SC, high) | compiled code = upstream (byte-identical copies, class files' `SourceFile`/line tables); `coercion_hierarchies.cljc` 43-48, 66-118; `clojure/core.clj` 5633; `ARef.notifyWatches`, `Var.alterRoot` 309-315; both minimized tests re-run under `classic` (FAIL); new `FindingCoercionHierarchyDeriveTest` (the writer is a global `derive`) FAIL under `classic`; callers in `types/core.cljc` 509, 525-530 and three call sites; upstream issues/PRs and history |
| Tool gap 1: Clojure classes fail the CFG check ("Jump edge must be produced by the last opcode…") and run uninstrumented | genuine, **new** (= penpot G2) | counts in the agent's logs; penpot verifier's reproducer `repos/penpot/tests/ToolGapDeadCodeTest.kt` (same kit and Lincheck build) |
| Tool gap 2: `clojure.lang.AFn` not instrumentable (`MethodTooLargeException` in `applyToHelper`) | genuine, **new** (= penpot G5), harmless here | `tests/ToolGapClassicLockingHangTest.kt` check `afn-apply`: FAIL-RESULTS, the lost update in a function called through `AFn.applyTo` is found |
| Tool gap 3: `OutOfMemoryError` in `LincheckClassFileTransformer.doTransform` under `sc`/`jmm` | genuine, **new** (= penpot G4) | counts in the agent's logs; penpot verifier's `repos/penpot/tests/ToolGapReadValueTraversalTest.kt` |
| Tool gap 4: `sc` internal `NullPointerException` in `ExecutionImpl.add` at thread start, then a hang | genuine, **new** (same as micrometer's and spark's of this run); trigger not determined | `Execution.kt` 196-200, `EventStructure.kt` 1364-1373; `tests/ToolGapThreadStartNpeTest.kt`: a timeout before the second thread starts gives the same hang without the NPE |
| Tool gap 5: `classic` hang at the Clojure `locking` of `start!` | genuine, **new**: lazy instrumentation leaves classes reached only through instance fields untransformed, so their monitors are real | `tests/ToolGapClassicLockingHangTest.kt` (hang reproduced; Kotlin and `ComponentHandle` locking pass), reduced to `tests/ToolGapLazyMonitorTest.kt` (no Clojure: reachable PASS, hidden FAIL-HANG) |
| Tool gap 6: `sc`/`jmm` too slow for Clojure code | **L26** (catalogued), made worse by gap 3 | agent's logs |

## Compiled code = upstream

- The six files under `tests/resources/metabase-src/` were fetched at the pinned commit
  (`raw.githubusercontent.com/metabase/metabase/94ab3cde…/src/metabase/…`): all six are byte-identical (`cmp`).
  `out/classes/metabase-src/` is identical to `tests/resources/metabase-src/` (`diff -r`).
- The AOT classes in `out/classes/metabase/` were written at 12:51:09 by the `MetabaseAot` run
  (`out/logs/MetabaseAot.aot.log`, PASS). They were never recompiled: every later `hunt-compile` (the agent's and mine)
  was given explicit files, so `out/classes` was not emptied.
- The class files carry `SourceFile coercion_hierarchies.cljc` and line tables that match the source:
  `base_type_hierarchy` 71, 74, 75; `base_type_hierarchy$fn__480` (the locked rebuild) 75-77;
  `define_types_BANG_` 43, 46-48; the three watches `fn__501` 99-102, `fn__503` 109-111, `fn__505` 116-118
  (parsed with a small class-file reader, no JVM). Their constant pools name exactly the vars of those lines.
- `MetabaseSupport` refuses to run unless the functions under test come from the application class loader (AOT).
- F1's namespace was compiled whole. `system.clj` and `send.clj` were compiled as verbatim sections
  (lines 25-294 and 316-455) under a minimal `ns` form (`tests/resources/hunt/metabase_forms.clj`). Only the tool
  gaps and the no-finding structures use them.
- `master` is still the pinned commit (`gh api repos/metabase/metabase/commits/master`: `94ab3cde`,
  2026-12-12T06:51:21Z).

## F1. `base-type-hierarchy` can return nil (callers' `isa?` throws a NullPointerException) or keep a stale hierarchy when a strategy registration or a global `derive` races with it

**Verdict: REAL-BUG, BUG-SC, severity high.**

**Source** (`src/metabase/types/coercion_hierarchies.cljc`, read in `tests/resources/metabase-src/`, identical upstream):

- `base-type-hierarchy` (71-80): `(when-not @base-type-hierarchy* (locking base-type-hierarchy* (when-not
  @base-type-hierarchy* (reset! base-type-hierarchy* (build-hierarchy … @strategy->allowed-base-types …)))))`, then
  `@base-type-hierarchy*` (80). The cache is read once to check it (74) and again to return it (80).
- `define-types!` (43-48) `swap!`s `strategy->allowed-base-types` (47). Its watch (106-111) runs
  `(reset! base-type-hierarchy* nil)` on the writer's thread (`ARef.notifyWatches` runs watches synchronously after
  the CAS), without the lock.
- The watch on `#'clojure.core/global-hierarchy` (95-102) resets both caches on every change of the global hierarchy.
  A global `derive` is `alter-var-root`, and `Var.alterRoot` (`Var.java` 309-315) calls `notifyWatches` after setting
  the root.
- All shared accesses are atomic (`clojure.lang.Atom`, `Var`). The failures are plain interleavings: no relaxed
  memory is involved.
- (a) Nil: the reset lands between the reads of 74 and 80, or between the store of 77 and the read of 80.
  `(isa? nil child parent)` evaluates `((:ancestors h) child)` (`clojure/core.clj` 5633), and calling nil throws
  `NullPointerException: Cannot invoke "clojure.lang.IFn.invoke(Object)"`.
- (b) Stale: a rebuild reads the strategy map (77) before the writer's `swap!` and stores its result (77) after the
  watch's reset. The cache is non-nil, so nobody rebuilds it until the next change.
- `effective-type-hierarchy` (85-92, watch 113-118) has the same code; not run separately.

**Contract.** No Javadoc-style thread-safety statement exists; the contract is evident from the code and its comments:

- docstring of `base-type-hierarchy`, line 72: "The global hierarchy, with coercion strategies added as ancestors of
  their allowed base type(s)." (nil is not a hierarchy);
- line 66: ";; atom is nil => rebuild the hierarchy" (nil is the rebuild marker, never a return value);
- line 94: ";; rebuild coercion hierarchies if the global hierarchy changes";
- line 104: ";; rebuild coercion hierarchies if the type map atoms change";
- the double-checked `locking` shows that concurrent callers are expected.

No usage protocol is broken: `types/is-coercible-from?` (`core.cljc` 509) is a pure query.

**Evidence without Lincheck's memory model** (`classic`, real memory):

- `FindingCoercionHierarchyNilTest.classic`, re-run: FAIL, `coercibleFromX(): false`, then
  `coercibleFromX(): NullPointerException ‖ defineX()`, then `coercibleFromX(): true`.
  Trace: T1's deref at 74 returns the map; switch at the `const__1.getRawRoot()` read before the deref of 80; T2's
  whole `defineX` (the `swap!` at 47, then the watch `fn__503` and its `reset!`); T1's deref returns null;
  `isa?` throws.
- `FindingCoercionHierarchyStaleTest.classic`, re-run: FAIL, `coercibleFromX(): false ‖ defineX()`, then
  `coercibleFromX(): false`. Trace: T1 holds the lock and has read `{}` from `Atom#2` (77); switch; T2's whole
  `defineX`; T1 stores the hierarchy built from `{}`; the post call reads it.
- New, `FindingCoercionHierarchyDeriveTest.classic`: FAIL, `coercibleFromX(): true`, then
  `coercibleFromX(): NullPointerException ‖ deriveModel()`, then `coercibleFromX(): true`.
  The writer is `(derive :model/HuntWidget :metabase/model)`, the shape of the model namespaces' top-level forms, with
  the strategy registered before the run. T2's trace shows `Var.alterRoot` → `notifyWatches` →
  `coercion_hierarchies$fn__501` (the watch of 95-102).
- The agent's `sc` and `jmm` runs of both minimized tests fail with the nil symptom; `classic` agrees, so it is not a
  relaxed-memory artefact.
- Checker artefacts: no §B1 shape (an interleaving bug); §B3: the atoms are global `defonce` objects created before
  the run and reset in the test constructor, which is what a freshly loaded namespace holds. L15/L16 are fixed in this
  build, and `classic` shows the interleaving on real objects. Some Clojure classes run uninstrumented in `classic`
  (`clojure.core$isa_QMARK_`, the `for` closure `fn__480$fn__483`, `clojure.core$derive`; tool gaps 1 and 5). That
  only removes switch points: the reported interleavings are real, and the NPE follows deterministically from
  `(isa? nil …)`.

**Production reach.**

- Readers: `is-coercible-from?` from the field model's update logic (`warehouse_schema/models/field.clj` 198),
  `uncoercible-strategies` (`warehouse_schema/db.clj` 76) and the field API through `is-coercible?`
  (`warehouse_schema_rest/api/field.clj` 155). `coercion-possibilities` (`core.cljc` 525-530) gets nil and returns no
  coercions, without an error.
- Writers after the cache is built: any change of the global hierarchy, such as a model namespace's top-level
  `(derive :model/… …)`. GitHub code search finds 37 files with `(derive :model/`.
  `metabase.core.init` loads the modules at launch, and `t2.model/resolve-model` (`models/resolution.clj` 211-220)
  requires a model's namespace on first use if it is not loaded yet.
- So the nil symptom needs a global `derive` (or other change of the global hierarchy) while a coercion check runs,
  which is rare after start-up. The stale symptom matters only when a strategy is registered during the race
  (`define-types!` runs when `metabase.types.core` loads): a stale cache that misses a `:model/…` derivation changes
  no coercion answer. The agent's "74 forms in 34 namespaces" and "loads model namespaces lazily while the server
  runs" were softened in the explanation accordingly.

**Severity: high.** A core query throws (`NullPointerException` in the field update and API paths), or a valid
coercion strategy is rejected until the next change (a lost update of the cache). The reproducers show both; the
likelihood is low.

**Upstream.** Not found:

- issue and PR searches for `base-type-hierarchy`, `coercion-hierarchies`, `effective-type-hierarchy`,
  "coercion hierarchy race", "coercion NullPointerException isa" give nothing related (#37212 is an unrelated LDAP
  build error);
- the file's history: `0be7ef31cf` (2025-10-17), `c27b676921` (2024-03-15), `df321754c7` (2023-11-16); unchanged on
  `master` (= the pinned commit).

**Explanation and story.** `explanations/F1.md` corrected:

- `types/coercion-strategies` (lines 528-532) → `types/coercion-possibilities` (lines 525-530);
- "sync (`warehouse_schema/db.clj`, line 76)" → `uncoercible-strategies`;
- the run-time writers (start-up loading by `metabase.core.init`, `resolve-model` lines 211-220, no unverifiable
  counts);
- the verifier's `derive` reproducer added;
- the stale outcome scoped to strategy registrations.

`stories/F1.json` checked unchanged: `--check-story` 0 problems; every line and value matches the source and
`out/verify-logs/FindingCoercionHierarchyNilTest.classic.log`.

## Tool gaps

1. **CFG check rejects Clojure bytecode (penpot G2)** — genuine, new (not in `data/lincheck-issues.json`).
   - What Lincheck does wrong: ASM's `COMPUTE_FRAMES` leaves `nop … athrow` dead code. Lincheck's control-flow
     analysis throws `IllegalArgumentException: Jump edge must be produced by the last opcode of the source block`,
     and the transformer leaves the whole class uninstrumented.
   - Metabase evidence: 0-2 classes per `classic` log, 149-213 per `sc`/`jmm` log (counted).
   - Reproducer: penpot's verifier reduced it to `repos/penpot/tests/ToolGapDeadCodeTest.kt` on the same kit (control
     FAIL-RESULTS, dead-code class PASS = the lost update missed; `repos/penpot/out/verify-logs/ToolGapDeadCodeTest.classic.log`).
     Not re-run here.
   - No effect on F1 (above).
2. **`clojure.lang.AFn` cannot be instrumented (penpot G5)** — genuine, new, harmless here.
   - What Lincheck does wrong: its instrumentation makes `AFn.applyToHelper` exceed the JVM method-size limit
     (`MethodTooLargeException`), so `AFn` runs uninstrumented in every run (all 18 logs).
   - Re-check: `tests/ToolGapClassicLockingHangTest.kt`, check `afn-apply` (RT loaded before the run, unlike
     penpot's check, which hung on `RT.<clinit>`): FAIL-RESULTS. The lost update inside a function called through
     `AFn.applyTo → applyToHelper` is found, so only `AFn`'s own dispatch code is invisible; it touches no shared
     state.
3. **`OutOfMemoryError` inside the transformer under `sc`/`jmm` (penpot G4)** — genuine, new.
   - Seen in all 12 `sc`/`jmm` logs, none of the `classic` ones (counted).
   - What Lincheck does wrong: the experimental strategy passes every read value to `ensureObjectIsTransformed`,
     which walks the value's object graph (from a Clojure `Var`: the whole runtime) and retransforms the classes it
     meets inside the execution until the heap is exhausted. The affected classes (`clojure.lang.RestFn` here) then
     run uninstrumented.
   - Reproducer: `repos/penpot/tests/ToolGapReadValueTraversalTest.kt` (penpot verifier, same kit). Not re-run here.
   - It feeds tool gap 6.
4. **`sc`: `NullPointerException` in `ExecutionImpl.add` at thread start** — genuine, new.
   - What Lincheck does wrong: `threadMap[event.threadId]!!` (`eventstructure/Execution.kt` 196-200) finds no entry
     for the second test thread when `EventStructureStrategy.onThreadStart` adds its start event
     (`EventStructure.kt` 1364-1373). The thread's task dies, and the invocation is reported as "The execution has
     hung". Both `sc` FAILs of the agent (`GlobalSystemTest`, `DedupPriorityQueueTest`) are this, not evidence. In
     both, the first thread had spent a long time retransforming classes (gap 3) before the second started.
   - Not catalogued: L25's ktor sub-case has the same NPE, but its trigger, a named `Thread` subclass, is absent here.
     The same NPE is in micrometer's and spark's logs of this run (`spark/out/logs/FindingBlockInfoRemovedBlockReadLockTest.sc.log`,
     without any OutOfMemoryError).
   - Reduction attempt, `tests/ToolGapThreadStartNpeTest.kt` (`sc`): with both threads sleeping 6 s under a 2 s
     invocation timeout, the second thread never starts and the run is reported as hung, with the same thread dump
     as metabase's, but **no** NPE (short-nap control PASS). So an invocation timeout before a thread starts is not
     enough. The trigger is not determined; the reproducers remain the agent's `GlobalSystemTest.sc` and
     `DedupPriorityQueueTest.sc` scenarios.
5. **`classic`: real monitors in uninstrumented classes deadlock with the scheduler** — genuine, new; reduced.
   - `tests/ToolGapClassicLockingHangTest.kt` reproduces the agent's hang: `ensure-started ‖ ensure-started`
     FAIL-HANG after 18.8 s. T0 is blocked natively at `system.clj:221` with no Lincheck frame; T1 is parked in
     `Injections.beforeReadField` inside the region (`system.clj:240`).
   - The same lock pattern in Kotlin (`kotlin-reentrant`: a lock created by `ConcurrentHashMap.computeIfAbsent`,
     taken reentrantly) PASSES, and so does `mc/reset! ‖ mc/reset!` (`component-reset`: Clojure `locking` in a
     `ComponentHandle` method).
   - Cause, from `LincheckInstrumentation.ensureClassHierarchyIsTransformed`/`ensureObjectIsTransformed` and
     `ManagedStrategy` (lines 1313, 1372, 1547, 2225 in `lincheck-src`): the lazy strategy transforms a class only
     when the test instance reaches its objects, when it is instantiated, when one of its static members is used, or
     when it is the class of a value read from a static field. A Clojure function reached through `Var.root` (an
     instance field) and called virtually — `system$start_BANG_` through `#'start!` — is never transformed. Its
     `monitorenter` stays a real one. `ComponentHandle` is reached from the test instance (the `handle` field), so it
     is transformed and its monitor is modelled.
   - Reduced without Clojure, `tests/ToolGapLazyMonitorTest.kt`: two identical lockers `synchronized(this) {
     cell.inc() }`. Reachable from the test instance: PASS. Reached through a static holder's instance field: FAIL-HANG,
     with the same dump shape (T0 blocked at `ToolGapHiddenLocker.run`, T1 parked in `ToolGapLazyCell.inc`).
   - Consequences:
     - false hangs wherever such code holds a monitor across a switch point of an instrumented callee;
     - fewer switch points, hence weaker `classic` passes, in all untransformed code (this also bears on logseq's
       classic false negative and on this repo's `classic` PASS of `LogThrottleTest` and `DedupPriorityQueueTest`).
   - Not in the catalogue (L33 is about classes instrumented inside an execution, L20's lazy-instrumentation case
     about replay divergence).
   - None of `GlobalSystemTest`'s four scenarios has a verdict.
6. **`sc`/`jmm` too slow for Clojure code** — **L26** (catalogued); 0-3 scenarios in 120 s, worsened by gap 3 (time
   spent retransforming). No reproducer needed.

## Runs made

8 `hunt-*` calls (budget 10); logs in `out/verify-logs/`.

| Call | Result |
|---|---|
| `hunt-compile` of `FindingCoercionHierarchyDeriveTest.kt`, `ToolGapClassicLockingHangTest.kt`, `ToolGapThreadStartNpeTest.kt` (explicit files; AOT classes kept) | compiled |
| `hunt-run FindingCoercionHierarchyNilTest classic 120` | FAIL, `coercibleFromX(): NullPointerException ‖ defineX()` |
| `hunt-run FindingCoercionHierarchyStaleTest classic 120` | FAIL, `coercibleFromX(): false ‖ defineX()`, post `false` |
| `hunt-run FindingCoercionHierarchyDeriveTest classic 120` (new) | FAIL, `coercibleFromX(): NullPointerException ‖ deriveModel()` |
| `hunt-run ToolGapClassicLockingHangTest classic 420` (new) | FAIL: `afn-apply` FAIL-RESULTS, `kotlin-reentrant` PASS, `component-reset` PASS, `ensure-started` FAIL-HANG |
| `hunt-run ToolGapThreadStartNpeTest sc 240` (new) | PASS (method never fails): `short-nap` PASS, `long-nap` FAIL-HANG, no NPE |
| `hunt-compile` of `ToolGapLazyMonitorTest.kt` | compiled |
| `hunt-run ToolGapLazyMonitorTest classic 240` (new) | FAIL: `reachable` PASS (98 invocations, exhausted), `hidden` FAIL-HANG |

No jcstress or herd: F1 is a plain interleaving. Upstream files were fetched with GET requests into a temporary
directory (deleted); no `upstream/` clone was made.
