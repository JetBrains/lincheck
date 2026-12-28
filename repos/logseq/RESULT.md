# logseq/logseq — github:logseq/logseq@004026859c (`logseq.common.defkeywords`), with org.clojure:clojure:1.12.4

Third run, upstream sources at the pinned commit `004026859c6889add81b0e6ee72a6344926a4850` (= `master` on 2026-12-12).
14 of the 18 allowed `hunt-*` calls, 1 structure, JDK 17, no jcstress, no herd (no relaxed-memory candidate).
The entry under "Findings" is a *candidate* for the verifier and the lead.

## Scope

Logseq is a ClojureScript application (976 `.cljs` files) that runs on JavaScript: in Electron, in a browser,
and in Capacitor on mobile. Only two kinds of its own code run on a JVM:

1. **The Android shell** (`android/app/src/main/java/com/logseq/app/`, 18 Java/Kotlin files, runs on ART):
   Capacitor plugins and Compose UI glue.
   The survey grep of `GUIDE-RUN3.md` §2 (plus `Handler`, `post(`, `runOnUiThread`, coroutines) finds no class with its
   own cross-thread coordination in use. Every plugin touches its state inside `activity.runOnUiThread` or a
   main-looper `Handler.post`, which hands work to the main thread with a happens-before edge.
   `NavigationCoordinator` is driven only from the main thread: by a `BroadcastReceiver` registered without a Handler
   (`MainActivity.java:111-149`) and by back callbacks.
   `ComposeHost` and `LogseqTheme` only use kotlinx.coroutines flows.
   The one class with threads of its own, `FsWatcher` (a polling watcher thread, a timer thread per deleted file and
   plain fields shared with the plugin thread), is dead code at this commit. `MainActivity.onCreate` does not register
   it (lines 36-43), `capacitor.plugins.json` does not list it, and nothing under `src/` or `deps/` refers to it.
   It would also need the Android runtime (`Uri`, `Os.stat`, the Capacitor bridge), real files and `Thread.sleep`.
2. **Clojure on the JVM** (102 `.clj` files and the `:clj` side of 33 `.cljc` files): e2e test suites
   (`clj-e2e/`, `cli-e2e/`), babashka build tasks (`scripts/`), clj-kondo hooks, dev tooling (`src/dev-cljs/`), and the
   **macro namespaces** that the ClojureScript compiler runs on the JVM while it compiles the app.
   Tests and tooling are out of scope. Among the macros, only `logseq.common.defkeywords` keeps JVM-side state: a
   global registry in a `(volatile! {})` (`deps/common/src/logseq/common/defkeywords.cljc:5`), updated with a
   check-then-act at every expansion (lines 21-26). `frontend.common.thread-api/def-thread-api` and
   `logseq.common.profile/profile-fn!` mutate volatiles only in the ClojureScript they emit. The other `.cljc` files under
   `deps/` require JavaScript modules and say so (";; Disable clj linters since we don't support clj",
   `mldoc.cljc:4`, `entity_plus.cljc:7`); they are not run on the JVM, and their atoms are function-local.

`defkeywords` runs on several threads at once in practice. shadow-cljs 3.4.6 (pinned in `pnpm-lock.yaml:4433`)
gives every build a fixed thread pool with one thread per processor (`shadow/cljs/devtools/server/common.clj:76-83`,
`server/util.clj:94`). It compiles in parallel unless the build sets `:parallel-build false`
(`shadow/build/compiler.clj:1369-1383`), and logseq's `shadow-cljs.edn` does not set it. Each namespace is a task
that starts once its requires are compiled (`compiler.clj:1263-1327`), and macros expand inside those tasks.
The four namespaces that call `defkeywords` (`frontend.common-keywords`, `frontend.worker.undo-redo`,
`frontend.worker.sync.const`, `frontend.worker.sync.log-and-state`) do not require one another, directly or
through other logseq namespaces (a scan of their `ns` forms). Line numbers are from the 3.4.6 jar on Clojars.

So the repository has one structure worth testing: the `defkeywords` registry, kind (c) of `GUIDE-RUN3.md` §2.3
(check-then-act on shared state). It is a compile-time lint, so the stakes are low.

How it is tested: the unmodified `defkeywords.cljc` is under `tests/resources/logseq/common/`. `tests/LogseqAot.kt`
AOT-compiles it into `out/classes` after every compile (penpot's G1: the checkers cannot see classes Clojure compiles
at run time). `tests/LogseqSupport.kt` calls the macro function the way the ClojureScript analyser expands a form:
`(macro &form &env :kw config)`, where `&form` carries reader metadata `{:file …, :line 7, :column 1}`, as shadow-cljs's
`indexing-push-back-reader` attaches it (`compiler.clj:421`). The operation returns `"ok"`, or `"duplicate"` when the
macro throws its `ExceptionInfo`. The registry is global, so every test instance resets it, to `{}` or to a map built
before the run. The sequential specification is the test class itself. Lincheck's LTS verifier rebuilds every state
from a fresh instance (`LTS.kt` `copyAndApply`), so the reset keeps it consistent.
`hunt.defkeywords-fixed` (`tests/resources/hunt/defkeywords_fixed.clj`) is a test-only copy that records with one
`swap-vals!` on an atom and checks the replaced value. Sequentially it behaves exactly like the original, and it is
the control.

## Inventory

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `logseq.common.defkeywords/defkeywords` (registry `*defined-kws`) | registry | global `(volatile! {})` read at line 22, updated with `vswap!` (non-atomic) at lines 24/26; runs on shadow-cljs's parallel compile pool | `DefkeywordsTest`, `FindingDefkeywordsMissedDuplicateTest`, `FindingDefkeywordsLostUpdateTest` |
| `com.logseq.app.FsWatcher` (+ `PollingFsWatcher`) | other (file watcher) | polling `Thread` per `watch()`, a `Thread` per deleted file, plain `mPath`/`mWatcher`/`mThread` shared with the plugin thread, `interrupt` | no: dead code at this commit (never registered or called); Android runtime, real files, `Thread.sleep` |
| `com.logseq.app.NavigationCoordinator` | state machine | plain `mutableMapOf` of stacks + `ArrayDeque`, no synchronisation | no: main-thread confined |
| `com.logseq.app.WebViewSnapshotManager` | registry | Kotlin `object`, plain maps of `WeakReference`s, main-looper `Handler` | no: main-thread confined; Android views |
| `com.logseq.app.WebViewKeyboardRecovery` | listeners | Kotlin `object`, `WeakHashMap` of layout listeners | no: main-thread confined; Android views |
| `com.logseq.app.NativeBottomSheetPlugin` | state machine | plain fields touched only in `runOnUiThread` / `mainHandler.post` | no: main-thread confined; Android UI |
| `LiquidTabsPlugin`, `NativeTopBarPlugin`, `NativeEditorToolbarPlugin`, `NativeSelectionActionBarPlugin` (`com.logseq.app`) | other (UI plugins) | state touched only in `runOnUiThread` | no: main-thread confined; Android UI |
| `com.logseq.app.ComposeHost` | event bus | `MutableSharedFlow(extraBufferCapacity = 64)` + `tryEmit` | no: library primitive only |
| `com.logseq.app.LogseqTheme` | other | `MutableStateFlow` of immutable colours | no: library primitive only |
| `frontend.common.thread-api/def-thread-api`, `logseq.common.profile/profile-fn!` | registry, counter | `vswap!` emitted into the generated ClojureScript | no: state lives in the JavaScript runtime |

## Results

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| DefkeywordsTest | `logseq.common.defkeywords/defkeywords` | `define(file 1..2, kw 1..2)`, empty registry, random 8 × 1000 (2 threads × 2, 1 before, 1 after) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingDefkeywordsMissedDuplicateTest | same | registry `{:hunt/kw3}`; `defineKw1InUndoRedo ‖ defineKw1InSyncConst` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingDefkeywordsLostUpdateTest | same | registry `{:hunt/kw3}`; `defineKw1InUndoRedo ‖ defineKw2InSyncConst`, then `defineKw1InCommonKeywords` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| ToolGapClassicEmptyRegistryTest | same | empty registry; `defineInUndoRedo ‖ defineInSyncConst` | PASS (false negative, 142 invocations, exhausted) | FAIL | FAIL | TOOL-GAP (G2) |
| FixedDefkeywordsTest | `hunt.defkeywords-fixed/defkeywords` (test-only fix, control) | `define(file 1..3, kw 1..2)`, random 8 × 1000 + the 3 scenarios above | not run | not run | PASS (11 scenarios, 385 invocations, all exhausted, fewest 4) | NO-FINDING (control) |

Times: DefkeywordsTest jmm 26.4 s, sc 20.7 s, classic 16.5 s (default heap). The other runs used `HUNT_XMX=1200m`:
MissedDuplicate 37.2 / 35.7 / 19.4 s, LostUpdate 35.5 / 38.7 / 21.2 s, ToolGap 35.0 / 28.8 / 17.7 s, Fixed jmm 113.5 s.
`LogseqAot.aot` PASS (run after each of the three compiles).

## Findings

### F1. `defkeywords`' duplicate-keyword check is a non-atomic check-then-act on a global volatile — BUG-SC (low severity)

- Tests: `tests/FindingDefkeywordsMissedDuplicateTest.kt`, `tests/FindingDefkeywordsLostUpdateTest.kt` (and
  `tests/DefkeywordsTest.kt`). Logs: `out/logs/FindingDefkeywords*.{classic,sc,jmm}.log`, `out/logs/DefkeywordsTest.*.log`.
- Scenario and observed results (identical under all three checkers):

  ```
  FindingDefkeywordsMissedDuplicateTest (registry {:hunt/kw3 → frontend/common_keywords.cljs})
  | defineKw1InUndoRedo(): ok | defineKw1InSyncConst(): ok |

  FindingDefkeywordsLostUpdateTest (same registry)
  | defineKw1InUndoRedo(): ok       | defineKw2InSyncConst(): ok |
  | defineKw1InCommonKeywords(): ok |                            |
  ```

  Sequentially, the second of two definitions of `:hunt/kw1` in different files returns `duplicate`. In the second test
  the last call must return `duplicate`, because `undo_redo.cljs` defined `:hunt/kw1` first.
  `DefkeywordsTest` shows a third form of the race. After `define(1, 1)`, `define(1, 1) ‖ define(2, 1)` gives
  `ok ‖ duplicate`, and then `define(2, 1)` gives `duplicate`: the re-pointing of line 24 is lost.
- Explanation (`deps/common/src/logseq/common/defkeywords.cljc`):

  ```clojure
  5  (def ^:private *defined-kws (volatile! {}))
  ...
  21     (doseq [kw kws]
  22       (when-let [info (get @*defined-kws kw)]
  23         (when (not= (:file current-meta) (:file info))
  24           (vswap! *defined-kws assoc kw current-meta)
  25           (throw (ex-info "keyword already defined somewhere else" {:kw kw :info info}))))
  26       (vswap! *defined-kws assoc kw current-meta))
  ```

  The check (line 22) and the record (line 26) are separate accesses of the registry. `vswap!` is itself a `.deref`
  followed by a `.reset` (`clojure/core.clj:2556-2563`), both on the `volatile` field `val` of `clojure.lang.Volatile`
  (`Volatile.java:15, 21-27`). All accesses are volatile, so this is a plain interleaving bug: `sc` and `jmm` cannot
  differ, and they don't.
  jmm graph of the missed duplicate: both threads read the initial map at line 22 (`T0:48`, `T1:46`, both `rf` the
  initial `PersistentArrayMap#22`). Thread 1 writes `{kw3, kw1→undo_redo}` (`T0:92`). Thread 2's `vswap!` reads that map
  (`T1:56`) and overwrites the entry with `kw1→sync/const` (`T1:95`); neither throws.
  jmm graph of the lost update: both threads read `#22` in their `vswap!` (`T0:58`, `T1:56`), and coherence order
  `T-1:0 → T0:92 → T1:90` drops thread 1's `:hunt/kw1`. The post call then reads thread 2's map (`T0:173`, `rf T1:90`)
  and returns `ok`.
  classic: thread 2 checks and enters its `vswap!`. Thread 1 runs its whole expansion. Thread 2 then writes its stale
  map back, so both calls return `ok` and thread 1's entry is gone.
- Contract: no documentation beyond the docstrings. The macro's own check is the contract: a keyword that is already
  recorded for another file makes the expansion throw "keyword already defined somewhere else" (lines 22-25), which
  fails the build. Its use is evidently concurrent: shadow-cljs's default parallel compilation runs the expansions
  (Scope). `vswap!`'s docstring: "Non-atomically swaps the value of the volatile" (`clojure/core.clj:2557`).
- Impact: a missed compile-time error, or a lost record that hides a later duplicate. There is no runtime effect, and
  no wrong output as long as the code has no real duplicate.
  The check is incomplete already for another reason: shadow-cljs restores unchanged namespaces from its cache without
  expanding their macros (`compiler.clj:929`, used at lines 1116-1119 before any compilation),
  so only the namespaces expanded in the current compiler process are checked against each other.
- Hardware: not applicable (no relaxed memory). jcstress and herd not run.
- Control: the fixed copy passes `jmm` on the same scenarios (`FixedDefkeywordsTest`). So the harness can meet the
  expectations, and the global registry with its per-instance reset does not cause false failures.
- Upstream: not found. A GitHub issue search for `defkeywords` gave 8 unrelated PRs; `"already defined somewhere"`
  gave none (2026-12-12). The file was last changed by `92ed692151` (2025-08-26).
- Confidence: medium. The race is certain and real under shadow-cljs's default parallel build. What it misses is
  only a lint, and no document says the check must be exact. Measuring how often a real logseq build compiles two of
  the four namespaces at the same moment would settle the practical weight.

## Tool gaps and limitations met

- **G1. Clojure-compiled macro classes run uninstrumented under `sc`/`jmm`.** `logseq/common/defkeywords$defkeywords`
  (and `hunt/defkeywords_fixed$defkeywords`) fail the transformer's control-flow analysis:
  `IllegalArgumentException: Jump edge must be produced by the last opcode of the source block: source=B39, target=B1,
  last=606, jumpIdx=601` (every `sc`/`jmm` log). This is penpot's G2 (dead code after a `goto` in Clojure bytecode),
  and the same message is in metabase's logs. It does not affect the verdicts here: every shared access happens inside
  `clojure.lang.Volatile` / `clojure.lang.Atom` / `clojure.lang.Var`, which are instrumented (the graphs show the
  `Volatile#21.val` reads and writes at `Volatile.java:22/26`), and `classic` reproduces F1. No stripping workaround was
  applied (budget).
- **G2. Classic false negative on the F1 scenario with an empty registry** (`tests/ToolGapClassicEmptyRegistryTest.kt`).
  `classic` passes (142 invocations, "exploration exhausted") while `sc` and `jmm` fail with the missed duplicate.
  The classic logs contain no access of `clojure.lang.Volatile` and no event of the macro's own class. The only switch
  points inside the macro are reads of objects created before the run: in `DefkeywordsTest.classic.log` the switch is
  at a read of the form's metadata map (`Array<Object>#4[0]` in `PersistentArrayMap.indexOf`). Maps created during the
  run and published only through the untracked volatile write give no switch point. Evidence: the same scenario with
  the unrelated keyword added by an init-part operation again passed `classic` with 142 invocations
  (`out/logs/superseded/FindingDefkeywordsMissedDuplicateTest-initpart.*.log`; its `sc`/`jmm` failed). With a registry
  map built before the run, `classic` fails (the finding tests). Cause not traced in Lincheck. Possibly the classic mode
  never transforms the macro class or `Volatile` (no "Unable to transform" warning is printed for them, unlike
  `sc`/`jmm`), and its local-object analysis then treats the published maps as thread-local.
- **G3.** `clojure.lang.AFn` and `clojure.lang.RestFn` cannot be instrumented (`MethodTooLargeException`; penpot G5).
  At the default `-Xmx900m`, RestFn's transformation first ran out of heap (`DefkeywordsTest.{sc,jmm}.log`,
  `[ERROR] Java heap space` in the jmm log; penpot G4). The run still completed. The later runs used `HUNT_XMX=1200m`.
- Penpot's G1 (classes compiled at run time are invisible to the checkers) was avoided with `tests/LogseqAot.kt`.
  Penpot's G3 (protocol-cache hang) did not occur: the macro makes no protocol calls.

## Notes

- **Re-running the tests needs the AOT step after every full `hunt-compile`** (which empties `out/classes`):
  `bin/hunt-compile repos/logseq && bin/hunt-run repos/logseq LogseqAot aot 300`. `LogseqAot` also removes the source
  copies from `out/classes`, so that `require` loads the AOT classes. `LogseqSupport` stops with
  "is not AOT-compiled: run LogseqAot.aot" otherwise. `scripts/run_classic.py` does not know about this step.
- `FindingDefkeywordsMissedDuplicateTest` went through three versions. The first used an empty registry, and its logs
  were overwritten by the second; that version is now `ToolGapClassicEmptyRegistryTest`. The second added the
  unrelated keyword in an init part (logs kept in `out/logs/superseded/`). The third, final version starts from a
  registry built before the run (G2).
- `DefkeywordsTest`'s random scenarios use an empty registry; its failing scenario was the first random one, minimized
  by Lincheck.
- No library code was modified. The only test-only code is `hunt.defkeywords-fixed`; there are no stubs.
- `upstream/` (sparse clone) and `upstream-dl/` (shadow-cljs master `compiler.clj` and the 3.4.6 jar, read for the
  line numbers above) were deleted at the end.
