# Verification — Anuken/Mindustry @ `19a0f40d44514f4802a8b79770456e7e32e34da0` (JitPack `com.github.Anuken.Mindustry:core:19a0f40d44`)

Verifier of the third run. I read the agent's `RESULT.md`, `findings.json`, `tests/`, `out/logs/`, `herd/`,
`explanations/` and `stories/`, and re-derived both candidates from `sources/` (the JitPack sources jar of `core` at
the pinned commit, and Arc's `arc-core` sources). I fetched (GET only) the few upstream files that are not in
`sources/`: `desktop/src/mindustry/desktop/steam/SNet.java` at the pinned commit, Arc's `InputStreamSender.java`,
`TcpIdleSender.java` and `Server.java` at `7445105cd2`, and AOSP ART's `code_generator_arm64.cc`,
`code_generator_arm_vixl.cc`, `instruction_builder.cc` and `runtime/interpreter/mterp/arm64ng/object.S`
(`refs/heads/main`, read on 2026-12-12). They were kept in `/tmp` and deleted afterwards.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. `Pathfinder.getTargetTile` sees `initialized == true` but `weights == null` (BUG-JMM-WEAK) | **REAL-BUG** (BUG-JMM-WEAK, high) | Source lines and access modes; happens-before edges through `Core.app.post`, the `TaskQueue` and the volatile `hasComplete` (none in the window); contract; `jmm`/`sc`/`classic` re-run (FAIL/PASS/PASS); all four herd tests re-run (JAM21 Sometimes, AArch64 C2 Sometimes, C1/interpreter Never, x86-TSO Never); new ART litmus (Sometimes) after reading ART's code generator; upstream |
| F2. Two concurrent streams get the same id (`StreamBegin.lastid++`) (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source; the reach through `NetConnection.sendStream`, `ArcConnection`'s override, Arc's `InputStreamSender`/`TcpIdleSender`/`Server`, and `SNet.SteamConnection`; the client's handling of two streams with one id; `classic`/`sc` re-run (FAIL/FAIL); upstream |
| G1. Identity hash 0 in analysed code (tool gap) | genuine, `new` (same as easyexcel G1, penpot G3) | Not re-run, as instructed; the agent's logs read |
| G2. `IncrementalStream` `jmm` timeout (tool gap) | genuine, L26 | Not re-run, as instructed; the agent's logs read |

Rule breach to record: the agent ran `javap` once on the JitPack jar outside the scripts (`RESULT.md`, Notes),
against `GUIDE.md` §1 (no JVMs outside the `hunt-*` scripts). It only read the class-file version and line
numbers; no action needed.

## F1. `Pathfinder.getTargetTile` can see a new flow field as initialized but read its weight array as null, and throws a NullPointerException on the main thread

**Source** (`sources/mindustry/ai/Pathfinder.java`), confirmed:

- `getField` (main thread, lines 357–369) creates the field (`weights == null`, `initialized == false`), caches it
  and posts `registerPath(field)` to the pathfinding thread's `TaskQueue` (line 366).
- The pathfinding thread runs it from `queue.run()` (line 330). `registerPath` (lines 477–495) calls `setup()`
  (line 479), which makes the plain store `this.weights = new int[length]` (line 657), allocates `searches` and
  `completeWeights` (lines 658–659), calls `frontier.ensureCapacity` (line 660) and makes the plain store
  `this.initialized = true` (line 661). Then it posts `mainList.add(path)` with `Core.app.post` (line 484) and
  fills the weights (lines 487–494).
- `getTargetTile` (main thread, "Main thread only", line 381) reads `path.initialized` (plain `boolean`, declared
  line 642) at line 387, then `path.hasComplete` (`protected volatile boolean`, line 618) and `path.weights` (plain
  `public int[]`, line 623) at line 407, and indexes the array at line 411.
- `hasComplete` is written only in `updateFrontier` once a field is complete (lines 544–547).

**Happens-before edges the agent might have missed — none in the window.**
`TaskQueue.run` (`sources/arc/util/TaskQueue.java`, lines 9–19) copies the tasks under `synchronized(runnables)` and
runs them *after* releasing the lock, so `registerPath`'s stores are not before any release the main thread
acquires, until the pathfinding thread's next `queue.run()` (one `Thread.sleep(updateInterval)` later, line 346);
and the main thread takes that lock only when it posts (a new field, a tile refresh). `Core.app.post(() ->
mainList.add(path))` (line 484) comes after `setup()`, so once the main thread drains the application's runnables at
the start of its next frame it is ordered; before that it is not. The volatile `hasComplete` is read *after*
`initialized` in program order, so it cannot order that read; when it reads `true` the main thread uses
`completeWeights`, which is then safely published, and the failing case is `hasComplete == false`. The
`synchronized(path.targets)` at line 398 runs only for fields with a positive refresh rate (`PositionTarget`), not
for `EnemyCoreField` (refresh rate 0), and the pathfinding thread does not take that monitor in `registerPath`.
The game calls `getTargetTile` for every ground unit every frame right after `getField`
(`pathfinder.getField(unit.team, costType, pathTarget).getNextTile(...)`, `AIController.java:154` — the agent wrote
153). The wave team's ground core field is preloaded on the main thread at world load (`preloadPath`, line 134), so
the race concerns fields first requested during play (other teams, cost types, field types).

**Contract.** `/** whether this flow field is ready to be used */ boolean initialized;` (lines 641–642), relied on by
`getTargetTile`: `//uninitialized flowfields are not applicable` (line 385). The roles are documented: "Gets next
tile to travel to. Main thread only." (lines 371, 376, 381), "Pathfinding thread only." (line 475). A
`NullPointerException` from the main thread's path query is not allowed by anything.

**Checker artefacts.** Two threads only (no relayed visibility); no read-back of an own write; no CAS; the racing
reads are in `Pathfinder`, not in JDK classes; no fences. The field and its arrays are allocated inside the scenario
(`T0:2347 Alloc TargetZeroField`, `T0:2571`/`T0:2582` the stores). The static inputs (`wwidth`/`wheight`,
`fieldTypes`, `Core.app`, `Vars.world`) are set once and only read. The two `[WARN] Failed to get object field offset
for field arg$1/arg$2` lines are the captured fields of the posted lambda, written once in the init part; they do not
touch the racing fields. The `Core.app` fake drops the posted `mainList.add`; in the game it runs a frame later,
which is exactly the window the scenario models.

**Evidence.**

- Re-runs (`out/verify-logs/`): `jmm` FAIL — `nextTile(): NullPointerException` at `Pathfinder.java:411`;
  graph: `T1:10 Read Plain ...initialized read=true rf: T0:2582` (the store at line 661), `T1:18 Read Volatile
  ...hasComplete read=false`, `T1:20 Read Plain ...weights read=null rf: T0:2347` (the allocation of the field).
  `sc` PASS (4 invocations, exploration exhausted). `classic` PASS (5000 invocations). So it is a relaxed-memory
  outcome, not an interleaving.
- herd7, all re-run:
  - `herd/PathfinderFlowfieldPublish.java.litmus` (JAM21): **Sometimes**.
  - `herd/PathfinderFlowfieldPublish.litmus` (AArch64, C2): **Sometimes**. Checked against `herd/README.md` and
    addendum §B1: reader `LDR initialized; LDAR hasComplete; LDR weights` (C2 emits a volatile load as `LDAR` with
    no leading barrier); writer `STR weights; DMB ISHST; STR initialized`, the `DMB ISHST` being the allocation
    barrier of `searches`/`completeWeights` between the two stores — the conservative choice, since it only makes
    the writer stronger. The file is correct.
  - `herd/PathfinderFlowfieldPublish-c1interp.litmus` (HotSpot interpreter / C1: `DMB ISH` before and `DMB ISHLD`
    after the volatile load): **Never**.
  - `herd/PathfinderFlowfieldPublish.x86-litmus` (x86-TSO, `herd7 -model x86tso-mixed.cat`): **Never**.
- ART (Android, arm64). The optimizing compiler (JIT and AOT) compiles a volatile field get through
  `CodeGeneratorARM64::LoadAcquire` (`code_generator_arm64.cc`, `HandleFieldGet` lines 2381–2389), which emits
  `ldarb` for a `boolean` (line 1971) with no barrier before it; nterp's `iget-boolean` of a volatile field also
  uses `ldarb` (`mterp/arm64ng/object.S`, line 149 and the slow path at lines 191–219), and plain gets are `ldrb`/
  `ldr`. Every `new-array` gets an `HConstructorFence` (`instruction_builder.cc`, `BuildConstructorFenceForAllocation`
  line 1562, called for new-array at line 3717), emitted as `DMB ISHST` (`VisitConstructorFence`, lines 6530–6533;
  `GenerateMemoryBarrier`, lines 2207–2228). Nothing orders the earlier plain load of `initialized` before the
  load of `weights`: an `LDAR` orders only later accesses, and the branch on `initialized` is a control dependency,
  which does not order two loads on Arm. New litmus `herd/PathfinderFlowfieldPublish-art.litmus` (writer with the
  `DMB ISHST`; reader `LDRB; CBZ; LDARB; LDR`): **Sometimes**. On 32-bit Arm, ART emits a volatile load as `ldr`
  followed by `DMB ISH` (`code_generator_arm_vixl.cc`, lines 6378–6384 and 5908–5926), which orders the earlier load,
  as in the C1/interpreter control: 32-bit devices are not affected.

So JAM21 and the Arm model for the instructions of both HotSpot's C2 and ART allow the outcome; x86 and HotSpot's
interpreter/C1 forbid it. `getTargetTile` is hot (every ground unit, every frame), so it runs C2-compiled on AArch64
HotSpot (Apple Silicon, Linux Arm) and compiled by ART on Android arm64. Not reproduced on hardware (no Arm machine;
jcstress is x86 only and the pattern is not store buffering).

**Severity: high.** The reproducer shows the core path query of the main thread throwing a
`NullPointerException`. (The lead's note called F1 "medium"; that matches the agent's *confidence*, not the
severity scale of the brief, under which a core operation that throws is high.)

**Upstream.** Not found: issue/PR search for `getTargetTile` (0), `Pathfinder.java:411` (0), "Pathfinder
NullPointerException" (#1100, 2019, older code), "Pathfinder crash" (10 issues; the two Android crash reports among
them, #9635 and #10269, carry an `OutOfMemoryError` in `ControlPathfinder` and no trace). `master` is still
`19a0f40d` (2026-11-18).

**Write-up corrected.** `explanations/F1.md`: `AIController.java` line 154 (not 153); "a plain `LDAR`" replaced by
"an `LDAR` (load-acquire) with no barrier before it", with the control dependency and the ART case added to the
brief and to the "Why" section; steps 3–4 now say which later read misses or sees each store (the writer's stores
stay in order on Arm; the reader's loads are what reorder). `stories/F1.json`: the same wording in steps 2–3;
`--check-story`: 9 steps, 0 problems.

## F2. Two streams started at the same time on two threads can get the same stream id (static non-atomic `StreamBegin.lastid++`); reachable on Steam-hosted games

**Source**, confirmed: `private static int lastid; public int id = lastid++;` (`sources/mindustry/net/Packets.java`,
lines 92–94) is a plain read-modify-write of a static field, run by the field initialiser of every `StreamBegin`.
`NetConnection.sendStream(Streamable)` creates the `StreamBegin` on the calling thread and tags every chunk with its
id (`NetConnection.java`, lines 108–125); `sendStreamAsync`'s default calls it directly (lines 98–101: "default
implementation assumes async stream sending is allowed"). The server calls it from `mainExecutor` tasks
(`sendAssetRequirements`, `NetServer.java` lines 538–545; `requestAssets`, lines 982–994) and from the main thread
(`sendWorldData`, lines 547–553; `sendTexture`, lines 560–574, documented "Should be called on main thread", line
559). `Vars.mainExecutor` is `Core.executor` (`Vars.java`, line 266), a pool of `OS.cores` threads
(`arc/Core.java`, line 32).

**Reach**, re-derived:

- `ArcConnection` (dedicated, LAN and Android hosts) overrides `sendStream` (`ArcNetProvider.java`, lines 428–451)
  and creates the `StreamBegin` in `InputStreamSender.start()`. Arc's `TcpIdleSender.idle` calls `start()` once
  (`TcpIdleSender.java`, lines 8–12), and `Server.update` calls `connection.notifyIdle()` for every idle connection
  (`Server.java`, lines 342–343) on the single "Net Server" thread (`ArcNetProvider.hostServer`, lines 384–392).
  Packets a server receives are also deserialized on that thread. So ArcNet hosts create every `StreamBegin` on one
  thread: not affected.
- `SNet.SteamConnection` (`desktop/src/mindustry/desktop/steam/SNet.java`, line 563) overrides only `send`,
  `isConnected`, `kickDisconnect` and `close`; it keeps the default `sendStream`, and its `send` is "Can be called
  on any thread." (line 614). So on a Steam-hosted desktop game the main thread and executor threads create
  `StreamBegin`s concurrently. (A Steam host also runs the ArcNet server, `SNet.hostServer` → `provider.hostServer`,
  line 267, whose ids come from the "Net Server" thread and race on the same counter too.)
- A lost update gives exactly the two overlapping streams the same id; later ids continue normally. The client keeps
  one builder map, so the duplicate hurts only when both streams go to the same client while both are open. In the
  base game a client's streams come one after another (asset requirements, then assets after the client's
  `requestAssets`, then the world), so the harmful case needs a mod or script that sends that Steam client a texture
  (`NetServer.sendTexture`, main thread) while its assets are being sent from the executor. Narrow, but within the
  documented APIs.

**What two streams with one id do on one client** (`Net.java`): the second `StreamBegin` replaces the first
stream's builder (`streams.put(b.id, ...)`, line 292); the chunks of both streams go into that builder (lines
299–303); once it has its total it is removed and built from the mixed bytes (lines 312–316); the next chunk with
that id finds no builder and throws "Received stream chunk without a StreamBegin beforehand!" (line 301). On a Steam
client the exception goes to `net.handleException` (`SNet.java`, lines 145–149) → `showError`, which disconnects the
client (`Net.java`, lines 137–139). One stream is lost, the other is built from mixed data, and the client is
disconnected.

**Contract.** No Javadoc on the id. Evident contract: the client identifies a stream by it (`Net.java`, lines 292
and 299–301, quoted above), and concurrent sends are expected ("default implementation assumes async stream sending
is allowed", `NetConnection.java:99`; "Can be called on any thread.", `SNet.java:614`; "concurrent streams are sent in
FIFO order", `ArcNetProvider.java:429`).

**Checker artefacts.** None: `lastid` is static, but the test compares the two ids of one execution, never an
absolute value, and the `classic` trace shows the plain interleaving.

**Evidence.** Re-runs (`out/verify-logs/`): `classic` FAIL — both threads read `Packets$StreamBegin.lastid ➜ 2` at
`Packets.java:94` before either writes, both write 3, outcome "same id". `sc` FAIL — 3 executions, exhausted,
`{distinct ids=2, same id=1}`. (`jmm` FAIL in the agent's run; not re-run.) An interleaving bug: no herd or jcstress
needed.

**Severity: high.** The id generator returns a duplicate id; on one client that makes a stream transfer fail with an
exception and drops the connection (a core operation returns a wrong result and an operation throws). Not critical:
no stored data is corrupted and the client can reconnect.

**Upstream.** Not found: issue/PR search for `StreamBegin`, `lastid`, "Received stream chunk", "stream chunk
without", `StreamBuilder` — no issue (only PR #2329, unrelated, matches the text loosely). `master` is still
`19a0f40d`.

**Write-up corrected.** `explanations/F2.md`: the brief now says the transfer fails and that only Steam-hosted games
are affected; the executor quote is at `NetServer.java` line 982 (not 983); new section "Which games are affected"
(the `ArcConnection` override and its single server thread, the Steam connection, the same-client condition).
`stories/F2.json`: the caption names the Steam host and the same client; a last step shows the client's exception
(`Net.java:301, 312-313`). `--check-story`: 8 steps, 0 problems.

## Tool gaps

- **G1** (identity hash 0 in analysed code, also for objects hashed before the run; `Net.getPacketId` misses its
  `Class` key): genuine, not in `data/lincheck-issues.json` (`new`), the same gap as easyexcel G1 and penpot G3,
  already verified there; not re-run. The agent's `out/logs/ToolGapClassKeyHashTest.{classic,sc,jmm}.log` show
  `missing/missing` under all three checkers.
- **G2** (`jmm` TIMEOUT on the `IncrementalStream` programs built on `LinkedBlockingQueue`, while `sc` exhausts them
  in 24 and 29 executions): genuine, L26 (lock-heavy code is slow under the experimental checker); not re-run.

## Runs made by the verifier

6 of the 10 allowed `hunt-*` calls, no jcstress:

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/mindustry` (a test source was newer than `out/classes`) | 6 files compiled |
| 2 | `hunt-run … mindustry.ai.FindingPathfinderUninitializedWeightsTest jmm 120` | FAIL (52.9 s) |
| 3 | `hunt-run … mindustry.ai.FindingPathfinderUninitializedWeightsTest sc 120` | PASS, 4 invocations, exhausted |
| 4 | `hunt-run … mindustry.ai.FindingPathfinderUninitializedWeightsTest classic 120` | PASS, 5000 invocations |
| 5 | `hunt-run … mindustry.net.FindingStreamBeginDuplicateIdTest classic 120` | FAIL |
| 6 | `hunt-run … mindustry.net.FindingStreamBeginDuplicateIdTest sc 120` | FAIL, `same id` in 1 of 3 executions |

All with `HUNT_LOG_DIR=repos/mindustry/out/verify-logs`. herd7 (free): the four agent tests and the new
`herd/PathfinderFlowfieldPublish-art.litmus`, results above.
