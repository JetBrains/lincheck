# lenve/vhr — github:lenve/vhr@28a9f8a5b5619234b9d6d99389f9046dd79c99d5 (vhr-web login)

Not published as a library: the upstream sources at the pinned commit, which is the head of `vhr3.0` on 2026-12-12
(`git rev-parse HEAD` of the sparse clone). JDK 17. Three upstream files are compiled unmodified from `java-src/`
(`hunt-javac`): `org.javaboy.vhr.config.LoginFilter` (vhr-web) and its principal classes `org.javaboy.vhr.model.Hr`
and `Role` (vhr-model). They run against the versions that vhr's parent `pom.xml` selects through Spring Boot 4.1.2
(`spring-boot-dependencies-4.1.2.pom`): Spring Security 7.1.2, Spring Framework 7.0.10, Jackson 3.1.7 (`LoginFilter`
imports `tools.jackson.databind.ObjectMapper`), Jakarta Servlet 6.1.0, slf4j-api 2.0.20; spring-test 7.0.10 for
the request, response and session mocks. Coursier resolved commons-logging 1.3.5 (the BOM says 1.3.6; only logging).
No stubs. `coordinates.txt`, `fetch-commands.txt`.

Budget: 12 `hunt-*` calls of 18. 2 fetches (the second for slf4j-api, which `LoginFilter` imports and which the kit's
class path does not have), 2 `hunt-javac` (the first failed on that import), 2 compiles, 2 `hunt-run-class`,
4 `hunt-run`. No jcstress, no herd (the candidate is an interleaving).

## Scope
vhr ("微人事") is a Spring Boot HR application: a REST backend (`vhrserver`: modules vhr-mapper, vhr-model,
vhr-service, vhr-web) and a mail consumer (`mailserver`); the Vue front end is out of scope (JavaScript).
The repository has 92 Java files: 88 production files (mapper 22, model 27, service 15, web 22, mailserver 2), one Maven
wrapper downloader and 3 tests. The survey grep of `GUIDE-RUN3.md` §2 (`synchronized|volatile|Atomic…|ConcurrentHashMap|
…|getAcquire`) matches **no file at all**, and neither does a second grep for `Thread|Executor|@Async|ThreadLocal|
Timer|Lock`. There is no static mutable field except `FastDFSUtils.client1`, and no Spring bean holds a mutable field
of its own besides injected beans. The coordination of the application lives in MySQL (MyBatis), Redis (Spring Cache
and the mail consumer's de-duplication), RabbitMQ and Spring Security.

All other classes were read; the inventory lists those that touch state shared between request threads. One structure
was testable at the class level and was tested:

- **The one-session-per-user login of vhr-web**: vhr's own `org.javaboy.vhr.config.LoginFilter`, wired as
  `SecurityConfig.loginFilter()` wires it (lines 93–102) to Spring Security's `ConcurrentSessionControlAuthenticationStrategy`
  with `setMaximumSessions(1)` and a `SessionRegistryImpl` (lines 50–53). The strategy counts the user's sessions;
  `LoginFilter.successfulAuthentication` registers the new session afterwards (LoginFilter.java:95–98). A check-then-act
  on a concurrent registry (category (c) of `GUIDE-RUN3.md` §2.3).

Tested at the class level (`GUIDE-RUN3.md` §2.4): `tests/LoginSupport.kt` builds the filter, the strategy and the
registry directly and drives `LoginFilter.doFilter` with spring-test's `MockHttpServletRequest`/`MockHttpServletResponse`/
`MockHttpSession` (form login: `username`, `password`, verification code `code` against the session attribute
`verify_code`; vhr's form branch, LoginFilter.java:76–78). Fakes, each irrelevant to the race:

- `FakeAuthenticationManager` for the `DaoAuthenticationProvider` over `HrService`: returns an authenticated token
  with a fresh `Hr` as principal, as `HrService.loadUserByUsername` (HrService.java:34–41) reads a fresh `Hr` from the
  database (`Hr.equals`/`hashCode` compare the user name, Hr.java:35–46, which the registry relies on);
- `PerRequestContextStrategy` for the static, thread-local `SecurityContextHolder` strategy, and `NoOpContextRepository`
  for vhr's `DelegatingSecurityContextRepository` (SecurityConfig.java:97–99): both only store the new context of the
  login request itself;
- no-op success and failure handlers that set the response status; vhr's handlers (SecurityConfig.java:63–92) only
  write a JSON body.

Operations: `login(sessionId)` (`POST /doLogin` of user "admin" from browser session `sessionId`; returns "ok" or
"failed") and `activeSessions()` (the user's registered, non-expired sessions, i.e. those that vhr's
`ConcurrentSessionFilter`, SecurityConfig.java:149–157, lets through; ConcurrentSessionFilter.java:138–153).

Contract: Spring Security's reference documentation for the configuration vhr uses: "This will prevent a user from
logging in multiple times - a second login will cause the first to be invalidated."
(`docs/modules/ROOT/pages/servlet/authentication/session-management.adoc`, line 403, tag 7.1.2), and its note that a
customised authentication filter has to configure concurrent session control explicitly (line 592), which
`SecurityConfig` does. vhr's own intent: the limit of one (SecurityConfig.java:101), the message for the expired
session, "您已在另一台设备登录，本次登录已下线!" ("you have logged in on another device; this login is now offline",
SecurityConfig.java:154), and the comment on the registration's placement (LoginFilter.java:91–92: registering before
authentication made the strategy expire the user's own new session).

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `org.javaboy.vhr.config.LoginFilter` with `SecurityConfig.loginFilter()` | registry | check (`ConcurrentSessionControlAuthenticationStrategy.onAuthentication`) then act (`SessionRegistryImpl.registerNewSession` in `successfulAuthentication`, LoginFilter.java:97) on two `ConcurrentHashMap`s and a `CopyOnWriteArraySet`, no lock | `tests/FindingConcurrentLoginsTest.kt`, `tests/LoginSessionLimitTest.kt` |
| `org.javaboy.vhr.config.FastDFSUtils` | other (shared client) | one fastdfs-client `StorageClient1` in a static field (line 34), created in the static initialiser (lines 36–47) and used by every upload (`HrInfoController.updateHrUserface`, line 68); `StorageClient` keeps per-call state in plain fields | no: needs a FastDFS tracker and storage server: fastdfs-client opens the storage socket itself (`TrackerClient.getStoreStorage` → `new StorageServer(…)` → `ClientGlobal.getSocket`). Untested observation in Notes |
| `org.javaboy.vhr.config.CustomAuthorizationManager` | other (authorizer) | singleton; no state of its own besides Spring's `AntPathMatcher` (line 35); reads the menus from `MenuService` on every request | no: no own shared state |
| `org.javaboy.vhr.service.MenuService` (`getAllMenusWithRole`) | cache | Spring `@Cacheable` on cache `menus_cache` (lines 27, 37); spring-boot-starter-data-redis is on the class path, so a Redis cache | no: Spring Cache over Redis, no own code |
| `org.javaboy.mailserver.receiver.MailReceiver` | other (idempotent consumer) | check-then-act on a Redis hash (`entries(…).containsKey(msgId)`, line 74; `put`, line 96) around sending the mail; RabbitMQ manual ack/nack | no: needs RabbitMQ and Redis; the race is between processes in Redis, not in JVM memory |
| `org.javaboy.vhr.task.MailSendTask` | scheduler | Spring `@Scheduled` every 10 s (line 34): re-sends mails whose database status is "delivering" | no: needs the Spring scheduler, MySQL and RabbitMQ; the shared state is database rows |
| `org.javaboy.vhr.config.RabbitConfig` | other (callbacks) | publisher-confirm callback updates the mail log row (lines 28–37) | no: RabbitMQ callback threads and MySQL |
| `org.javaboy.vhr.controller.HrInfoController` (`updateHrUserface`) | other | mutates the session's `Hr` principal with a plain setter (line 72) and replaces the authentication of the thread's `SecurityContext` | no: per-session object without coordination; nothing to check beyond a stale avatar URL in a concurrent request of the same session |
| `org.javaboy.vhr.config.VerificationCode` | other | plain field `text` (line 76) | no: one instance per request (`LoginController.verifyCode`, line 32) |
| `org.javaboy.vhr.converter.DateConverter` | other (converter) | singleton, stateless (`LocalDate.parse`, line 29) | no: no shared state |

## Results
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails; the other runs are single
`hunt-run` calls. Checker timeout 120 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `org.javaboy.vhr.config.FindingConcurrentLoginsTest` | `org.javaboy.vhr.config.LoginFilter` + `ConcurrentSessionControlAuthenticationStrategy` + `SessionRegistryImpl` (Spring Security 7.1.2) | `loginS2()` ‖ `loginS3()`; post `activeSessions()` | FAIL | FAIL (tool gap G2, not evidence) | FAIL (tool gap G2, not evidence) | BUG-SC (F1) |
| `org.javaboy.vhr.config.LoginSessionLimitTest` | same | random: `login(s2\|s3)`, `activeSessions()`; 2 threads × 2, 1 before, 1 after, 3 scenarios × 300 invocations | FAIL | not run (G2) | not run (G2) | BUG-SC (F1 family, see Notes) |
| `ToolGapPrincipalGetNameTest` | `java.security.Principal.getName()` on a test class | `name()` ‖ `name()` | FAIL (tool gap G1) | not run | not run | TOOL-GAP |
| `ToolGapLocaleDefaultTest` | `Locale.getDefault()` reached from spring-test's `MockHttpServletResponse` | `mockResponse()` ‖ `mockResponse()`; `scJdk`: `jdkLocale()` ‖ `jdkLocale()` | not run | FAIL (tool gap G2); `scJdk` PASS | not run | TOOL-GAP |

`FindingConcurrentLoginsTest` ran twice. The first version (`out/logs/first-run/`) called `authentication.getName()`
in the fake authentication manager: `classic` crashed with G1, `sc` and `jmm` with G2. The second version reads the
principal instead and runs `java.util.Locale` and `org.springframework.mock.*` as ignored sections
(`ignoredInLoginTests`, tests/LoginSupport.kt). `classic` then found F1. Under `sc` and `jmm` the ignored sections did
not take effect, and both failed with G2 again (`out/logs/org.javaboy.vhr.config.FindingConcurrentLoginsTest.{sc,jmm}.log`).

## Findings
### F1. Two concurrent logins of the same user both stay active despite the one-session limit — BUG-SC
- Test: `tests/FindingConcurrentLoginsTest.kt`; log: `out/logs/org.javaboy.vhr.config.FindingConcurrentLoginsTest.classic.log`.
- Scenario and results (`classic`):
  ```
  | loginS2(): ok           | loginS3(): ok |
  | activeSessions(): s2,s3 |               |
  ```
  Sequentially the second login expires the first: `activeSessions()` returns `s2` or `s3`.
- Explanation. `AbstractAuthenticationProcessingFilter.doFilter` authenticates (line 250; vhr's `attemptAuthentication`,
  LoginFilter.java:77–78), runs the session strategy (line 276), then `successfulAuthentication` (line 281), where vhr
  registers the session (LoginFilter.java:97). The strategy reads the user's sessions
  (`ConcurrentSessionControlAuthenticationStrategy.java:105`; `SessionRegistryImpl.java:79–81`) and returns when there
  are fewer than one (lines 106–110); only otherwise does it expire the oldest (lines 111–125, 158–160).
  `registerNewSession` stores the session (SessionRegistryImpl.java:137) and adds it to the user's set (lines 138–143).
  The classic trace: login `s3` passes the check (no sessions) and stores `s3`, but is switched out inside
  `principals.compute` before `s3` is in the user's set; login `s2` then runs entirely: its check finds no set, so it
  expires nothing and registers `s2`; login `s3` finishes and adds `s3` to the set `{s2, s3}`. Neither session is
  expired, so vhr's `ConcurrentSessionFilter` lets both through. The window is everything between a login's check and
  the end of its registration; two logins that both check first behave the same. Plain interleaving: no relaxed
  memory involved, and every access is to a `ConcurrentHashMap` or `CopyOnWriteArraySet`.
- Where the race lives. The check-then-act is Spring Security's design: in Spring's own configuration
  (`sessionManagement().maximumSessions(1)`) the check and `RegisterSessionAuthenticationStrategy` also run one after
  the other without a lock. vhr's `LoginFilter` moves the registration further from the check (after the success
  handler has written the response), which widens the window but does not create it.
- Contract: Spring Security reference, session-management.adoc:403 at tag 7.1.2: "This will prevent a user from logging
  in multiple times - a second login will cause the first to be invalidated." vhr: SecurityConfig.java:100–102
  (`setMaximumSessions(1)`) and the expiry message at line 154. Effect in vhr: a user can keep two (or more) browser
  sessions by logging in from several devices at the same moment; the limit only takes effect at the next sequential
  login.
- Hardware: not applicable (an interleaving).
- Upstream: known in Spring Security, open: spring-projects/spring-security#3121 (SEC-2905, 2015, "Concurrent Session
  Control does not work correctly within race condition") and #18155 (2025, "Session Control does not work properly
  when race condition happens", on 6.5.2). Not reported in lenve/vhr (issue search for "session", "maximumSessions",
  "同时登录", "踢"). The pinned commit is the head of `vhr3.0`.
- Confidence: high that the behaviour is real (classic interleaving explained by the source lines, matching two
  upstream reports). The attribution is the open question for the lead: the defect is Spring Security's, reproduced
  through vhr's configuration and vhr's own `LoginFilter`.

## Tool gaps and limitations met
- **G1 (new, classic): every `java.security.Principal` method is faked as a file operation.**
  `DeterministicFileMethodDescriptor.kt:128` (`lincheck-src/` at 1e5ae73e) matches
  `receiver is Principal && methodSignature in Java.Nio.File.Principal.methods`, and that method set is the one of
  `java.security.Principal` (`JavaStandardLibrary.kt:180–182`), meant for `java.nio.file.attribute.UserPrincipal`.
  So any `getName()` (and the other `Principal` methods) on any principal throws "File operations are not supported in
  Lincheck", reported as "Wow! You've caught a bug in Lincheck". Spring Security's `Authentication` extends `Principal`:
  every `Authentication.getName()` in analysed code crashes the run. Reproducer: `tests/ToolGapPrincipalGetNameTest.kt`
  (`classic` FAIL, `out/logs/ToolGapPrincipalGetNameTest.classic.log`); first seen in
  `out/logs/first-run/org.javaboy.vhr.config.FindingConcurrentLoginsTest.classic.log`. `sc`/`jmm` not run on the
  reproducer. Workaround in the login tests: the fake reads `authentication.principal`.
- **G2 (sc, jmm): a read of the static field `Locale.defaultLocale` returns an unrelated object.** Inside
  `Locale.getDefault()` (Locale.java:924, JDK 17), reached from the constructors of spring-test's
  `MockHttpServletRequest` (through `LinkedCaseInsensitiveMap`) and `MockHttpServletResponse` (line 112), the read takes
  its value from the `Init` event but returns the String `""` (login test: `read=String#94("")`, line 493 of
  `out/logs/first-run/…FindingConcurrentLoginsTest.jmm.log`) or an `ArrayList` (reproducer), and the caller throws
  `ClassCastException: … cannot be cast to class java.util.Locale`; replay then fails with "Expected to replay event …".
  Reproducer: `tests/ToolGapLocaleDefaultTest.kt`: `sc` FAIL (`out/logs/ToolGapLocaleDefaultTest.sc.log`); a direct
  `Locale.getDefault()` from the test (`scJdk`) passes with one invocation and records no read of the field. A guarantee
  that ignores `java.util.Locale` and `org.springframework.mock.*` did not prevent it under `sc`/`jmm` (the read is still
  recorded). Probably the open part of L20 (initial values cached in labels that outlive an execution) or of L16
  (objects created before tracking starts); not reduced further. It blocks `sc`/`jmm` for every test built on
  spring-test's servlet mocks.
- Logs print `[WARN] Failed to get object field offset for field arg$1` (harmless here) and SLF4J's "no providers"
  warning.

## Notes
- **Second shape found by the random test** (`out/logs/org.javaboy.vhr.config.LoginSessionLimitTest.classic.log`):
  the same browser session `s2` logs in again in two threads (a double submit). `registerNewSession` of an id that is
  already registered removes it first and adds it back (SessionRegistryImpl.java:131–143), not atomically. Thread 2's
  `activeSessions()` ran between thread 1's removal and re-registration and returned "" although `s2` is registered
  before and after. The final state is correct. It matters only through F1: a login from another device whose check
  falls into that window does not see `s2` and does not expire it. Not a separate candidate.
- **Untested observation, not a candidate: `FastDFSUtils` shares one `StorageClient1` between all request threads.**
  fastdfs-client documents `StorageClient` as not thread-safe from its tag V1.27 on: "Note: the instance of this class
  is NOT thread safe !!!" (`src/main/java/org/csource/fastdfs/StorageClient.java:21` of happyfish100/fastdfs-client-java
  at tag V1.27). The artifact vhr uses, `net.oschina.zcx7878:fastdfs-client-java:1.27.0.0`, lacks the note but has the
  same code: `newWritableStorageConnection` (StorageClient.java:1622–1633 of its sources jar) is a check-then-act on the
  plain field `storageServer`. A second concurrent upload sees the first one's storage server, does not open its own
  connection and writes its request on the same socket, and the first upload's `finally` block closes that server and
  sets the field to `null` (lines 763–770) while the second may still use it (`this.storageServer.getSocket()`, line
  643). Concurrent avatar uploads (`POST /hr/userface`) could therefore fail or mix up their replies. Not tested: the
  code needs a FastDFS tracker and storage server (the storage socket is opened inside fastdfs-client), which the rules
  exclude.
- `upstream/` (the sparse clone) was deleted after the work; `upstream-dl/` holds read-only downloads (the fastdfs-client
  sources jar and V1.27 files, Spring Security 7.1.2 files and docs) and is not committed.
