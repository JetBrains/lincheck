# Verification — apache/logging-log4j2 (log4j-core 2.26.1, log4j-api 2.26.1), JDK 17

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `FixedDateFormat.format` prints the next day's date (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 419–430, 554–607, 629–655; sharing in `InstantPatternLegacyFormatter`, `DatePatternConverter` 2.26.1 and 2.24.3; manual quote; `classic` re-run FAIL; T1 (sc/jmm false negative) analysed with one extra run; upstream 2.x/main, GitHub, JIRA |
| F2 `LazyBoolean.getAsBoolean` returns the default `false` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines 36–53; package doc; production caller `LoaderUtil.GET_CLASS_LOADER_DISABLED` and its effect; `jmm`/`sc`/`classic` re-run FAIL; upstream |
| F3 `Lazy.pure` publishes through a plain field (BUG-JMM-WEAK) | **BY-DESIGN** | source lines 143–159; no caller in log4j-api/core; package doc; litmus files checked (JAM21 and Arm Sometimes, x86 Never); `jmm` FAIL / `sc` PASS re-run |
| F4 `Lazy.lazy(...).set` lost during the first `value()` (BUG-SC) | **BY-DESIGN** | source lines 96–126; only `set` caller is a test hook; package doc; `classic` re-run FAIL |

The package of F2–F4 is documented as internal:
"Internal utility classes for the Log4j 2 API. Note that the use of any classes in this package is not supported.
There are no guarantees for binary or logical compatibility in this package."
(`sources/org/apache/logging/log4j/util/package-info.java:19-20`).
So F2–F4 count only through a production caller that exposes the effect.
F2 has one (`LoaderUtil`); F3 and F4 have none.

## F1. `FixedDateFormat.format` prints the next day's date for a time just before midnight

**Source** (`sources/org/apache/logging/log4j/core/util/datetime/FixedDateFormat.java`), confirmed:
- 419–420: `midnightToday`, `midnightTomorrow` are `volatile long`; 429–430: `cachedDate` (`char[]`) and
  `dateLength` are plain. The comment at 423–428 claims that "changes to cachedDate in one thread are visible to
  other threads" because of the volatile write after and the volatile read before.
- 554–559 `millisSinceMidnight`: volatile reads of both midnights (555); `updateMidnightMillis` only when the time is
  outside the cached day (556); then `currentTime - midnightToday` (558, a second volatile read).
- 561–571: re-check (562), `synchronized (this)` (563), `updateCachedDate` first (564: plain writes of
  `cachedDate` at 604 and `dateLength` at 605), then the volatile midnights (565, 566), each computed with a new
  `Calendar` (`calcMidnightMillis`, 573–582).
- 637–655: `format` takes `millisSinceMidnight` (643), then `writeDate` copies the plain `cachedDate`/`dateLength`
  without the lock (652–653).
- A thread whose time lies in the old day (23:59:59.999) passes the check at 555 with the old midnights, never takes
  the lock and copies whatever `cachedDate` holds. The piggybacking argument of 423–428 only covers a reader that
  sees the *new* midnights. The updater writes the new date text (604) before the new midnights (565–566), so a
  reader in between mixes the two days. Plain interleaving, no reordering needed.

**Who shares one instance.**
2.26.1: `DatePatternConverter` holds one `InstantFormatter` (`pattern/DatePatternConverter.java:52, 56`) and calls it
from every logging thread (210). With `log4j2.instantFormatter=legacy`
(`util/internal/instant/InstantPatternFormatter.java:42-43`), `build()` returns an `InstantPatternLegacyFormatter`
(125–127) that wraps one `FixedDateFormat` (`InstantPatternLegacyFormatter.java:58`); only the `char[]` buffer is per
thread (64–73), and `formatInstant` goes through the same `format(long, char[], int)` (`FixedDateFormat.java:615-617`).
The option is documented: "legacy — Enables the usage of legacy formatters (i.e., FixedDateFormat and FastDateFormat)"
(https://logging.apache.org/log4j/2.x/manual/systemproperties.html, `log4j2.instantFormatter`).
2.24.3 and earlier (`out/upstream/rel-2.24.3-DatePatternConverter.java`): without thread locals,
`formatWithoutThreadLocals` (326–336) builds a `CachedTime` (161–171) whose constructor calls the converter's one
`formatter`, a `FixedFormatter` over one `FixedDateFormat` (96–110). Thread locals are off by default in Web-app mode
("log4j2.enableThreadlocals … Default value false if Web-app mode is enabled", systemproperties page;
`Constants.java:65-66`, the same in 2.26.1 and in 2.24.3, `out/verify-upstream/rel-2.24.3-Constants.java`), so in those releases every web application with a fixed `%d`
pattern shares the instance.

**Contract.** "Date — Outputs the instant of the log event" (https://logging.apache.org/log4j/2.x/manual/pattern-layout.html,
section Date). `FixedDateFormat` itself is deprecated and "assumed to be internal" since 2.25.0 (line 31), but it is
the documented legacy `%d` formatter, it is shared by Log4j itself, and its own comment (423–428) and lock (563) show
it is meant for concurrent use. A sequential order always gives `2026-12-08 23:59:59,999` (run second, the reader's
time is below the new `midnightToday` and it moves the cache back).

**Checker artefacts.** None: the failure is from `classic`, which runs real code on real memory and only controls
thread switches. The switch falls inside JDK code (`Calendar.getInstance` → `LocaleProviderAdapter.getAdapter`), a
point where a real thread can be preempted; on two cores no preemption is needed. The formatter is created per
invocation in the test constructor; class initialisation and `FastDateFormat`'s static cache are warmed up outside.

**Evidence.** `verify-logs/FindingFixedDateFormatMidnightTest.classic.log`: FAIL in 15.7 s,
`formatBeforeMidnight(): 2026-12-09 23:59:59,999 | formatMidnight(): 2026-12-09 00:00:00,000`; the detailed trace shows
Thread 2's `cachedDate = CharArray#2` (604), then Thread 1 reading `midnightTomorrow ➜ 1796774400000`,
`midnightToday ➜ 1796688000000` (555, 558) and `cachedDate ➜ CharArray#2` (652–653), then Thread 2's
`midnightToday = 1796774400000` (565). Same as the agent's log.

**Severity: high** — the core formatting operation returns a wrong result: a log line of 8 December carries the date of
9 December.

**Upstream.** Not found: GitHub issues (`FixedDateFormat midnight` → only #2943, a DST bug; `FixedDateFormat race` →
none) and ASF JIRA LOG4J2 (19 issues mention `FixedDateFormat`, none is this race). The `2.x` branch has the same
`FixedDateFormat.java` (`out/verify-upstream/2.x-FixedDateFormat.java`, identical); `main` (3.x) has no
`FixedDateFormat` (HTTP 404). 2.26.1 is the newest 2.x release on Maven Central.

### T1. The experimental checker's false negative on this scenario

`out/logs/FindingFixedDateFormatMidnightTest.sc.log`: PASS, `#Total invocations = 1`, `#Events per exec graph = 3364`,
`#Events per event struct = 3364`, `#Discarded early = 0`. The event structure never held a single event outside the
first execution: no alternative reads-from was even created. This is not a scenario with only one execution (the
reader's reads of `midnightToday`, `midnightTomorrow`, `cachedDate` and `dateLength` each race with the writer's
writes), and no read of the race lies inside an ignored or untracked section (the classic trace shows all of them as
tracked `FixedDateFormat` accesses; the experimental profile instruments `org.apache.logging.*` and `java.util.*`).

What decides the outcome is the thread order. The experimental scheduler never switches outside a replay
(`EventStructureStrategy.kt:385-413`) and runs the first switchable thread (`:415-446`): the scenario's Thread 1 runs
on T0, which forks T1 (`FindingLazyBooleanStaleDefaultTest.sc.log`: `T0:3 ThreadFork [1]`, `T1:1 ThreadStart^rsp
senders: T0:3`). In the agent's test Thread 1 is the reader, so it runs to the end before the writer starts, and the
failing execution needs backward revisits (the writer's later writes offered to the reader's earlier reads). None was
created.

My one re-run swaps the threads (`tests/VerifyFixedDateFormatWriterFirstTest.kt`, writer first;
`verify-logs/VerifyFixedDateFormatWriterFirstTest.sc.log`). Now the structure gets 7 events beyond the first execution
(6245 vs 6238), but the first execution already returns a result that no execution can produce:
`formatMidnight(): 2026-12-09 00:00:00,000 | formatBeforeMidnight(): 2026-12-08 00:00:00,000`.
The time printed for `MIDNIGHT - 1` is `MIDNIGHT - 1 - midnightToday` (line 558). That is 86,399,999 ms (23:59:59,999) or
−1 ms (`00:00:00,00/`, lines 696–704) for the two midnights the field can hold, never 0.
Then the replay that collects the trace leaves the recorded path inside the JDK's locale-provider cache
(`Expected to replay event with label [0, 27] Read^req(Locale@11::hashCodeValue) but got
Read^req(ConcurrentHashMap@34::table)` at `ConcurrentHashMap.get` ← `LocaleProviderAdapter.getAdapter` ←
`Calendar.getInstance`), with 14 such errors and 273,998 `Check failed.` lines. So on this code the experimental
checker gives a false negative in one thread order and a false failure in the other.

Catalogued defects: the replay divergence has the shape of L29 (trace collection fails with replay errors), in JDK
state the experimental profile does not instrument (`sun.*` is not transformed, `TransformationProfile.kt:493-497`;
the shape of L15/L20). No catalogued defect covers the missing backward revisits.
A hypothesis from reading the code, not verified: `EventStructure.createEvent` makes every write depend on the
allocation event of the object whose number equals the written value, primitive values included
(`EventStructure.kt:551-552, 560`, `getAllocation(writeValue.toInt())`). The writer's `Calendar` code writes many
small integers, and the reader allocates its result `String` (`FixedDateFormat.java:632`) after all its reads. If one
of those integers equals that object's number, every later write of the writer is causally after the reader's reads.
Then every revisit is dropped by `isCausalityViolated` (`EventStructure.kt:654-671`).
Shortest reproduction from the logs:
`HUNT_JVM_ARGS=-Dlincheck.logLevel=INFO bin/hunt-run repos/log4j2 FindingFixedDateFormatMidnightTest sc`
(PASS, 1 invocation, struct = graph = 3364) and the same for `VerifyFixedDateFormatWriterFirstTest sc` (FAIL with the
impossible result and the replay errors). The verifier's log of the second run was cut from 251 MB to its first 190
lines and its final report; the note in the file gives the counts.

## F2. `LazyBoolean.getAsBoolean()` returns the default `false` to one of two concurrent first callers

**Source** (`sources/org/apache/logging/log4j/util/LazyBoolean.java`), confirmed: `initialized` and `value` are
volatile (29–30). `getAsBoolean` copies both before the lock (38–39). A thread that waits at `lock.lock()` (41) while
the other thread runs the supplier finds `initialized == true` (43), skips the supplier, and returns the copy from
line 39 (52), which is the field's default `false`. The local is refreshed only at 45. Plain interleaving.

**Contract and caller.** `LazyBoolean` has no Javadoc beyond `@since 2.22.0` (24), and its package is internal (quote
above). The finding stands through its only production use, the static
`LoaderUtil.GET_CLASS_LOADER_DISABLED` (`util/LoaderUtil.java:59-80`). Its supplier returns `true` when a security manager
denies Log4j `getClassLoader` (60–78). `LoaderUtil.getThreadContextClassLoader` documents the consequence: "If this
class does not have the runtime permission `getClassLoader`, then the only ClassLoader this attempts to look up is
the loader behind this class" (136–139). A thread that loses the first-call race gets `false`. It then asks for the
thread context class loader through `runPrivileged(TCCL_GETTER)` (148) instead of returning Log4j's loader. It calls
`Thread.getContextClassLoader()` in `getClassLoader(Class, Class)` (104–106) and `ClassLoader.getSystemClassLoader()` in
`findUrlResources` (475), the calls the check exists to avoid. Depending on the security policy, such a call throws
a `SecurityException`, or (at 148–150) the lookup returns `null`. These downstream effects are derived from the source;
they were not run. The sibling `Lazy.lazy` promises that "all threads will see the same published value when this returns"
(`Lazy.java:62-64`); `LazyBoolean` returns a value its supplier never computed.

**Checker artefacts.** None: the failure reproduces under `classic` (real memory, a lock wait), with a fresh
`LazyBoolean` and a named supplier class per invocation.

**Evidence.** Re-run: `verify-logs/FindingLazyBooleanStaleDefaultTest.{jmm,sc,classic}.log` all FAIL with
`get(): true | get(): false`; the classic trace shows Thread 2 reading `initialized ➜ false`, `value ➜ false` (38–39),
blocking in `lock.lock()`, Thread 1 writing `value = true`, `initialized = true`, and Thread 2 then reading
`initialized ➜ true` and returning `false`.

**Severity: high** — the class's only operation returns a wrong result (a value the supplier never computes). In
Log4j this happens only when the supplier answers `true`, i.e. under a security manager that denies `getClassLoader`,
and only for a thread that races the first call. That limits how often it happens, not what goes wrong.

**Upstream.** Not found: GitHub issues `LazyBoolean` → only #1964 (Java 17 build work); JIRA none. `2.x` has the same
`LazyBoolean.java` (`out/verify-upstream/2.x-LazyBoolean.java`, identical); `main` has no `LazyBoolean` (404).

## F3. `Lazy.pure` publishes through a plain field — BY-DESIGN

**Source**, confirmed: `PureLazy.value` (`LazyUtil.java:152-159`) reads the plain field `value` (145, 153), runs the
supplier (155) and stores the result with a plain write (156). Unsafe publication of whatever the supplier built.

**Callers.** None in log4j-api or log4j-core 2.26.1: `Lazy.pure` appears only at its declaration (`Lazy.java:90-93`);
all production `Lazy` fields use `Lazy.lazy` (`PropertiesUtil.java:68-69`, `Log4jProvider.java:88-89`,
`BasicContextSelector.java:32`, `ClassLoaderContextSelector.java:57`, `ThreadDumpMessage.java:44`). The class is in the
internal package. Verdict: **BY-DESIGN — internal class, no caller exposes it.**

**Hardware check (for the record).** `herd/PureLazyPublish.java.litmus`: JAM21 Sometimes (plain on both sides).
`herd/PureLazyPublish.litmus` is right for HotSpot on AArch64 (`herd/README.md`, addendum §B1). The writer's `new int[2]`
gets its allocation barrier (`DMB ISHST`) before the slot store, and no allocation lies between the slot store and the
publishing `STR`. `TableSupplier.get`, its bridge and `wrapNull` return with `areturn`, so the interpreter's barrier at
`return` of a `void` method does not apply. The reader loads through an address dependency. Result: Arm Sometimes.
The control with the slot store before the barrier is Never; x86-TSO is Never (all four re-run by the verifier with
`bin/hunt-herd` and `herd7 -model x86tso-mixed.cat`, same answers as `out/logs/herd.txt`). Had a caller published a filled
table this way, the class would be BUG-JMM-WEAK. Re-run: `verify-logs/FindingPureLazyUnsafePublicationTest.jmm.log`
FAIL (`T1:10 Read^rsp Plain int[]#4[0] read=0` after `T1:6` read the published reference), `.sc.log` PASS.

## F4. `Lazy.lazy(...).set` lost during the first `value()` — BY-DESIGN

**Source**, confirmed: `SafeLazy.value` (`LazyUtil.java:106-121`) reads the volatile field (107), locks (109), re-reads
(111), runs the supplier (113) and stores its result (114); `set` is a lone volatile write without the lock (124–126),
so a `set` between 111 and 114 is overwritten.

**Callers.** The only production call of `Lazy.set` is `Log4jProvider.resetThreadContextMap()`
(`core/impl/Log4jProvider.java:146-149`, commented "Used in tests", package-private, not called from any main source of
log4j-api or log4j-core). The `set` Javadoc says only "Sets this lazy value to the provided value" (`Lazy.java:55-60`).
Verdict: **BY-DESIGN — internal class, no caller exposes it.** Re-run:
`verify-logs/FindingSafeLazyLostSetTest.classic.log` FAIL (`first(): 7 | set(5): void`, then `first(): 7`).

## Runs made by the verifier (6 `hunt-*` calls, all with `HUNT_LOG_DIR=repos/log4j2/out/verify-logs`)

| Call | Result |
|---|---|
| `hunt-compile repos/log4j2 repos/log4j2/tests/VerifyFixedDateFormatWriterFirstTest.kt` | compiled |
| `hunt-run … FindingFixedDateFormatMidnightTest classic 120` | FAIL, 15,745 ms |
| `HUNT_JVM_ARGS=-Dlincheck.logLevel=INFO hunt-run … VerifyFixedDateFormatWriterFirstTest sc 120` | FAIL (impossible result, replay errors), 58,529 ms |
| `hunt-run-class … FindingLazyBooleanStaleDefaultTest 120` | jmm FAIL 22,092 ms; sc FAIL 22,416 ms; classic FAIL 12,610 ms |
| `hunt-run-class … FindingPureLazyUnsafePublicationTest 120` | jmm FAIL 12,391 ms; sc PASS 9,969 ms |
| `hunt-run … FindingSafeLazyLostSetTest classic 120` | FAIL, 13,895 ms |

Upstream copies fetched by GET: `out/verify-upstream/2.x-{FixedDateFormat,LazyBoolean,LazyUtil}.java`, `out/verify-upstream/rel-2.24.3-Constants.java`,
`out/verify-upstream/docs/{pattern-layout,systemproperties}.html`.
Edited: `explanations/F1.md` (manual quote, pre-2.25 sharing, checker note), `explanations/F2.md` (package status,
caller contract and effect), `stories/F2.json` (lock column); both stories pass `--check-story`.
`explanations/F3.md`, `F4.md` and `stories/F3.json`, `F4.json` were left as the agent wrote them; with a BY-DESIGN verdict
they are not findings.
