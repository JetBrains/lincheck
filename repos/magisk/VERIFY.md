# Verification — topjohnwu/Magisk @5ac1a11142c4211d371b08edf2a60d67650d0adc (run 3)

Verifier's re-check of the testing agent's candidate and its two tool gaps.
The tested files (`kotlin-src/.../DBConfig.kt`, `kotlin-src/.../RootUtils.kt`) are byte-identical to the pinned commit,
which is still the head of `master` (GitHub API `repos/topjohnwu/Magisk/commits/master` returns `5ac1a111`).
JDK 17. 7 `hunt-*` calls (1 compile, 5 `hunt-run`, 1 `hunt-run-class`), no jcstress, no herd (no relaxed-memory candidate).
New logs are in `out/verify-logs/`; the agent's logs are untouched.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `IntDBProperty`: overlapping `set` calls leave the cache and the database with different values (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source of `setValue`/`getValue` and of the app's callers; `classic` re-run (FAIL, same trace); new test of the app's own usage, one setter thread and a two-worker pool (`classic` FAIL); contract from the docs and the native daemon that reads the table; upstream issues |
| G1 `VerifyError` when Lincheck retransforms `RootUtils` (TOOL-GAP) | **Genuine Lincheck defect**, new (same effect as L17, different trigger) | reduced to a 9-line method: a non-local `return` out of an inlined `useLines`; `RootConnectionLitmusTest.sc` re-run (FAIL, impossible outcomes) and re-run with bytecode verification off (PASS, 37 executions, only the correct outcome) |
| G2 `runBlocking` inside an operation crashes `sc`/`jmm` (TOOL-GAP) | **Genuine Lincheck defect**, a remaining case of **L19** (L15 mechanism) | reduced to `@Operation fun rb() = runBlocking { 7 }` plus one racing write/read; `jmm` and `sc` FAIL with "You've caught a bug in Lincheck", `classic` PASS, single-execution control PASS |

## F1. Two quick changes of a database-backed setting can leave the database, which the Magisk daemon reads, with the older value

**Source** (`kotlin-src/com/topjohnwu/magisk/core/repository/DBConfig.kt`, identical to upstream).
`setValue` stores the value under the delegate's monitor (lines 40–42) and then, outside it, launches the database
write: `thisRef.coroutineScope.launch { thisRef.settingsDB.put(name, value) }` (lines 43–45).
`getValue` (`@Synchronized`, line 32) reads the database only while `value == null` (lines 34–36).
In the app `coroutineScope` is `GlobalScope` (`Config.kt:16`), so every write is a separate coroutine on
`Dispatchers.Default`; `SettingsDao.put` (`SettingsDao.kt:10-14`) runs `REPLACE INTO settings` through
`MagiskDB.exec` (`MagiskDB.kt:26-30`, `withContext(Dispatchers.IO)`) and `Shell.Job.await` (`XSU.kt:16`, a second
`withContext(Dispatchers.IO)`). Nothing orders two launched writes. The agent's explanation is correct.
No access mode is involved: every cache access is under the monitor, so this is a plain interleaving.

**Who calls it.** All setters run on the main thread: `SettingsViewModel.kt:179` (`Config.zygisk`), `:209`
(`suAuth` → `suBiometric`), `:214` (`suMultiuserMode`), `:219` (`suMntNamespaceMode`), `HomeScreen.kt:308`
(`bootloop`, safe mode). So the agent's two-setter scenario does not occur in the app as such; the realistic trigger
is one thread changing a setting twice, with the two writes reordered by the pool. The agent named that variant but
could not test it. I tested it (below).

**Contract.** Evident, not stated in a sentence: `DBConfig.kt` has no KDoc (lines 1–61).
The class is the app's database-backed setting: `dbSettings(name, default)` (`DBConfig.kt:14-17`), `setValue` writes
`settingsDB.put(name, value)` (line 44). Magisk's docs: "Database storing settings and root permissions /
`MAGISKDB=$SECURE_DIR/magisk.db`" (`docs/details.md:76-77`); "if Safe Mode was triggered via key combo or the Magisk
app, all modules and Zygisk are disabled" (`docs/details.md:102`). The daemon applies the table, not the app's cache:
`native/src/core/su/daemon.rs:172-177` reads `multiuser_mode` through `get_db_settings()` whenever it builds the
decision for a requesting app (`get_su_info`, lines 154-166, reuses a decision only while its cache entry is fresh) (feature `su-check-db`, on by default: `native/src/core/Cargo.toml:11`); `native/src/core/db.rs:59-64,
110-113` reads `mnt_ns`, `zygisk` and `bootloop` from the same table. So the database must end with the value the
user set last; a reordered write loses that update. The same shape of contract was accepted for okio F1 and
artemis F2 in this run.

**Evidence** (no Lincheck memory model involved):
- `FindingDBPropertyOrderTest.classic` (agent's test, my re-run `out/verify-logs/FindingDBPropertyOrderTest.classic.log`):
  FAIL. `set(2) ‖ set(3)`, then `get(): 3`, `stored(): 2`. Trace: thread 1 stores 2 (`DBConfig.kt:41`), leaves the
  monitor, starts its write; switch inside `put`; thread 2 runs its whole `set(3)` (`table.put("zygisk", 3): null`);
  thread 1's `table.put("zygisk", 2): 3` lands last.
- `VerifyDBPropertyMainThreadTest.classic` (new, `tests/VerifyDBPropertyMainThreadTest.kt`,
  `out/verify-logs/VerifyDBPropertyMainThreadTest.classic.log`): FAIL. The app's own usage: thread 1 runs
  `set(2); set(3)`; the scope's dispatcher queues each launched write (FIFO, like the global queue of
  `Dispatchers.Default`); threads 2 and 3 each run one queued write; post `drain(); get(); stored()`.
  Results: `worker(): true`, `worker(): true`, `get(): 3`, `stored(): 2`. Trace: thread 2 takes the write of 2
  (`queue.poll(): Continuation#3`) and is switched out before `put`; thread 1 queues the write of 3; thread 3 takes it
  and runs `table.put("zygisk", 3)`; thread 2 then runs `table.put("zygisk", 2): 3`. Any sequential order runs the
  writes in FIFO order and ends with 3.
- Agent's `sc`/`jmm` logs of `FindingDBPropertyOrderTest`: FAIL with the same results (not re-run).

**Checker artefacts.** None of addendum §B1/§B3 applies: the failure is under `classic` on real memory; the objects
are created in the test constructor; no static state, reflection or records; the coroutine `launch` with a direct or
queueing dispatcher runs cleanly under every checker (the agent's `sc`/`jmm` logs show no replay error).
The fake `SettingsDao` makes each statement atomic, as one sqlite statement is; it does not create the reordering.

**Upstream.** Not found: GitHub issues and PRs of topjohnwu/Magisk searched for `IntDBProperty`, `DBConfig`,
`dbSettings`, "zygisk setting reverts", "zygisk toggle not saved", "multiuser mode not saved" (no related result; the nearest hit,
#9452 "Zygisk not consistently enabled on Android x86 emulator", was closed by the bot as an invalid report and gives no
detail that links it to this race).
`DBConfig.kt` last changed in `1240c2e35c` (2026-10-22); `setValue` has this shape since `3e38b8fed1` (2024-07-04);
unchanged on `master`.

**Severity: high** — an update is lost: the newer value of a setting is overwritten in the database by the older one,
while the app shows the newer value and never re-reads the table. The daemon applies the older value (superuser
multi-user and mount-namespace modes on every request; Zygisk and safe mode at boot), and the next start of the app
shows it. In practice the window is small: the second change has to come before the first write's shell command
starts (two dispatcher hops), i.e. a quick double toggle.

`explanations/F1.md` and `stories/F1.json` were rewritten around the app's usage (one setter thread, two pool
threads), with the values of `VerifyDBPropertyMainThreadTest.classic.log`; the story check passes (8 steps, 0 problems).

## G1. `VerifyError` when Lincheck retransforms a class with a non-local return out of `useLines`

**Genuine Lincheck defect.** `RootUtils` loads and runs without Lincheck (the warm-up calls it), but Lincheck's
retransformed version of `RootUtils.getAppProcessImpl` (`RootUtils.kt:50-70`) fails verification:
"Bad local variable type ... @3394: aload. Reason: Type top (current frame, locals[34]) is not assignable to reference
type" (`out/logs/diag/RootConnectionLitmusTest.sc.log`). The whole class then stays uninstrumented.

**Smallest reproducer** (`tests/ToolGapVerifyErrorMinTest.kt`, run with `HUNT_JVM_ARGS="-Xlog:exceptions=info"`,
`out/verify-logs/ToolGapVerifyErrorMinTest.sc.log`). Six classes, each with one never-called method and a companion
field the explored block touches, all loaded before the run. Verification fails for exactly the three methods with a
non-local `return` out of the lambda of `File.useLines` (which inlines `use`, a try/finally):
- `VeUseLinesReturn.f` (9 lines: `File(path).useLines { val line = it.firstOrNull(); if (line != null) return line };
  return null`): "Bad local variable type ... @1199: aload. Reason: Type top (current frame, locals[10]) is not
  assignable to reference type";
- `VeUseLinesElvisReturn.f` (`?: return null` inside `useLines`, as `RootUtils.kt:62`): @1138;
- `VeLoopUseLinesElvisReturn.f` (the loop of `RootUtils.kt:52-69`): @1362.

No error for `useLines` without a non-local return (`VeUseLines`, `VeLoopUseLines`) nor for a non-local return out of a
plain inline function without try/finally (`VeLoopInlineElvisReturn`). The trigger is the combination: a non-local
return through an inlined `finally`. The frames contain Lincheck's method-call locals (`ThreadDescriptor`,
`ResultInterceptor`) and many `Throwable` slots, so the injected code on the duplicated `finally` paths is the likely
place (hypothesis; Lincheck's transformers were not bisected).

**Effect**, re-run: `RootConnectionLitmusTest.sc` FAIL, exhaustive after 4 executions with outcomes
`proc=2 fs=0`, `proc=0 fs=2`, `proc=0 fs=0` besides the correct `proc=2 fs=2`
(`out/verify-logs/RootConnectionLitmusTest.sc.log`); 0 is the warm-up's service, overwritten before the threads
start, so no execution can return it. With `-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote`:
`sc` PASS, 37 executions, only `proc=2 fs=2` (`out/verify-logs/noverify/RootConnectionLitmusTest.sc.log`; the agent's
`jmm` run likewise: 39 executions). The reduced test shows the `VerifyError` but not wrong outcomes (its accesses all
stay in the uninstrumented class), as the agent found.

**Catalogue.** Not an existing defect: L17 has the same effect ("`VerifyError`; the calling class stays
uninstrumented") but its trigger is `Unsafe.unpark(Object)` and it is fixed (5afd50fa; agrona's `ToolGapUnsafeUnparkTest`
passes on experimental build). New defect of the L17 family.

## G2. `runBlocking` inside an operation: replay error and internal error under `sc`/`jmm`

**Genuine Lincheck defect.** `runBlocking { 7 }` is deterministic and single-threaded; `classic` passes everything.

**Smallest reproducer** (`tests/ToolGapRunBlockingMinTest.kt`, `out/verify-logs/ToolGapRunBlockingMinTest.{jmm,sc,classic}.log`),
three variants in one JVM:
- `RbAlone`: `@Operation fun rb() = runBlocking { 7 }`, one thread, one execution: `jmm` PASS, `sc` PASS, `classic` PASS;
- `RbInit`: `rb()` in the initial part, then `w() { x = 1 } ‖ r() = x` (two executions): `jmm` FAIL, `sc` FAIL
  ("Wow! You've caught a bug in Lincheck"), `classic` PASS;
- `RbThread`: `rb(); r()` ‖ `w()`: `jmm` FAIL, `sc` FAIL, `classic` PASS.

The first error, in the replay of the second execution, is
`Expected to replay event with label [0, 156] Read^req(CombinedContext@20::element) but got Read^req(CombinedContext@49::element)`
at `CombinedContext.get` ← `DispatchedTask.run(DispatchedTask.kt:99)` ← `EventLoopImplBase.processNextEvent` ←
`BlockingCoroutine.joinBlocking` ← `runBlocking`. The events match up to that point; then the same coroutine context
gets a different object number, and the replay diverges. No monitor, lazy load or library code is needed; the agent's
`ToolGapRunBlockingTest` is a larger instance. In its minimisation log the replay errors follow only the scenarios
whose `get()` runs `runBlocking` before a parallel part with two threads (scenarios 1, 3 and 5); the final internal
error, which the agent attributed to the single-threaded `get(); set(3); set(3)` printed just before it, prints no
scenario, and the single-execution control `RbAlone` passes, so it most likely belongs to the last failing scenario
(`get()`, then `set(3) ‖ set(3)`). It is not leftover thread-local state (L20): the thread's event loop is removed
after every `runBlocking` (`shutdown()` → `ThreadLocalEventLoop.resetEventLoop()`, kotlinx.coroutines 1.7.3
`EventLoop.common.kt:107-115, 217-219`), and the replay takes the same path up to the mismatch.

**Catalogue.** The symptom and mechanism are those of **L19** ("`suspend` operations and `startCoroutine` under the
experimental strategy: replay errors; the classic strategy passes"), whose cause is L15 (an object reached outside an
observed allocation gets a new number on replay). Both are listed as fixed in the kit's integration build (the experimental change, the experimental change),
and the experimental change's regression tests cover `suspendCancellableCoroutine` and `createCoroutine`, not `runBlocking`. So L19 is
not fully fixed: `runBlocking` in tested code still breaks the experimental checker on experimental build (`experimental build`).

## Runs made by the verifier

| # | Call | Result | Log |
|---|---|---|---|
| 1 | `hunt-compile` (3 new test files) | compiled | — |
| 2 | `hunt-run FindingDBPropertyOrderTest classic 120` | FAIL (`get(): 3`, `stored(): 2`) | `out/verify-logs/FindingDBPropertyOrderTest.classic.log` |
| 3 | `hunt-run VerifyDBPropertyMainThreadTest classic 120` | FAIL (`get(): 3`, `stored(): 2`) | `out/verify-logs/VerifyDBPropertyMainThreadTest.classic.log` |
| 4 | `hunt-run-class ToolGapRunBlockingMinTest 120` | jmm FAIL, sc FAIL, classic PASS | `out/verify-logs/ToolGapRunBlockingMinTest.{jmm,sc,classic}.log` |
| 5 | `HUNT_JVM_ARGS=-Xlog:exceptions=info hunt-run ToolGapVerifyErrorMinTest sc 120` | PASS (3 `VerifyError`s logged) | `out/verify-logs/ToolGapVerifyErrorMinTest.sc.log` |
| 6 | `hunt-run RootConnectionLitmusTest sc 120` | FAIL (impossible outcomes) | `out/verify-logs/RootConnectionLitmusTest.sc.log` |
| 7 | same, `-XX:+UnlockDiagnosticVMOptions -XX:-BytecodeVerificationRemote` | PASS (37 executions) | `out/verify-logs/noverify/RootConnectionLitmusTest.sc.log` |

All with `HUNT_LOG_DIR=repos/magisk/out/verify-logs` (run 7: `.../verify-logs/noverify`). The upstream files read for
this check (`Config.kt`, `SettingsDao.kt`, `MagiskDB.kt`, `SettingsViewModel.kt`, `HomeScreen.kt`, `XSU.kt`,
`docs/details.md`, `native/src/core/{db.rs,su/daemon.rs,Cargo.toml}`, kotlinx.coroutines 1.7.3 `EventLoop.common.kt`)
were fetched with GET requests into `upstream/` and deleted afterwards.
