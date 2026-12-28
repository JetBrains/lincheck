# qos-ch/logback — verification (second run)

Artifacts: `ch.qos.logback:logback-core:1.6.8`, `ch.qos.logback:logback-classic:1.6.8`, JDK 17.
1.6.8 is the newest release (GitHub releases: `v_1.6.8`, 2026-11-19); `master` is `021059ef` (2026-12-03),
and `COWArrayList.java` and `BatchedFixedIntervalInvocationGate.java` there are identical to 1.6.8 (line endings aside).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. An appender attached while another thread logs is skipped by every later event (agent: BUG-SC) | `REAL-BUG` (BUG-SC, critical) | `COWArrayList` fields, reader refresh and writer order read in `sources/`; `classic` re-run FAIL with the same interleaving; contract quoted; users of the class listed; Rob Eden's comment, the fix and the regression read with GET requests; issue/PR search |
| F2. `clear()` and seven other modifiers mark the cache stale before the change (agent: BUG-SC) | `REAL-BUG` (BUG-SC, high) | `classic` re-run FAIL; counterfactual copy with `clear()` in the 2017 order passes the same scenario (new `tests/VerifyClearFixedOrderTest.kt`); history checked commit by commit and per release tag; kept separate from F1 (different root cause, see F2) |
| F3. `BatchedFixedIntervalInvocationGate`: two concurrent calls both proceed through a batch of one (agent: BUG-SC) | `REAL-BUG` (BUG-SC, low) | `isTooSoon` read; `classic` re-run FAIL; Javadoc lines 24–27, 32–33, 125–126 and comment 155–156 read; only user `MDCBasedDiscriminator` read |
| F4. `Logger.callAppenders` reads the plain field `aai` twice (agent: JMM-SPEC-ONLY) | `SPEC-ONLY` | `jmm` re-run FAIL (same read-read incoherence), `sc` re-run PASS; both litmus files checked and re-run with `bin/hunt-herd`: JAM21 `Sometimes`, AArch64 `Never` |

## F1. An appender attached while another thread logs is skipped by every later event

**Verdict: REAL-BUG, BUG-SC, critical.**
The cached array of `COWArrayList` can be marked fresh for a copy taken before a write,
and it stays that way until the next write.

### Source (re-derived, `ch/qos/logback/core/util/COWArrayList.java`)
- State: `AtomicBoolean fresh = new AtomicBoolean(false)` (line 72), `CopyOnWriteArrayList<E> underlyingList` (73),
  the plain field `E[] ourCopy` (74), `final E[] modelArray` (75).
- Reader: `asTypedArray()` (136–139) calls `refreshCopyIfNecessary()` (101–105), which reads `fresh.get()` (108,
  volatile) and, if it is `false`, runs `refreshCopy()` (111–114):
  `ourCopy = underlyingList.toArray(modelArray)` (112: a snapshot of the list, plain store into `ourCopy`), then
  `fresh.set(true)` (113, volatile). It returns `ourCopy` (138, plain read). `toArray()`, `toArray(T[])` and `get(int)`
  use the same path (116–127, 203–207).
- Writers `addIfAbsent`, `add(E)`, `remove(Object)` (145–162) change the list first and then call `markAsStale()`
  (141–143, `fresh.set(false)`).
- The race: a reader sees `fresh == false`, takes the snapshot at line 112; a whole write (change and
  `fresh.set(false)`) runs; the reader's `fresh.set(true)` at line 113 overwrites the writer's `false`.
  Now `fresh` is `true` and `ourCopy` is the old snapshot.
- **The stale cache is permanent until the next write.** No read clears the flag: every later `asTypedArray()` finds
  `fresh == true` (line 102) and returns the old `ourCopy` (line 138). Only `markAsStale()` (a write) repairs it.
- **No writer order fixes it.** The whole write lies between lines 112 and 113 of the reader, so marking before,
  after, or both before and after the change all happen inside the window and are overwritten by line 113.
  The fix has to be on the reader's side (e.g. a version counter that the reader checks after its copy, or a lock).
- The `classic` trace (`out/verify-logs/FindingAppenderAddedDuringLoggingTest.classic.log`) is exactly this:
  T1 `isFresh(): false`, `underlyingList.toArray(...)`, *switch*, T2 `addAppender()` runs to the end, T1
  `ourCopy = ...`, `fresh.set(true)`. Results: `appendLoop(): 0 ‖ addAppender(): void`, then
  `appendLoop(): 0`, `isAttached(): true`. No reordering is involved; all three checkers fail.

### Who uses `COWArrayList`
- `AppenderAttachableImpl.appenderList` (`AppenderAttachableImpl.java:30`). `appendLoopOnAppenders` iterates
  `asTypedArray()` (46–55); `detachAppender(String)` searches it (128–140); `isAttached` and `getAppender` iterate the
  underlying list (73–100), so they see the new appender while the event loop does not.
  `AppenderAttachableImpl` backs every `Logger` that has an appender (`Logger.java:222–227`, reached from
  `callAppenders`, 256–276, without a lock) and every `AsyncAppenderBase` (`AsyncAppenderBase.java:48`).
- `FilterAttachableImpl.filterList` (`FilterAttachableImpl.java:30`); `getFilterChainDecision` iterates
  `asTypedArray()` (51–65). It backs the filters of every `AppenderBase` (`AppenderBase.java:50`, used at line 80)
  and `UnsynchronizedAppenderBase` (`UnsynchronizedAppenderBase.java:50`, used at line 77).
- Appenders are attached while other threads log when a configuration is reloaded: `ReconfigureOnChangeTask` resets
  the context (`ReconfigureOnChangeTask.java:136`; `LoggerContext.reset`, line 383, clears every logger's list) and
  the new configuration attaches appenders (`AppenderRefModelHandler.java:81`). From reading; the test drives
  `AppenderAttachableImpl` directly.

### Contract
- `COWArrayList.java:25-27`: "A GC-free lock-free thread-safe implementation of the {@link List} interface for use
  cases where iterations over the list vastly out-number modifications on the list."
- `COWArrayList.java:130-132` (`asTypedArray`): "The returned array is intended to be iterated over. If the list is
  modified, subsequent calls to this method will return different/modified array instances."
- `AppenderAttachableImpl.java:44`: "Call the <code>doAppend</code> method on all attached appenders."
- `Logger.java:80-81`, `90`: "It is further assumed that the AppenderAttachableImpl is responsible for its internal
  synchronization and thread safety." … "4) AppenderAttachableImpl is thread safe".

### Checker artefacts
None. The failure is an interleaving under `classic` (real JDK `CopyOnWriteArrayList` and `AtomicBoolean`); the
list and the appender are created in the test's constructor; no static state, reflection, lambdas or records.

### Upstream
Not reported. GitHub issue and PR searches for `COWArrayList`, `asTypedArray`, `markAsStale`: 0 results.
Rob Eden's commit comment 20791176 (2017-02-08) describes only the mark-before-change order (F2) and suggests the
inversion; Ceki agreed (comment 20794394) and committed `7e3c7caf`. `refreshCopy()` is unchanged since the class was
added (`32a2047a`, 2017-02-03; `7e3c7caf` only renamed the field), so F1 is in every release since 1.1.10.
Related but different: open issue #822 (NPE "appenderArray[i] is null" in `appendLoopOnAppenders`, 1.5.2,
`scan="true"`); F1 and F2 give stale arrays with non-null elements, so they do not explain it.

### Severity
Critical: every event logged after the attach skips the attached appender until the list changes again, so log
events are lost for that destination (data lost), while `isAttached` reports the appender.

## F2. `clear()` (and seven other modifiers) mark the cache stale before the change

**Verdict: REAL-BUG, BUG-SC, high.** Kept separate from F1.

### Source (re-derived)
- `clear()` (`COWArrayList.java:197-201`): `markAsStale()` (199) before `underlyingList.clear()` (200).
  The same mark-first order is in `addAll(Collection)` (170–174), `addAll(int, Collection)` (177–181),
  `removeAll` (184–188), `retainAll` (191–195), `set` (210–214), `add(int, E)` (217–220), `remove(int)` (223–227).
- A reader that refreshes between the mark and the change (102, 112–113) copies the old contents and sets
  `fresh = true`; the change follows and nothing clears the flag. As in F1, every later read returns the old copy
  until the next write; `size()` (83) and `get` disagree (`get` reads the copy, 205–206).
- `classic` re-run (`out/verify-logs/FindingCOWArrayListClearTest.classic.log`): T1 `clear()` → `markAsStale()`,
  *switch*, T2 `asTypedArray(): [2]`, T1 `underlyingList.clear()`; afterwards `asTypedArray(): [2]`, `size(): 0`.
  The initial `asTypedArray()` leaves the cache fresh, so the reader can only refresh after the mark: the scenario
  tests the order, not the F1 race.

### Different root cause from F1
- The F2 scenario is fixed by the order alone: `tests/VerifyClearFixedOrderTest.kt`, a copy of the protocol
  (lines 101–114, 136–143) with `clear()` in the order of `7e3c7caf` (change, then mark), passes the same scenario
  under `classic` (`out/verify-logs/VerifyClearFixedOrderTest.classic.log`).
- F1 is not: its test fails through `addIfAbsent`, which already changes first and marks second.
- F2 is a writer-side order (one-line fix per method, restoring `7e3c7caf`); F1 is the reader's non-atomic refresh
  and needs a different mechanism. A correct redesign needs both. History differs too: F2 was reported, fixed and
  regressed; F1 was never reported and has been present since 2017.

### Contract
- `COWArrayList.java:65-67` (the class's implementation note): "markAsStale() should always be invoked *after*
  list-modifying actions. If not, readers might get a stale array until the next write."
- `COWArrayList.java:130-132` and `:25`, as in F1.

### Effect in logback
Within logback only `clear()` of the eight methods is called on these lists (`AppenderAttachableImpl` uses
`addIfAbsent`, `remove(Object)`, `clear`; `FilterAttachableImpl` uses `add`, `clear`).
`AppenderAttachableImpl.detachAndStopAllAppenders()` (105–110) is run for every logger by `LoggerContext.reset()`
(`LoggerContext.java:383` → `Logger.java:333` → `207–209`); `FilterAttachableImpl.clearAllFilters()` (42–44).
The random test shows it through the appender list: `out/logs/AppenderAttachableImplTest.classic.log`,
`detachAndStopAllAppenders(): void`, then `appendLoop(): 2` (the detached appender is still called).
Note: `AppenderBase.doAppend` drops events for a stopped appender (`AppenderBase.java:73`), and the extra entries
also make `callAppenders` count writes that did not happen (`Logger.java:259`, 265).

### Upstream
Known once, fixed, then regressed (all GET requests):
- comment 20791176 (robeden, 2017-02-08T00:10:55Z) on `32a2047a` describes exactly this order bug; reply 20794394
  (ceki): "I agree with your analysis";
- `7e3c7caf` (2017-02-08, "fix issue outlined by Rob Eden …") moves `markAsStale()` after the change in every method
  and adds the note; tags: 1.1.10 and 1.1.11 still mark first, 1.2.0 has the fix;
- `9ba3c69a` (2021-08-21, "markStale before operations in COWArrayList, minor changes") moves it before the change in
  the eight methods; compare API: contained in `v_1.3.0-alpha10`, not in `v_1.3.0-alpha9`. 1.2.13 has the safe order;
  1.3.0, 1.6.8 and `master` the unsafe one. No issue or PR about the regression.

### Severity
High: after `clear()` has returned, the array every logging thread iterates still holds the removed elements until
the next write, so events go to detached (stopped) appenders and removed filters keep deciding (a removal is lost).

## F3. `BatchedFixedIntervalInvocationGate`: two concurrent calls both proceed through a batch of one

**Verdict: REAL-BUG, BUG-SC, low.**

### Source (re-derived, `BatchedFixedIntervalInvocationGate.java`)
`isTooSoon` (138–163) checks the lull once (`currentTime < atomicNext.get()`, 143), then loops: `remaining.get()`
(148), `remaining.compareAndSet(left, left - 1)` (153); the caller that takes the last token sets
`atomicNext` (157) and then re-arms `remaining` (158) and returns `false` (160). A caller paused between 143 and 148
never re-reads `atomicNext` and takes a token of the re-armed batch. The `classic` re-run
(`out/verify-logs/FindingBatchedGateDoublePassTest.classic.log`) shows T2 `atomicNext.get(): 0`, *switch*, T1's whole
call (CAS 1→0, `atomicNext.set(15)`, `remaining.set(1)`, `false`), then T2 `remaining.get(): 1`, CAS, `false`;
afterwards `isTooSoon(5): true`. Only atomics; no reordering.

### Contract
- Lines 24–27: "Up to N invocations may receive false (proceed) in succession. After the N-th success, the gate enters
  a lull of increment milliseconds during which all callers receive true (skip)." (`{@linkplain}`/`{@code}` removed)
- Lines 32–33: "Token accounting and the lull deadline use atomics so concurrent callers share one batch."
- Lines 125–126: "During a lull (currentTime before the next open time), returns true."
- Comment at 155–156: "Order matters: set lull deadline before re-arming tokens so concurrent callers see the lull and
  do not drain the new batch." — the intent the race defeats.
In either sequential order the second call at time 5 falls into the lull [5, 15) and must return `true`; nothing in
the Javadoc makes the bound approximate.

### Severity
Low (diagnostics only). The only user in logback is `MDCBasedDiscriminator` (batch 4, lull 10 minutes,
`MDCBasedDiscriminator.java:63-64`), which gates `addWarn` calls (126–127, 133–134, 143–144): an extra pass emits one
more status warning. A racing caller takes at most one extra token (a successful CAS returns at line 160).

### Upstream
Not found (issue/PR search for the class name: 0). Added by `761821bf` (2026-08-13, "MDCBasedDiscriminator has a
gated warning mechanism"); `master` identical to 1.6.8.

## F4. `Logger.callAppenders` reads the plain field `aai` twice

**Verdict: SPEC-ONLY.**
- Source: `Logger.addAppender` (`Logger.java:222-227`, `synchronized`) stores `aai` with a plain write (224).
  `appendLoopOnAppenders` (270–276), called from `callAppenders` (259) without a lock, reads `aai` with two plain
  loads (271 null check, 272 call).
- `jmm` re-run (`out/verify-logs/LoggerAppenderPublicationTest.jmm.log`): `T1:7` at line 271
  `read=AppenderAttachableImpl#4`, `rf: T0:29`; `T1:9` at line 272 `read=null`, `rf: T-1:0` → `NullPointerException`.
  Two plain reads of one location going from new to old (addendum §B1.2). `sc` re-run: PASS.
- herd7 (`bin/hunt-herd`, re-run): `herd/LoggerAaiDoubleRead.java.litmus` (plain `set` against two plain `get`s)
  JAM21 `Sometimes 1 3`; `herd/LoggerAaiDoubleRead.litmus` (`STR` against `LDR; LDR` of one address, the code HotSpot
  emits for plain field accesses) AArch64 `Never 0 3` (read-read coherence). x86-TSO keeps loads in order as well (not
  run: `hunt-herd` takes no x86 files). The litmus files are correct; no allocation barrier is relevant to this shape.
- Contract: the comment at `Logger.java:72-91` assumes the racy check-then-use is safe; on HotSpot hardware it is.
- Reading `aai` once into a local would remove the JLS-level race.

## Runs (7 `hunt-*` calls, plus `hunt-herd`)

| Call | Result | Log |
|---|---|---|
| `bin/hunt-compile repos/logback` (adds `VerifyClearFixedOrderTest.kt`) | compiled 10 files | — |
| `FindingAppenderAddedDuringLoggingTest classic 120` | FAIL (12 s) | `out/verify-logs/FindingAppenderAddedDuringLoggingTest.classic.log` |
| `FindingCOWArrayListClearTest classic 120` | FAIL (25 s) | `out/verify-logs/FindingCOWArrayListClearTest.classic.log` |
| `FindingBatchedGateDoublePassTest classic 120` | FAIL (9 s) | `out/verify-logs/FindingBatchedGateDoublePassTest.classic.log` |
| `VerifyClearFixedOrderTest classic 120` | PASS (14 s) | `out/verify-logs/VerifyClearFixedOrderTest.classic.log` |
| `LoggerAppenderPublicationTest jmm 120` | FAIL (16 s) | `out/verify-logs/LoggerAppenderPublicationTest.jmm.log` |
| `LoggerAppenderPublicationTest sc 120` | PASS (20 s) | `out/verify-logs/LoggerAppenderPublicationTest.sc.log` |
| `bin/hunt-herd` on both `LoggerAaiDoubleRead` files | `Sometimes 1 3` / `Never 0 3` | — |

All with `HUNT_LOG_DIR=repos/logback/out/verify-logs`, JDK 17. No jcstress run (no store-buffering candidate).

## Corrections to the agent's files
- `explanations/F1.md`: "every logback logger" → "every logback logger that has appenders" (`aai` is created by the
  first `addAppender`).
- `explanations/F2.md`: the regression touched eight methods (both `addAll` overloads), not seven; release history
  made exact (fix first shipped in 1.2.0, regression first in 1.3.0-alpha10); the counterfactual run added.
- `explanations/F3.md`: the random test's three passes are at time 1 ms in a batch of two (wording).
- `stories/F2.json`: `ourCopy` starts as `null`, not `[]`; the column is now `text`.
- All three stories pass `--check-story`.
