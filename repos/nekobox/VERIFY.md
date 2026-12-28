# Verification — MatsuriDayo/NekoBoxForAndroid (`nekobox`)

Verifier of the third run. Sources re-read: the verbatim copies in `kotlin-src/` (checked identical with `cmp` to the
upstream files at `5768494d8ae3c74a057bb6d46c0f8dc071b0d821`), and, downloaded with GET requests into `upstream/`
(deleted at the end), all 186 app sources, `AndroidManifest.xml`, `app/build.gradle.kts`, `app/proguard-rules.pro`,
`buildSrc/.../Helpers.kt` and every `libcore/*.go` file of the same commit. ART sources read (GET,
`github.com/LineageOS/android_art`, branch `lineage-24.0`, a mirror of AOSP `art`): `compiler/optimizing/
code_generator_arm64.cc`, `instruction_builder.cc`, `compiler/driver/dex_compilation_unit.cc`,
`runtime/interpreter/mterp/arm64ng/control_flow.S`, `build/boot/boot-image-profile.txt`.
Upstream: the repository is archived (2026-02-09); the tested commit is `main` and release 1.4.2.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `awaitLoadSync()` returns early while another thread is in `register()` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source lines 21, 28, 70–83; classic re-run FAIL (same interleaving); thread map of every caller; effect in the app (caught, VPN start fails); stubs and `Unsafe` swap; upstream (fixed only in the fork, PR #114 diff read) |
| F2 `reload()` empties `uidMap` in place while the core resolves a uid (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source lines 59–64, `NativeInterface.kt:50–62`; classic re-run FAIL; core caller `platform_box.go:145` (error dropped); upstream issues/PRs, newest release, fork PR #114 diff |
| F3 two overlapping `selectMain` calls (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | Source lines 54–81; classic re-run FAIL; callers (selector callback coroutines on `Dispatchers.Default`, loop's first pass); effect: statistics only |
| F4 plain publication of `packageMap` (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, high) | jmm re-run FAIL (same graph), sc re-run PASS (4 of 4, exhausted), new `classicShort` PASS (2 000 interleavings); jmm graph read; herd7: agent's 3 files re-run, 5 new (ART optimizing / interpreter / volatile control, JAM21 volatile control, x86); ART code generator, interpreter and boot profile read; R8 rules; app path |
| G1 `runBlocking` in an operation breaks `sc` replay | genuine, **L19** (open part) | Log `out/logs/FindingPackageCacheEarlyReturnTest.sc.run2-fresh-mutex.log`; same shape as magisk's `ToolGapRunBlockingMinTest` |
| G2 static kotlinx `Mutex` inconsistent after the restore between invocations | genuine, **L20** | Re-run of `ToolGapStaticMutexRestoreTest` (FAIL/FAIL/PASS); new diagnostic `ToolGapStaticStateRestoreDiagTest` shows what the restore leaves |

## Checks common to F1, F2 and F4: the test harness against the real code

**Who calls what, on which thread** (all in the `:bg` process unless said otherwise):

- `register()`: the start-up coroutine `runOnDefaultDispatcher { PackageCache.register() }` (`SagerNet.kt:75-78`,
  `Dispatchers.Default`, `Asyncs.kt:13-14`), in the main and the `:bg` process; and any reader through
  `awaitLoadSync()` (line 75).
- `reload()`: the package receiver that `register()` installs (`PackageCache.kt:30-33`); `listenForPackageChanges`
  registers a plain `BroadcastReceiver` without a handler (`Utils.kt:115-127`), so `onReceive` runs on the main thread.
  In the UI process also `AppManagerActivity` on `Dispatchers.IO` (`AppManagerActivity.kt:109, 186`), not a reader of
  the tested lookups.
- `uidMap` lookup: `NativeInterface.packageNameByUid` (`NativeInterface.kt:50-63`), called by the Go core from its
  own threads for every connection whose owner it looks up (`libcore/platform_box.go:122-147`; the error is dropped,
  `packageName, _ := intfBox.PackageNameByUid(uid)`, line 145).
- `packageMap` lookup: `ConfigBuilder.kt:485, 495` (rules with apps), which runs on the **main thread**: the service
  builds the configuration inside `runOnMainDispatcher` (`BaseService.kt:359, 365` → `BoxInstance.kt:55-56`), the
  reload broadcast's `canReloadSelector()` runs from the receiver, and the UI's export runs in `onMenuItemClick`
  (`ConfigurationFragment.kt:1693-1695`). `NativeInterface.uidByPackageName` (`:65-68`) has **no caller**: libcore
  declares `UIDByPackageName` (`platform_java.go:20`) and never calls it (grep over all `libcore/*.go`).
- No `PackageCache` operation runs on a binder thread (the AIDL methods of `BaseService.Binder` do not touch it).

So the real code has no lock or confinement that the tests lack for F1 (start-up coroutine vs main-thread
configuration build, or vs the core's threads) and F2 (main-thread receiver vs the core's threads). For F4 the
tested pair (receiver vs `uidByPackageName`) does not occur in the app, but the first publication has the same race
(see F4).

**Stubs.** About 20 stub files are used (`RESULT.md` "about 30" refers to the untested `BaseService`). None adds or
removes an ordering on the racing paths: the fake `PackageManager` returns new lists of new objects, like the binder
proxy; the fake `listenForPackageChanges` keeps the callback (the real one makes a binder call after `reload()` and
before `loaded.unlock()`, on the writer's side only); `Plugins.isExe` returns `false` for packages without providers,
as upstream; `Logs.d` (upstream `Libcore.nekoLogPrintln`) is called at `TrafficLooper.kt:58`, before the racing reads,
and holds nothing across them; `DataStore.profileTrafficStatistics = false` removes only a database-write coroutine
launched from `selectMain` (`:65-73`).

**The `Unsafe` swap of `loaded`.** `tests/NekoBoxSupport.kt:41-47` resets the `object`'s state in the test constructor,
before each invocation, and installs a new `Mutex(true)` in the `static final` field with `putObjectVolatile`. The
failing executions never touch the latch: F1's reader returns at line 76, F2's and F4's at line 72, and the writers
of F2/F4 run `reload()` only. A stale latch could only make the init part's `unlock()` throw. The re-runs used the JIT
exclusion of `RESULT.md` line 225, so `PackageCache` runs interpreted and reads the field afresh.

## F1. `awaitLoadSync()` returns before the cache is loaded when another thread is in `register()`

- **Source.** Confirmed: `awaitLoadSync()` reads `packageMap` (line 71, plain), `registerd.get()` (line 74), calls
  `register()` and returns (lines 75–76). `register()` returns at once when `registerd.getAndSet(true)` is true
  (line 28). The latch (lines 78–82) is only reached when the flag was already true. The re-run trace: T1 reads
  `packageMap` null (71) and `registerd` false (74), switch; T2's `getAndSet` returns false (28) and starts
  `reload()`; T1's `getAndSet` returns true (28), `get("pkg.a")` → `getPackageMap()` throws (68, 21).
- **Contract.** No documentation. Evident from the name `awaitLoadSync` and the latch branch's comment
  `// just await` (`PackageCache.kt:80`): it returns once the cache is loaded.
- **Evidence.** `classic` re-run: FAIL, 18.7 s (`out/verify-logs/FindingPackageCacheEarlyReturnTest.classic.log`,
  the same trace as the agent's log). No relaxed-memory effect involved.
- **Effect in the app.** The configuration build of a service started together with its process can lose the race:
  `PackageCache[it]` (`ConfigBuilder.kt:495`) throws; the exception reaches `catch (exc: Throwable)`
  (`BaseService.kt:385`) and `stopRunner(false, "service failed: …")` (`:392-394`): no crash, the VPN does not start.
  NekoBox's release build lists `Intrinsics.throwUninitializedPropertyAccessException` under
  `-assumenosideeffects` (`proguard-rules.pro:8, 19`; minify on, `Helpers.kt:52, 162-164`), so there the getter
  returns `null` and the lookup throws a `NullPointerException` instead. The core's `packageNameByUid` finds `uidMap`
  empty and answers "unknown uid" (dropped by the core). The window is a few instructions wide.
- **Upstream.** Not reported (issues and PRs searched for `PackageCache`, `awaitLoadSync`, `packageMap`,
  `"lateinit property"`, `"has not been initialized"`: only #1194, an unrelated MIUI dual-app routing report).
  Upstream is archived with the bug. **Fixed in the fork hawkff/NekoBox, PR #114** (merged 2026-07-03): the agent
  said its description does not mention this branch, but the diff does fix it: after `register()`,
  `awaitLoadSync()` checks `packageMap` again and then waits on the latch.
- **Severity: high** — the lookup that follows `awaitLoadSync()` throws.
- **Explanation and story** corrected: the reader is the configuration builder (main thread), not the core's
  `uidByPackageName` (never called); effect in the app, release-build NPE, fork fix, re-run time.

## F2. A package change empties `uidMap` in place while the core resolves a uid

- **Source.** Confirmed: `reload()` stores the new `packageMap` (line 59, through the setter at line 21), then
  `uidMap.clear()` (60) and the refill (61–64) of the plain `HashMap` (22). The reader returns from `awaitLoadSync()`
  at line 72 and reads `PackageCache.uidMap[uid]` (`NativeInterface.kt:57`), then throws at `:62`. Re-run trace: the
  switch comes inside `HashMap.clear`'s loop after slot 2 was cleared; `HashMap#1.get(10002)` → `null` → `unknown uid
  10002`.
- **Contract.** No documentation. Evident: `error("unknown uid $uid")` (`NativeInterface.kt:62`) is meant for uids
  that belong to no installed app; `pkg.a` is installed throughout.
- **Evidence.** `classic` re-run: FAIL, 18.2 s (`out/verify-logs/FindingPackageCacheReloadTest.classic.log`).
- **Effect in the app.** The core drops the error (`platform_box.go:145`): that connection's process info gets an
  empty package name (a `package_name` rule does not match, the log cannot name the app). NekoBox's own per-app
  rules use `user_id` lists built from `packageMap` (`ConfigBuilder.kt:487-503`), so they are not affected. No crash.
- **Upstream.** Not reported upstream (same searches); archived with the bug. Fixed in hawkff/NekoBox PR #114 (diff
  read: `@Volatile var uidMap`, built in a local and swapped). The agent's statement is correct.
- **Severity: high** — the uid lookup throws for an installed app (the reproducer's effect); in the app the
  consequence is the missing package name of one connection.
- **Explanation** corrected: the core uses `packageNameByUid` to name the owner of a connection, not to apply
  NekoBox's per-app rules; the dropped error; the fork's fix; re-run time. Story unchanged.

## F3. Two overlapping `TrafficLooper.selectMain` calls leave two profiles tagged `proxy`

- **Source.** Confirmed line by line (`TrafficLooper.kt:54-81`): plain fields, no lock; the read of `selectorNowId`
  (59) and the write (76) are separated by the restore of the old item (62–63) and the save of the new tag (75). The
  re-run trace is the agent's: T2 reads id 2, restores item 2, reads `tag4`, switch; T1's `selectMain(3)` runs whole
  with old id 2; T2 overwrites `tag3` with `tag4`.
- **Can two calls overlap?** Yes. Every selection (from the app: the reload broadcast → `selectOutbound`,
  `BaseService.kt:180-189`; from the core's web panel) reaches `selector_OnProxySelected`, which starts a new
  `GlobalScope.launch(Dispatchers.Default)` coroutine (`NativeInterface.kt:91`, `Asyncs.kt:13-14`) that does a Room
  lookup (`:94`) and then `selectMain` (`:97`); `Dispatchers.Default` is a pool. The loop's first pass also calls
  `selectMain` (`TrafficLooper.kt:124-126`) on a `Dispatchers.Default` coroutine (`ProxyInstance.kt:52-55`).
- **Effect.** Statistics only. `TrafficUpdater` queries counters by tag (`TrafficUpdater.kt:32-33`) and adds the
  same `proxy` traffic to both items (`:53-65`); the speed sums every non-ignored item (`TrafficLooper.kt:142-146`),
  so the proxy speed is doubled until the lost profile is selected again; its saved tag stays `proxy`, so its traffic
  is no longer written to the database on a switch (`:66`). Routing is decided by the core's selector, not by the
  looper.
- **Contract.** No documentation. Evident from the code: the old item gets its own tag back (`tag = selectorNowFakeTag`,
  `TrafficLooper.kt:62`), so one profile carries `TAG_PROXY` at a time.
- **Evidence.** `classic` re-run: FAIL, 6.1 s (`out/verify-logs/FindingTrafficLooperLostSelectTest.classic.log`).
- **Upstream.** Not found; unchanged in hawkff/NekoBox after PR #114 (its callback change only captures
  `data.proxy` once).
- **Severity: medium** — statistics are off (doubled speed, a profile's traffic attributed wrongly).
- **Explanation** corrected (where selections come from, statistics only, re-run time); story unchanged.

## F4. `packageMap` is published with a plain static write

- **Source and graph.** `reload()` publishes the new map with the plain static store at line 59 (setter, line 21);
  the reader reads it with plain loads at lines 71 and 21/68. Re-run `jmm` graph (identical to the agent's): T1 reads
  `packageMap` = `LinkedHashMap#110` (rf `T0:2407`, the store at line 21), `table` (rf `T0:2265`, `HashMap.resize`),
  slot 12 = `Entry#115` (rf `T0:2390`, `HashMap.putVal:629`), `hash` and `key` (final, rf the constructor), and
  `value` = `null` (rf `T0:2379`, the allocation), so `get` returns `null` → 0. Two threads, no read-back, no CAS, no
  concurrent JDK class: none of the addendum §B1/§B3 shapes.
- **Real machines.** That exact graph is ruled out by the constructor barrier of `HashMap.Node` (final `hash`, `key`):
  HotSpot's, and ART's (`BuildReturn` adds an `HConstructorFence` at the end of `<init>` when the class has a final
  instance field, `instruction_builder.cc:910-935`, `dex_compilation_unit.cc:60-85`). The same answer comes from the
  slot read empty: between the slot store of the last entry and the store of `packageMap` there is no allocation.
  ART's optimizing compiler emits plain `STR`s for both (`HandleFieldSet` → `Store` for non-volatile fields,
  `code_generator_arm64.cc:2565-2573`) and `DMB ISHST` only for constructor fences (`VisitConstructorFence`,
  `:6673-6676`). The calls in between, `HashMap.putVal`, `LinkedHashMap.afterNodeInsertion`, `ArrayList$Itr.hasNext`,
  are hot in ART's boot-image profile (`build/boot/boot-image-profile.txt:5747, 5952, 4931`), so compiled ahead of
  time; R8 removes the setter's `Intrinsics.checkNotNullParameter` (`proguard-rules.pro:8, 18`). nterp executes
  `dmb ishst` at every `return-void` (`control_flow.S:142-146`), so only an interpreted void method between the two
  stores would order them.
- **herd7** (`out/verify-logs/herd.txt`):

  | Test | Model | Result |
  |---|---|---|
  | `herd/PackageMapPublish.java.litmus` (agent) | JAM21 | Sometimes |
  | `herd/PackageMapPublish-volatile.java.litmus` (new control: `setVolatile`/`getVolatile`) | JAM21 | Never |
  | `herd/PackageMapPublish-compiled.litmus` (agent, HotSpot C1/C2) | Arm | Sometimes |
  | `herd/PackageMapPublish-interp.litmus` (agent, HotSpot interpreter) | Arm | Never |
  | `herd/PackageMapPublish-art-opt.litmus` (new: ART optimizing code, table store, `DMB ISHST`, slot `STR`, `STR packageMap`; reader `LDR` chain) | Arm | Sometimes |
  | `herd/PackageMapPublish-art-interp.litmus` (new: nterp `DMB ISHST` between the two stores) | Arm | Never |
  | `herd/PackageMapPublish-art-volatile.litmus` (new control: `STLR`/`LDAR`) | Arm | Never |
  | `herd/PackageMapPublish.x86-litmus` (new) | x86-TSO | Never |

  The agent's AArch64 files match addendum §B1 (no allocation between the two stores, address dependency on the
  reader). JAM21 and the Arm model for ART's code both allow the outcome; x86 forbids it.
- **classic.** The agent's two `classic` runs timed out (10 000 interleavings at about 50 ms each). New method
  `classicShort` (same scenario, 2 000 interleavings): PASS, 100.6 s
  (`out/verify-logs/FindingPackageCacheMapPublicationTest.classicShort.log`). `sc` re-run: PASS, 4 executions,
  exploration exhausted (`…sc.log`); the reader's only reads of changing data are the two reads of `packageMap`, and
  under SC the map it sees is complete. `jmm` re-run: FAIL, 34.2 s (`…jmm.log`).
- **Where in the app.** The tested pair does not meet in the app (configuration builder and receiver are both on the
  main thread; `uidByPackageName` is never called). The first publication has the same racing accesses: the start-up
  coroutine runs `reload()` on `Dispatchers.Default` (`SagerNet.kt:75-78`), and the configuration builder on the
  main thread of `:bg` returns from `awaitLoadSync()` at line 72 as soon as it sees the field set, without the latch,
  then `PackageCache[it]` (`ConfigBuilder.kt:495`) gives `null` and the rule's `user_id` list lacks that app
  (`:487-503`). The agent's earlier `jmm` run of `register() ‖ lookup` returned 0 the same way
  (`out/logs/FindingPackageCacheEarlyReturnTest.jmm.run2-fresh-mutex.log`).
- **Contract.** No documentation. Evident: `PackageCache[packageName] ?: 0` (`NativeInterface.kt:67`) and
  `PackageCache[it]?.takeIf { uid -> uid >= 1000 }` (`ConfigBuilder.kt:495`) map an installed package to its uid.
- **Upstream.** Not found; present in hawkff/NekoBox after PR #114 (`packageMap` is still a plain `lateinit var`,
  only `uidMap` became `@Volatile`).
- **Severity: high** — a lookup of an installed package returns nothing (0); in the app a per-app routing rule can be
  built without that app.
- **Explanation and story** rewritten for ART (the agent's "ART was not examined"), the app path, the controls and the
  re-runs; the story keeps the checker's execution and says where arm64 differs.

## Tool gaps

### G1. `runBlocking` inside an operation breaks `sc` replay — genuine, L19 (open part)

`out/logs/FindingPackageCacheEarlyReturnTest.sc.run2-fresh-mutex.log:14`: `Expected to replay event with label
[1, 165] Read^req(CombinedContext@155::element) but got Read^req(CombinedContext@238::element)`, inside
`runBlocking` (`PackageCache.kt:78-82`, frames at lines 28-30 of the log). Same shape as magisk's
`tests/ToolGapRunBlockingMinTest.kt` (`GUIDE-RUN3.md` §6), listed under L19 in `review/lincheck-issues-run3.md`.
No new reproducer needed.

### G2. A static kotlinx `Mutex` is left half-restored between invocations — genuine, L20

- Re-run of the agent's reducer `tests/ToolGapStaticMutexRestoreTest.kt` (no NekoBox code): `StaticGate` FAIL,
  `StaticGateSpec` FAIL ("The execution has hung", `open(): <hung> | pass(): IllegalStateException`), `FreshGate` PASS
  (2 000 invocations) — `out/verify-logs/ToolGapStaticMutexRestoreTest.classic.log`.
- New diagnostic `tests/ToolGapStaticStateRestoreDiagTest.kt` (`out/verify-logs/ToolGapStaticStateRestoreDiagTest.classic.log`):
  - controls: a static holder with a plain index and an `AtomicReferenceArray` (or a plain array) that every
    invocation appends to: PASS, and after the run the index is 0 and every cell `null` — such state is restored in
    full;
  - the G2 shape again fails with `unexpected: <TAKEN>` at `SemaphoreImpl.tryResumeAcquire(Semaphore.kt:356)`, and
    after the run the static `Mutex` reads `_availablePermits=0, enqIdx=0, deqIdx=0` but `acquirers=[<PERMIT>, …]` in
    the head segment. A `PERMIT` in cell 0 needs `deqIdx ≥ 1` in any real execution: the restore put back the permit
    count and the queue indices but not the cell.
- **What Lincheck does wrong:** `SnapshotTracker.restoreValues` returns the static `Mutex` to a mix of values from
  different moments (indices at their first-seen values, a segment cell with a later value), a state no execution
  reaches; the next invocation takes the stale `PERMIT` without a real `unlock()`, and the releaser then meets
  `<TAKEN>` and throws, while `open()` loops. Without the restore (or with a full one) the scenario is consistent, as
  the fresh-`Mutex` control and the plain controls show. This is L20 ("SnapshotTracker restores only state that
  instrumented code touched"; `review/lincheck-issues-run3.md` already lists "a static kotlinx `Mutex` after
  restore" for nekobox), here under `classic`, where L20's catalogued cases are event-structure replay errors.

## Runs made (8 of 10 `hunt-*` calls; no jcstress)

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile` | 7 files (adds `classicShort` and the G2 diagnostic) | — |
| 2 | `hunt-run FindingPackageCacheEarlyReturnTest classic 120` (JIT exclusion) | FAIL 18.7 s | `out/verify-logs/FindingPackageCacheEarlyReturnTest.classic.log` |
| 3 | `hunt-run FindingPackageCacheReloadTest classic 120` (JIT exclusion) | FAIL 18.2 s | `out/verify-logs/FindingPackageCacheReloadTest.classic.log` |
| 4 | `hunt-run FindingTrafficLooperLostSelectTest classic 120` | FAIL 6.1 s | `out/verify-logs/FindingTrafficLooperLostSelectTest.classic.log` |
| 5 | `hunt-run-class FindingPackageCacheMapPublicationTest 150` (JIT exclusion) | jmm FAIL 34.2 s, sc PASS 25.0 s (4, exhausted) | `out/verify-logs/FindingPackageCacheMapPublicationTest.{jmm,sc}.log` |
| 6 | `hunt-run FindingPackageCacheMapPublicationTest classicShort 200` (JIT exclusion) | PASS 100.6 s (2 000) | `out/verify-logs/FindingPackageCacheMapPublicationTest.classicShort.log` |
| 7 | `hunt-run ToolGapStaticMutexRestoreTest classic 240` | FAIL (2 static variants), control PASS | `out/verify-logs/ToolGapStaticMutexRestoreTest.classic.log` |
| 8 | `hunt-run ToolGapStaticStateRestoreDiagTest classic 240` | FAIL (G2 shape), controls PASS, state dump | `out/verify-logs/ToolGapStaticStateRestoreDiagTest.classic.log` |
| — | `hunt-herd` × 7 + `herd7 -model x86tso-mixed.cat` × 1 (free) | see F4 | `out/verify-logs/herd.txt` |

JIT exclusion: `HUNT_JVM_ARGS="-XX:CompileCommand=quiet -XX:CompileCommand=exclude,io/nekohasekai/sagernet/utils/PackageCache*.* -XX:CompileCommand=dontinline,io/nekohasekai/sagernet/utils/PackageCache*.*"`.
No `VerifyError` or `Failed to retransform` in any verifier log.

## Corrections to the agent's RESULT.md

- F1 "real path … the core's callbacks (`NativeInterface.kt:51, 66`)": `uidByPackageName` (line 66) has no caller;
  the configuration build runs on the main thread. Upstream: the fork's PR #114 does fix F1.
- F2 explanation "to apply per-app routing rules": the core uses it for the owner of each connection and drops the
  error; NekoBox's per-app rules come from `packageMap`.
- F4 "classic TIMEOUT", "ART's code was not examined": `classicShort` passes; ART's code and boot profile read, Arm
  `Sometimes` for its compiled code. The tested pair does not occur in the app; the first load does.
