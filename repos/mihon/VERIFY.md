# mihonapp/mihon — verification of the third run

Pinned commit `2cf5477dd03632af1ba30b5a1a5da0dfaedb8637` (main's HEAD, 2026-12-11; still main's HEAD on 2026-12-12).
The four copied files in `kotlin-src/` are byte-identical to the raw files at that commit
(`Installer.kt` sha256 `9143c7f5…4b0f`, `InstallStep.kt`, `DownloadStream.kt`, `DeDupeConcurrentRequests.kt`: `cmp`
clean). `Installer.kt` is also identical on `main` and in the newest release, v0.21.3 (2026-10-25).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. A cancel of the extension whose install is just finishing stops the installer service while the next extension installs (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source copy vs pinned raw file; every stub; the classic trace and the sc/jmm coherence order; re-ran `classic` (FAIL, same outcome); a verifier's variant with `ShizukuInstaller`'s verbatim `cancelEntry` (classic FAIL, same outcome); threads of the callers in the app (`ExtensionsViewModel`, `PackageInstallerInstaller`, `ExtensionInstallService`); the targeted invariant; upstream main, v0.21.3, issues, PRs. Explanation and story corrected (the lock thread 1 holds is `queue.remove`'s, line 135, not the scan's). |
| F2. A cancel of a queued extension that the main thread starts at the same moment is lost (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Same source and stub checks; the classic, sc/jmm and third-path traces; re-ran `classic` (FAIL, same outcome); which installer honours a cancel of a just-started entry (`PackageInstallerInstaller` yes, `ShizukuInstaller` no); upstream. Explanation corrected (thread of the UI cancel; Shizuku case). |

F1 and F2 are kept as **two findings**: they share the root (cancelQueue works on a copy of `waitingInstall` taken at
line 129, and none of its steps is atomic with the main thread's queue continuation), but they have different effects
(F1 hits *another* extension's install and stops the service; F2 loses the cancel of the extension itself) and
different minimal fixes (F1: `waitingInstall.compareAndSet(toCancel, null)` guarding the second `checkQueue`; with
that fix alone F2's classic path still loses the cancel, which needs the slot read and the queue search/removal in one
critical section with the promotion). A single redesign of `cancelQueue` under the queue lock fixes both; the lead may
merge them if findings are counted per upstream patch.

## F1. Cancelling an extension just as its install succeeds stops the installer service while the next extension installs

**Source** (`kotlin-src/eu/kanade/tachiyomi/extension/installer/Installer.kt`, identical to upstream).
`cancelQueue` (lines 128–143) loads `waitingInstall` once (line 129, `AtomicReference.get`), searches the queue under
its monitor (line 131), falls back to the copy if its id matches (line 132), calls `cancelEntry` (line 134),
`queue.remove` (line 135, its own monitor), compares the *copy* with `toCancel` (line 136), and then stores `null`
unconditionally (line 138, `set`) and calls `checkQueue` (line 139). `continueQueue` (lines 78–84) does
`exchange(null)` (line 79, `getAndSet`), reports the step (line 81) and calls `checkQueue` (line 82). `checkQueue`
(lines 92–105) stops the service if the queue is empty (lines 97–98), else CASes the first entry into the slot and
removes it (lines 101–102) under the queue monitor, then calls `processEntry` outside it (line 104). Every shared
access is a volatile/CAS on the `AtomicReference` or inside the list's monitor: `jmm` cannot differ from `sc`.

Classic trace (`out/logs/FindingInstallerCancelClobberTest.classic.log`, reproduced in
`out/verify-logs/FindingInstallerCancelClobberTest.classic.log`), entry 2 active, entry 3 queued:
T1 `cancel(2)` loads E2 (129), scans and finds no id 2 (131), falls back to E2 (132), `cancelEntry` true, enters
`queue.remove` (135, holds the list monitor) → switch; T2 `installed()`: `getAndSet(null)` returns E2 (79),
`updateInstallStep(2, Installed)` (81), `checkQueue` blocks on the monitor (96); T1: remove returns false, copy == E2
(136), `set(null)` on the already empty slot (138), `checkQueue` promotes E3 and `processEntry(E3)` reports
`Installing` (101–104, 58), reports 2 `Idle` (141); T2 gets the monitor, queue empty, `stopSelf()` (97–98).
Result `2=Idle 3=Installing active=3 stops=1`. The sc/jmm graphs show the same path through the coherence order of
the slot, `T0:15 → T0:103 (E2) → T1:13 (getAndSet null) → T0:297 (store null, line 138) → T0:343 (CAS E3)`, with the
two step reports of entry 2 in the other order (`2=Installed`). The monitor is incidental: the needed order is only
"T1's load before T2's exchange, T1's `checkQueue` before T2's". A second path (T2's whole `checkQueue` first, then
T1's store erases E3 and T1's `checkQueue` stops the service) follows from the same lines.

**Stubs.** None takes part in the coordination: `Service.stopSelf` only counts calls (Android's `stopSelf` does not
call `onDestroy` synchronously either), `Context`/`Uri`/`CallSuper`/`LogPriority`/`logcat` are inert, `appGraph`
returns the test's `ExtensionManager`, whose two methods write an `AtomicReferenceArray`/`ConcurrentHashMap`
(upstream: a `ConcurrentHashMap` lookup and a `MutableStateFlow` write, `ExtensionInstaller.kt:206-208`); neither
blocks or orders the installer's accesses. The one modelling choice that matters is `cancelEntry`: `TestInstaller`
keeps the base class's `true`. In the app, `PackageInstallerInstaller.cancelEntry` (lines 142–155) returns `true` for
the active entry when `abandonSession` throws `SecurityException` ("Highly likely the session has succeeded",
lines 148–151), i.e. exactly when the success broadcast is being delivered, and also once `processEntry` of the next
entry has cleared `activeSession` (lines 101, 154: the second path). To rule out the stub, the verifier ran
`tests/VerifyInstallerShizukuCancelTest.kt` with `ShizukuInstaller`'s rule verbatim
(`cancelEntry(entry) = getActiveEntry() != entry`, `ShizukuInstaller.kt:134-135`): classic FAIL with the same result,
`2=Idle 3=Installing active=3 stops=1`. The test's `installed()` skips `PackageInstallerInstaller`'s session filter
(lines 35–36), which reads `activeSession` before `continueQueue`; in F1's window `activeSession` is still entry 2's,
so the filter passes. Static state: the fixture unregisters the listener from the static `cancelListeners` set
(onDestroy on the empty installer) and calls the private listener directly (reflective read in the constructor);
the Kotlin `lazy` is initialised in the constructor. No B1/B3 shape; no `VerifyError` or batch-retransform failure.

**Threads in the app.** The cancel is `ExtensionInstaller.cancelInstall` → `Installer.cancelInstallQueue`
(`ExtensionInstaller.kt:178-181`), called first by every `downloadAndInstall` of the same extension (line 67);
`ExtensionsViewModel` starts installs and updates, including "update all", with `viewModelScope.launch(Dispatchers.IO)`
(`ExtensionsViewModel.kt:168-188`), so the cancel runs on an IO thread. The result broadcast is handled on the main
thread (`PackageInstallerInstaller.kt:80`; `ShizukuInstaller.kt:73`). Upstream's own changelog for 07b9fb695
("Fixed a crash when updating an extension while others were installing") and the comment it added at line 26 confirm
the concurrent use.

**Contract.** `Installer.kt:130` "Every new install cancels its own previous attempt first, which mustn't hit another
extension's install"; `Installer.kt:26` "Guarded by itself: cancellation comes from any thread, not only main";
`Installer.kt:49-51` "Proceeds to install the APK of this entry inside this method. Call [continueQueue] when the
install process for this entry is finished to continue the queue." (and `Installer.kt:17` "To be used inside a
foreground [Service]"). Changelog of ae749bb4f: "Fixed installing or updating an extension sometimes cancelling the
install of another one".

**The targeted invariant** of the final test (`checkClobber`: if entry 2's result reached entry 2 and entry 3 is
`Installing`, then entry 3 is active and `stopSelf()` was not called) is the code's own design, not a test property:
the entry being processed stays in `waitingInstall` until its `continueQueue` (lines 49–51, 71–76; subclasses rely on
it through `getActiveEntry()`, `PackageInstallerInstaller.kt:137`, `ShizukuInstaller.kt:135`), and the service stops
only when there is no work (sequentially `checkQueue` sees an empty queue only after the slot was cleared). Both
sequential orders return "ok". The `result2` guard only excludes the order where the test's `installed()`, which has
no session filter, would hand entry 2's result to entry 3; it narrows the check and cannot add failures. The first
version's milder classic outcome (`active=3 2=Idle 3=Installing stops=0`: the cancel wins, entry 2's result is
dropped) is what the app's session filter would also produce, so excluding it was right.

**Effect.** `stopSelf()` destroys the service: `ExtensionInstallService.onDestroy` → `installer.onDestroy()`
(`ExtensionInstallService.kt:62-63`) → `PackageInstallerInstaller.onDestroy` unregisters the result receiver and
cancels the install scope (lines 157–160); `Installer.onDestroy` reports only queued entries as `Error`
(lines 113–116). Extension 3's install is dropped (coroutine cancelled before it starts) or its result is never
handled (no receiver, no user-confirmation activity), and its row stays at `Installing`. Severity **high**: an install
of another extension is aborted and its result notification lost (no data loss, no hang of the app).

**Upstream.** `Installer.kt` unchanged on main and v0.21.3. No issue found (searches: "installer cancel",
"extension stuck installing", "stuck installing", "cancel extension install", "extension installer",
"ExtensionInstallService", issues and PRs). Related only: #3293 (open, crash on parallel installs, v0.19.9, before
07b9fb695). Open PR #4409 makes `Installer.onDestroy` also report the active entry as `Error`; that would turn the
stuck `Installing` of path 1 into `Error` but does not fix the race.

## F2. A cancel of a queued extension is lost when the main thread starts that extension at the same moment

**Source.** Same method. `cancelQueue` looks for the entry in the slot (line 129) and in the queue (line 131) at two
different moments and removes it from the queue at a third (line 135); `checkQueue` moves the head of the queue into
the slot (lines 101–102) under the queue monitor.
Classic trace (`out/logs/FindingInstallerCancelMissTest.classic.log`, reproduced in
`out/verify-logs/FindingInstallerCancelMissTest.classic.log`): T2 `installed()` empties the slot (79), reports 2
`Installed`, enters `checkQueue` and reads E3 as head (96, 101) → switch; T1 `cancel(3)` loads `null` (129), blocks
on the monitor (131); T2 CASes E3 into the slot, removes it, `processEntry(E3)` (101–104); T1 finds no id 3, its copy
is `null` (132) → returns (133). Result `active=3 2=Installed 3=Installing 4=- stops=0`; both sequential orders give
`active=null 2=Installed 3=Idle 4=- stops=1`. sc/jmm (`FindingInstallerCancelMissTest.{sc,jmm}.log`): T1 loads E2,
finds E3 in the queue, T2 promotes E3 before T1's `queue.remove`, which returns false; the copy E2 ≠ E3, so T1 only
reports 3 `Idle` while E3 is active (`active=3 2=Installed 3=Idle stops=0`; coherence
`T0:13 → T0:102 (E2) → T1:13 (null) → T1:95 (E3) → T0:422`). A third path (`InstallerQueueTest.{sc,jmm}.log`,
`cancel(2) ‖ cancel(3)`) uses a different window, `processEntry` running after the monitor is released (line 104):
`active=null 2=Idle 3=Installing stops=1`.
All plain interleavings; the root is the stale copy plus the separate find/remove, not the store at line 138 (which
is involved only in the third path).

**Stubs.** As for F1. Here `cancelEntry` is not called in the classic path; in the sc/jmm path it is called for the
still-queued E3, for which all three implementations return `true` (base; `PackageInstallerInstaller` lines 143–154,
`activeSession` is entry 2's or `null`; `ShizukuInstaller` line 135, E3 not active yet).

**Contract.** `Installer.kt:161-163` "Attempts to cancel the installation entry for the provided download ID. /
Runs on the calling thread, so the cancellation is done by the time this returns."; `Installer.kt:26`. "Attempts"
covers an installer refusing (`cancelEntry` false); here the entry was in the queue or the slot the whole time and
nothing refused. With the default installer (`ExtensionInstallerPreference.kt:29-33`: `PACKAGEINSTALLER` unless MIUI),
a cancel just after the move is honoured (`cancelEntry` true while the new entry has no session, lines 101, 154, or
the session is abandoned, lines 143–147), so the lost cancel violates the promise. With `ShizukuInstaller`, which
refuses to cancel a started entry ("Don't cancel if entry is already started installing", lines 134–135), the classic
outcome equals a later cancel's and is allowed; only the stray `Idle` of the sc/jmm path is wrong there.

**Threads and effect.** The racing cancel is the one at the start of every `downloadAndInstall` (IO thread, see F1);
the UI cancel (`ExtensionsViewModel.kt:190-192`) runs on the main thread and can race only with
`PackageInstallerInstaller`'s own `continueQueue(Error)` from its install coroutine on `Dispatchers.IO` (line 137).
Effect: `cancelInstallQueue` returns, the earlier attempt is installed anyway, and the new attempt starts right after
(`ExtensionInstaller.kt:69-72`). Severity **high**: a cancel request is silently lost (a core operation has no
effect); no data loss.

**Upstream.** As for F1: not found; `Installer.kt` unchanged on main and v0.21.3.

## Tool gaps

- `DownloadStreamTest.jmm` and `DeDupeConcurrentRequestsTest.jmm` TIMEOUT while `sc` exhausts both (34 and 37, 73 and 73
  executions): L26 (lock-heavy code slow under the experimental checker), known. Not re-run.
- JDK concurrent collections in test fakes (`ConcurrentHashMap`, `ConcurrentLinkedQueue`) made F1's second version
  time out under `sc`/`jmm`: L26, known. Not re-run.
- New, report-only, from the agent's `RESULT.md` (not in its `tool_gaps`): the interleaving table of the
  experimental checker's report is not a valid interleaving. In `out/logs/FindingInstallerCancelClobberTest.sc.log`
  the table prints thread 1's `waitingInstall.set(null)` (line 138) and its whole `checkQueue` before thread 2's
  `waitingInstall.getAndSet(null): Entry#1` (line 79), which cannot return entry 2 after that store; the graph's
  coherence order (`T0:15 -> T0:103 -> T1:13 -> T0:297 -> T0:343`) puts the `getAndSet` first. The `jmm` table has the
  same order but annotates the read with `[reads-from W79]`; the `sc` table has no reads-from labels. Closest
  catalogued defects: L27 and L29 (report kind); not reduced to a minimal reproducer (no runs spent; the log is the
  evidence). It does not affect any verdict: the failures are read from the graphs and the classic traces.

## Runs made by the verifier (4 `hunt-*` calls)

| Call | Result |
|---|---|
| `bin/hunt-compile repos/mihon` (all tests + `tests/VerifyInstallerShizukuCancelTest.kt`) | compiled 7 files |
| `HUNT_LOG_DIR=repos/mihon/out/verify-logs bin/hunt-run repos/mihon FindingInstallerCancelClobberTest classic 120` | FAIL, 11.6 s, `2=Idle 3=Installing active=3 stops=1` |
| `HUNT_LOG_DIR=… bin/hunt-run repos/mihon FindingInstallerCancelMissTest classic 120` | FAIL, 14.4 s, `active=3 2=Installed 3=Installing 4=- stops=0` |
| `HUNT_LOG_DIR=… bin/hunt-run repos/mihon VerifyInstallerShizukuCancelTest classic 120` | FAIL, 13.5 s, `2=Idle 3=Installing active=3 stops=1` |

Upstream files read for context (GET, deleted afterwards): `PackageInstallerInstaller.kt`, `ShizukuInstaller.kt`,
`ExtensionInstallService.kt`, `ExtensionInstaller.kt`, `ExtensionManager.kt`, `ExtensionsViewModel.kt`,
`ExtensionDetailsViewModel.kt`, `BasePreferences.kt`, `ExtensionInstallerPreference.kt` at the pinned commit;
`Installer.kt` on main and v0.21.3; commits 07b9fb695 and ae749bb4f.
