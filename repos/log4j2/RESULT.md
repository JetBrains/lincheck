# apache/logging-log4j2 — org.apache.logging.log4j:log4j-core:2.26.1, org.apache.logging.log4j:log4j-api:2.26.1

JDK 17. Scout mode of the second run: 12 of 18 `hunt-*` calls used
(2 fetches, 1 compile, 6 `hunt-run-class`, 3 single `hunt-run`); herd7 runs in `out/logs/herd.txt`.
log4j-api is log4j-core's API module from the same repository (already on the classpath);
its sources were fetched with a second `hunt-fetch` because three of the four structures live there.

## Scope
Chosen, in the order of `GUIDE.md` §3a:

- `org.apache.logging.log4j.core.util.datetime.FixedDateFormat` (core) — a racy cache: the formatted date
  (`cachedDate`, `dateLength`, `dstOffsets`) lives in plain fields, the day boundaries in two volatile longs,
  updates run under `synchronized (this)`, reads run without it (`FixedDateFormat.java:419-430, 554-571, 637-655`).
  Deprecated since 2.25.0 ("assumed to be internal", line 31), but still the formatter of PatternLayout's `%d`
  with `log4j2.instantFormatter=legacy`, where one instance is shared by all threads.
- `org.apache.logging.log4j.util.LazyBoolean` (api) — double-checked lazy boolean, a lock and two volatiles.
- `org.apache.logging.log4j.util.LazyUtil$PureLazy` (api, created by `Lazy.pure`) — racy single-check lazy
  value through a plain field.
- `org.apache.logging.log4j.util.LazyUtil$SafeLazy` (api, created by `Lazy.lazy`) — double-checked locking with a
  volatile field; used by core (`Log4jProvider.java:88-89`, `BasicContextSelector.java:32`,
  `ClassLoaderContextSelector.java:57`). Tested as the twin control of `PureLazy` and for its `set`.

Threading contracts: none of the four has a Javadoc sentence saying "thread-safe". The concurrent use is evident:
`FixedDateFormat` reasons about cross-thread visibility in its field comment (lines 423-428) and is shared by
`InstantPatternLegacyFormatter` (lines 58, 64-73: only the char buffer is per thread). `LazyBoolean` is the static
`LoaderUtil.GET_CLASS_LOADER_DISABLED` (`LoaderUtil.java:59`). `Lazy.lazy`: "The supplier is guaranteed to only be
invoked by at most one thread, and all threads will see the same published value when this returns"
(`Lazy.java:62-64`). `Lazy.pure`: "The supplier may be invoked more than once, and the return value should be a
purely computed value as the result may be a different instance each time. This is useful for building cache tables
and other pure computations" (`Lazy.java:86-88`). The package `org.apache.logging.log4j.util` is documented as
"Internal utility classes ... the use of any classes in this package is not supported" (`package-info.java`).

Left out (read, not tested):
- `config.AppenderControlArraySet` (the brief's first starting point): copy-on-write array swapped by CAS on a
  volatile field — volatile/CAS only (§3a item 4, cannot differ between `sc` and `jmm`), textbook retry loops over
  immutable snapshots, and its copies come from `Arrays.copyOf`, which the checker does not see (addendum B3).
  The four-structure budget went to plain-field code.
- `util.internal.instant.InstantPatternDynamicFormatter` (the default `%d` formatter since 2.25): an
  `AtomicReference` CAS of an immutable holder with final fields; `InstantPatternThreadLocalCachedFormatter`:
  thread-local. `pattern.DatePatternConverter` in 2.26.1 only delegates to them.
- `filter.BurstFilter`: `DelayQueue` + `ConcurrentLinkedQueue`, with `System.nanoTime()` inside `LogDelay`
  (not injectable); its plain `expireTime` is written before `history.add` and read under the queue's lock.
- `AbstractLifeCycle` (one volatile `state`), `appender.AbstractManager` (static registry under a static lock:
  static state survives between explored executions, addendum B3), `filter.TimeFilter` (two volatiles updated under
  `synchronized`), `config.AwaitCompletionReliabilityStrategy` / `LockingReliabilityStrategy` (atomics, locks,
  timed `Condition.await`), `RoutingAppender`'s route controls (need a full `Configuration`), `CachedClock` /
  `CoarseCachedClock` (static singletons with a background thread), rolling-file managers (files),
  `MarkerManager.Log4jMarker` (copy-on-write under `synchronized`), `InternalLoggerRegistry` (weak references).

No structure of the first run (JCTools, Agrona, ConcurrentLinkedHashMap copies) is carried by these artifacts.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| FindingFixedDateFormatMidnightTest | org.apache.logging.log4j.core.util.datetime.FixedDateFormat | custom: `format(23:59:59.999)` ‖ `format(00:00:00.000)`, cache on the earlier day | FAIL | PASS (1 execution explored) | PASS (false negative) | BUG-SC (F1); sc/jmm TOOL-GAP (T1) |
| FixedDateFormatInOrderTest | org.apache.logging.log4j.core.util.datetime.FixedDateFormat | custom: `format(00:00:00.000)` ‖ `format(00:00:00.001)`, cache on the earlier day | PASS | not run | not run | NO-FINDING (classic; see H1) |
| FindingLazyBooleanStaleDefaultTest | org.apache.logging.log4j.util.LazyBoolean | custom: `get` ‖ `get` on a fresh value | FAIL | FAIL | FAIL | BUG-SC (F2) |
| LazyBooleanTest | org.apache.logging.log4j.util.LazyBoolean | `get`, `set(b)`; 8 random scenarios | PASS | TIMEOUT | TIMEOUT | NO-FINDING (weak, see Notes); TOOL-GAP (T2) |
| FindingPureLazyUnsafePublicationTest | org.apache.logging.log4j.util.LazyUtil$PureLazy (`Lazy.pure`) | custom: `value()[0]` ‖ `value()[0]` | not run | PASS | FAIL | BUG-JMM-WEAK (F3) |
| SafeLazyPublicationTest | org.apache.logging.log4j.util.LazyUtil$SafeLazy (`Lazy.lazy`) | custom: `value()[0]` ‖ `value()[0]`; `value()[0]` ‖ `isInitialized`, `value()[0]` | not run | not run | PASS | NO-FINDING (twin control of F3) |
| FindingSafeLazyLostSetTest | org.apache.logging.log4j.util.LazyUtil$SafeLazy (`Lazy.lazy`) | custom: `value()[0]` ‖ `set([5,5])`, then `value()[0]` | FAIL | FAIL | FAIL | BUG-SC (F4) |

Run settings: custom scenarios with 10,000 invocations (2,000 for `FixedDateFormat`, whose tests also raise
`loopBound` to 2000 and `loopIterationsBeforeThreadSwitch` to 1000 because the `Calendar` code has loops of a few
dozen iterations, defects L24/L32); `LazyBooleanTest` 8 random scenarios × 1000 invocations, 2 threads × 2
operations, 1 before, 1 after. Checker timeout 120 s. `FindingFixedDateFormatMidnightTest.classic` and
`FixedDateFormatInOrderTest.classic` were run explicitly (`hunt-run … classic 120`, addendum B2);
`FindingFixedDateFormatMidnightTest.sc` was run with `-Dlincheck.logLevel=INFO` to get the exploration statistics.

## Findings

### F1. `FixedDateFormat.format` prints the next day's date for a time just before midnight — BUG-SC
- Test: `tests/FindingFixedDateFormatMidnightTest.kt` (helpers in `tests/FixedDateFormatInOrderTest.kt`),
  log: `out/logs/FindingFixedDateFormatMidnightTest.classic.log`.
- Scenario and results (`yyyy-MM-dd HH:mm:ss,SSS`, UTC; the constructor formats `MIDNIGHT − 2`, so the cache holds
  2026-12-08; `MIDNIGHT` = 2026-12-09T00:00:00Z = 1796774400000):

  | Thread 1 | Thread 2 |
  |---|---|
  | formatBeforeMidnight(): 2026-12-09 23:59:59,999 | formatMidnight(): 2026-12-09 00:00:00,000 |

  Sequentially Thread 1 always gets `2026-12-08 23:59:59,999` (run second, its time is below the new
  `midnightToday` and it moves the cache back first, line 555).
- Explanation: `millisSinceMidnight` compares the time with the volatile `midnightTomorrow`/`midnightToday`
  (`FixedDateFormat.java:555`) and takes the lock only when the time lies outside the cached day (lines 556, 563).
  The updater writes the plain `cachedDate`/`dateLength` first (lines 604-605) and the volatile midnights only after
  computing them with a `Calendar` (lines 565-566). Thread 1, whose time lies in the old day, reads the old
  midnights (lines 555, 558), so it computes 23:59:59.999, and then copies the plain `cachedDate` without the lock
  (lines 652-653) — already Thread 2's `"2026-12-09 "`. The piggybacking argument of the comment at lines 423-428
  holds only for a reader that sees the *new* midnights; a reader of the old day gets whatever `cachedDate` holds.
  Plain interleaving, one thread switch inside Thread 2's update (the classic trace switches inside
  `Calendar.getInstance` at line 565). The same race has other outcomes in other interleavings, derived from the
  code and not shown by the run (the checker stops at the first failure): Thread 1 reading `midnightToday` before the
  update at line 555 and after it at line 558 gets −1 ms and prints `2026-12-09 00:00:00,00/`; an old-day thread
  moving the cache back while a new-day thread is between lines 558 and 652 makes the latter print
  `2026-12-08 00:00:00,000`.
- Contract: no Javadoc sentence; the evident one is the field comment ("changes to cachedDate in one thread are
  visible to other threads", lines 423-428), the `synchronized (this)` update (line 563) and the sharing of one
  instance by all threads in `InstantPatternLegacyFormatter` (lines 58, 64-73), which `InstantPatternFormatter`
  selects for `log4j2.instantFormatter=legacy` (`InstantPatternFormatter.java:42-43, 125-127`); `format` itself
  promises nothing but a function of its argument (`millisSinceMidnight` Javadoc, lines 544-550). In 2.24.3 (read
  upstream, `out/upstream/rel-2.24.3-DatePatternConverter.java`) one `FixedDateFormat` per converter was shared by all
  threads when thread locals are disabled (`formatWithoutThreadLocals`, lines 326-336, and `CachedTime`, line 169),
  the default for web applications (`log4j2.enable.threadlocals` defaults to `!IS_WEB_APP`,
  `org/apache/logging/log4j/util/Constants.java:65-66` of 2.26.1).
- Hardware: an interleaving bug, no reordering needed; jcstress not applicable (not store buffering).
- Upstream: not found. GitHub issues mentioning `FixedDateFormat` (17; #2943 is a DST bug) and ASF JIRA LOG4J2
  (19 issues) have nothing on this race. Branch `2.x` has the same `FixedDateFormat.java` as 2.26.1
  (`out/upstream/2.x-FixedDateFormat.java`); `main` has no `FixedDateFormat`.
- Confidence: high that the behaviour is real (classic trace, every step matched to a source line); medium on
  impact: since 2.25.0 the class is reached only in legacy mode, and the window is a single thread switch at the
  first formatting of a new day.

### F2. `LazyBoolean.getAsBoolean()` returns the default `false` to one of two concurrent first callers — BUG-SC
- Test: `tests/FindingLazyBooleanStaleDefaultTest.kt`, logs: `out/logs/FindingLazyBooleanStaleDefaultTest.{classic,sc,jmm}.log`.
- Scenario and results (fresh `LazyBoolean(() -> true)`):

  | Thread 1 | Thread 2 |
  |---|---|
  | get(): true | get(): false |

- Explanation: `getAsBoolean` copies the volatile `value` into a local before the lock (`LazyBoolean.java:39`). A
  thread that waits for the lock (line 41) while the other thread computes the value finds `initialized` = `true`
  under the lock (line 43), skips the supplier and returns its stale local (line 52) — the field's default `false`.
  The local is refreshed only in the branch that runs the supplier (line 45). Plain interleaving.
- Contract: `LazyBoolean` has no Javadoc beyond `@since 2.22.0` (line 24); its object counterpart `Lazy.lazy`
  promises "all threads will see the same published value when this returns" (`Lazy.java:62-64`). A lazy value
  that returns something its supplier never computed breaks the evident contract. Its only user,
  `LoaderUtil.GET_CLASS_LOADER_DISABLED` (`LoaderUtil.java:59`, read at lines 104, 148, 170, 475), answers `true`
  only under a security manager that denies `getClassLoader`; the losing thread then takes the "allowed" branch at
  line 148.
- Hardware: interleaving bug; jcstress not applicable.
- Upstream: not found (GitHub issues: one unrelated hit, #1964; JIRA: none). `2.x` has the same file; `main` has no
  `LazyBoolean`.
- Confidence: high on the behaviour; medium on the contract (undocumented internal class) and low on impact (needs a
  restrictive security manager, deprecated since Java 17).

### F3. `Lazy.pure` publishes the computed value through a plain field: a reader sees another thread's table with default contents — BUG-JMM-WEAK
- Test: `tests/FindingPureLazyUnsafePublicationTest.kt`, log: `out/logs/FindingPureLazyUnsafePublicationTest.jmm.log`
  (`sc` PASS: `out/logs/FindingPureLazyUnsafePublicationTest.sc.log`).
- Scenario and results (supplier fills `int[2]` with 7, 8 in a loop):

  | Thread 1 | Thread 2 |
  |---|---|
  | first(): 7 | first(): 0 |

- Explanation: `PureLazy.value` reads the plain field `value` (`LazyUtil.java:145, 153`), runs the supplier and
  stores the result with a plain write (line 156). In the graph Thread 1 writes the slots (`T0:12`, `T0:13`, plain)
  and the reference (`T0:14`, plain); Thread 2 reads the reference (`T1:6`, `rf: T0:14`) and slot 0 from the
  allocation (`T1:10`, `read=0`, `rf: T0:11`). Unsafe publication (message passing with plain accesses on both sides).
  The strict twin `SafeLazy` declares the field volatile (line 99) and passes the same scenario
  (`SafeLazyPublicationTest`, `jmm` PASS).
- herd7: `herd/PureLazyPublish.java.litmus` JAM21 Sometimes; `herd/SafeLazyPublishTwin.java.litmus` JAM21 Never;
  `herd/PureLazyPublish.litmus` Arm Sometimes (allocation barrier `DMB ISHST` before the slot store, plain `STR`s,
  address-dependent reader); `herd/PureLazyPublish-folded.litmus` Arm Never (control: barrier between slot store and
  publication, as when C2 folds a constant store into the allocation); `herd/PureLazyPublish.x86-litmus` x86-TSO Never.
- Contract: `Lazy.java:86-88` allows a different instance per call and recommends the method "for building cache
  tables"; it does not allow a reader to see an instance before its contents, and a table filled by the supplier is
  that use case. No Log4j code calls `Lazy.pure`, and the package is documented as internal.
- Hardware: needs store-store reordering on the writer side: not on x86 (TSO, herd Never); allowed by the Arm model
  for HotSpot's instructions when the table is filled after its allocation (a loop, or C1/interpreter code).
  jcstress not run (not store buffering).
- Upstream: not found; `2.x` has the same `LazyUtil.java`; `main` has none.
- Confidence: high that JAM21 and Arm allow it; low on impact (no caller) and medium on the contract.

### F4. `Lazy.lazy(...).set(x)` is lost when it runs during the first `value()` — BUG-SC
- Test: `tests/FindingSafeLazyLostSetTest.kt`, logs: `out/logs/FindingSafeLazyLostSetTest.{classic,sc,jmm}.log`.
- Scenario and results (supplier builds `[7, 8]`):

  | Thread 1 | Thread 2 |
  |---|---|
  | first(): 7 | set(5): void |
  | first(): 7 (after) | |

- Explanation: `SafeLazy.value` reads the volatile field (`LazyUtil.java:107`), locks (109), reads it again (111),
  runs the supplier (113) and stores the result (114). `set` is one volatile write without the lock (line 125); a
  `set` between lines 111 and 114 is overwritten after it returned. Plain interleaving (classic trace: switch after
  `supplier.get()`).
- Contract: "Sets this lazy value to the provided value" (`Lazy.java:55-60`); "all threads will see the same
  published value when this returns" (lines 62-64). `LazyBoolean.setAsBoolean` takes the lock for the same purpose
  (`LazyBoolean.java:55-64`). Log4j calls `set` only in a test hook (`Log4jProvider.java:146-148`,
  `threadContextMapLazy.set(null)`).
- Hardware: interleaving bug; jcstress not applicable.
- Upstream: not found; `2.x` has the same `LazyUtil.java`.
- Confidence: high on the behaviour; low on impact.

## Tool gaps and limitations met
- **T1 (false negative, new).** For `FindingFixedDateFormatMidnightTest` the event-structure checker explored exactly
  one execution and reported PASS under `jmm` and `sc` — `out/logs/FindingFixedDateFormatMidnightTest.sc.log`:
  `#Total invocations = 1`, `#Events in exec graph (max) = 3364` — while `classic` finds F1 in a 16-second run.
  The executions differ only in which writes Thread 1's reads of `midnightToday`, `midnightTomorrow` and `cachedDate`
  see, so one execution cannot be the whole space. The cause was not analysed (no reproducer in scout mode).
  Candidates: the JDK `Calendar`/locale-provider code that runs inside the update (objects allocated in
  uninstrumented `sun.util` code, defects L15/L16), or the size of the execution. `FixedDateFormatInOrderTest` was
  therefore not run under `sc`/`jmm`.
- **T2 (timeout).** `LazyBooleanTest` `sc` and `jmm` timed out at 120 s in random scenario 7 of 8; every operation
  takes a `ReentrantLock` (defect L26). `classic` passed.
- **T3 (blind spot, known L21).** `FixedDateFormat.updateCachedDate` fills its new `char[]` inside
  `String.toCharArray` (line 604), JDK code the checker does not instrument, so no checker can show a reader seeing
  that array before its contents (hypothesis H1 below).
- Precaution, not a failure: the `FixedDateFormat` tests raise the loop bounds (L24, L32) and warm up class
  initialisation and `FastDateFormat`'s static cache outside the checker (`warmUpFixedDateFormat`).

## Notes
- `LazyBooleanTest` is weak: with one operation before the parallel part, and both `get` and `set` initialising the
  value, its random scenarios never reach the first-initialisation race of F2; its `classic` PASS covers only `get`/
  `set` on an initialised value. Not re-run (budget); F2's custom scenario covers the race.
- **H1, hypothesis, not a candidate.** Two threads that format the first events of a new day can both update the
  cache (the check at line 562 is outside the lock). The first updater then formats and copies `cachedDate`
  (lines 652-653) while the second updater stores its own freshly filled array there (line 604). If the first
  updater's volatile read of `midnightToday` (line 558) returns its own write, nothing orders the second updater's
  `toCharArray` writes before that copy. herd: `herd/FixedDateFormatTwoUpdaters.java.litmus` JAM21 Sometimes,
  `herd/FixedDateFormatTwoUpdaters.litmus` Arm Sometimes. Lincheck cannot show it (T3), so it is not reported as a
  candidate; `FixedDateFormatInOrderTest`'s classic PASS says nothing about it.
- Upstream copies used for the checks above are in `out/upstream/` (GET requests to raw.githubusercontent.com).
