# Verification — alibaba/spring-cloud-alibaba (2025.1.0.0, tag commit `09d0a1a7`)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `NacosRefreshHistory`: a read during an add throws CME; two adds leave an uncounted record (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | Source of the history, listener and endpoint; JDK 17 `LinkedList` lines; both classic tests re-run (FAIL); Nacos 3.1.1 client threading read on GitHub; upstream searched; explanation and story corrected |
| F2 `NacosServiceManager.getNamingService()` returns null during `nacosServiceShutDown()` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of the manager and of every caller; shutdown paths; the fake naming service; default branch `9bb0335d` read; classic re-run (FAIL); upstream searched |
| Tool gap 1: replay divergence on a `Date` written in the `SimpleDateFormat` constructor (sc/jmm) | genuine, **new** (clock family) | Reduced to `tests/ToolGapClockReplayMinTest.kt`, no library code, no guarantee needed: FAIL under sc. The agent's cause (an ignored `ThreadLocal.get`) is wrong |
| Tool gap 2: `Locale.getDefault()` null under sc/jmm | genuine, easyexcel G2 (new, L15/L16 family) | Not re-run separately (verified in `repos/easyexcel/`); struck again in this verifier's library variants |
| Tool gap 3: classic misses the lost count with the constructor analysed (agent: L24 b) | **not genuine** | `tests/ToolGapLoopSwitchLostRecordTest.kt` with the forced loop switch raised to 100: still PASS, not exhausted: an incomplete search, not L24 (b) |
| Note: the `DateFormat.format` guarantee did not take effect | **test mistake** | Lincheck matches guarantees against the receiver's runtime class (`ShadowStack.kt:126`); the same makes the agent's `ThreadLocal.get` guarantee inert |

Lincheck: the kit's build (`lincheck-libs/LINCHECK_COMMIT` `experimental build`), JDK 17. Line numbers of the library are those of
`sources/` (release 2025.1.0.0); JDK lines are from jdk17u (they match the frames in the logs); Nacos client lines from
`alibaba/nacos` tag `3.1.1` (not in `sources/`, read on GitHub).

## F1. NacosRefreshHistory shares a plain LinkedList between the Nacos config listener and the nacosconfig actuator endpoint

**Source.** `NacosRefreshHistory.java:40` `private final LinkedList<Record> records`; `addRefreshRecord` (71-77) does
`records.addFirst(...)`, `records.size()`, `records.removeLast()` with no lock; `getRecords()` (79-81) returns the live
list. Writer: the listener of `NacosContextRefresher` (line 125, `nacosRefreshHistory.addRefreshRecord(dataId, group,
configInfo)`). Reader: `NacosConfigEndpoint.invoke()` puts the live list into its result (line 70); the web layer's JSON
writer iterates it after `invoke()` returns, on the request thread (a `LinkedList` is not `RandomAccess`, so Jackson
walks its iterator). JDK 17 `LinkedList.linkFirst` (130-138) does plain `size++` (137) and `modCount++` (138);
`ListItr` saves `expectedModCount` (879), `next()` checks it (892, `checkForComodification` 969-970). The agent's
explanation matches the source and both traces.

**Threads (reachability).** The listener extends `AbstractSharedListener`, whose `getExecutor()` returns `null`
(nacos-api `AbstractSharedListener.java:44-46`), so the Nacos 3.1.1 client runs it on the thread that checks the config
(`CacheData.safeNotifyListener`, `CacheData.java:495-506`, `job.run()`): the single `listen-executor` thread
(`ClientWorker.java:864-885, 899-913`) or the single thread of a sync task (`ensureSyncExecutor`, 1001-1010; the listen
thread waits for the task futures). The server push only flags the cache and rings the listen bell (746-764). So:

- read during an add: one config change while one request to an exposed `/actuator/nacosconfig` is being written out —
  two threads with no common lock, clearly reachable;
- two adds at once: only from two sync tasks, i.e. when the client listens to more configs than `PER_TASK_CONFIG_SIZE`
  (default 3000, `ParamUtil.java:49`) or that property is lowered. The refresher registers listeners only for the
  application's own property sources, so this half is practically unreachable in a default setup. It is real behaviour of
  the class (and the agent said so), but it does not drive the severity.

**Contract.** No Javadoc on the class. The library wires one bean to a writer thread and to request threads by
construction; the endpoint's Javadoc (`NacosConfigEndpoint.java:34-35`): "Endpoint for Nacos, contains config data and
refresh history." The maintainers treated concurrent use of this class as a bug: issue #652 ("Thread-unsafe may happen in
spring-cloud-alibaba-nacos-config module. … DateFormat instance is not thread-safe in NacosRefreshHistory class") and
merged PR #668 ("fix thread-unsafe in NacosRefreshHistory": "Fixed thread-unsafe may happen … Specific in
NacosRefreshHistory class … Create multiple threads for validation"), which fixed only the `DateFormat`. #3853 is about the
md5 length, unrelated.

**Checker artefacts.** None: plain interleavings under `classic`; the racing accesses are the JDK's own `LinkedList`
fields, written and read by two threads of one scenario; the history is created per invocation. sc/jmm fail for other
reasons (tool gaps 1 and 2) and are not used as evidence.

**Evidence.** Re-run, classic:
`FindingRefreshHistoryReadDuringAddTest` — `add2() | add3() ‖ records() | size()` → `records(): ConcurrentModificationException`,
`size(): 2` (FAIL, 17 s); the trace: the iterator saves modCount 1, the add runs `linkFirst` (size 2, modCount 2) between
two `next()` calls, `hasNext()` sees 1 < 2, `next()` throws at `LinkedList.java:970`.
`FindingRefreshHistoryLostRecordTest` — `add2() ‖ add3()`, then `records()`, `size()` → `[3]`, `1` (FAIL, 10 s); the trace:
thread 2 links node 3 and reads size 0, thread 1 runs its whole add (size 0 → 1), thread 2 writes size 1 and modCount 2;
`node(0)` with size 1 starts from `last` (`LinkedList.java:573, 579`) and shows only record 3.

**Severity: medium.** The reachable effect is the endpoint request failing with CME (an auxiliary, diagnostic read); the
list itself is not changed by the reader. The permanent lost count is a corruption of a diagnostic history and needs two
notification threads (above).

**Upstream.** Not found (issue and PR searches for `NacosRefreshHistory`, `RefreshHistory ConcurrentModificationException`,
`nacosconfig ConcurrentModificationException`). Same code on the default branch `2025.1.x` at `9bb0335d`
(`NacosRefreshHistory.java:41, 73-81`; `NacosConfigEndpoint.java:70`); last changes there are annotations (#4269) and the
Boot 4 port (#4068).

**Not tested.** With non-empty content two concurrent adds would also share the one `MessageDigest md` (lines 45, 95);
same reachability as the lost count.

**Edits.** `explanations/F1.md`: removed the lost-node/`NullPointerException` outcome that no run showed; steps 2 and 5 of
the CME trace corrected (the switch happens while the listener formats the time stamp, before the record exists); the
reachability paragraph now cites the Nacos client code; the brief says the second race is rare. `stories/F1.json`: the
same two steps. Both stories pass `--check-story`.

## F2. NacosServiceManager.getNamingService() returns null when nacosServiceShutDown() clears the field between its null check and its return

**Source.** `NacosServiceManager.java:40` `private volatile NamingService namingService`; `getNamingService()` (44-49)
reads it at 45 (null check) and again at 48 (return), outside the `synchronized (NacosServiceManager.class)` of
`buildNamingService` (86-95). `nacosServiceShutDown()` (115-124) checks at 116, calls `shutDown()` at 117 and writes
`null` at 118, all without the lock. A clear between 45 and 48 returns `null`. Confirmed.

**Callers during a close.** `NacosServiceDiscovery.getInstances` → `namingService().selectInstances(...)` (line 58) on
request threads through `NacosDiscoveryClient.getInstances` (`NacosDiscoveryClient.java:60-74`, which rethrows the NPE as
`RuntimeException("Can not get hosts from nacos server …")` or, with failure tolerance, answers from `ServiceCache`);
`NacosDiscoveryHealthIndicator.doHealthCheck` (line 62, actuator health checks); `NacosDiscoveryEndpoint` (line 64);
`NacosServiceRegistry.register/deregister/getStatus` (67, 101, 155); `NacosWatch.start/stop` (92, 127). No heartbeat path
calls it (`NacosDiscoveryHeartBeatPublisher` only publishes events). The shutdown runs in `NacosServiceRegistry.close()`
(118-125), called by `AbstractAutoServiceRegistration.stop()` (spring-cloud-commons 5.0.0, line 310). Two paths run it
while requests are served: `NacosGracefulShutdownDelegate.doGracefulShutdown` stops the registration and then sleeps
`gracefulShutdownWaitTime` for requests in flight (69-72; it runs on `ContextClosedEvent`, before the web server stops);
`NacosAutoServiceRegistration.restart()` (110-117) runs on `NacosDiscoveryInfoChangedEvent`, which
`NacosDiscoveryProperties.init()` publishes when the properties change (325-327) — the application keeps running.

**Fake.** `tests/FakeNacosNamingService.kt` stands in for `com.alibaba.nacos.client.naming.NacosNamingService`, which
nacos-api's `NamingFactory.createNamingService` loads by name and constructs with `Properties`
(`NamingFactory.java:55-63`). The manager calls only the constructor and `shutDown()`; the fake's no-op `shutDown()` only
narrows the real window (the real shutdown closes the gRPC client between lines 117 and 118), and the null result depends
only on the manager's own field accesses. Faithful for this race.

**Contract.** No Javadoc. Every caller dereferences the result at once; the field is `volatile` with double-checked
locking, i.e. built for concurrent callers; the default branch (`9bb0335d`, `NacosServiceManager.java:53-55`) makes a null
result an error: `throw new IllegalStateException("NamingService is not initialized")`. Sequentially every call returns a
service (the old one before the shutdown, a new one after it).

**Checker artefacts.** None: one volatile field, plain interleaving, identical outcome under classic, sc and jmm; the
manager is created per invocation; the reflective factory runs as ignored sections and touches no manager state.

**Evidence.** Re-run, classic: `get() | get() ‖ shutdown() | get()` → `get(): service | get(): null ‖ shutdown(): void |
get(): service` (FAIL, 17 s); the trace reads `namingService ➜ NacosNamingService#1` at line 45, switches, runs the
whole shutdown, then reads `null` at line 48. The agent's sc and jmm logs show the same outcome.

**Default branch.** At `9bb0335d` the getter reads the field at 46, 53 and 56: a clear between 46 and 53 throws
`IllegalStateException("NamingService is not initialized")`, a clear between 53 and 56 returns `null`. The agent's claim is
correct (by reading; not run).

**Upstream.** Not found for the concurrent case. #1981, #2185 and #2283 are sequential double-shutdown NPEs
(`this.namingService.shutDown()` on a null field), fixed by the checks at 116/120 — a different bug. #4081/#4082 and PRs
#4283/#4286 (closed, not merged) are NPEs inside the Nacos client's shutdown (`NotifyCenter.INSTANCE` null).

**Severity: high.** The core accessor returns `null` instead of a service, and the caller's lookup throws (a
discovery request fails or falls back to the cache, a health check reports DOWN). The window is the registry close
(context close or restart).

## Tool gaps (step 4a)

### 1. Replay divergence on the real clock under sc/jmm — genuine, new

Agent: "an ignored `ThreadLocal.get` with a `SimpleDateFormat` constructor"; no reproducer. Two attempts:

- `tests/ToolGapIgnoredClockWriteTest.kt` (`variants`): the constructor called directly with a `SimpleDateFormat`
  guarantee, inside an ignored user method (the brief's suggestion), the agent's `ThreadLocal` shape with its three
  guarantees, and a `Calendar` time stamp in an ignored method; each followed by an `AtomicInteger` race. All PASS (sc,
  2-3 executions, exhausted; classic PASS, 14 invocations).
- `tests/ToolGapClockReplayHistoryTest.kt` (`variants`, scenario `add2 ‖ size`, the agent's minimized shape): the library
  with the agent's set and with only the `SimpleDateFormat` guarantee FAIL on tool gap 2 this time (Locale NPE); a Kotlin
  copy of the history's add (`ThreadLocal<DateFormat>` + `format(Date())` + `LinkedList`) and the copy without the list FAIL
  with the agent's error ("Expected to replay event … Write(Date@7::fastTime, -727513084485) but got … -727513084459",
  "You've caught a bug in Lincheck"); the copy without the `format` call PASSES.
- Smallest: `tests/ToolGapClockReplayMinTest.kt` (`variants`), no library code, scenario `add() ‖ read()` with
  `add() { last = SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(Date()) }` and a volatile `last`: FAIL under sc in all
  three variants — direct with the `SimpleDateFormat` guarantee, `ThreadLocal` with it, and `ThreadLocal` with **no
  guarantee at all**. The ignore() guarantees are irrelevant.

What Lincheck does wrong: the divergent write is `Date.fastTime` in `Date.<init>` (Date.java:181) ← `Calendar.getTime()`
(Calendar.java:1776) ← `SimpleDateFormat.initializeDefaultCentury()` (SimpleDateFormat.java:905-907:
`calendar.setTimeInMillis(System.currentTimeMillis()); calendar.add(Calendar.YEAR, -80);
parseAmbiguousDatesAsAfter(calendar.getTime());`). Lincheck instruments only `java.util.*`, `Thread` and `Throwable` of
`java.*` (`lincheck-src/jvm-agent/.../TransformationProfile.kt:364-373`) and replaces the clock by a constant only at an
intercepted call site (`DeterministicTimeMethodDescriptor.kt:18-21`). `java.text.SimpleDateFormat` is not instrumented,
so its `System.currentTimeMillis()` returns the real time; the value flows into instrumented `java.util` code, whose
write the event-structure checker records; the next execution writes a different value and the replay check fails.
Classic does not compare written values (its trace shows `getTimeImpl(): -727513553444`, the real clock minus 80 years).
Five shapes without the `format` call passed; what decides whether a replay meets the differing write was not isolated.
Not in `data/lincheck-issues.json`; same family as the `java.time` wall-clock pitfall of `GUIDE-RUN3.md` §6 (spotube,
`ToolGapWallClockReplayTest`), and the uninstrumented-code mechanism of L15.

The agent's description is wrong in one point: its `forClasses { it == "java.lang.ThreadLocal" }.methods("get")`
guarantee never matched (see 4), and the sc stack (`out/logs/…NacosRefreshHistoryTest.sc.log`, lines 33-58) passes
through `ThreadLocal.get` with tracking on.

### 2. `Locale.getDefault()` reads a static as null under sc/jmm — genuine, easyexcel G2

`NullPointerException: Cannot invoke "java.util.Locale.getLanguage()" because "<local13>" is null` at
`Locale.initDefault` (Locale.java:1012), inside the `SimpleDateFormat` constructor, also in single-threaded parts. This is
the easyexcel verifier's G2 (`repos/easyexcel/tests/ToolGapStaticPreRunObjectTest.kt`, new, L15/L16 family). Not re-run
separately; it struck again in `ToolGapClockReplayHistoryTest` (`library/agentSet`, `library/sdfOnly`).

### 3. Classic misses the lost count with the constructor analysed — not genuine

v1 of `FindingRefreshHistoryLostRecordTest` (`ignoreFormatAndDigest`) passed classic with 10 000 invocations, **not
exhausted** (97 s). `tests/ToolGapLoopSwitchLostRecordTest.kt` runs v1 with `loopIterationsBeforeThreadSwitch = 100` and
`loopBound = 300`: still PASS, 10 000 invocations, not exhausted (130 s). So the forced switch every 10 loop iterations
(L24 b) is not shown to be the cause. A non-exhausted pass is an incomplete search: the analysed constructor adds many
switch points before the racing `addFirst` in both threads; with it ignored (v2) classic finds the outcome in 10-20 s.
No defect shown.

### 4. The `DateFormat.format` guarantee "did not take effect" — test mistake

`methodAnalysisSectionType` matches the class predicate against `owner?.javaClass?.canonicalName ?: className`
(`lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ShadowStack.kt:126`): the receiver's runtime
class. `DateFormat.format(Date)` is called on a `SimpleDateFormat`, so `forClasses { it == "java.text.DateFormat" }`
never matches (the classic trace of `FindingRefreshHistoryReadDuringAddTest` shows `SimpleDateFormat#1.format(Date#3)`
analysed), while the first set, which names `java.text.SimpleDateFormat`, hides it (v2 trace). For the same reason the
`ThreadLocal.get` guarantee never matched the `ThreadLocal.SuppliedThreadLocal` that `ThreadLocal.withInitial` returns.
Working as implemented; at most a documentation gap (the KDoc of `forClasses` does not say the runtime class is used).
The KDocs of `ignoreTimestampAndDigest`/`ignoreFormatAndDigest` in `tests/NacosRefreshHistoryTest.kt` describe the
guarantees' effect wrongly; the finding tests are unaffected (their classic failures do not depend on the guarantees).

## Runs (10 `hunt-*` calls, no jcstress)

| # | Call | Result | Log (`out/verify-logs/`) |
|---|---|---|---|
| 1 | `hunt-compile` (two tool-gap tests added) | 9 files | — |
| 2 | `hunt-run …FindingRefreshHistoryReadDuringAddTest classic 120` | FAIL, CME (17 s) | `com.alibaba.cloud.nacos.refresh.FindingRefreshHistoryReadDuringAddTest.classic.log` |
| 3 | `hunt-run …FindingRefreshHistoryLostRecordTest classic 120` | FAIL, `[3]`/size 1 (10 s) | `com.alibaba.cloud.nacos.refresh.FindingRefreshHistoryLostRecordTest.classic.log` |
| 4 | `hunt-run FindingServiceManagerGetDuringShutdownTest classic 120` | FAIL, `get(): null` (17 s) | `FindingServiceManagerGetDuringShutdownTest.classic.log` |
| 5 | `hunt-run ToolGapIgnoredClockWriteTest variants 400` | PASS, all 5 runs (17 s) | `ToolGapIgnoredClockWriteTest.variants.log` |
| 6 | `hunt-run …ToolGapLoopSwitchLostRecordTest classicSwitch100 300` | PASS, not exhausted (130 s) | `com.alibaba.cloud.nacos.refresh.ToolGapLoopSwitchLostRecordTest.classicSwitch100.log` |
| 7 | `hunt-compile` | 10 files | — |
| 8 | `hunt-run …ToolGapClockReplayHistoryTest variants 400` | FAIL: library ×2 Locale NPE, copy ×2 replay error, copyNoFormat PASS (102 s) | `com.alibaba.cloud.nacos.refresh.ToolGapClockReplayHistoryTest.variants.log` |
| 9 | `hunt-compile` | 11 files | — |
| 10 | `hunt-run ToolGapClockReplayMinTest variants 400` | FAIL: replay error in all 3 variants (101 s) | `ToolGapClockReplayMinTest.variants.log` |

Runs 2-4 and 6 used `HUNT_JVM_ARGS=-Dsun.reflect.inflationThreshold=2147483647`, as the agent's runs did. No log
contains `VerifyError` or `Failed to retransform`. Upstream was read with GET requests only (`gh api -X GET`, raw
GitHub files); no upstream clone was kept.
