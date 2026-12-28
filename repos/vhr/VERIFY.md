# lenve/vhr — verification (third run)

Verifier's re-check of the testing agent's `RESULT.md` / `findings.json`.
Library code: vhr at `28a9f8a5` (`LoginFilter.java`, `Hr.java` in `java-src/`, checked byte-identical to upstream),
Spring Security 7.1.2 (`sources/`), JDK 17.
Five `hunt-*` calls (one compile, four runs); logs of the re-runs in `out/verify-logs/`.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 two simultaneous logins of one user both stay active despite `setMaximumSessions(1)` (BUG-SC) | **REAL-BUG** (BUG-SC, high), **attributed to Spring Security**, inherited by vhr | Source lines of the filter, strategy and registry; `classic` re-run: FAIL, same interleaving; new Spring-only control without any vhr code: `classic` FAIL, same interleaving; spring-test mocks checked out of the race; contract; Spring Security 7.1.2 vs `main`; issues #3121, #5775, #18155 and their maintainer comments |
| G1 `classic` fakes `java.security.Principal` methods as file operations | genuine Lincheck defect, **new** (not catalogued), **not** introduced by fix the experimental change–the experimental change | Reproducer without Spring (`tests/ToolGapPrincipalGetNameTest.kt`): `classicMembers` and `sc` run; descriptor source read; history in the study checkout and JetBrains/lincheck |
| G2 `sc`/`jmm` read of `Locale.defaultLocale` returns another object | genuine; known family: the same defect as easyexcel's G2 (L15/L16 family) | Agent's log read (`rf: Init`, `read=ArrayList#5`); not re-run |

## F1. Two simultaneous logins of one user both stay active despite `maximumSessions(1)`

**Source.** The sequence of one login, as the re-run trace shows it:
`AbstractAuthenticationProcessingFilter.doFilter` authenticates (`AbstractAuthenticationProcessingFilter.java:250`,
vhr's `LoginFilter.attemptAuthentication`, `LoginFilter.java:77-78`), calls the session strategy (line 276), then
`successfulAuthentication` (line 281), where vhr registers the session after the success handler
(`LoginFilter.java:96-97`).
The strategy reads the user's sessions (`ConcurrentSessionControlAuthenticationStrategy.java:105`, through
`SessionRegistryImpl.getAllSessions`, `SessionRegistryImpl.java:79-81`) and returns when there are fewer than the
limit (lines 106-110); only otherwise does it expire the least recently used ones (lines 111-125, 156-160).
`registerNewSession` puts the session into `sessionIds` (`SessionRegistryImpl.java:137`) and then adds its id to the
principal's set in `principals.compute` (lines 138-145).
Every step is a thread-safe `ConcurrentHashMap` / `CopyOnWriteArraySet` operation, but nothing makes "count" and
"register" one step: no lock, no re-check.
The classic trace: login `s3` passes the check (`principals.get` → `null`, size 0), stores `s3`, and is switched out
inside `principals.compute` (after `tabAt` returned `null`, before `casTabAt` of its reservation node); login `s2`
runs completely (`principals.get` → `null`, size 0, expires nothing, creates the set `{s2}`); `s3`'s CAS fails, it
retries and adds `s3` to the existing set. `activeSessions()` → `s2,s3`. The agent's explanation is correct.

**The mocks do not create the race.** The strategy (`ConcurrentSessionControlAuthenticationStrategy`), the registry
(`SessionRegistryImpl`) and the filter's `doFilter` are the real Spring Security 7.1.2 classes from `lib/`, and
`LoginFilter` and `Hr` (whose `equals`/`hashCode` on the user name the registry relies on, `Hr.java:35-46`) are vhr's
unmodified sources. The spring-test objects (`MockHttpServletRequest`, `MockHttpServletResponse`, `MockHttpSession`)
are created per login and never shared; the shared `MockServletContext` is only stored by them and is not on the
strategy's or registry's path. All `org.springframework.mock.*` classes run as ignored sections, so no thread switch
happens inside them: the only switch of the failing interleaving is inside `ConcurrentHashMap.compute` called from
`SessionRegistryImpl.java:138`, and the two racing reads are `SessionRegistryImpl.java:79` of each login.
The fakes (authentication manager, per-request context strategy, no-op context repository, status-only handlers)
replace components that touch only the login's own request; vhr's real success handler (`SecurityConfig.java:63-73`)
writes a JSON body before the registration, which only lengthens the window.

**Checker artefacts.** None: a plain interleaving found by `classic`, no relaxed-memory step, no object created
outside the run in the racing accesses, no static state (each invocation builds its own registry, strategy and filter).
No `VerifyError` or retransform failure in the logs.

**Contract.** Spring Security 7.1.2, Javadoc of `ConcurrentSessionControlAuthenticationStrategy.setMaximumSessions`:
"@param maximumSessions the maximum number of permitted sessions a user can have open simultaneously."
(`ConcurrentSessionControlAuthenticationStrategy.java:180-181`), and the reference documentation for this
configuration: "This will prevent a user from logging in multiple times - a second login will cause the first to be
invalidated." (`docs/modules/ROOT/pages/servlet/authentication/session-management.adoc:403`, identical at tag 7.1.2
and on `main` `2d74e6b2`). Neither the Javadoc of the strategy, of `SessionRegistryImpl`, of
`SessionManagementConfigurer.maximumSessions`, nor the reference page calls the limit approximate or best effort.
vhr's intent: `setMaximumSessions(1)` (`SecurityConfig.java:100-102`) and the expiry message
"您已在另一台设备登录，本次登录已下线!" (`SecurityConfig.java:154`).

**Attribution: Spring Security's bug, inherited by vhr.**
The control test `tests/FindingConcurrentLoginsSpringTest.kt` contains no vhr code: Spring's own
`UsernamePasswordAuthenticationFilter`, Spring's `User` as principal, and the session strategy that
`SessionManagementConfigurer` builds for `maximumSessions(1)` — `ConcurrentSessionControlAuthenticationStrategy` then
`RegisterSessionAuthenticationStrategy` in a `CompositeSessionAuthenticationStrategy`
(`SessionManagementConfigurer.java:570-583` at tag 7.1.2; the session-fixation strategy Spring puts between them is
left out, it only lengthens the window). `classic` FAIL with the same result (`s2,s3`) and the same interleaving
(switch inside `principals.compute` called from `RegisterSessionAuthenticationStrategy.java:70`).
vhr's `LoginFilter` registers later than Spring does (after `super.successfulAuthentication`, i.e. after the response
is written), which widens the window, but its configuration is a legitimate use of the documented API, and the same
race exists in Spring's default wiring. So the defect is Spring Security's.
**Not BY-DESIGN:** the limit is documented without a caveat. A Spring Security team member wrote on #5775 (2018,
jzheaux) that the check-mitigate-register order "was designed to protect a human from logging in twice, not an
automated test" and that two close requests "will both pass the check"; rwinch added that a synchronized decorator
does not help across several servers. That is an issue comment, not documentation, and the issues stay open with
#3121 labelled `type: bug`. The lead may weigh the comment differently; it is the only argument for BY-DESIGN.

**Evidence without Lincheck's memory model.** `classic` FAIL on both tests (an interleaving).
`sc`/`jmm` are not evidence here: they fail on G2 before reaching the race (agent's logs).

**Upstream.** Spring Security: #3121 (SEC-2905, 2015, open, `type: bug`, no maintainer comment), #5775 (2018, open,
`status: waiting-for-triage`, maintainer comments above), #18155 (2025, open, `status: waiting-for-triage`, on 6.5.2).
Not fixed on `main` (`2d74e6b2`, 2026-12-10): `ConcurrentSessionControlAuthenticationStrategy` and
`SessionRegistryImpl` are identical to 7.1.2 from the class declaration on; no `synchronized` or lock in them or in
`RegisterSessionAuthenticationStrategy`. lenve/vhr: no issue (searched "maximumSessions", "session", "同时登录", "踢").

**Severity: high.** The expiry that the second login must perform is lost: the user ends with two valid sessions
although the limit is one, and both stay valid until a later login. No data is corrupted; it is a lost update of a
security control (with `exceptionIfMaximumExceeded`/`maxSessionsPreventsLogin` the same race admits a login that must
be rejected).

**Explanation and story.** `explanations/F1.md` and `stories/F1.json`: every line number re-read in `sources/`
(and `SecurityConfig.java` at the pinned commit); values match the log. Corrected: the brief now attributes the race to
Spring Security and names #5775; added a section "It is Spring Security's race" with the Spring-only control and
`SessionManagementConfigurer.java:570-583` (tag 7.1.2); the story's outcome mentions the control.
`--check-story`: 8 steps, 0 problems.

The agent's second shape (`LoginSessionLimitTest`, a double submit from one session: `registerNewSession` removes and
re-adds an id non-atomically, `SessionRegistryImpl.java:131-145`) was not re-run; as the agent says, it matters only as
another way into F1's window. The `FastDFSUtils` observation is untested and not a candidate.

## Tool gaps

### G1. Every call of a `java.security.Principal` method is faked as a file operation and throws

Genuine Lincheck defect, new (no entry in `data/lincheck-issues.json`), affects `classic` and `sc` (and `jmm`, same
code path).
`DeterministicFileMethodDescriptor.kt:128` (`lincheck-src/`, the kit's build) matches
`receiver is Principal && methodSignature in Java.Nio.File.Principal.methods`, where `Principal` is
`java.security.Principal` (import at line 36) and the method set is
`getMethods<java.security.Principal>(isPublic and isInstance)` (`JavaStandardLibrary.kt:180-182`), i.e. the declared
methods of `java.security.Principal`: `getName()`, `toString()`, `equals(Object)`, `hashCode()`, `implies(Subject)`.
The match yields `ioPure`, whose fake behaviour is `throwUnsupportedFileError()` (lines 49-56), and
`ManagedStrategy.processDeterministicMethodCall` always runs the fake (`ManagedStrategy.kt:2105`), so the call throws
`IllegalStateException: File operations are not supported in Lincheck`, reported as "Wow! You've caught a bug in
Lincheck". The set is evidently meant for the file-ownership principals of `java.nio.file.attribute`
(`UserPrincipal`/`GroupPrincipal`, returned by `UserPrincipalLookupService`, line 127), but it matches on the
`java.security.Principal` supertype, so every principal is hit: user classes, Spring Security's `Authentication`
(`Authentication.getName()`, string conversion or `equals` of a token), and JDK principals.

Reproducer `tests/ToolGapPrincipalGetNameTest.kt` (no Spring code), runs in `out/verify-logs/`:
- `classicMembers` (each case a separate one-line classic run): `NamedUser(Principal).getName()`, `.toString()`,
  `.equals(null)` and the JDK's `javax.management.remote.JMXPrincipal("admin").getName()` CRASH with the message;
  `.hashCode()` passes (it is rewritten earlier by `ConstantHashCodeTransformer.kt:42`); the control, the same class
  without `implements Principal`, passes. So the descriptor matches on the receiver's `java.security.Principal` type
  plus the method signature, not on anything file-related.
- `sc`: FAIL, same exception from `ManagedStrategy.beforeMethodCall` (`ManagedStrategy.kt:2204`).
- The agent's `classic` (two threads calling `getName()`): FAIL, same exception (`out/logs/`).

**Not a regression of the fix PRs.** None of the experimental change–the experimental change changes a file under `strategy/nativecalls/` (file lists
fetched with `gh api`); the two that touch `MethodCallTransformer.kt` (the experimental change read-result tracking, the experimental change the cast of
intercepted results) do not change which calls are intercepted. Line 128 and the always-fake path are identical on
the study checkout `main` (`experimental build`), in public JetBrains/lincheck `master` and `develop`, and already at JetBrains/lincheck
`e9552a0c` (2025-07-10), where Lincheck mode also always ran `runFake` (`ManagedStrategy.kt:1910` there).
Pre-existing; it simply had not been met before because earlier runs did not analyse code that calls principals.

### G2. Under `sc`/`jmm` the read of `Locale.defaultLocale` returns another object

Known family: the same defect as easyexcel's G2 (its `VERIFY.md`, reproducer `repos/easyexcel/tests/
ToolGapStaticPreRunObjectTest.kt`), in the L15/L16 family (objects created before the run). The agent's
graph shows it: `Read^rsp Volatile Locale.defaultLocale read=ArrayList#5`, `rf` the `Init` event
(`out/logs/ToolGapLocaleDefaultTest.sc.log`, lines 135-137): the static's initial value, the JDK's default `Locale`
created before the run, is cached as an object number that a newly allocated object of the execution takes over.
Not re-run. It blocks `sc`/`jmm` for every test built on spring-test's servlet mocks, so F1 has only `classic`
evidence, which is enough for an interleaving bug.

## Runs

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile repos/vhr` | compiled 6 files | — |
| 2 | `hunt-run … org.javaboy.vhr.config.FindingConcurrentLoginsTest classic 120` | FAIL (24.6 s): `loginS2(): ok ‖ loginS3(): ok`, post `activeSessions(): s2,s3`; same interleaving as the agent's | `verify-logs/org.javaboy.vhr.config.FindingConcurrentLoginsTest.classic.log` |
| 3 | `hunt-run … org.javaboy.vhr.config.FindingConcurrentLoginsSpringTest classic 120` (new, no vhr code) | FAIL (22.5 s): same results, same interleaving | `verify-logs/org.javaboy.vhr.config.FindingConcurrentLoginsSpringTest.classic.log` |
| 4 | `hunt-run … ToolGapPrincipalGetNameTest classicMembers 300` (new) | FAIL = gap present: getName/toString/equals/JMXPrincipal CRASH, hashCode PASS, control PASS | `verify-logs/ToolGapPrincipalGetNameTest.classicMembers.log` |
| 5 | `hunt-run … ToolGapPrincipalGetNameTest sc 120` | FAIL: "File operations are not supported in Lincheck" | `verify-logs/ToolGapPrincipalGetNameTest.sc.log` |
