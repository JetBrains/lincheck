# alibaba/p3c — com.alibaba.p3c:p3c-pmd:2.1.1 (with github:alibaba/p3c@6c59c8c read for the plugins)

p3c is Alibaba's Java coding guidelines: a set of PMD rules (`p3c-pmd`, published on Maven Central) and two IDE plugins
that run them (`idea-plugin`, `eclipse-plugin`, not published as libraries). Tested: the newest release of p3c-pmd,
2.1.1 (2020-08-23), the version of `p3c-pmd/pom.xml` at the pinned commit `6c59c8c36ecd8722c712d5685b8c3822c1c8b030`
(head of `master` on 2026-12-12, `git rev-parse HEAD` of the sparse clone). Its sources jar equals
`p3c-pmd/src/main/java` at that commit for every class the tests reach (only `ClassMustHaveAuthorRule` differs).
The plugins' sources at the commit were read, not compiled: they need the IntelliJ or Eclipse platform.
JDK 17. No stubs, no `hunt-javac`.

Budget: 9 `hunt-*` calls of 18: 1 fetch, 3 compiles, 2 `hunt-run-class`, 3 `hunt-run`. No jcstress run, no herd
(the finding is a plain interleaving).

## Scope

**Survey.** The grep of `GUIDE-RUN3.md` §2 over the 166 production files (p3c-pmd 75, idea-plugin/p3c-common 59,
eclipse-plugin 32; `upstream-files.txt`) matched 19 files. Most matches are rules that *detect* concurrency misuse
in the analysed code (`CountDownShouldInFinallyRule`, `ThreadLocalShouldRemoveRule`, `ThreadPoolCreationRule`, and
"Condition" in `AvoidComplexConditionRule`). The real building blocks are few: a `ReentrantReadWriteLock` +
`ConcurrentHashMap` registry and Guava caches in the IDEA plugin, two static `ConcurrentHashMap` caches in p3c-pmd,
a scheduling rule, a `synchronized`/`wait`/`notifyAll` hand-off and a synchronized cache in the Eclipse plugin.
p3c has no lock-free code, no relaxed accesses (`lazySet`, `VarHandle`, `Unsafe`) and no queue or pool of its own.

A second search looked for mutable state that threads share without a lock: non-final fields of the 75 p3c-pmd
classes (a script over the class bodies) and static mutable fields. It found one rule with per-file state in an
instance field, **`MethodTooLongRule.sortedNodeAndComment`**, besides the static caches listed below.
PMD lets a rule keep such state because every PMD thread gets its own copy of each rule. The IDEA plugin, however,
uses one rule object for every file and every thread (F1). This is the one structure tested: category (c) of
`GUIDE-RUN3.md` §2, shared state with a check-then-use window, whose concurrent use is evident from the plugin and
whose thread-safety rules are documented by PMD and IntelliJ.

**Tested at the class level** (`GUIDE-RUN3.md` §2.4): the unmodified rule object from the Maven jar, applied to two
small parsed Java files from two threads, the way PMD's `RuleSet.apply` calls it (`rule.apply(acuList, ctx)`,
RuleSet.java:499). `tests/P3cSupport.kt` parses the files in a static initializer, outside the checkers, as PMD's
`SourceCodeProcessor.processSource` prepares them (parse, qualified names, symbol table), and checks the sequential
results before every run:

- `A.java`: method `a()` on lines 2-82 (81 lines), line 3 a comment: 80 counted lines, **0** violations;
- `B.java`: the same without the comment: 81 counted lines, **1** violation;
- `C.java`: a two-line method: **0** violations.

Each thread checks its own file, so in the custom scenarios the threads share only the rule object.
`AbstractAliRule.visit` (AbstractAliRule.java:44-60) first runs a p3c type resolution, unless its static
`TYPE_RESOLVER_MAP` already holds the key `fileName + "-" + node.hashCode()`. Inside the checkers that hash code is 0
(`Injections.hashCodeDeterministic`). The tests run both ways: with the file name `"n/a"` (resolution on every call,
p3c's unit-test path, `FindingMethodTooLongSharedRuleTest`), and with real file names after seeding the keys
`"A.java-0"` etc. by reflection outside the checkers (the state of an AST that is already resolved, as the plugin's
AST cache reuses it; the other tests). The seeding is test setup only; it also keeps the static map from changing
during the checkers' executions.

Left out (details in the inventory): everything in the plugins that needs the IntelliJ or Eclipse runtime (the AST
and invoker caches, the file-context registry, the batch work queue, the Eclipse jobs), and the static caches of
p3c-pmd (static state that survives between executions; their races only repeat idempotent work).

## Inventory

| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.alibaba.p3c.pmd.lang.java.rule.other.MethodTooLongRule` | other (PMD rule with per-file state) | plain instance field `sortedNodeAndComment` written per file (MethodTooLongRule.java:61), read per method (line 128); no lock; one object shared by the IDEA plugin's threads | `tests/FindingMethodTooLongSharedRuleLightTest.kt`, `tests/FindingMethodTooLongSharedRuleMinTest.kt`, `tests/FindingMethodTooLongSharedRuleTest.kt`, `tests/FixedMethodTooLongRulePerCallTest.kt` |
| `com.alibaba.p3c.idea.inspection.AliPmdInspection` / `AliLocalInspectionToolProvider.ruleInfoMap` | registry | static `HashMap` filled once in the companion initializer (AliLocalInspectionToolProvider.kt:70, 142); every `AliPmdInspection` takes its `Rule` object from it (AliPmdInspection.kt:53-55) | no: needs the IntelliJ platform; it is the sharing behind F1, whose consequence is tested on the rule |
| `com.alibaba.p3c.idea.inspection.AliPmdInspectionInvoker` | cache | companion `lateinit` Guava `Cache<FileRule, invoker>` (line 108); with `ruleCacheEnable` a check, `synchronized(virtualFile)`, re-check (lines 128-137) whose re-check uses the `String` path instead of a `FileRule` key (line 131), so it never hits; plain `var violations` rewritten by `refreshFileViolationsCache` (lines 52, 146) | no: needs the IntelliJ platform (`PsiFile`, `InspectionManager`, `ServiceManager` in the companion initializer); the wrong re-check key only duplicates work; the VFS listener that rewrites `violations` runs in a write action, readers in read actions (ordered by the platform lock) |
| `com.alibaba.p3c.idea.component.AliProjectComponent` (`getFileContext`, `FileContext`) | registry | `ConcurrentHashMap<String, FileContext>` with double-checked creation under a `ReentrantReadWriteLock` (lines 51-55, 129-149); `FileContext.ruleViolations` is a plain `var` set by the batch analysis (PmdGlobalInspectionContextImpl.kt:326) and nulled by the VFS listener (line 69) | no: needs the IntelliJ platform (`Project`, `VirtualFile`, VFS listener); creation is correct by inspection (re-check under the write lock); the `ruleViolations` writes and reads are ordered by the platform's write and read actions |
| `com.alibaba.p3c.idea.pmd.SourceCodeProcessor` | cache | two Guava caches of parsed ASTs in companion `lateinit var`s replaced by `reInitNodeCache` (lines 234-252); per-file `ReentrantReadWriteLock` with `tryLock(50 ms)` around parse-and-cache (lines 85-139); one cached AST is reused by all rules for `astCacheTime` | no: needs IntelliJ (`Document`, `ServiceManager` in the companion initializer) and a timed `tryLock`; sharing one AST between concurrently running rules (symbol table, DFA and type resolution rerun on it, lines 211-217) is PMD code |
| `com.alibaba.p3c.idea.action.PmdGlobalInspectionContextImpl` | work queue | fork of IntelliJ's `GlobalInspectionContextImpl`: `ArrayBlockingQueue(1000)` filled by a background scan, drained by `JobLauncherImpl.processQueue` (lines 136, 168-174); new rule sets per file (line 314) | no: IntelliJ platform internals (progress indicators, read actions, `JobLauncher`) |
| `com.alibaba.p3c.idea.vcs.AliCodeAnalysisCheckinHandler.hasViolation` | other | `AtomicBoolean`/`AtomicInteger` as result boxes of one modal background task (lines 166, 175) | no: one worker thread, the atomics are boxes |
| `com.alibaba.p3c.idea.util` (`withLockNotInline.kt`) | lock | try/finally helpers over `Lock` and `Semaphore`; the `tryLock` variants throw `ProcessCanceledException` | no: thin wrappers over JDK locks |
| `com.alibaba.p3c.pmd.lang.java.rule.AbstractAliRule` | lazy init | static `ConcurrentHashMap TYPE_RESOLVER_MAP`; `containsKey`, `resolveType`, `put` (AbstractAliRule.java:38, 55-59): check-then-act keyed by file name + identity hash | no (as a structure): static state that survives between executions; two threads can both resolve the same AST, which only repeats an idempotent type resolution; the tests seed it (see Scope) |
| `com.alibaba.p3c.pmd.lang.java.util.SpiLoader` | cache | static `ConcurrentHashMap` `get`, `ServiceLoader`, `putIfAbsent`, returns its own instance (lines 28-47) | no: static; its only caller is `NameListConfig`'s static initializer (NameListConfig.java:25), run once under the class-initialization lock |
| `com.alibaba.p3c.pmd.I18nResources` | lazy init | plain static fields `currentLocale`/`resourceBundle`, check-then-act in `changeLanguage` (lines 40-58); `XmlResourceBundle` has a non-final `props` field (line 93) | no: static; set at plugin start and on a language switch from the UI; the bundle is built and cached by `ResourceBundle.getBundle` (a `ConcurrentHashMap`) before the plain store, and allocations in between order its field store on HotSpot (addendum B1): no practical publication race |
| `com.alibaba.p3c.pmd.lang.java.util.namelist.NameListConfig` / `NameListServiceImpl` | other | `static final` fields set in static initializers | no: class initialization only |
| `com.alibaba.p3c.pmd.fix.FixClassTypeResolver` | other | instance fields per resolver (`importedClasses`, `importedOnDemand`); static maps unmodifiable | no: a new resolver per call (AbstractAliRule.java:85), not shared |
| `com.alibaba.p3c.pmd.lang.AbstractXpathRule` (and its 9 XPath rules) | other | PMD's `XPathRule` (query built lazily in the rule object), shared by the IDEA plugin like F1 | no: the state is PMD's code, not p3c's |
| `com.alibaba.smartfox.eclipse.job.P3cMutex` / `CodeAnalysis` / `SmartfoxActivator.ruleSets` | lock | Eclipse `ISchedulingRule` serializing the analysis jobs that use the one shared `RuleSets` (CodeAnalysis.kt:90, SmartfoxActivator.kt:44, 52); the quick-fix job runs the same analysis without it (QuickFixAction.kt:60-90) | no: Eclipse Jobs runtime; the unprotected quick-fix path reaches the same shared rule objects as F1 (noted in F1) |
| `com.alibaba.smartfox.eclipse.util.CleanUps` (local class `UIRunnable`) | other | `synchronized` + `notifyAll` on completion; the waiter loops on `wait(500)` over a plain `fDone` flag (lines 267-299); all accesses under the monitor | no: Eclipse file-buffer runtime and a timed `Object.wait` (`GUIDE-RUN3.md` §6); correct by inspection |
| `com.alibaba.smartfox.eclipse.ui.pmd.SyntaxManager` | cache | `@Synchronized` get-or-load over a `Hashtable` (lines 16, 41-52) | no: fully synchronized, UI only |

## Results

Custom scenarios only: one rule object, two threads, one `check` each (`GUIDE-ADDENDUM.md` §A: aimed at one
suspicion). Loop bounds raised to 300 (`loopDetection`), as in `repos/mall`, because a type resolution copies a
34-entry map. Checker timeout 120 s. `FindingMethodTooLongSharedRuleTest` and `…MinTest` ran with `hunt-run-class`
(jmm, then sc, then classic); `…LightTest` ran `sc` and `classic` with `hunt-run`, and the control ran `classic` only
(its sc/jmm would time out like `…MinTest`, which has the same operations).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingMethodTooLongSharedRuleLightTest | com.alibaba.p3c.pmd.lang.java.rule.other.MethodTooLongRule (one object, two threads) | checkA() ‖ checkC() | FAIL | FAIL | not run | BUG-SC (F1) |
| FindingMethodTooLongSharedRuleMinTest | com.alibaba.p3c.pmd.lang.java.rule.other.MethodTooLongRule (one object, two threads) | checkA() ‖ checkB(), type resolution skipped | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F1) |
| FindingMethodTooLongSharedRuleTest | com.alibaba.p3c.pmd.lang.java.rule.other.MethodTooLongRule (one object, two threads) | checkA() ‖ checkB(), full type resolution per call | FAIL | TIMEOUT | CRASH (checker error) | BUG-SC (F1) |
| FixedMethodTooLongRulePerCallTest | com.alibaba.p3c.pmd.lang.java.rule.other.MethodTooLongRule (new object per call: control) | checkA() ‖ checkB() | PASS | not run | not run | NO-FINDING (control) |

The control passed 500 invocations without exhausting the exploration
(`out/logs/FixedMethodTooLongRulePerCallTest.classic.log`).

## Findings

### F1. MethodTooLongRule counts the comments of another file when one rule object checks two files at once — BUG-SC
- Test: `tests/FindingMethodTooLongSharedRuleLightTest.kt`;
  logs `out/logs/FindingMethodTooLongSharedRuleLightTest.sc.log` and `.classic.log`.
  Same race: `tests/FindingMethodTooLongSharedRuleMinTest.kt`
  (`out/logs/FindingMethodTooLongSharedRuleMinTest.classic.log`) and `tests/FindingMethodTooLongSharedRuleTest.kt`
  (`out/logs/FindingMethodTooLongSharedRuleTest.classic.log`). Control: `tests/FixedMethodTooLongRulePerCallTest.kt`.
  Explanation: `explanations/F1.md`; state diagram: `stories/F1.json`.
- Scenario and observed results (sc and classic, LightTest):

  | Thread 1 | Thread 2 |
  |---|---|
  | checkA(): 1 | checkC(): 0 |

  Sequentially `checkA()` is always 0 (A.java's method has 81 lines, one a comment: 80 counted lines). The other
  direction (MinTest and the full-resolution test, classic):

  | Thread 1 | Thread 2 |
  |---|---|
  | checkA(): 0 | checkB(): 0 |

  Sequentially `checkB()` is always 1 (81 lines, no comment).
- Explanation: `MethodTooLongRule` stores the comments and expressions of the file being checked in the plain field
  `sortedNodeAndComment` (MethodTooLongRule.java:57): `visit(ASTCompilationUnit)` writes it (line 61), and
  `getCommentLineCount` reads it again for every method (line 128) to subtract comment lines before the test
  `endLine - startLine - commentLineCount + 1 > 80` (line 92). Between the write and the read the rule walks the whole
  file. In the sc execution (`…LightTest.sc.log`, execution graph): thread 1 writes A.java's map (event `T0:331`,
  line 61), thread 2 writes C.java's empty map (`T1:227`, line 61), and thread 1's read at line 128 (`T0:404`) takes
  its value from `T1:227`; coherence order `T0:331 -> T1:227`. Thread 1 counts 0 comment lines and reports a()
  (81 > 80). In the classic trace of `…MinTest`, thread 2 (B.java) is switched out after its write, thread 1 runs
  A.java to the end, and thread 2 then reads A.java's map, counts A's comment and computes 80: no violation.
  A plain interleaving: every checker that finished reports it, and the control with one rule object per call passes.

  **Why the plugin runs one object on two files at once.** The IDEA plugin takes the rule from the static
  `AliLocalInspectionToolProvider.ruleInfoMap`, one object per rule name (AliPmdInspection.kt:53-55), and passes it
  for every file (line 71). With the default `ruleCacheEnable = false` (P3cConfig.kt:36), `invokeInspection` runs a new
  invoker with no lock (AliPmdInspectionInvoker.kt:123-126) that builds `AliPmdProcessor(rule)` (line 56); the
  processor wraps the object with `createSingleRuleRuleSet(rule)` (AliPmdProcessor.kt:65), which adds it without a
  copy (PMD 6.15.0 RuleSetFactory.java:274-288), and PMD calls `rule.apply` on it (RuleSet.java:499). With the cache
  on, the lock is per file (`synchronized(virtualFile)`, line 130). IntelliJ's "Inspect Code" drains its file queue with
  `JobLauncherImpl.processQueue` (GlobalInspectionContextImpl.java:448, 501, branch 183 = IDEA 2018.3, the plugin's
  `idea_version`), "concurrently maintaining `JobSchedulerImpl.CORES_COUNT` parallelism" (JobLauncherImpl.java:257-258),
  and runs every file's local inspections there, so `checkFile` of the same `AliPmdInspection` rule runs on several
  files at once (the on-the-fly path, `isOnTheFly = true`, also always analyses with the shared object,
  AliPmdInspectionInvoker.kt:61-62). The plugin's own batch action escapes for the files it prepares itself
  (new rule sets per file, PmdGlobalInspectionContextImpl.kt:314), unless a file changes in between
  (the VFS listener clears its prepared result, AliProjectComponent.kt:69).
  The Eclipse plugin shares one `RuleSets` (SmartfoxActivator.kt:44, 52) and serializes its analysis jobs with
  `P3cMutex` (CodeAnalysis.kt:90), but its quick-fix job re-analyses the fixed files without that rule
  (QuickFixAction.kt:60-82; the outer job holds `P3cMutex` only while it schedules it, lines 84-90).
- Contract: the rule's own definition, MethodTooLongRule.java:42-44: "The total number of lines for a method should not
  be more than 80. Note: The total number of lines, including the method signature, closing brace, codes, blank lines,
  line breaks and any invisible lines, should not be more than 80 (comments are not included)." The result for a file
  must not depend on another file being checked at the same time. The plugin breaks the protocol of both platforms it
  sits between: PMD 6.15.0 AbstractPMDProcessor.java:59-61, rule instances "**must not** be used by different threads.
  Each thread must create its own copy of the rules" (PmdRunnable.java:63 deep-copies the rule sets per thread); and
  IntelliJ LocalInspectionTool.java:112 (branch 183), "Visitor created must be thread-safe since it might be called on
  several elements concurrently." The rule itself may keep the state (PMD's protocol allows it); the defect is the
  sharing in the IDEA plugin (`AliPmdInspection` → `AliPmdProcessor`), and it shows in this rule.
- Hardware: not applicable (plain interleaving; no jcstress needed).
- Upstream: not found (searches of alibaba/p3c issues for MethodTooLongRule, thread safety, concurrent inspection, and
  Chinese terms for false "method too long" reports); the code is unchanged on `master` at the pinned commit, and
  p3c-pmd 2.1.1 (2020) is the newest release.
- Confidence: high that one rule object gives wrong results when two files are checked at once (shown on the
  unmodified rule by classic and sc) and that the IDEA plugin shares that object (traced in the code). Not observed in
  a running IDE; running the plugin's inspection on two files in a batch "Inspect Code" would raise it further.
  Impact: a wrong or missing "method too long" warning, no crash.

## Tool gaps and limitations met

- **Checker error under `jmm` with a type resolution in the operations** (`FindingMethodTooLongSharedRuleTest.jmm`):
  `IllegalStateException: Check failed` at `EventStructure.inReplayPhase` (`addThreadFinishEvent`) after 97 s, then
  "The execution has hung" with the thread inside `HashMap.putAll` (`FixClassTypeResolver.populateImports`). No verdict.
  A replay divergence of the L20 family (partly fixed in the kit) is suspected: the operations touch static PMD state
  (`PMDASMClassLoader`'s singleton and its `dontBother` map, JUL loggers). Not reduced (budget; no fixed defect is
  involved for sure).
- **`sc`/`jmm` TIMEOUT at 120 s** for a two-operation scenario in which one operation reports a PMD violation
  (`FindingMethodTooLongSharedRuleTest.sc`, `FindingMethodTooLongSharedRuleMinTest.sc` and `.jmm`): the violation path
  formats messages (`String.format`, `MessageFormat`), throws and catches a `MissingResourceException`
  (`AbstractAliRule.addViolationWithMessage` looks the formatted message up as a key) and builds a `JavaRuleViolation`.
  With the violation only in the failing execution (`…LightTest`), `sc` finished in 80 s. Slowness of the L26 kind.

## Notes

- Inside the checkers `Object.hashCode()` of an object without its own `hashCode` returns 0
  (`Injections.identityHashCodeDeterministic`), which is why the seeded keys end in `-0`; the classic trace of
  `…MinTest` shows `TYPE_RESOLVER_MAP.containsKey("B.java-0"): true`.
- The fixtures (parsed ASTs) and PMD's static state (language registry, `I18nResources`, `PMDASMClassLoader`) are
  created by `P3cFixtures.warmUp()` at the start of every `@Test` method, outside the checkers. The rule objects are
  created in the test class constructor (one per execution) or, in the control, in each operation.
- The tests call `rule.apply` directly instead of going through `RuleSets.apply` and PMD's `TimeTracker`; that is the
  call `RuleSet.apply` makes for a rule that is not a rule-chain rule (RuleSet.java:493-499, RuleSets.java:139-145).
- The logs of `FindingMethodTooLongSharedRuleTest` come from the first compile, in which `P3cFixtures.violations` had
  no file-name parameter and always used `"n/a"`, and `warmUp` did not seed the map; for `"n/a"` the code path is the
  same as in the current sources (the seeded keys are never looked up on that path).
- A random-scenario test (`MethodTooLongRuleTest`, operations checkA/checkB) was written and deleted before it ran:
  in random scenarios both threads may check the same AST, and the custom scenarios already cover the suspicion.
- `upstream/` (the sparse clone) was deleted; `upstream-dl/` holds the PMD 6.15.0 and IntelliJ 183 sources fetched for
  the quotes (GET, not committed).
