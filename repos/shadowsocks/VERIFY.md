# Verification — shadowsocks/shadowsocks-android @ ae28fd91931fe4d2d5aab044de9ceaf9ed07ad56

Verifier's re-check of the testing agent's three candidates, all in `com.github.shadowsocks.bg.TrafficMonitor`.
The tested files `kotlin-src/.../bg/TrafficMonitor.kt`, `net/LocalSocketListener.kt` and `aidl/TrafficStats.kt` are
byte-identical to the pinned commit (`md5sum` against `raw.githubusercontent.com`), which is still the head of `master`
(GitHub API `commits/master`: `ae28fd91`, 2026-02-10, tag `v5.3.5-nightly`); `TrafficMonitor.kt` last changed in
`27ca5fd5` (2022-12-20), so v5.3.3 and v5.3.4 carry the same code.
Context files read at the pinned commit (GET, kept in `/tmp`, not in the repo): `ProxyInstance.kt`, `BaseService.kt`,
`GuardedProcessPool.kt`, `StatsBar.kt`, `MainActivity.kt`, `ProfilesFragment.kt`, and shadowsocks-rust
`crates/shadowsocks-service/src/local/mod.rs` at the submodule commit `76551f56`.
ART sources read (GET, `android.googlesource.com/platform/art`, `main`): `compiler/optimizing/code_generator_arm64.cc`,
`runtime/interpreter/mterp/arm64ng/object.S`.
JDK 17. 5 `hunt-*` calls (5 `hunt-run`), no jcstress (no store-buffering candidate); herd7 runs are free.
New logs are in `out/verify-logs/`; the agent's logs are untouched.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `requestUpdate` clears `dirty` after copying, between the listener's two updates: a report is lost (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | source lines 45-54, 64-89; classic re-run FAIL (trace of the lasting loss); agent's exhaustive sc log; caller `BaseService.kt:145-163`; ss-local's reporting loop; upstream |
| F2 `requestUpdate` sees the plain `dirty` set and reads the old totals (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, medium) | jmm re-run FAIL (same witness, 100 of 301 executions), sc re-run PASS (8 of 8, exhausted), classic re-run PASS; execution graph; herd7 re-run; ART's AArch64 code for plain and volatile fields read; new ART litmus test and two `@Volatile` controls |
| F3 `persistStats` on stop reads the totals while the listener stores the last report: half a report persisted (BUG-SC) | **WRONG-TEST** | the race is real (classic re-run FAIL), but the oracle demands that tx and rx be persisted as a pair, which nothing promises; the outcome it flags loses less than the outcome it accepts; `ProxyInstance.kt:141` and `TrafficMonitor.kt:93` weighed, history of both read |

No tool gaps were reported, and none were met (`"tool_gaps": []`).
Two warnings in the classic logs do not change any verdict:
`Cannot reproduce the interleaving: cannot walk along the given interleaving path` (`ModelCheckingStrategy.kt:373`)
truncates an interleaving, so it can hide a failure but not invent one; F2's classic PASS is backed by the exhaustive
sc exploration (8 of 8 correct).
`Failed to get object field offset for field arg$1` (`UnsafeHolder.kt:322`) concerns a lambda's captured field.

## Stubs

The stubs were read against what `TrafficMonitor` needs.
`LocalServerSocket.accept()` hands the client over through a static volatile and `LockSupport.park/unpark`;
`StatReport.close()`/`awaitHandled()` synchronize on a monitor.
Both add happens-before edges that the app does not have (ss-local connects from another process), so they can only
remove relaxed behaviours, never add one.
The second poll in the F1/F2 programs comes after `awaitHandled()`, so it runs in the quiescent state after the report.
`SystemClock` is a manual clock set before each poll by the polling thread; `requestUpdate` only needs it to move
(line 69).
`ProfileManager` (a static fake store, reset at the start of each execution) is used by F3 only.
Static state: `huntPending` and `huntNow` are reset or set by the program before use in each execution; the failing
events in the graphs belong to the current execution's monitor (`TrafficMonitor#2`, `TrafficStats#19`).

## F1. `requestUpdate` clears `dirty` after copying the totals, so a report stored in between is not shown until the traffic changes

**Source.** The listener thread runs `acceptInternal` for each report (`TrafficMonitor.kt:39-55`):
`if (current.txTotal != tx) { current.txTotal = tx; dirty = true }` (47-50), then the same for rx (51-54).
`requestUpdate` (64-89), on the main thread: `if (dirty)` (70), `out = current.copy().apply { rates }` (71-74),
`dirty = false` (75), `updated = true` (76); otherwise it only zeroes non-zero rates (77-85).
`dirty` is a plain `private var` (61); `txTotal`/`rxTotal` are plain `var`s of the data class `TrafficStats`
(`TrafficStats.kt:33-34`); `current` is a `val` (58). No lock, volatile or atomic access anywhere.
The agent's explanation is right: a copy between lines 48 and 52 takes tx 5, rx 0; the listener then stores rx 7 and
sets `dirty` (52-53); the clear at 75 erases it.
The window is wider than the two-field case: any listener store that falls between the copy (71) and the clear (75)
is lost the same way, e.g. a one-field report while `dirty` is still set by the previous report (read, not run).
ss-local sends its totals every 500 ms whether they changed or not (`mod.rs:645-653`), so while the traffic is idle
`current.rxTotal != rx` (51) stays false, `dirty` stays false, and the polls keep returning rx 0
until a report with other totals arrives.
The caller is the binder loop on `Dispatchers.Main.immediate` (`BaseService.kt:119`), which polls (150) and broadcasts
to the UI only if a poll returned `updated` (153); the UI asks for 500 ms (`MainActivity.kt:223`) and shows the totals
(`StatsBar.kt:92-94`).

**Contract.** The class has no documentation. The contract is evident from the code:
the listener sets `dirty = true` exactly when it changes `current` (47-54), and `dirty` is the only way a change of
`current` reaches `out`, which is all the UI ever sees (70-76; `BaseService.kt:153`).
A change stored after the poll's copy must therefore leave `dirty` set; here it is erased, and the poll that runs after
the report was handled still returns the old total, indefinitely while the traffic is idle.
This is not the "approximate statistic" of addendum B4: the value is wrong in the quiescent state, after the update
completed, the shape of the accepted status-method findings F74 and F90.
The torn first poll (`5,0,true / 5,7,true`, which the agent's classic method also flags) is not a fault by itself:
tx and rx are separate counters, and ss-local itself reads them one after the other (`mod.rs:649-650`).
Only the lasting loss `5,0,true / 5,0,true` is the finding.

**Evidence.** `classic` re-run: FAIL, 29 s (`out/verify-logs/FindingTrafficLostUpdateTest.classic.log`), with the
trace of `5,0,true / 5,0,true`: the main thread reads `dirty ➜ true` and copies while the listener is inside
`setRxTotal(7)`; the listener then stores `rxTotal = 7` and `dirty = true`; the main thread writes `out` and
`dirty = false`; the second poll reads `dirty ➜ false`.
The agent's `sc` log explores all 24 executions (4 lasting losses), the `jmm` log stops at the witness.

**Severity.** medium: a status query (`requestUpdate`, the UI's traffic totals) is wrong for a while, until the traffic
changes; the totals saved to the profile come from `current` (`persistStats`, lines 98-99), not from `out`, and are
not affected.

**Upstream.** Not found: issue searches `TrafficMonitor`, `traffic total`, `traffic stats`, `traffic statistics`,
`traffic not updated`, `persistStats` (GET); the hits (#528, #495, #1186, …) are 2015-2017 reports about the old
Java implementation or unrelated. No change since 2022.

`explanations/F1.md`: line numbers checked; added the general window and that the torn first poll is not a fault.
`stories/F1.json`: outcome sentence rewritten to name the lasting loss; `--check-story`: 0 problems.

## F2. `requestUpdate` can see `dirty` set and still read the old totals (publication through a plain flag)

**Source.** Same lines as F1. With a report that changes tx only (tx 5, rx 0) the listener sets `dirty` once, so no
interleaving can lose it (sc: 8 of 8 executions correct).
The `jmm` execution graph (re-run, `out/verify-logs/FindingTrafficStaleTotalsTest.jmm.log`) is the agent's:
T1:30 `Write Plain TrafficStats#19.txTotal write=5` (line 48 via `setTxTotal`), T1:33 `Write Plain
TrafficMonitor#2.dirty write=true` (line 49, through the synthetic accessor); T0:116 `Read Plain dirty read=true`
`rf: T1:33` (line 70); T0:124 `Read Plain TrafficStats#19.txTotal read=0` `rf: T0:81` (the constructor's write,
`TrafficStats.kt:33`; in `copy$default`, line 71); T0:147 `Write Plain dirty write=false` (75); after
`awaitHandled()` (T0:167-169, hb from T1:49/52), T0:182 `Read Plain dirty read=false` `rf: T0:147`.
Message passing through a plain flag: two threads, plain accesses on both sides, nothing between the two stores or
the two loads.

**Checker artefacts.** None of addendum B1/B3: two threads only (no relayed visibility); no read-back of a thread's
own plain write; the volatile `huntPending` accesses before the racing events do not order the later plain reads;
no JDK internals, fences, reflection or records in the racing frames.

**Hardware model.** The app runs on ART, not HotSpot. ART's AArch64 code for these accesses, read in AOSP `main`:
the optimizing compiler emits `Load`/`Store` (`LDRB`/`STRB` for `boolean`, `LDR`/`STR` for `long` and references) for
non-volatile fields and `LoadAcquire`/`StoreRelease` (`LDAR*`/`STLR*`) for volatile ones
(`code_generator_arm64.cc`, `HandleFieldGet` and `HandleFieldSet`); the reference load of `current` uses the Baker
read-barrier fast path, a `CBNZ` on the marking register and a plain `LDR` (`GenerateFieldLoadWithBakerReadBarrier`).
The nterp interpreter does the same (`arm64ng/object.S`: `op_iget_boolean` `ldrb`/`ldarb`, `op_iput_boolean`
`strb`/`stlrb`, `op_iput_wide` `str`/`stlr`); its only barrier is the `dmb ishst` after `new-instance`, and the listener
allocates nothing between lines 48 and 49.
herd7 (re-run and new):

| Test | Model | Result |
|---|---|---|
| `herd/TrafficMonitorStaleTotals.java.litmus` (agent) | JAM21 | Sometimes |
| `herd/TrafficMonitorStaleTotals.litmus` (agent: `STR`/`STR` vs `LDR`/`CBZ`/`LDR`) | Arm | Sometimes |
| `herd/TrafficMonitorStaleTotals-art.litmus` (new: `STR X`/`STRB` vs `LDRB`/`CBZ`/`LDR current`/`LDR X txTotal`, as ART emits it) | Arm | Sometimes |
| `herd/TrafficMonitorStaleTotals.x86-litmus` (agent) | x86-TSO | Never |
| `herd/TrafficMonitorStaleTotals-volatile.java.litmus` (new control: `dirty` volatile) | JAM21 | Never |
| `herd/TrafficMonitorStaleTotals-art-volatile.litmus` (new control: ART's `STLRB`/`LDARB` for a `@Volatile dirty`) | Arm | Never |

So the outcome is allowed by JAM21 and by the Arm model for the code ART emits (HotSpot's code for the same accesses is
the same plain `STR`/`LDR`), and a `@Volatile` on `dirty` would forbid it (F1 would remain).
Not reproducible on x86 (the Android emulator's usual CPU), hence no jcstress run.

**Contract.** As F1: the evident `dirty` protocol; the poll after the report returns the old total and reports no
change, indefinitely while the traffic is idle.

**Evidence.** `jmm` re-run: FAIL, 42 s, witness `0,0,true / 0,0,false` at the 9th execution; full histogram
(301 executions, exhausted): `0,0,false / 5,0,true` ×101, `5,0,true / 5,0,true` ×100, `0,0,true / 0,0,false` ×100.
`sc` re-run: PASS, witness search and overlap exhausted at 8 executions each (4 + 4 allowed outcomes), control 4 of 4.
`classic` re-run: PASS, 60 s (2,000 control invocations, then up to 10,000 overlapping ones).

**Severity.** medium, as F1 (the whole report is missing from the UI until the traffic changes; persisted totals are
not affected).

**Upstream.** Not found (as F1).

`explanations/F2.md`: the paragraph "whose generated code was not checked" replaced by ART's code and the new herd
results; brief adjusted. `stories/F2.json` matches the graph; `--check-story`: 0 problems.

## F3. On stop, `persistStats` reads the two totals while the listener may store the last report

**Source.** Confirmed as far as the race goes. `ProxyInstance.shutdown` (`ProxyInstance.kt:138-146`) calls
`thread.shutdown(scope)` (140) and then `persistStats(profile.id)` (141). `LocalSocketListener.shutdown`
(`LocalSocketListener.kt:69-81`) clears the volatile `running` (70), shuts the listening socket down (71-79) and only
launches the wait for the thread's end (80); `running` is read between connections only (56), so an accepted report is
handled to the end. The listener's plain stores at `TrafficMonitor.kt:48`/`52` race with the plain loads at `98`/`99`.
`classic` re-run: FAIL, 17 s, both mixed results found (`out/verify-logs/FindingTrafficPersistTornTest.classic.log`).

**Contract — weighed and not found.**
- `ProxyInstance.kt:141`, "Make sure update total traffic when stopping the runner", asks that the session totals be
  added to the profile on stop. They are. It cannot mean byte-exactness: the stop does not stop ss-local before the
  persist in any ordered way (`killProcesses` at `BaseService.kt:286` only cancels the guard, whose `process.destroy()`
  runs in a coroutine, `GuardedProcessPool.kt:88-106, 122-126`), and whatever ss-local relays after the last report the
  listener handled is never persisted. The persisted totals are short by up to one 500 ms report interval by design.
- `TrafficMonitor.kt:93`, `check(persisted == null || persisted == current) { "Data loss occurred" }`, is about a
  second `persistStats` call, not about the listener: it replaced `check(!persisted) { "Double persisting?" }` in
  `53ef74d78b` "Reduce double persisting panics" (2019-10-17). As written it can never fail: `persisted` is assigned the
  same object (line 94) and `current` is a `val` (58).
- The test's oracle accepts `100,200` (the whole report not counted) and flags `105,200` and `100,207`, which lose
  less of the same report. Each persisted counter is a value ss-local reported (the latest or the previous); only the
  pairing differs. tx and rx are independent counters, which ss-local itself reads one after the other
  (`mod.rs:649-650`), so a report is not an atomic pair to begin with, and nothing reads them as one.

A broader reading, "since `6b9f224584` 'Join threads non-blockingly' (2019-02-08) `persistStats` no longer waits for
the listener, so a report accepted at the stop can be lost in whole or in part", is true of the history
(the old `SocketListener.close()` ended with `join()`), but the loss is bounded by one report interval, the same
inexactness the stop already has, and no comment or check promises more: by design.

**Verdict.** WRONG-TEST: the test asserts that the persisted pair comes from one report, which the code never promises.
`explanations/F3.md` and `stories/F3.json` should not be published.

**Notes for the lead (read, not run).** `persistStats` adds the totals each time it runs; it runs on `ACTION_SHUTDOWN`
(`BaseService.kt:94`, added in `bd9f61406b`) and again in `ProxyInstance.shutdown`, and the check at line 93 does not
stop the second call. A shutdown broadcast followed by a stop would count the session twice. This is sequential, was
not tested, and is not a candidate of this run.

## Corrections to the agent's text

- `ProxyInstance.kt:127` (RESULT.md notes, `ShadowsocksSupport.kt` comment) is `cmd += "--acl"`; ss-local is started at
  line 131 (`service.data.processes!!.start(cmd)`). No effect on any verdict.
- RESULT.md, F2 "The app runs on Android's ART, whose code for these plain accesses was not checked": now checked, see F2.

## Runs

| # | Call | Result |
|---|---|---|
| 1 | `hunt-run FindingTrafficStaleTotalsTest jmm 120` | FAIL, 41.5 s |
| 2 | `hunt-run FindingTrafficStaleTotalsTest sc 120` | PASS, 23.6 s |
| 3 | `hunt-run FindingTrafficStaleTotalsTest classic 150` | PASS, 59.8 s |
| 4 | `hunt-run FindingTrafficLostUpdateTest classic 150` | FAIL, 29.4 s |
| 5 | `hunt-run FindingTrafficPersistTornTest classic 150` | FAIL, 17.2 s |

All with `HUNT_LOG_DIR=repos/shadowsocks/out/verify-logs`. herd7: the agent's three tests re-run with the same results,
three new tests (`-art.litmus`, `-art-volatile.litmus`, `-volatile.java.litmus`).
