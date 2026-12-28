# logseq/logseq — verification (third run)

Verifier's re-check of the testing agent's `RESULT.md` / `findings.json`.
Code under test: `deps/common/src/logseq/common/defkeywords.cljc` at `004026859c6889add81b0e6ee72a6344926a4850`.
`tests/resources/logseq/common/defkeywords.cljc` is identical to that file (`diff` against the raw GitHub file),
with Clojure 1.12.4. JDK 17.
Runs: 8 `hunt-*` calls (budget 10), no jcstress, no herd (no relaxed-memory candidate).
The re-run logs are in `out/verify-logs/`; the agent's logs in `out/logs/` are untouched.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `defkeywords`' duplicate-keyword check is a non-atomic check-then-act on a global volatile (BUG-SC) | `REAL-BUG` (BUG-SC, low) | Macro source (`defkeywords.cljc:5, 21-26`), `vswap!` (`core.clj:2556-2563`), `Volatile.java:15, 21-27`. shadow-cljs **3.4.4** sources (the version `deps.edn` pins; the agent read 3.4.6): parallel compile is the default, and macro expansion takes no lock. **Nine** namespaces call the macro, not four. Classic re-runs of both finding tests: FAIL. New test with real threads, no Lincheck: FAIL in 37,404 of 50,000 rounds (missed duplicate) and 16,410 of 50,000 (lost keyword). Upstream: not found. Explanation corrected. Story checked, unchanged. |
| G2 (tool gap). Classic false negative on the F1 scenario with an empty registry | genuine, **new** Lincheck defect | Agent's test re-run: classic PASS, 142 invocations, exhausted. Cause found in Lincheck's lazy instrumentation. Reduced to a 10-line counter without Clojure (`tests/ToolGapClassicUninstrumentedFieldTest.kt`): classic PASS after 6 invocations, `sc` FAIL `1 ‖ 1`, control (same counter in a static field) classic FAIL `1 ‖ 1`. |
| G1, G3, G4 (tool gaps) | sightings of penpot's G2, G5, G1 | Read in the logs (G1, G3); G4 not met here. No effect on F1. |

## F1. Two compiler threads can both pass `defkeywords`' duplicate-keyword check, and one can erase the other's keyword

**Source.**
The registry is `(def ^:private *defined-kws (volatile! {}))` (`defkeywords.cljc:5`).
For each keyword, the macro checks with `(get @*defined-kws kw)` (line 22). If the keyword is recorded for another
`:file`, it re-points the entry with `vswap!` (line 24) and throws `"keyword already defined somewhere else"` (line 25).
Otherwise it records the keyword with `(vswap! *defined-kws assoc kw current-meta)` (line 26).
`vswap!` is a macro: `(.reset v (f (.deref v) args))` (`clojure/core.clj:2556-2563`, docstring "Non-atomically swaps
the value of the volatile"). Both calls access the `volatile Object val` of `clojure.lang.Volatile`
(`Volatile.java:15`, `deref` 21-23, `reset` 25-27).
So the check, the read and the write are three separate volatile accesses. The race is a plain interleaving, and
`sc`/`jmm` cannot differ from each other.
The agent's explanation matches the source.
The `jmm` graph events it cites are in `out/logs/FindingDefkeywordsMissedDuplicateTest.jmm.log`, lines 384-909.
Both checks read the initial map `#22` (`T0:48`, `T1:46`). Thread 1 writes `#27` (`T0:92`). Thread 2's `vswap!` reads
`#27` (`T1:56`) and writes `#51` (`T1:95`). Coherence order: `T-1:0 -> T0:92 -> T1:95`.

**Is the macro really expanded on several threads at once?** Yes. I fetched the shadow-cljs jar logseq actually uses.
`shadow-cljs.edn` has `:deps true` and every `cljs:*` script runs `clojure -M:cljs …` (`package.json:86-117`), so the
compiler is the `thheller/shadow-cljs {:mvn/version "3.4.4"}` of `deps.edn:35`. The `"shadow-cljs": "^3.4.6"` of
`package.json:42` is only the npm launcher. In 3.4.4 (Clojars jar):
- `shadow/cljs/devtools/server/common.clj:76-83`: `:build-executor` is `Executors/newFixedThreadPool`, with
  `:compile-threads` or `availableProcessors` threads.
- `shadow/cljs/devtools/server/util.clj:94`: every `new-build` gets that executor. `api/compile*` and `api/release*`
  call `new-build` (`api.clj:295`, `:328`).
- `shadow/build/compiler.clj:1369-1383`: `compile-cljs-sources` uses `par-compile-cljs-sources` when there is an
  executor and `:parallel-build` is not `false`. Logseq's `shadow-cljs.edn` never sets `:parallel-build`.
- `compiler.clj:1263-1346`: one task per namespace, submitted to the pool (`(.submit executor (bound-fn [] (par-compile-one …)))`,
  lines 1321-1325).
  `par-compile-one` (1200-1256) waits until the namespace's requires are compiled, then runs `maybe-compile-cljs`,
  which analyses every form (`analyze`, 333-395, `ana/analyze*` at line 393). The ClojureScript analyser expands
  macros there.
- The only lock is `require-lock` in `shadow/build/macros.clj:96`, around *loading* macro namespaces. `compiler.clj`
  has no `locking`, and expansion runs unlocked.
- Nine namespaces call `defkeywords` at this commit. A GitHub code search plus raw files at the commit found
  `frontend.common-keywords`, `frontend.worker.undo-redo`, `frontend.worker.sync.const`,
  `frontend.worker.sync.log-and-state`, `logseq.db.frontend.property`, `.class`, `.kv-entity`, `logseq.outliner.op`
  and `logseq.outliner.input`. (The agent counted the four under `src/main`.)
  `frontend.common-keywords` and `logseq.db.frontend.kv-entity` require nothing but `logseq.common.defkeywords`. So in
  a build that contains both, both become ready to compile in the same polling step (`Thread/sleep 5`, line 1230).
- The registry is one JVM-wide `def`. The macro namespace is required once per JVM (`active-macros-ref`,
  `macros.clj:96-99`). So all builds of one process share it, sequential CLI builds (`cli_actual.clj:37-48`) as well
  as concurrent `watch` workers.

**Contract.** No documentation states the check.
`AGENTS.md:20`, `prompts/review.md:26` and `.agents/skills/logseq-review-workflow/rules/modules/db-model.md:8` only say
to define keywords through the macro. The clj-kondo hook (`.clj-kondo/hooks/defkeywords.clj`) checks the argument
shape, not duplicates.
The contract is evident from the code: `defkeywords.cljc:22-25` throws
`(ex-info "keyword already defined somewhere else" {:kw kw :info info})` when a keyword is already recorded for another
file. The check was added on purpose with the registry in `8470da1786` ("enhance: defkeywords all
built-in-properties", 2025-01-08). Shadow-cljs's default build runs the macro concurrently, as shown above.
`vswap!`'s docstring says it is non-atomic (`core.clj:2557`).
Other run-3 verifiers accepted contracts that are evident from the code (dbeaver, jadx, magisk).

**Evidence without Lincheck's memory model.**
- `classic` re-runs: `FindingDefkeywordsMissedDuplicateTest.classic` FAIL, `defineKw1InUndoRedo(): ok ‖
  defineKw1InSyncConst(): ok` (`out/verify-logs/FindingDefkeywordsMissedDuplicateTest.classic.log`).
  `FindingDefkeywordsLostUpdateTest.classic` FAIL, `ok ‖ ok`, then the post `defineKw1InCommonKeywords(): ok`
  (`out/verify-logs/FindingDefkeywordsLostUpdateTest.classic.log`).
  The interleaving: thread 2 checks (`valAt` → `null`) and starts `assoc` on the old map. Thread 1 runs its whole
  expansion. Thread 2 then writes its map built from the old one.
- Real threads, no Lincheck (`tests/VerifyDefkeywordsRealThreadsTest.kt`, new). Two threads spin on a shared round
  number and then call the same AOT-compiled upstream macro function. 50,000 rounds per phase, from `{:hunt/kw3}`
  (`out/verify-logs/VerifyDefkeywordsRealThreadsTest.stress.log`):
  - kw1 from two files: `ok ‖ duplicate` 5,926, `duplicate ‖ ok` 6,670, **`ok ‖ ok` 37,404**;
  - kw1 ‖ kw2: registry `kw1,kw2,kw3` 33,590, **`kw2,kw3` 7,495, `kw1,kw3` 8,915**.
  The rounds start the two threads together, so the rates say that the race window is real. They do not say how
  often it happens in a real build.
- The control `FixedDefkeywordsTest` (agent's, `swap-vals!` on an atom) passes `jmm` on the same scenarios
  (`out/logs/FixedDefkeywordsTest.jmm.log`), so the harness (global registry, reset per test instance) does not
  cause the failures.

**Checker artefacts.** None. All shared accesses are volatile, and the failures reproduce under `classic` and with
real threads.
The registry is static state, but every test instance resets it, and the fixed copy passes with the same harness.
G1 (the macro class runs uninstrumented under `sc`/`jmm`) does not matter, because the racing accesses are inside
`clojure.lang.Volatile`.

**Does a missed duplicate matter?** Little. Severity **low**: diagnostics only.
- The macro's output `(vector ~@keyvals)` does not depend on the registry. The generated JavaScript is the same
  whether the check fires or not. Only the build error is lost.
- The check is already partial by design. Namespaces restored from shadow-cljs's cache are not expanded
  (`compiler.clj:1100-1122`, `load-cached-cljs-resource` at 929). Duplicates inside one file pass (`not=` on
  `:file`, line 23).
- Most of logseq's build scripts compile several builds in one JVM (`cljs:release` = `app db-worker db-worker-node
  publishing electron`, `cljs:test` = `db-worker-node test`, the `watch` scripts). The registry survives between those
  builds. So a duplicate missed in one build is caught by the next build that expands both files again: the first of
  the two to expand finds the other file's entry. This holds unless that build serves them from its cache, or no
  later build contains both files.
- Who loses: a developer who defines a keyword in a second file. Their build passes (nondeterministically) when it
  should stop. A lost entry can also hide a later duplicate of that keyword (the lost-update test).

**Upstream.** Not known. GitHub issue and PR searches for `defkeywords`, `"already defined somewhere else"` and
`defined-kws` returned no issue and no related PR (2026-12-12). The file was last changed by `92ed692151`
(2025-08-26). The history (`7b9ae93982`, `8470da1786`, `1c5761e279`, `92ed692151`) never touched the check's
atomicity. A fix would be one `swap-vals!` on an atom (the agent's `hunt.defkeywords-fixed`), or a `locking` around
lines 21-26.

**Corrections made.** `explanations/F1.md`: shadow-cljs 3.4.4 (`deps.edn:35`, `:deps true`) instead of 3.4.6
(`pnpm-lock`). Nine calling namespaces, with a concrete independent pair, instead of "three worker namespaces". The
lock-free expansion (`macros.clj:96`). The real-thread counts. The fact that the output does not depend on the
registry. All shadow-cljs line numbers were re-read in 3.4.4 and are unchanged from the agent's 3.4.6 numbers.
`stories/F1.json`: checked against the `jmm` graph; values and lines are correct; `--check-story` reports 0 problems.

## G2. Classic checker false negative: an object graph reached through a static field is instrumented one level deep

**Agent's claim.** On the F1 scenario with an empty registry, `classic` passes after 142 invocations while `sc`/`jmm`
fail. The agent did not trace the cause.
**Re-run.** `ToolGapClassicEmptyRegistryTest.classic` PASS, `1 scenario, 142 invocations … exploration exhausted`
(`out/verify-logs/ToolGapClassicEmptyRegistryTest.classic.log`).

**Cause, from Lincheck's sources** (`./lincheck-src`; the stack traces in the logs carry the same line
numbers, e.g. `ManagedStrategy.kt:1372`, `EventStructureStrategy.kt:974`):
- Outside trace recording and live debugging, the agent instruments lazily (`LincheckInstrumentation.kt:425-436`). A
  class that was never requested is not transformed (`LincheckClassFileTransformer.kt:121-127`).
- The classic strategy requests a class on a static field access (`ManagedStrategy.kt:1312-1314`), a static method
  call (`:2224-2226`) or an allocation (`:1543-1547`). For a value read from a **static** field it requests only that
  value's class hierarchy (`:1371-1372`). Values read from instance fields, and receivers of instance calls, trigger
  nothing.
- The test instance's object graph is transformed at creation (`ExecutionScenarioRunner.kt:206`). That traversal
  skips static fields "since Lincheck analysis transforms them itself lazily upon reads from static fields"
  (`LincheckInstrumentation.kt:781-783`). But the static read transforms one class, not the graph.
- The experimental checker instead calls `ensureObjectIsTransformed` on the value of every read
  (`EventStructureStrategy.kt:972-976`). That is why `sc`/`jmm` see what `classic` misses.

In logseq: `Logseq.ORIGINAL` is a static field, so `DefkeywordsImpl` is instrumented. Its instance fields `macro`
(the macro function, class `logseq.common.defkeywords$defkeywords`) and `registry` (`clojure.lang.Volatile`) are not.
The classic traces show no event of the macro class and no `Volatile.deref`/`reset`, only calls into the instrumented
`PersistentArrayMap` (`out/logs/FindingDefkeywordsMissedDuplicateTest.classic.log`).
This has two effects. The registry reads and writes are not switch points. And the maps the macro creates and
publishes through the uninstrumented `Volatile.reset` never get `registerObjectLink`, so `LocalObjectManager` keeps them
"local" (`ModelCheckingStrategy.kt:463-541`), and their reads are not switch points either.
With an empty registry no read between the check and the write is a switch point. The agent's finding tests start
from a map built before the run. Its entry array is an external, non-local object, which gives `classic` its switch
point inside `assoc`.

**Reduced reproducer** (`tests/ToolGapClassicUninstrumentedFieldTest.kt`, no Clojure). A plain counter
(`val v = value; value = v + 1`) is created before the run. It is reached as `ToolGapGlobals.HOLDER.counter`: a static
field, then an instance field. Two threads each call `inc()` once.
- `ToolGapClassicUninstrumentedFieldTest.classic`: **PASS**, `6 invocations … exploration exhausted`, no
  `ToolGapPlainCounter` event in the log.
- `ToolGapClassicUninstrumentedFieldTest.sc`: FAIL, `inc(): 1 ‖ inc(): 1`. The trace shows `value ➜ 0` in both threads.
- `ToolGapClassicUninstrumentedFieldControlTest.classic` (same counter, read directly from the static field
  `ToolGapGlobals.COUNTER`): FAIL, `inc(): 1 ‖ inc(): 1`, with a switch between `value ➜ 0` and `value = 1`.

**Verdict.** A genuine Lincheck defect: a false negative of the classic checker for object graphs that exist before
the run and are reached through static fields (singletons, registries, caches held by Kotlin `object`s or Clojure
vars). It is not in `data/lincheck-issues.json`. It is not L24 (atomics' update functions, loop bound). It shares only
the lazy-instrumentation mechanism with L33 (whose effect is a hang). **New.**
A fix would traverse the object graph of a value read from a static field (as `ensureObjectIsTransformed` does for
the test instance), or request the receiver's class on instance calls.

## G1, G3, G4 (sightings, no new reproducer)

- **G1**: `Unable to transform logseq/common/defkeywords$defkeywords` with `IllegalArgumentException: Jump edge must be
  produced by the last opcode of the source block` under `sc`/`jmm` (`out/logs/ToolGapClassicEmptyRegistryTest.sc.log:11-20`).
  This is penpot's G2 (Clojure's dead-code filler after `goto`), reproducer `repos/penpot/tests/ToolGapDeadCodeTest.kt`.
  It is genuine, not catalogued, and has no effect on F1.
- **G3**: `clojure/lang/AFn` (`MethodTooLargeException` in `applyToHelper`) and `clojure/lang/RestFn` cannot be
  instrumented (same log, lines 41 and 66; `AFn` also in every classic log). This is penpot's G5 and the clojure run's
  gap. It is genuine, not catalogued, and has no effect on F1.
- **G4**: classes Clojure compiles at run time are invisible to the checkers (penpot's G1,
  `repos/penpot/tests/ToolGapChildLoaderStaticReadTest.kt`). Not met here: `tests/LogseqAot.kt` AOT-compiles the
  namespaces before any run. Not re-checked.

## Runs made by the verifier

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/logseq tests/ToolGapClassicUninstrumentedFieldTest.kt tests/VerifyDefkeywordsRealThreadsTest.kt` | compiled 2 files (a partial compile keeps the agent's AOT classes; the two Clojure sources it re-copies into `out/classes` were deleted again, as `LogseqAot` does, and `LogseqSupport`'s class-loader check passed in every run) |
| 2 | `hunt-run FindingDefkeywordsMissedDuplicateTest classic 120` (`HUNT_XMX=1200m`) | FAIL, 14.7 s |
| 3 | `hunt-run FindingDefkeywordsLostUpdateTest classic 120` (`HUNT_XMX=1200m`) | FAIL, 13.6 s |
| 4 | `hunt-run VerifyDefkeywordsRealThreadsTest stress 120` | FAIL (expected): 37,404 / 50,000 missed, 16,410 / 50,000 lost; 14.6 s |
| 5 | `hunt-run ToolGapClassicUninstrumentedFieldTest classic 120` | PASS, 6 invocations (false negative) |
| 6 | `hunt-run ToolGapClassicUninstrumentedFieldControlTest classic 120` | FAIL `1 ‖ 1` (control) |
| 7 | `hunt-run ToolGapClassicUninstrumentedFieldTest sc 120` | FAIL `1 ‖ 1` |
| 8 | `hunt-run ToolGapClassicEmptyRegistryTest classic 120` (`HUNT_XMX=1200m`) | PASS, 142 invocations (agent's G2 reproduced) |

All with `HUNT_LOG_DIR=repos/logseq/out/verify-logs`.
After a *full* `hunt-compile`, `bin/hunt-run repos/logseq LogseqAot aot 300` must run first (agent's note). After a
partial compile, it is enough to delete `out/classes/logseq/common/defkeywords.cljc` and
`out/classes/hunt/defkeywords_fixed.clj`.
The shadow-cljs 3.4.4 jar and logseq's config files were read from `upstream-dl/` (GET from Clojars and
raw.githubusercontent.com) and deleted afterwards.
