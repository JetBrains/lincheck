# iBotPeaches/Apktool — verification (third run)

Verifier's re-check of `RESULT.md` / `findings.json` (artifacts `org.apktool:apktool-lib:3.0.3`,
`org.apktool:brut.j.util:3.0.3`, JDK 17; upstream `main` at `111870fc920b8645e13dd63393ce8b40657afe94`).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. Two threads that resolve new resource ids at the same time make `ResId.of` throw `ConcurrentModificationException` (BUG-SC) | **REAL-BUG** (BUG-SC, high) | Source of `ResId` (3.0.3 and `main`), every `ResId.of` caller, the threads of `ApkDecoder`/`ApkBuilder`, catch blocks on the decode path; `classic` and `realThreads` re-run (both FAIL); PR #4148 with its whole discussion and events; issues #711, #2251 / PR #2257, #1940, #2529, PR #4244; apktool.org docs, README, INTERNAL.md, ROADMAP.md; the 2.12.x `ResID` |
| Tool gap: `Thread.interrupt()` does not wake a parked thread under `sc`/`jmm` | **genuine, new** | Reduced to `tests/ToolGapInterruptParkMinTest.kt` (park + interrupt, park + unpark control, `Condition.await` + interrupt); `sc` FAIL (both interrupt programs deadlock, the unpark control passes), `classic` PASS; the agent's `ToolGapInterruptParkedTest.sc` re-run FAIL; the cause found in `lincheck-src` |

## F1. Two threads that resolve new resource ids at the same time make `ResId.of` throw `ConcurrentModificationException`

**Source.** `sources/brut/androlib/res/table/ResId.java`:
line 25 `private static final Map<Integer, ResId> sCache = new HashMap<>();`,
lines 33–35 `public static ResId of(int id) { return id != 0 ? sCache.computeIfAbsent(id, ResId::new) : NULL; }`.
No lock anywhere in the class. JDK 17 `HashMap.computeIfAbsent` reads `modCount` (HashMap.java:1219), calls the mapping
function (1220), throws if `modCount` moved (1221); an insertion sets `modCount = mc + 1` (1236). The classic trace
(`out/verify-logs/FindingResIdConcurrentOfTest.classic.log`) is exactly this: thread 2 reads `modCount` 4 and builds its
`ResId`, thread 1 runs a whole `of(0x7f010002)` (slot 3, `modCount` 5), thread 2 reads 5 and throws. The agent's
explanation is correct.

`ResId.of` callers (all in the resource package): `BinaryResourceParser.java` 404, 439, 635, 756, 779;
`BinaryXmlResourceParser.java` 682; `ResDecoder.java` 240, 280; `ResEntrySpec.java` 34; `ResPackage.java` 159, 166,
182, 226, 238, 260; `ResItem.java` 41, 44; `ResReference.java` 84; `ResStyle.java` 53; `ResAttribute.java` 116.
Framework install parses resources too (`Framework.java` 117–120; the agent wrote 117–119, corrected in the
explanation). No `catch` of `RuntimeException`/`Exception`/`Throwable` on the decode path (only `SmaliBuilder` has
one), and `ApkDecoder.decode` is `try { … } finally { … }` (lines 70–106): the exception reaches the library's caller.
Side effect, not needed for the verdict: lost insertions are harmless for lookups (`ResId.equals` compares `mId`,
lines 79–89), but `ResReference.equals` compares `mResId == other.mResId` by identity (`ResReference.java:146`), which
relies on the interning.

**Does apktool itself call `ResId.of` on two threads?** No. With `jobs > 1`, `ApkDecoder.decode` creates a
`BackgroundWorker(jobs - 1)` (line 68) and submits only smali jobs (`decodeSourcesSmali`, lines 150–164, which run
`SmaliDecoder.decode`); `decodeResources` and `decodeManifest` (lines 84–85, 171–204) run on the calling thread, and the
owner joins with `waitForFinish()` (lines 87–92). Nothing in `brut/androlib/smali/` references `ResId` or the resource
table (3.0.3 sources and `main` checked). `ApkBuilder` does the same with smali builds; resources go to aapt2. The only
other thread users are `OS.java:157` (process stream forwarders). So the CLI never overlaps resource decoding with
anything that calls `ResId.of`: the race needs two decodes (or a decode and a framework install) in one JVM, i.e.
library use.

**Contract.** No Javadoc, README or apktool.org page states a threading contract either way
(`docs/cli-parameters` only says `-j, --jobs <NUM>`: "Sets the number of threads to use when parallel operations are
available."; the FAQ, install and wiki pages say nothing about library use; #1940, owner, 2018: "We don't have any
documentation for using Apktool in a library environment."). Library use is intended: INTERNAL.md:37 (`main`)
"New to Apktool is publishing releases to Maven, so plugin authors can directly integrate." The API shares no object
between two `ApkDecoder(File, Config)` instances; `ResId.sCache` is the only mutable static on the resource path (the
other statics are constant tables, `Log`'s `ConcurrentHashMap`, and `Jar.sExtracted`, which serves aapt2 only).
The maintainers have treated concurrent use in one JVM as supported:
- #711 (2014, migrated 2015) "StringBlock isn't Thread Safe": "We are using the apktool in an multithreaded
  enviroment"; the owner committed the patch (closed as completed).
- #2251 (2019): a user running `Androlib.build` from an `ExecutorService`; the owner (iBotPeaches) answered "Thanks
  for the investigation. So maybe our temporary file creation for building the APK isn't thread safe. Are you
  available to make a pull-request to help solve this?" and merged the fix, PR #2257 (2020-04-11).
- On `main`, PR #4244 (collaborator IgorEisberg, merged 2026-10-11) put the other static cache, `JarUtils.sTmpCache`,
  under `synchronized (sTmpCache)` in `getResourceAsFile` (JarUtils.java:54–75).
- 2.x had no shared cache: `ResID` (2.12.x, `res/data/ResID.java`) was a plain `new ResID(id)`. The static
  `HashMap` came with "refactor: Apktool Remastered (#3885)", 2025-06-05. So parallel decodes that work with 2.x fail
  with 3.x.

**PR #4148 — what the maintainers said.** Outside contributor Luciftias, "fix: expert-level security, threading, and
bug fixes", opened 2026-06-08 06:46, 24 files and some 36 changes; its "Thread Safety" bullet lumps "`BackgroundWorker`
sync, `Jar` ConcurrentHashMap, `ResId` ConcurrentHashMap". The whole discussion is one comment, by collaborator
IgorEisberg at 07:44: "Many of these changes show a lack of understanding of the design and flow of the code." There
are no reviews and no inline comments, the owner never commented, and the `closed` event (08:25) was by the author
himself, not by a maintainer. Nothing in it is about `ResId` or about concurrent library use; the `BackgroundWorker`
part of that bullet (synchronising an owner-only list) is the kind of change the comment fits. So there is **no**
maintainer statement that concurrent use in one JVM is unsupported by design, and the precedents above point the other
way. The agent's report calls it "closed, unmerged" without saying the author closed it.

Verdict on the contract: an evident contract (independent instances of a library class can be used from different
threads; hidden process-wide state must not break that), backed by the maintainers' handling of #711 and #2251, not a
documented sentence. That is why it is `REAL-BUG` and not `BY-DESIGN`; the lead may weigh the missing written
contract differently.

**Checker artefacts.** None that matter: the Lincheck test touches static state created outside the run (the companion
object loads `ResId` and the test constructor removes the two ids from the cache), but the decisive evidence is the
`classic` trace (real JVM threads under the classic scheduler) and the `realThreads` method, which uses no Lincheck at all.

**Evidence (re-run).**
- `classic`: FAIL, the same report as the agent's (`of(2130771970): 2130771970 | of(2130771971):
  ConcurrentModificationException`, thrown at `HashMap.computeIfAbsent(HashMap.java:1221)` from `ResId.of(ResId.java:34)`).
- `realThreads` (two plain threads, disjoint fresh ids): FAIL, 2,410 `ConcurrentModificationException`s in 800,000
  calls (1,933 in phase A, 477 in phase B), and only 672,733 of the 800,000 ids in the cache afterwards (127,267 lost).
  The agent's run: 1,083 exceptions, 3,134 ids lost.
- `sc`/`jmm`: not re-run (the agent's logs show FAIL with the same results; not needed for a BUG-SC).

**Upstream.** No issue (searched for `ConcurrentModificationException`, "thread-safe", "thread safe", "concurrent",
"parallel", "multiple threads", "as a library"). `main` at `111870fc`: `ResId.java` lines 17–40 are identical to
3.0.3 (only `equals` was rewritten, by #4220), and `ApkDecoder` still decodes resources on the calling thread with smali
on the worker (main lines 87–129, 155–198). Newest release v3.0.3 (2026-07-20). PR #4148 (unmerged, closed by its author)
is the only proposal of a fix.

**Severity: high.** A core operation throws: `ResId.of` throws, and the exception aborts the caller's
`ApkDecoder.decode`. The cache corruption shown by the lost ids is not shown to damage any output, so not critical.

**Explanation and story.** `explanations/F1.md`: corrected `Framework.java` lines (117–120), added the line numbers of
`ApkDecoder.decode`'s `try`/`finally`, the 2.x note, the maintainers' precedent and the verifier's run; every other
line number and value checked against `sources/` and the logs. `stories/F1.json` checked unchanged
(`--check-story`: 5 steps, 0 problems).

## Tool gap. `Thread.interrupt()` does not wake a blocked thread under `sc`/`jmm`

**Reproducer.** `tests/ToolGapInterruptParkMinTest.kt` (verifier's reduction of the agent's
`tests/ToolGapInterruptParkedTest.kt`). Each program has a child that counts down a `CountDownLatch` and then blocks;
the main thread awaits the latch, acts, and joins the child.

| Program | JVM result | `classic` | `sc` |
|---|---|---|---|
| `parkInterrupt`: `while (!stop && !interrupted) park()`, main calls `t.interrupt()` | 1 | PASS | deadlock, `completed=0` |
| `parkUnpark` (control): same child, main sets `stop` and calls `LockSupport.unpark(t)` | 1 | PASS | PASS, 34 executions, exhausted |
| `awaitInterrupt`: `lock.lock(); while (true) cond.await()` on a `ReentrantLock` condition, main calls `t.interrupt()` | 2 | PASS | deadlock, `completed=0` |

The `sc` traces show `PARK` (resp. `cond.await()` / "switch (reason: wait on monitor)") in the child, then
`Thread#1.interrupt()` and `Thread#1.join()` in the main thread, and "All unfinished threads are in deadlock".
The agent's `ToolGapInterruptParkedTest.sc` re-run: FAIL, both programs deadlock (`completed=0`), as in its logs.
`jmm` was not re-run: the agent's `jmm` log shows the same, and the cause is in the strategy, shared by both models.

**What Lincheck does wrong** (`./lincheck-src/lincheck/src/jvm/main/org/jetbrains/lincheck/`, the source tree as
found; the kit runs `lincheck-libs` built from `experimental build`, and the runs behave as this code says):
`ManagedStrategy.unblockInterruptedThreads()` (`strategy/managed/ManagedStrategy.kt:556–575`) unblocks a thread whose
interrupt flag is set when its blocking reason is interruptible (`Parked`, `Waiting`, `ThreadJoin`,
`strategy/ThreadScheduler.kt:74–77`) and tells the tracker (`parkingTracker.interruptPark` /
`monitorTracker.interruptWait`). Only the classic strategy calls it, from `ModelCheckingStrategy.onSwitchPoint`
(`modelchecking/ModelCheckingStrategy.kt:91–99`, the call at line 98). `EventStructureStrategy.onSwitchPoint`
(`eventstructure/EventStructureStrategy.kt:417–419`) only records the thread, and the event-structure trackers do not
implement the hooks: `EventStructureMonitorTracker.interruptWait` (line 1054–1056) and
`EventStructureParkingTracker.interruptPark` (line 1248–1250) are both `TODO("Not yet implemented")`. `park()`
returns at once only if the flag is set *before* parking (`ManagedStrategy.kt:1130–1131`); an interrupt that comes
later never unblocks the thread, so it stays blocked, the joining thread blocks too, and the run is reported as a
deadlock. `Condition.await` is modelled as a monitor wait (`ManagedStrategy.kt:1921–1934`), so `LinkedBlockingQueue.take`
and every idle `ThreadPoolExecutor` worker hit the `Waiting` branch: `shutdownNow()` cannot stop a JDK pool
(`out/logs/BackgroundWorkerLitmusTest.sc.log`, `.jmm.log`, the owner had already returned `"1/2"`).

**Catalogue.** Not in `data/lincheck-issues.json` (37 entries; the nearest are L14, blocking `take`/`put` of JDK queues
that do not terminate, and L34, a timed park that waits for an unpark, both different triggers), not in
`GUIDE-RUN3.md` §1 or §6, not in `review/` and not in any other repository's `tool_gaps`. The guide's general note that
thread pools are not supported (`GUIDE.md` §5, addendum B3) is a usage rule, not this defect. **New.**

## Other remarks on the agent's work

- `tests/ToolGapInterruptParkedTest.kt`, header: "classic hung on the same program (TIMEOUT, no report)" refers to
  `BackgroundWorkerLitmusTest.classic` with 2,000 invocations (slowness, RESULT.md says so); the reproducer itself passes
  `classic`.
- `BackgroundWorkerLitmusTest` (`classic` PASS with 200 invocations; `sc`/`jmm` the tool gap above): agreed, no finding.
- The inventory and the scope agree with the sources I read (no relaxed accesses; `ResId.sCache` the only mutable
  static on the resource path).

## Runs made (6 `hunt-*` calls, logs in `out/verify-logs/`)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/apktool` (adds `ToolGapInterruptParkMinTest.kt`) | compiled 4 files |
| 2 | `hunt-run … FindingResIdConcurrentOfTest classic 120` | FAIL (CME), 12 s |
| 3 | `hunt-run … FindingResIdConcurrentOfTest realThreads 120` | FAIL: 2,410 CME / 800,000 calls, 127,267 ids lost |
| 4 | `hunt-run … ToolGapInterruptParkMinTest sc 120` | FAIL: `parkInterrupt` and `awaitInterrupt` deadlock, `parkUnpark` passes |
| 5 | `hunt-run … ToolGapInterruptParkMinTest classic 120` | PASS (all three programs, 200 invocations each) |
| 6 | `hunt-run … ToolGapInterruptParkedTest sc 120` | FAIL: both programs deadlock |
