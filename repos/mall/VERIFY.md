# macrozheng/mall — verification

Verifier of the third run. Code: `github:macrozheng/mall@dcaa93b3150352e5044708d7211b5bed0af4509f`, which is still
the head of `master` (GitHub API, commit of 2026-09-15). The tested file `java-src/.../DynamicSecurityMetadataSource.java`
is byte-identical to the upstream file at that commit (`diff` against `raw.githubusercontent.com`). The callers
(`DynamicAuthorizationManager`, `UmsResourceController`, `MallSecurityConfig`, `CommonSecurityConfig`,
`SecurityConfig`, `AdminUserDetails`, `UmsResourceServiceImpl`) were read at the same commit, outside the repository
directory. JDK 17.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. A request during a resource change gets a `NullPointerException`, a `null` rule or no rules (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 20, 26, 29-32, 43-57 and the callers; contract (issue #346); re-ran `classic`: FAIL in 10 s with the same interleaving; upstream |
| F2. A reload that races with a resource change brings back the rules from before the change (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 24-27, 29-32, 44 and the callers; re-ran `sc`: FAIL; new `classic` test with the checker's await-loop heuristic off: FAIL in 13 s, a plain interleaving; the agent's `classic` PASS explained (tool gap G3) |
| F3. The update's check reads the field as a map and then as the older `null` (JMM-SPEC-ONLY) | **SPEC-ONLY** | execution graph (`T1:8` rf `T0:79`, `T1:33` rf `T-1:0`, co `T-1:0 -> T0:79`); re-ran both herd files: JAM21 Sometimes, Arm Never |
| G1. classic misses F1 with the default loop settings (L24 b) | genuine false negative; attribution to L24 b doubtful | log read (2000 invocations, not one); not re-run |
| G2. `sc` reports "exploration exhausted" without the F2 execution (new) | genuine, not reduced | logs read; a reduced test on instance fields does **not** reproduce it |
| G3. classic does not reach F2 (cause suspected) | **genuine, new defect**: await-loop analysis takes a scanning loop for a busy wait | cause found in the Lincheck sources; reduced to `tests/ToolGapAwaitLoopTest.kt`: `classic` PASS ("exploration exhausted") vs the same test with the analysis off FAIL |
| G4. `AntPathMatcher` regular expressions: timeouts and a "hang" inside `Injections.lock` (L26-like) | genuine, L26 | log read; not re-run |

## F1. A request during a resource change gets a NullPointerException, a null rule or no rules

**Source** (`java-src/com/macro/mall/security/component/DynamicSecurityMetadataSource.java`, upstream identical).
The rules live in a plain static field, `private static Map<String, ConfigAttribute> configAttributeMap = null;`
(line 20). `getConfigAttributesWithPath` reads it four times without a local copy: the `null` check (line 44), the
reload store when it was `null` (line 26 through `loadDataSource()`), the iteration (`configAttributeMap.keySet()
.iterator()`, line 47) and one `configAttributeMap.get(pattern)` per matching pattern (line 52). `clearDataSource`
empties the map (line 30) and then stores `null` (line 31). No lock, no `volatile`. The bean is a singleton
(`CommonSecurityConfig.java:49-53`), called on every request by `DynamicAuthorizationManager.check`
(`DynamicAuthorizationManager.java:55`, installed for `anyRequest()` at `SecurityConfig.java:51-53`), and cleared by
`UmsResourceController` after every create, update and delete (`UmsResourceController.java:35, 49, 70`). So a
request and a resource change run the two methods at the same time. The agent's explanation is right.

Effects in the application, from `DynamicAuthorizationManager.check`: a `null` field at line 47 or 52 throws
`NullPointerException` out of the authorization manager; a `null` element in the list (line 52 runs `get` on the
emptied map) makes `.map(ConfigAttribute::getAttribute)` (line 57) throw; an empty list (line 47 iterates the emptied
map) leaves `needAuthorities` empty, so `hasAuth` is empty and the request is denied (lines 63-69).

**Contract.** No Javadoc beyond the class comment "动态权限数据源，用于获取动态权限规则" (line 15). The concurrent use
is evident (above), and the maintainer stated that the static field is safe in the singleton bean: issue #346, "有考虑
在这样单例bean下是否有引起线程不安全的可能呢？" (could it be thread-unsafe in a singleton bean?), answered "不会，
configAttributeMap这个静态变量只是用来存储数据库中所有基于URL的权限校验规则的，只有重新加载所有和清空操作" ("No: the
static variable configAttributeMap only stores the URL-based permission rules from the database; it only has
'reload all' and 'clear' operations"),
https://github.com/macrozheng/mall/issues/346#issuecomment-630164570 (2020-05-18).

**Checker artefacts.** None of addendum B1/B3 applies: the failure is a plain interleaving found by `classic`;
no relaxed-memory reasoning. The fake `DynamicSecurityService` (`tests/MallSupport.kt`) mirrors
`MallSecurityConfig.java:36-47` (a new `ConcurrentHashMap` per call); the reflective injection of the fake and the
reset of the static field happen in the test instance's constructor, and the failing trace starts from the expected
state (the initial `request()` reads `null` and loads `1:r1`).

**Evidence.** Re-run of `FindingRulesClearRaceTest.classic`: FAIL in 10.0 s, `request(): NullPointerException |
updateResource(): ok`, post `request(): 1:r3` (`out/verify-logs/FindingRulesClearRaceTest.classic.log`). The trace:
thread 2's authorization check reads the map at lines 44 and 47 and matches `/**`; thread 1 reads it at lines 44 and
47 and matches; thread 2 reads it at line 52 (`1:r1`), renames the resource, empties the map (line 30) and stores
`null` (line 31); thread 1 then reads `null` at line 52 and `Map.get` throws. The same as the agent's log. The agent's
`sc` and `jmm` logs show the `request(): null` variant (line 52 reads the emptied map). The test raises the loop bounds
to 300; with the defaults `classic` passed 2000 invocations (G1).

**Upstream.** Not reported. Issue #346 is the only thread-safety question about the class; searches for
`configAttributeMap`, `clearDataSource`, `loadDataSource`, `DynamicSecurityMetadataSource`, `动态权限`, `线程安全`,
`NullPointerException` find nothing else on it (#659 is about `SecurityContextHolder`, #884/#934 about the
context path). The file has two commits (2020-02-16 and 2026-05-14, the Spring Boot 3.5 upgrade); unchanged at the
head of `master`.

**Severity: high**: the authorization check of a request throws (an HTTP 500 for the request) or wrongly denies it.
Not observed but by the same code: two concurrent resource changes that both passed their check before the first
clear make the second `clearDataSource()` throw at line 30 after its database commit.

## F2. A reload that races with a resource change brings back the rules from before the change

**Source.** A request that finds the field `null` (line 44) calls `loadDataSource()`, which stores the map returned
by the service (line 26) only after the service has read the database (`MallSecurityConfig.java:41`, `resourceService
.listAll()`). A resource change commits (`UmsResourceController.java:48`) and then clears (lines 30-31). If the change
commits and clears between the request's read and its store, the request stores a map built from the old rows, and
no later request reloads it, because the field is no longer `null` (line 44). The agent's explanation is right; the
order of the first steps in its story differed from the classic trace and was corrected.

**Contract.** As F1 (issue #346: the field "only has 'reload all' and 'clear' operations" and is not a thread-safety
problem). The clear after every change (`UmsResourceController.java:35, 49, 70`) exists so that later requests use
the changed rules; a lost clear leaves the old rules in force. The rules are the authority strings `id:name` that a
URL pattern needs (`MallSecurityConfig.java:43`); users carry the same strings for their resources
(`AdminUserDetails.java:29-33`), so a stale rule still demands (and accepts) the old resource's authority for the old
pattern until the next change or a restart.

**Checker artefacts.** None: a plain interleaving, shown by `classic`.

**Evidence.** The agent's `classic` runs passed (2000 invocations, both thread orders). The verifier found why
(G3): every pass through `StringTokenizer.skipDelimiters`, which `AntPathMatcher` runs inside the update's own
authorization check, is taken by Lincheck for a busy-wait loop and forces a switch back to the waiting request, which
then stores its map before the update clears. `tests/FindingRulesLostReloadClassicTest.kt` is the agent's test with
only `awaitLoopsAnalysisEnabled = false` added (turning the heuristic off removes forced switches; every reported
interleaving is still a real one). Its `classic` method FAILs in 12.8 s with `updateResource(): ok | touch(): void`,
post `request(): 1:r1` (`out/verify-logs/FindingRulesLostReloadClassicTest.classic.log`). The trace: the request
reads `null` at line 44 and reads `r1` from the fake table, and is switched out before its store; the update reads
`null`, reloads `r1`, stores its map, passes its check (lines 47-52), renames the resource to `r3`, empties its map
and stores `null` (lines 30-31); the request then stores its map at line 26; the post request reads it and returns
`1:r1`. Re-run of `FindingRulesLostReloadTest.sc`: FAIL in 23.6 s with the same results
(`out/verify-logs/FindingRulesLostReloadTest.sc.log`).

**Upstream.** Not reported (same searches as F1); unchanged at the head of `master`.

**Severity: high**: an update is lost; the cache invalidation of a resource change that returned success is undone,
and the stale authorization rules stay until the next change or a restart.

## F3. The update's check reads the field as a map and then as the older null

`out/logs/run3-loop-bound-300/FindingRulesLostReloadTest.jmm.log` (the agent's earlier version with `touch` in
thread 1): `T1:8` reads `configAttributeMap` at line 44 from `T0:79` (the other thread's store at line 26), `T1:33`
reads it at line 47 from `T-1:0` (the initial `null`), and the coherence order is `T-1:0 -> T0:79`. Two plain reads of
one location by one thread going backwards (addendum B1.2, CoRR). Re-ran the herd files: `herd/RulesMapCoRR.java.litmus`
JAM21 `Sometimes` (1 of 3 states), `herd/RulesMapCoRR.litmus` (AArch64, `STR` against `LDR; LDR`) `Never`. Plain loads
are `LDR`, so the Arm file matches what C2 emits. **SPEC-ONLY**: allowed by JAM21, forbidden by the hardware model;
`sc` passed the same test.

## Tool gaps

### G3 (new defect). The await-loop analysis takes a scanning loop for a busy wait

`LoopTransformer.findCleanBackEdge` (`lincheck-src/jvm-agent/src/main/org/jetbrains/lincheck/jvm/agent/transformers/
LoopTransformer.kt:549`) marks a back edge as an await path when the path from the loop header has a field or array
read and no write, monitor operation or call with side effects. The guard against induction variables, `headerGuard`
(line 612), only counts locals loaded in the loop's *first basic block* (lines 561-571). JDK 17 `StringTokenizer.skipDelimiters`
(`StringTokenizer.java:247`, `while (!retDelims && position < maxPosition) { ...; position++; }`) loads `position`
only in the second block of its condition, so `position++` does not count and the loop is taken for a busy wait.
`BoundedLoopDetector.onAwaitLoopPath` (`LoopDetector.kt:196-199`) then returns `SWITCH_THREAD` on every pass, and the
analysis is on by default (`LincheckSettings.kt:815, 865`). A forced switch hands control to the other runnable
thread, so no thread can run through such a loop while another thread waits: the classic checker loses every
interleaving that needs it, and still reports the exploration as exhausted.

Reproducer `tests/ToolGapAwaitLoopTest.kt`: `touch()` reloads `cache` from `row` when it is empty; `update*()` does
the same reload, one scan, `row = 2`, `cache = 0`; the post part reads `cache`. The value 1 needs one context switch
(the whole update between touch's read of `row` and its store). Scenario 1 scans with
`StringTokenizer("//a", "/").hasMoreTokens()`, scenario 2 with a five-line user loop of the same shape.

- `classic` (analysis on, the default): **PASS**, "No failure found: 2 scenarios, 420 invocations; exploration
  exhausted in 2 of 2 scenarios" (`out/verify-logs/ToolGapAwaitLoopTest.classic.log`).
- `classicNoAwait` (`awaitLoopsAnalysisEnabled = false`): **FAIL** in 4.7 s, `cached(): 1` with the one-switch
  interleaving (`out/verify-logs/ToolGapAwaitLoopTest.classicNoAwait.log`).
- A first version scanned with `while (i < a.size && a[i] == 0) i++` (`i` loaded in the first block): not flagged,
  `classic` FAIL in 2.9 s and `classicNoAwait` FAIL in 3.1 s (`out/verify-logs/ToolGapAwaitLoopTest-v1.*.log`; that
  source was replaced). This confirms the first-block guard as the cause.
- `sc` (the experimental checker, analysis on): FAIL in 4.6 s (`out/verify-logs/ToolGapAwaitLoopTest.sc.log`): the
  experimental checker is not affected here.

Not in `data/lincheck-issues.json`. The closest entries are L24 (classic false negatives: function-update methods of
atomics, loop bound) and L32 (loop bound), which are different mechanisms. It also explains G1 in part: the F1 classic
traces ping-pong between the threads at every `skipDelimiters` pass.

### G2 (not reduced). `sc` reports "exploration exhausted" without an SC execution

The agent's logs `out/logs/run3-loop-bound-300/FindingRulesLostReloadTest.sc.log` (67 executions) and
`out/logs/run2-default-loop-bound/FindingRulesLostReloadTest.sc.log` (73) report "exploration exhausted in 1 of 1
scenarios" for `touch() | updateResource()`, `request()` after. The F2 execution does not depend on the thread
numbering, and both `sc` (update in thread 1) and `classic` (above) find it, so the exhaustion claim is wrong: a
genuine false negative of the experimental checker. The reduced test above has the same shape on instance fields
with `touch` in thread 1, and `sc` finds the violation there. So the cause is something the reduction dropped: the
static field (L20 is about static state between executions), the `ConcurrentHashMap` inside the reload, or the size of
the code. The test version that showed it (threads swapped) is not kept; swapping the two `thread { }` lines of
`tests/FindingRulesLostReloadTest.kt` reproduces it. Recorded as new, not reduced. `GUIDE-RUN3.md` §6 now lists it
with termux's G1 under "`exhausted=true` with `completed=0` (or a tiny number of executions)". Here the exploration
did complete 67 and 73 executions, but it missed this one, so it differs from termux's case, where none completed.

### G1. classic misses F1 with the default loop settings

`out/logs/run2-default-loop-bound/FindingRulesClearRaceTest.classic.log`: PASS, 2000 invocations, exploration not
exhausted. The agent attributes it to L24 b. The catalogued L24 b shape ("ends the exploration after one invocation")
is not what the log shows. More likely the forced switches of the loop detector cause it, as in G3: with
`loopIterationsBeforeThreadSwitch = 10` every walk of the 16-bin map (17 iterations of `Traverser.advance`) forces a
switch, and so does every `skipDelimiters` pass. A thread then cannot finish the update's check and clear while the
request waits before line 52. Not re-run; the catalogued id is kept with this note.

### G4. Slowness with `AntPathMatcher` patterns that compile a regular expression

`out/logs/run1-two-patterns/FindingRulesClearRaceTest.jmm.log`: "The execution has hung", with the update thread
inside Lincheck's `Injections.lock` (`ArrayList.removeAll`) under `ConcurrentHashMap.clear`; the other checkers timed
out. Lock-heavy code being slow under the experimental checker is L26. Not re-run (the test version is gone).

## Runs (10 `hunt-*` calls, the budget; `hunt-herd` twice, free)

All logs in `out/verify-logs/`.

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` (adds `FindingRulesLostReloadClassicTest.kt`, `ToolGapAwaitLoopTest.kt` v1) | OK |
| 2 | `hunt-run FindingRulesClearRaceTest classic 120` | FAIL, 10.0 s |
| 3 | `hunt-run FindingRulesLostReloadTest sc 120` | FAIL, 23.6 s |
| 4 | `hunt-run FindingRulesLostReloadClassicTest classic 120` | FAIL, 12.8 s |
| 5 | `hunt-run ToolGapAwaitLoopTest classic 120` (v1, log renamed `-v1`) | FAIL, 2.9 s |
| 6 | `hunt-run ToolGapAwaitLoopTest classicNoAwait 120` (v1, log renamed `-v1`) | FAIL, 3.1 s |
| 7 | `hunt-compile` (`ToolGapAwaitLoopTest.kt` final) | OK |
| 8 | `hunt-run ToolGapAwaitLoopTest classic 120` | PASS, exploration exhausted, 5.2 s |
| 9 | `hunt-run ToolGapAwaitLoopTest sc 120` | FAIL, 4.6 s |
| 10 | `hunt-run ToolGapAwaitLoopTest classicNoAwait 120` | FAIL, 4.7 s |
| — | `hunt-herd herd/RulesMapCoRR.java.litmus` / `herd/RulesMapCoRR.litmus` | Sometimes / Never |

Edited in place: `explanations/F1.md` (two sentences), `explanations/F2.md` and `stories/F2.json` (step order from the
classic trace, classic evidence); both stories pass `--check-story`.
