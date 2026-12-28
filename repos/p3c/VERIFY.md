# alibaba/p3c — verification of the third run

Verifier's re-check of `RESULT.md` / `findings.json` (p3c-pmd 2.1.1 from Maven Central; IDEA and Eclipse plugins read at
`github:alibaba/p3c@6c59c8c36ecd8722c712d5685b8c3822c1c8b030`, the head of `master`, re-cloned sparsely into `upstream/`
and deleted afterwards). JDK 17.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `MethodTooLongRule` counts another file's comments when one rule object checks two files at once (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | Rule source (lines 57, 61, 71-72, 90-93, 128); classic re-run of the three finding tests (all FAIL, both directions); the hash-code seeding; the plugin's sharing (static rule map, default `ruleCacheEnable = false`, no copy in PMD's `createSingleRuleRuleSet`); IntelliJ 2018.3 sources for concurrent `checkFile` calls (Inspect Code and the highlighting daemon); the Eclipse quick-fix path; Marketplace plugin 2.1.1 bytecode; upstream issues |
| Tool gap: jmm "Check failed" in `EventStructure.inReplayPhase` | genuine, catalogued (L20 suspected); **not** reflection inflation | Two jmm re-runs (with and without `-Dsun.reflect.inflationThreshold=2147483647`): no "Check failed" in either; both end in an L26 false hang report. No reflective call on the analysed path |
| Tool gap: sc/jmm TIMEOUT | genuine, L26 | Both jmm re-runs: "The execution has hung" with the thread inside Lincheck's own bookkeeping |

## F1. The p3c IntelliJ plugin runs one `MethodTooLongRule` object on several files at once: the rule counts another file's comments and gives a false or missed "method too long" warning

**Verdict: REAL-BUG, BUG-SC, severity medium.** The defect is in the IDEA plugin (part of the repository), which shares
one PMD rule object between inspection threads against PMD's documented protocol; `MethodTooLongRule` is where it shows.

### Source (p3c-pmd 2.1.1, `sources/com/alibaba/p3c/pmd/lang/java/rule/other/MethodTooLongRule.java`)

- Line 57: `private SortedMap<Integer, Node> sortedNodeAndComment;` — a plain instance field
  (comment at 54-56: "sortedMap will be reinitialized for each source file").
- Line 61, `visit(ASTCompilationUnit)`: `sortedNodeAndComment = orderedCommentsAndExpressions(cUnit);`, then line 62
  `super.visit` walks the whole file (`AbstractAliRule.visit`, AbstractAliRule.java:44-60, first resolves types if needed).
- Lines 71-72 read the method's begin/end line, line 90 calls `getCommentLineCount`, which iterates the field again
  (line 128); line 92 `endLine - startLine - commentLineCount + 1 > MAX_LINE_COUNT`, line 93 reports.
- No lock anywhere. Two threads applying one object to two files: thread 2's write at line 61 can land between
  thread 1's write at line 61 and its read at line 128. The agent's explanation is correct.

### Evidence (no relaxed memory involved)

Verifier's classic re-runs (`out/verify-logs/`), all `FAIL`, each a concrete interleaving on the unmodified rule:

| Test (method `classic`) | Result | Interleaving in the trace |
|---|---|---|
| `FindingMethodTooLongSharedRuleLightTest` (A ‖ C, seeded keys) | `checkA(): 1 \| checkC(): 0` (12 s) | T1 stores `TreeMap#1` (line 61), reads start line 2 (71), switch; T2 stores `TreeMap#2` (61), reads it (128), returns 0; T1 reads end line 82 (72), reads `TreeMap#2` (128), 0 comment lines, reports (93) |
| `FindingMethodTooLongSharedRuleMinTest` (A ‖ B, seeded keys) | `checkA(): 0 \| checkB(): 0` (14 s) | T2 (B) stores its map and is switched out; T1 (A) stores `TreeMap#2`, finishes; T2 reads `TreeMap#2` at 128, counts A's comment (1), 80 lines, no violation |
| `FindingMethodTooLongSharedRuleTest` (A ‖ B, `"n/a"`: full type resolution every call, no seeded key looked up) | `checkA(): 0 \| checkB(): 0` (25 s) | same as MinTest, with `FixClassTypeResolver` running between line 61 and line 128 |

Sequentially (checked by `P3cFixtures.warmUp` before every run, also with a reused rule object) A=0, B=1, C=0.
Agent's runs, kept: `LightTest.sc` FAIL with the same results (graph: `T0:331` write, `T1:227` write, `T0:404` read
`rf T1:227`, coherence `T0:3 -> T0:331 -> T1:227`); control `FixedMethodTooLongRulePerCallTest.classic` (a new rule
object per call) PASS, 500 invocations. `jmm` is not needed for a classic failure (it timed out or crashed, see tool gaps).

### The hash-code seeding cannot change the outcome

Inside the checkers an identity `hashCode()` is 0 (the trace shows `StringBuilder.append(0)` and the key `"A.java-0"`;
the gap of easyexcel G1 / penpot G3), so `AbstractAliRule.visit` (line 55) would miss the key that a real JVM finds.
`P3cFixtures.warmUp` applies the rule to the *same* AST objects outside the checkers (keys `"A.java-<real hash>"` go
into `TYPE_RESOLVER_MAP`, line 58) and then puts `"A.java-0"`, `"B.java-0"`, `"C.java-0"` by reflection. That gives
the checked code the answer a real JVM gives (the AST is already resolved), and keeps the static map constant across
executions. It cannot create the failure:

1. `MethodTooLongRule`'s verdict reads only line numbers, the first token's image, annotation tokens and the
   comment/expression map (lines 66-96, 105-152), never a resolved type.
2. Type resolution, when it runs, runs inside `super.visit` at line 62, i.e. *between* the racing write (61) and read
   (128): skipping it only shortens the window.
3. The test without any seeded lookup (`FindingMethodTooLongSharedRuleTest`, file name `"n/a"`, type resolution on
   every call; 151 `FixClassTypeResolver` frames in the trace) fails the same way under `classic`.

### Contract

- The rule's definition, MethodTooLongRule.java:41-44: "[Recommended] The total number of lines for a method should
  not be more than 80. Note: The total number of lines, including the method signature, closing brace, codes, blank
  lines, line breaks and any invisible lines, should not be more than 80 (comments are not included)." Reporting an
  80-line method (A.java) or missing an 81-line one (B.java) violates it; a file's verdict depending on another file
  checked at the same time is evidently wrong.
- The protocol the plugin breaks, PMD 6.15.0 `AbstractPMDProcessor.java`:58-60 (`upstream-dl/pmd/`): "the returned
  instances <strong>must not</strong> be used by different threads. Each thread must create its own copy of the
  rules." PMD's runner deep-copies per thread (`PmdRunnable.java`:63, `new RuleSets(ruleSets)` →
  `RuleSet.java`:79-88 `rule.deepCopy()`). So the rule's instance field is legal for PMD; sharing it is the plugin's bug.
- IntelliJ's side, `LocalInspectionTool.java`:129 (branch 183): "Visitor created must be thread-safe since it might be
  called on several elements concurrently"; the default visitor calls `checkFile` (lines 137-141).

### The plugin really calls one rule object from two threads (sources at 6c59c8c)

- One object per rule name: `AliLocalInspectionToolProvider.ruleInfoMap` is a companion (static) `HashMap` filled once
  (AliLocalInspectionToolProvider.kt:70, 140-142) from one `RuleSet` (`java/ali-pmd`, whose `ali-pmd.xml`:15 includes
  `ali-other.xml` with `MethodTooLongRule`, ali-other.xml:83-85). `AliPmdInspection` takes `rule = ruleInfo.rule`
  (AliPmdInspection.kt:53-55) and passes it for every file (line 71). The registered classes are javassist copies of
  `DelegatePmdInspection`, each of which creates an `AliPmdInspection(ruleName)` (DelegatePmdInspection.kt:37-48), so
  even several tool instances (several projects, profile copies) share the one `Rule`.
- No lock with the default settings: `ruleCacheEnable = false` (P3cConfig.kt:36) → `invokeInspection` builds a new
  invoker and runs it (AliPmdInspectionInvoker.kt:123-126) → `AliPmdProcessor(rule)` (line 56) → `processFile` when
  `isOnTheFly || ruleViolations == null` (lines 61-62) → `createSingleRuleRuleSet(rule)` (AliPmdProcessor.kt:65), which
  adds the object itself (PMD RuleSetFactory.java:274-288 → `RuleSetBuilder.addRule`, RuleSet.java:127-143,
  `rules.add(newRule)`) → `ruleSets.apply` (plugin SourceCodeProcessor.kt:220, PMD SourceCodeProcessor.java:184) →
  `rule.apply` (RuleSet.java:499). The plugin's per-file locks (SourceCodeProcessor.kt:96-139, around parse and AST
  cache only) and the cache-mode `synchronized(virtualFile)` (AliPmdInspectionInvoker.kt:130) are per file.
- IntelliJ 2018.3 (`idea_version=2018.3`, since-build 183.4284) runs `checkFile` for different files concurrently:
  - Analyze | Inspect Code: `GlobalInspectionContextImpl.java`:448 (file queue), 464 (`inspectFile` with the one
    `localTools` list built at 428-430, from which every file takes its tool wrappers, lines 820-832), 501
    (`JobLauncherImpl.processQueue`); `JobLauncherImpl.java`:330-331 submits `getJobPoolParallelism()` tasks that each
    drain the queue (a queue already complete at start is processed on one thread, lines 315-318, so small scopes
    stay serial). This path has `isOnTheFly = false` and `ruleViolations == null` (only the plugin's own action fills it).
  - Highlighting while editing: `PassExecutorService.java`:153-164 and 194-195 submit the passes of every visible
    document as separate jobs (`submitToJobThread`, line 352), so two editors side by side inspect two files at once;
    this path is `isOnTheFly = true` and always analyses with the shared object.
- The plugin's own "Alibaba Coding Guidelines Analyze" action escapes for files it prepares itself (fresh rule sets
  per file, PmdGlobalInspectionContextImpl.kt:314, results stored at 326), unless the file changes in between (the VFS
  listener clears them, AliProjectComponent.kt:69). That workaround came with commit b9adb32 (2020-06-21, "fix
  Inconsistency results in different scans"); the inspection path kept the shared rule.
- Eclipse claim checked and correct: one shared `RuleSets` (SmartfoxActivator.kt:44, 52, used at CodeAnalysis.kt:113,
  119); analysis jobs carry `P3cMutex` (CodeAnalysis.kt:90), but the quick-fix job (QuickFixAction.kt:60) re-analyses
  with `CodeAnalysis.processFileToMakers` (line 77) and has no rule; the outer job holds `P3cMutex` only while it calls
  `job.schedule()` (lines 84-91). A later analysis job or a second quick fix can overlap it. A narrower path than IDEA's.

### Newest release

JetBrains Marketplace (GET `plugins.jetbrains.com/api/plugins/10046/updates`): the newest release is
**2.1.1 (2021-07-30)**, since-build 183.4284; there is no GitHub release or tag for it (newest tag `idea-plugin-2.1.0`).
Its zip bundles `p3c-common-2.0.1.jar` and `p3c-pmd-2.1.0.jar`. Checked by reading the class files (constant pool,
no JVM; script `a temporary verification script` of the the study checkout checkout): `MethodTooLongRule.class` and
`AbstractAliRule.class` in p3c-pmd 2.1.0 are byte-identical to the tested 2.1.1; `AliPmdInspection` reads
`AliLocalInspectionToolProvider$Companion.getRuleInfoMap` / `RuleInfo.getRule`; `AliPmdInspectionInvoker$Companion`
calls `P3cConfig.getRuleCacheEnable` and `new AliPmdInspectionInvoker(PsiFile, InspectionManager, Rule)`;
`AliPmdProcessor` calls `RuleSetFactory.createSingleRuleRuleSet(Rule)`; `P3cConfig.<init>` sets `astCacheEnable` to
true and leaves `ruleCacheEnable` at its default false. Same code as `master`.

### Upstream

Not found: issue search for `MethodTooLongRule` (0 results), "thread safe" (0), "总行数" (5, unrelated). Related but
different: #744 (closed, Aug 2020) "The results of each scan are inconsistent, Right-click scanning will miss some
detections" — repeated scans of one file with the plugin's own action, answered "the new version released this week
will fix this" (plugin 2.1.0). Our race needs two files at once in IntelliJ's inspection paths, which 2.1.0/2.1.1 and
`master` still have.

### Severity: medium

The effect is the rule's advisory output: one inspection run shows a false "method too long" warning on a compliant
method, or misses one on an 81-line method. Nothing is stored or changed, no exception, and the next inspection of the
file is right — a query that is wrong for a while. (If the lead counts the rule's verdict as a core operation, the
scale's "wrong result" would make it high.)

### Runs made by the verifier (6 `hunt-*` calls)

1. `bin/hunt-compile repos/p3c` — `P3cSupport.kt` was newer than `out/classes`; 5 files compiled.
2. `FindingMethodTooLongSharedRuleLightTest classic 120` → FAIL, `checkA(): 1 | checkC(): 0`.
3. `FindingMethodTooLongSharedRuleMinTest classic 120` → FAIL, `checkA(): 0 | checkB(): 0`.
4. `FindingMethodTooLongSharedRuleTest classic 120` → FAIL, `checkA(): 0 | checkB(): 0`.
5. `HUNT_JVM_ARGS=-Dsun.reflect.inflationThreshold=2147483647 … FindingMethodTooLongSharedRuleTest jmm 120` → FAIL
   (75 s): "The execution has hung", no "Check failed" (`out/verify-logs/no-inflation/`).
6. `FindingMethodTooLongSharedRuleTest jmm 120` (default inflation, same build) → FAIL (99 s): "The execution has
   hung", no "Check failed" (`out/verify-logs/FindingMethodTooLongSharedRuleTest.jmm.log`).

All with `HUNT_LOG_DIR=repos/p3c/out/verify-logs` (5 and 6 are the tool-gap runs). No jcstress, no herd (plain
interleaving).

## Tool gaps

### G1. jmm "Check failed" in `EventStructure.inReplayPhase` (`FindingMethodTooLongSharedRuleTest`, full type resolution)

Agent's log `out/logs/FindingMethodTooLongSharedRuleTest.jmm.log` (first compile): `IllegalStateException: Check
failed` at `EventStructure.inReplayPhase(EventStructure.kt:1883)` ← `addThreadFinishEvent(EventStructure.kt:1380)`,
then a hang report with the thread inside `HashMap.putAll` (`FixClassTypeResolver.populateImports`). An internal
check of the checker failed, so the failure is Lincheck's, not p3c's: **genuine**.

It is **not** androidutilcode's reflection-inflation gap: nothing on the analysed path calls `Method.invoke` or
`Constructor.newInstance` (constant-pool scan of every class of p3c-pmd 2.1.1, pmd-java and pmd-core 6.15.0: the only
callers are `AbstractRule.deepCopy`, `RuleChain`, renderers, Ant and jaxen classes, none reached by `rule.apply`), and
the operations are called directly by `TestThreadExecution1.run`. The re-run with
`-Dsun.reflect.inflationThreshold=2147483647` and the same re-run without it behave alike: neither reproduces
"Check failed"; both stop with an L26 hang report (G2) after 75 s and 99 s. The "Check failed" itself was seen once
(97 s, older build) and is unexplained; a replay divergence from static state carried between executions (L20, open;
PMD's `PMDASMClassLoader` singleton, JUL, `ClassLoader` lock maps) is the plausible family, not proven. Not reduced:
it did not reproduce, and one run costs two minutes of a slot.

### G2. sc/jmm TIMEOUT and false "execution has hung" on PMD rule runs (L26)

Agent: `FindingMethodTooLongSharedRuleTest.sc`, `FindingMethodTooLongSharedRuleMinTest.sc/.jmm` TIMEOUT at 120 s.
Verifier's two jmm runs end with "The execution has hung" while the tested thread is in Lincheck's own bookkeeping —
`EventStructure.canAppendLockResponse` → `ExtendedExecutionImpl.reset` → `EventIndexing.getLocations` for the monitor
of `Throwable.fillInStackTrace` (a `MissingResourceException` built per violation message lookup,
`I18nResources.getMessageWithExceptionHandled`), and `Injections.afterObjectConstructor` inside `HashMap.putAll` of the
type resolution. The code does not hang (classic finishes in 12-25 s). Slowness of the experimental strategy on
lock- and allocation-heavy code: L26, **genuine**.
