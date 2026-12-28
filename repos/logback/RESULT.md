# qos-ch/logback — ch.qos.logback:logback-core:1.6.8, ch.qos.logback:logback-classic:1.6.8

JDK 17 (default). `slf4j-api` 2.0.19 came in as a dependency of logback-classic. Second run, scout mode:
13 `hunt-*` calls (1 fetch, 2 compiles, 10 test runs), no jcstress (no store-buffering candidate).

## Scope
logback has no `Unsafe`, `VarHandle`, field updater or relaxed atomic access (`grep` over `sources/` for
`lazySet|putOrdered|setRelease|setOpaque|getAcquire|getOpaque|getPlain|weakCompareAndSet|VarHandle|FieldUpdater`
finds nothing). Its shared state on the logging hot path is plain fields read without locks, and caches that sit on
top of JDK concurrent collections. I chose the four structures that every logging call goes through, or that
coordinate threads with atomics:

1. `ch.qos.logback.core.util.COWArrayList` — a copy-on-write list with a cached array (plain field `ourCopy`,
   flag `fresh` in an `AtomicBoolean`): a flag-then-check protocol (§3a, items 2 and 3).
   Documented as "A GC-free lock-free thread-safe implementation of the {@link List} interface"
   (`COWArrayList.java:25`).
2. `ch.qos.logback.core.spi.AppenderAttachableImpl` — the appender list of every `Logger`, a `COWArrayList`
   iterated on every event. `Logger.java:90`: "4) AppenderAttachableImpl is thread safe".
3. `ch.qos.logback.core.util.BatchedFixedIntervalInvocationGate` (new in 1.6.3) — token accounting with two atomics.
   "Token accounting and the lull deadline use atomics so concurrent callers share one batch"
   (`BatchedFixedIntervalInvocationGate.java:32-33`). The caller passes the time, so the test is deterministic.
4. `ch.qos.logback.classic.Logger` with `LoggerContext` — effective-level propagation (`synchronized` `setLevel` /
   `handleParentLevelChange`, plain `effectiveLevelInt` read without a lock) against child creation in
   `LoggerContext.getLogger`; and the plain field `aai` that `addAppender` sets under the logger's monitor and
   `callAppenders` reads without one (`Logger.java:72-92`, `222-227`, `270-276`).
   Loggers are shared between threads by design (SLF4J loggers are obtained once and used from any thread).

Left out: `AsyncAppenderBase` (starts a worker thread); `CachingDateFormatter` (one CAS on immutable tuples with
final fields, every result is recomputed when the cache misses, and `DateTimeFormatter` is heavy for the checker);
`DefaultInvocationGate` (its racy counter is documented: "we don't care about the actual value of the field",
`DefaultInvocationGate.java:35-38`); `FixedIntervalInvocationGate` (one CAS per interval); `SimpleTimeBasedGuard`,
`NamedConverter`, `LRUMessageCache` (all `synchronized`); `FilterAttachableImpl` (the same `COWArrayList` as
`AppenderAttachableImpl`, so F1 and F2 apply by reading); `BasicStatusManager` (unsynchronized `count++` statistic;
upstream #858 "Thread safety issues within BasicStatusManager" is closed); file, socket and SMTP appenders (I/O).
No copy of a structure tested in the first run (JCTools, Agrona, …) is in logback.

## Results
Random tests: 8 scenarios × 1000 invocations, 2 threads × 2 operations, 1 before, 1 after. Finding tests and
`LoggerAppenderPublicationTest`: one custom scenario, up to 10 000 invocations. Checker timeout 120 s.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| COWArrayListTest | ch.qos.logback.core.util.COWArrayList | add, addIfAbsent, remove, clear, asTypedArray, size | FAIL | FAIL | FAIL | BUG-SC (F1) |
| AppenderAttachableImplTest | ch.qos.logback.core.spi.AppenderAttachableImpl | addAppender, detachAppender (by object, by name), isAttached, detachAndStopAllAppenders, appendLoopOnAppenders | FAIL | FAIL | FAIL | BUG-SC (F2) |
| BatchedFixedIntervalInvocationGateTest | ch.qos.logback.core.util.BatchedFixedIntervalInvocationGate (batch 2, lull 10 ms) | isTooSoon(t), t in 0..2 | FAIL | FAIL | FAIL | BUG-SC (F3) |
| LoggerLevelTest | ch.qos.logback.classic.Logger, LoggerContext | setLevel on "a" and on the root, effective level of "a.b.c", getLogger("a.b.d") | PASS (run explicitly) | not run | PASS | NO-FINDING |
| LoggerAppenderPublicationTest | ch.qos.logback.classic.Logger (field `aai`) | custom: first addAppender ‖ callAppenders | not run | PASS | FAIL | JMM-SPEC-ONLY (F4) |
| FindingAppenderAddedDuringLoggingTest | ch.qos.logback.core.spi.AppenderAttachableImpl / COWArrayList | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F1) |
| FindingCOWArrayListClearTest | ch.qos.logback.core.util.COWArrayList | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F2) |
| FindingBatchedGateDoublePassTest | ch.qos.logback.core.util.BatchedFixedIntervalInvocationGate (batch 1, lull 10 ms) | custom scenario | FAIL | FAIL | FAIL | BUG-SC (F3) |

All three random tests fail under plain interleavings with the same failures as their finding tests:
`COWArrayListTest` with F1 (`asTypedArray(): []` ‖ `addIfAbsent(2)`, then `asTypedArray(): []`),
`AppenderAttachableImplTest` with F2 (a refresh between `clear()`'s mark and its clearing, inside
`detachAndStopAllAppenders()`; then `appendLoop()` still calls the detached appender), the gate test with F3
(three calls proceed in a batch of two).

## Findings

### F1. An appender attached while another thread logs is skipped by every later event — BUG-SC
- Test: `tests/FindingAppenderAddedDuringLoggingTest.kt`; logs: `out/logs/FindingAppenderAddedDuringLoggingTest.{classic,sc,jmm}.log`
  (also `out/logs/COWArrayListTest.*.log`). Explanation: `explanations/F1.md`; story: `stories/F1.json`.
- Scenario and results (empty `AppenderAttachableImpl`; `appendLoop()` returns the bits of the appenders that saw its
  event):

  | Thread 1 | Thread 2 |
  |---|---|
  | appendLoop(): 0 | addAppender(): void |
  | appendLoop(): 0 (after) | |
  | isAttached(): true (after) | |

- Explanation: `COWArrayList.refreshCopy()` takes the copy and then sets the flag
  (`COWArrayList.java:112` `ourCopy = underlyingList.toArray(modelArray);`, `:113` `fresh.set(true);`, both reached
  through `asTypedArray()`, `:136-139`, when `fresh.get()` at `:108` is false). `addIfAbsent` changes the list and then
  clears the flag (`:146`, `:147` → `:142` `fresh.set(false)`). When a whole `addIfAbsent` runs between `:112` and
  `:113`, the reader's `fresh.set(true)` overwrites the writer's `false` for a copy taken before the change; every
  later `asTypedArray()` returns it (`:102`, `:138`) until the next change. `AppenderAttachableImpl.appendLoopOnAppenders`
  iterates that copy (`AppenderAttachableImpl.java:48-54`) while `isAttached` walks the underlying list (`:95`).
  All accesses involved are volatile/locked (`AtomicBoolean`, `CopyOnWriteArrayList`) except `ourCopy`; the failure is
  a plain interleaving with one thread switch, so the memory model plays no part. The implementation note at
  `COWArrayList.java:65-70` fixes the writer's order; no writer order can fix this race, the reader's refresh is not
  atomic. The same applies to `add(E)` and `remove(Object)`, to `detachAppender(String)` (which searches
  `asTypedArray()`, `AppenderAttachableImpl.java:128-140`), and to `FilterAttachableImpl.getFilterChainDecision`
  (`FilterAttachableImpl.java:51-53`) — by reading.
- Contract: `COWArrayList.java:25` "A GC-free lock-free thread-safe implementation of the {@link List} interface";
  `COWArrayList.java:130-132` (`asTypedArray`): "If the list is modified, subsequent calls to this method will return
  different/modified array instances."; `AppenderAttachableImpl.java:44` "Call the <code>doAppend</code> method on all
  attached appenders."; `Logger.java:90` "4) AppenderAttachableImpl is thread safe".
- Where it matters (from reading, not run): reloading a configuration with `scan="true"` resets the context
  (`ReconfigureOnChangeTask.java:136`) and attaches the new appenders through `Logger.addAppender`
  (`AppenderRefModelHandler.java:81`) while application threads keep logging.
- Hardware: not applicable (interleaving bug, no reordering needed); jcstress not run.
- Upstream: not found. Issue and PR search for `COWArrayList`, `asTypedArray`, `markAsStale`: no results. The only
  discussion is Rob Eden's 2017 commit comment (`32a2047a#commitcomment-20791176`), which is about the writer's order
  (F2), not this race. `COWArrayList.java` on `master` (021059ef, 2026-12-03) is identical to 1.6.8.
- Confidence: high (all three checkers, explained line by line). What would raise it: a stress test on a real JVM.

### F2. `clear()` (and six other modifiers) mark the cached array stale before the change: the cleared contents stay cached — BUG-SC
- Test: `tests/FindingCOWArrayListClearTest.kt`; logs: `out/logs/FindingCOWArrayListClearTest.{classic,sc,jmm}.log`
  (the same shape through `detachAndStopAllAppenders()` in `out/logs/AppenderAttachableImplTest.*.log`).
  Explanation: `explanations/F2.md`; story: `stories/F2.json`.
- Scenario and results:

  | Thread 1 | Thread 2 |
  |---|---|
  | add(2): true (before) | |
  | asTypedArray(): [2] (before) | |
  | clear(): void | asTypedArray(): [2] |
  | asTypedArray(): [2] (after) | |
  | size(): 0 (after) | |

- Explanation: `clear()` runs `markAsStale()` (`COWArrayList.java:199`, `fresh.set(false)` at `:142`) before
  `underlyingList.clear()` (`:200`). A reader that refreshes in between (`:102`, `:112-113`) copies `[2]` and sets the
  flag; the clearing follows and nothing clears the flag again, so `asTypedArray()` keeps returning `[2]` (`:138`)
  while `size()` (`:83`) returns 0 (and `get(0)`, `:205-206`, returns 2). The initial `asTypedArray()` makes the copy
  fresh, so the reader can only refresh after the mark: the scenario has no wrong outcome with the order of `add(E)`,
  and the failure isolates the order (it is not the F1 race). `addAll` ×2, `removeAll`, `retainAll`, `set`,
  `add(int, E)`, `remove(int)` have the same order (`:169-195`, `:209-227`), by reading.
  In logback `clear()` empties appender lists (`AppenderAttachableImpl.detachAndStopAllAppenders`, `:105-110`, run for
  every logger by `LoggerContext.reset`, `LoggerContext.java:383` → `Logger.java:333`) and filter lists
  (`FilterAttachableImpl.clearAllFilters`, `:42-44`): a logging thread can keep calling stopped appenders or removed
  filters until the next change (by reading; the random AAI test shows `appendLoop(): 2` after `detachAndStopAllAppenders()`).
- Contract: `COWArrayList.java:130-132` as in F1; and the class's own implementation note, `COWArrayList.java:65-67`:
  "markAsStale() should always be invoked *after* list-modifying actions. If not, readers might get a stale array until
  the next write."
- Hardware: not applicable (interleaving bug); jcstress not run.
- Upstream: known once, then regressed. Rob Eden reported the mark-before-change order in 2017 (commit comment
  20791176 on `32a2047a`); commit `7e3c7caf` (2017-02-08) moved `markAsStale()` behind the change in every method and
  added the note; commit `9ba3c69a` ("markStale before operations in COWArrayList, minor changes", 2021-08-21) moved it
  in front again in these seven methods. Checked: `v_1.2.13` has the safe order in `clear()`; `v_1.3.0-alpha10`,
  `v_1.3.0`, 1.6.8 and `master` have the unsafe one. No issue about the regression found.
- Confidence: high.

### F3. `BatchedFixedIntervalInvocationGate`: two concurrent calls both proceed through a batch of one — BUG-SC
- Test: `tests/FindingBatchedGateDoublePassTest.kt`; logs: `out/logs/FindingBatchedGateDoublePassTest.{classic,sc,jmm}.log`
  (random: `out/logs/BatchedFixedIntervalInvocationGateTest.*.log`, three passes at time 1 in a batch of 2).
  Explanation: `explanations/F3.md`; story: `stories/F3.json`.
- Scenario and results (fresh gate, batch 1, lull 10 ms):

  | Thread 1 | Thread 2 |
  |---|---|
  | isTooSoon(5): false | isTooSoon(5): false |
  | isTooSoon(5): true (after) | |

- Explanation: the lull check reads `atomicNext` once (`BatchedFixedIntervalInvocationGate.java:143`, volatile read);
  the token is read and taken later (`:148`, `:153`, volatile read and CAS). A caller paused between `:143` and `:148`
  misses the lull that another caller starts in between (`:157` `atomicNext.set(...)`, `:158` `remaining.set(batchSize)`)
  and takes a token of the re-armed batch. Only atomics are involved; the failure is a plain interleaving. The comment
  at `:155-156` ("set lull deadline before re-arming tokens so concurrent callers see the lull and do not drain the new
  batch") states the intent that is defeated.
- Contract: `:24-27` "Up to N invocations may receive false (proceed) in succession. After the N-th success, the gate
  enters a lull of increment milliseconds during which all callers receive true (skip)." (`{@linkplain}`/`{@code}` tags
  removed); `:32-33` "Token accounting and the lull deadline use atomics so concurrent callers share one batch.";
  `:125-126` "During a lull (currentTime before the next open time), returns true."
- Impact: low. Its only user in logback, `MDCBasedDiscriminator` (batch 4, lull 10 minutes, `MDCBasedDiscriminator.java:63-64`),
  rate-limits warnings (`:126`, `:133`, `:143`); the bug lets a few extra warnings through.
- Hardware: not applicable; jcstress not run.
- Upstream: not found (issue/PR search for the class name: no results). The class was added on 2026-08-13 (commit
  `761821bf`); `master` is identical to 1.6.8.
- Confidence: high for the behaviour; medium that the maintainers treat an extra pass as a bug (the Javadoc and the
  comment say it should not happen).

### F4. `Logger.callAppenders` reads the plain field `aai` twice: the second read can return `null` — JMM-SPEC-ONLY
- Test: `tests/LoggerAppenderPublicationTest.kt` (already a single custom scenario, used as the minimized test);
  logs: `out/logs/LoggerAppenderPublicationTest.jmm.log` (FAIL), `.sc.log` (PASS); herd7:
  `herd/LoggerAaiDoubleRead.java.litmus`, `herd/LoggerAaiDoubleRead.litmus`, output in `out/logs/herd.txt`.
- Scenario and results (logger "a" without appenders, the root with one):

  | Thread 1 | Thread 2 |
  |---|---|
  | addAppender(): void | log(): NullPointerException |

- Explanation: `Logger.addAppender` (`synchronized`, `Logger.java:222-227`) writes `aai = new AppenderAttachableImpl()`
  with a plain store (`:224`, event `T0:29`). `Logger.appendLoopOnAppenders` (`:270-276`), called without a lock from
  `callAppenders` (`:259`), reads `aai` twice with plain loads: `if (aai != null)` (`:271`, `T1:7`, `rf: T0:29`) and
  `return aai.appendLoopOnAppenders(event)` (`:272`, `T1:9`, `read=null`, `rf: T-1:0`). Read-read incoherence on a plain
  field: the second read returns the older value. JAM21 allows it (`LoggerAaiDoubleRead.java.litmus`: `Sometimes 1 3`);
  the AArch64 model forbids it for two `LDR`s of one address (`LoggerAaiDoubleRead.litmus`: `Never 0 3`), and x86 keeps
  loads of one address in order. It would need a compiler that reorders the two loads; C2 normally folds them into one.
  Same shape as akka's `Props.actorClass` (first run, SPEC-ONLY).
  The execution reported first is this one, so it was not determined whether the checker would also report a
  half-built `AppenderAttachableImpl` (its `appenderList` is final, the `COWArrayList` fields behind it are not;
  JLS §17.5 makes them visible through the final field).
- Contract: `Logger.java:81-84`: "Thus, we can get away with *not* synchronizing on the 'aai' (check null/ read)
  because ... 1) the 'aai' variable is immutable once set to non-null" — the comment assumes a racy check-then-use is
  safe; the JLS does not guarantee it, hardware does.
- Hardware: not reproducible on x86 or ARMv8 (coherence of loads to one address); jcstress not run.
- Upstream: not checked beyond `master` (`Logger.java` there differs from 1.6.8 only in `log(org.slf4j.event.LoggingEvent)`).
- Confidence: high that it is spec-only; reading `aai` once into a local would remove it.

## Tool gaps and limitations met
None. All failures above are explained by the library's code; F4 is allowed by JAM21, so it is not a false positive
of the checker.

## Notes
- `FindingCOWArrayListClearTest` was run twice. The first version had no initial `asTypedArray()`; all three checkers
  failed, but the printed interleaving was the F1 race (a refresh straddling `clear()`), not the mark-before-change
  order. I added the initial `asTypedArray()` so that only the order can fail, recompiled and re-ran it; the logs are
  from the second run and show the refresh between `COWArrayList.java:199` and `:200`.
- `LoggerLevelTest` reads one logger per operation: propagation of a level change is not atomic across loggers
  (`Logger.java:167-174`, `185-200`), so reading a parent and then a child in one thread fails under plain
  interleavings without a bug. `classic` was run explicitly after the `jmm` pass (addendum B2): PASS.
- Upstream sources used for the comparisons (raw.githubusercontent.com, fetched 2026-12-08; `master` was 021059ef)
  are in `out/upstream/`: `*-master.java`, and `COWArrayList.java` of `v_1.2.13`, `v_1.3.0-alpha10`, `v_1.3.0`.
- The tests use a minimal `Appender` (`tests/LogbackTestSupport.kt`) instead of `AppenderBase`, so the checker
  explores the list code only; with the real `AppenderBase.doAppend` the stale appender list of F1/F2 has the same
  effect, by reading.
