# Verification — square/leakcanary (run 3)

Verifier's re-check of the testing agent's `RESULT.md`, `findings.json`, tests and logs.
Tested code: `com.squareup.leakcanary:leakcanary-object-watcher:3.0-alpha-9` (the newest release on Maven Central,
`maven-metadata.xml` `<release>3.0-alpha-9</release>`, last updated 2026-06-24), and shark-hprof + shark-graph from
`github:square/leakcanary@7534888` (still the head of `main`, 2026-12-10). JDK 17.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1. A clear of `ReferenceQueueRetainedObjectTracker` (and so of `ObjectWatcher`) is visible half done: a retained object reads "not retained" and then "still strongly reachable" (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | Source lines and access modes; the classic trace step by step; contract (KDoc at 3.0-alpha-9 and `main`, 2.14 code, the commit and PR that dropped the lock, release notes); LeakCanary's own callers and readers at `7534888`; re-ran `classic`, `sc`, `jmm` of the finding test and `classic` of the `ObjectWatcher` variant (all FAIL); a test-only `*Fixed*` copy that removes before clearing passes `classic`; upstream issues/PRs, `main`, newest release |
| G1. okio 2.2.2 `Buffer` fails Lincheck's control-flow analysis (TOOL-GAP) | genuine Lincheck defect: penpot's G2 (not catalogued yet) | Log stack; a bytecode scan of okio 2.2.2 shows the `nop … athrow` filler after a `goto`/`athrow` that penpot's reproducer uses; the failing `sc`/`jmm` result is a tool artefact |
| G2. `ConcurrentModificationException` in `SnapshotTracker.restoreValues` (TOOL-GAP) | genuine Lincheck defect: zxing's G1 (not catalogued yet) | Log stack matches zxing's reduction; not re-run |
| G3. Shark reads too slow under the checkers (TOOL-GAP) | L26 | Logs |

No log of the agent or of this verification contains `Failed to retransform classes in batch` or a `VerifyError`;
`Unable to transform` appears only in the three okio 2.2.2 logs (`out/logs/okio-2.2.2/`, G1).

## F1. A clear of `ReferenceQueueRetainedObjectTracker` is visible half done: a retained object reads "not retained" and then "still strongly reachable"

**Source** (`sources/leakcanary/`, identical to `main` at `7534888`: downloaded and diffed
`ReferenceQueueRetainedObjectTracker.kt`, `ObjectWatcher.kt`, `KeyedWeakReference.kt`, `TrackedObjectReachability.kt`,
`RetainedObjectTracker.kt`). The agent's explanation is right:

- `ReferenceQueueRetainedObjectTracker.kt:26` — `watchedObjects` is a `ConcurrentHashMap<String, KeyedWeakReference>`.
- `:122-127` `clearObjectsTrackedBefore`: `filter` copies the matching entries into a new map (`:123-124`),
  `forEach { it.clear() }` clears every copied reference (`:125`), and only then
  `watchedObjects.keys.removeAll(...)` removes the keys (`:126`). `clearAllObjectsTracked` (`:132-135`) has the same
  two steps.
- `KeyedWeakReference.kt:49-52` — `clear()` calls `super.clear()` and then writes the `@Volatile`
  `retainedUptimeMillis = -1L` (`:43-44`); `retained` is `retainedUptimeMillis != -1L` (`:46-47`).
- `:102-114` — `isStronglyReachable` is `watchedObjects[key] != null`; `isRetained` is
  `watchedObjects[key]?.retained ?: false`. Both are lock-free `ConcurrentHashMap.get`s.

The classic trace (`out/verify-logs/FindingTrackerClearWindowTest.classic.log`) is this interleaving: T2's `isRetained`
looks K up and gets R (`:112`); T1 copies {K → R}, clears R (mark −1, `KeyedWeakReference.kt:51`) and enters
`ConcurrentHashMap.replaceNode` for K, taking the bin's monitor; T2 reads R's mark −1 (`isRetained == false`, `:113`)
and then `isStronglyReachable` finds R through the lock-free `get` (`:105-106`, `true`); T1 then unlinks the node
(`setTabAt(..., null)`). Every access is a CHM operation or a volatile field, so this is an interleaving of real
threads; no weak memory, no JDK-internal read, no object created outside the scenario, no static state that matters
(UUID keys differ per run; `SharkLog` is a no-op). None of the shapes of addendum §B1/§B3 applies.

**Contract.**
- "[ReferenceQueueRetainedObjectTracker] is thread safe." — `ReferenceQueueRetainedObjectTracker.kt:16`.
- "[ObjectWatcher] is thread safe." — `ObjectWatcher.kt:16`; `ObjectWatcher` delegates `RetainedObjectTracker` to the
  tracker (`:26-30`) and `clearObjectsWatchedBefore` calls `clearObjectsTrackedBefore` (`:99-101`).
- "true if the tracked object is currently strongly reachable." (`TrackedObjectReachability.kt:5`, `isStronglyReachable`);
  "true if the track object has been marked as retained and is currently strongly reachable."
  (`TrackedObjectReachability.kt:16`, `isRetained`); "Clears weak reachability expectations for objects that were
  created before [uptime]." (`RetainedObjectTracker.kt:40`).

The observed pair (`isRetained` `false`, then `isStronglyReachable` `true` on the same thread) matches no order of the
clear and the two queries: `false` places the reader after the clear, where the object is no longer tracked. With one
tracked object the weak consistency of a map iteration cannot explain it, and the per-object queries are not
aggregates (addendum §B4 does not apply). The same shape was accepted as `REAL-BUG` medium for Vavr's
`Future.cancel` (F166: `isCancelled()` `true` while `isCompleted()` is still `false`).

History of the contract (GET only): LeakCanary 2.14 (`v2.14`, `leakcanary-object-watcher/src/main/java/leakcanary/ObjectWatcher.kt`)
says "[ObjectWatcher] is thread safe." (`:32`), keeps the map in a `mutableMapOf` (`:50`), and marks every getter
(`:59, :69, :79, :90`), `clearObjectsWatchedBefore` (`:169`, same clear-then-remove code at `:172-173`),
`clearWatchedObjects` (`:179`) and `moveToRetained` (`:184`) `@Synchronized`. Commit `16ab2432` "Refactor reachability
APIs" (Pierre-Yves Ricau; PR #2612, merged 2024-01-04, first released in 3.0-alpha-1) moved the map into the new
`ReferenceQueueRetainedObjectTracker` as a `ConcurrentHashMap`, dropped every `@Synchronized`, kept the clear code, and
kept/added the "is thread safe" sentences. The PR description ("Starting to pull out the core pieces into clean APIs,
without breaking existing users.") and the 3.0-alpha-1 release note ("ObjectWatcher APIs refactor", `docs/changelog.md`)
say nothing about weaker thread safety. The only later change to the tracker (`0e20a37e`, 2024-05-01) fixes a KDoc
link.

**Who can read during the clear.**
- LeakCanary itself (pinned commit `7534888`, sparse clone): `HeapDumpTrigger` clears on its background handler
  (`leakcanary-android-core/.../HeapDumpTrigger.kt:196`) and reads `retainedObjectCount` only on that handler
  (`:105, :109, :135, :139`, and `:243` inside `backgroundHandler.post`). The instrumentation helpers clear on the test
  thread (`AndroidDetectLeaksAssert.kt:82`, `DetectLeaksAfterTestSuccess.kt:30`) after reading `hasTrackedObjects` /
  `hasRetainedObjects` on that thread (`AndroidDetectLeaksInterceptor.kt:19-53`). No production code calls
  `RetainTrigger.isRetained` or `isStronglyReachable`. The one cross-thread overlap is `AppWatcher`'s retained check,
  posted to the main thread (`AppWatcher.kt:35-39`), which calls `markRetainedIfStronglyReachable` → `moveToRetained`
  (`ReferenceQueueRetainedObjectTracker.kt:137-144`): inside the window it re-marks the removed reference and calls the
  listener once more, which the order "check, then clear" also produces (`ObjectWatcherRacesTest` scenario 1 passes
  under all three checkers); the re-marked reference has its referent cleared and is no longer in the map, so nothing
  reads it. A single `retainedObjectCount` read during the clear is also explained by an order.
- Library users: `ReferenceQueueRetainedObjectTracker`, `RetainedObjectTracker`, `TriggeredDeletableObjectReporter`
  and `TrackedObjectReachability` are public API of the `leakcanary-object-watcher` artifact, and `ObjectWatcher` is the
  type of `AppWatcher.objectWatcher`. Every query (`isRetained`, `isStronglyReachable`, `isDeletable`,
  `hasRetainedObjects`, `retainedObjectCount`, `hasTrackedObjects`, `trackedObjectCount`, `trackedWeakReferences`,
  `retainedWeakReferences`, `ObjectWatcher.hasWatchedObjects`, `retainedObjects`) reads the map without a lock and can
  land between `:125` and `:126`. A known external caller of the same `ObjectWatcher` methods is Android Studio's
  Profiler bridge, which calls `getRetainedObjectCount()` and `clearObjectsWatchedBefore(long)` reflectively (PR #2925,
  merged 2026-08-03); its threads are not documented there.

**Evidence without Lincheck's memory model.** `classic` fails (agent: 25.7 s; verifier: 20.7 s) with the interleaving
above; `sc` and `jmm` give the same results. As a control, `tests/FindingTrackerClearWindowFixedTest.kt` (new) runs the
same scenario against a test-only copy, `ReferenceQueueRetainedObjectTrackerFixed`, that is the original class except
that both clears do `watchedObjects.remove(key)?.clear()`: `classic` PASS, 5000 invocations, no failure. So the
expectation of the test is met by a tracker whose clear is atomic per entry, and the failure is the library's.

**Severity: medium.** The reproducer shows a status query (`isStronglyReachable`, and through `ObjectWatcher`
`hasWatchedObjects`) answering with the state before the clear after the same thread saw the clear take effect: "a
query or status method is wrong for a while". Nothing is lost or corrupted, the window closes when the clear returns,
and LeakCanary's own code never observes it; only callers of the public API that read from another thread do. That
narrows who is affected, but by the rules severity follows the effect the reproducer shows, not the likelihood; the
same effect was rated medium for F166.

**Upstream.** Not found: issue and pull-request searches of `square/leakcanary` (2026-12-12) for
`clearObjectsTrackedBefore`, `clearObjectsWatchedBefore`, `ReferenceQueueRetainedObjectTracker`,
"RetainedObjectTracker thread", "ObjectWatcher synchronized", "ObjectWatcher race", "ObjectWatcher thread safe" return
nothing related (only #2904, design docs, and #2925, the Studio bridge). The code is unchanged in 3.0-alpha-9 and on
`main` (`7534888`, 2026-12-10). Fix: remove each entry before clearing it, or restore the lock around the clears and
`moveToRetained`.

**Explanation and story.** `explanations/F1.md` and `stories/F1.json` reviewed and corrected: the steps now follow the
classic trace exactly (T2 looks R up before the clear and reads its mark after it; T1 holds the bin lock without having
unlinked the entry), the contract paragraph argues from "thread safe" and the impossible order instead of the
`isRetained` definition alone, and the `HeapDumpTrigger` line names its module. Every line number was read in
`sources/leakcanary/` (or, for `HeapDumpTrigger.kt`, in the pinned commit). `--check-story`: 10 steps, 0 problems.

## Tool gaps

**G1 — okio 2.2.2's `okio.Buffer` runs uninstrumented ("Jump edge must be produced by the last opcode of the source
block").** Genuine Lincheck defect; it is penpot's G2 (verified there with `repos/penpot/tests/ToolGapDeadCodeTest.kt`:
an instruction after an unconditional `goto`/`athrow` that is not a jump target joins the previous basic block,
`BasicBlockControlFlowGraph.validateEdgeInvariants` throws, and `LincheckClassFileTransformer` leaves the whole class
uninstrumented). Not yet in `data/lincheck-issues.json`. New here is only the trigger: a bytecode scan
(`scripts/deadcode.py`, no JVM) of `okio-2.2.2.jar` finds the same filler (`nop, nop, athrow` after a `goto` or
`athrow`) in 18 methods of 11 classes, including `Buffer.selectPrefix$jvm` and `Buffer.indexOfElement`, `Timeout`,
`Pipe`, `RealBufferedSource`, `InflaterSource`, `Utf8`; okio-jvm 3.18.2, `leakcanary-object-watcher` 3.0-alpha-9,
`shark-log` and the shark classes compiled with kotlinc 2.2 have none. okio 2.2.2 was built with the Kotlin 1.2/1.3
toolchain (its POM depends on `kotlin-stdlib` 1.2.60), so the bug is not limited to Clojure: Kotlin libraries built
by older compilers trigger it too. Effect here:
`sc`/`jmm` report an impossible `KotlinNullPointerException` in `okio.Segment.pop` plus a hang
(`out/logs/okio-2.2.2/HprofHeapGraphReadTest.{sc,jmm}.log`): Shark gives each pooled `Buffer` to one thread at a time
through a `ConcurrentLinkedQueue` (`RandomAccessHprofReader.kt:48-71`) and okio 2.2.2's `SegmentPool.take` and
`recycle` run under `synchronized(this)` (tag `2.2.2`, `okio/src/main/kotlin/okio/SegmentPool.kt:36-37, 49-53`), so this
is the checker's half-instrumented state, not a Shark bug. No new reproducer: penpot's covers the mechanism
and an okio-based one would need okio 2.2.2 on a classpath that holds okio 3.

**G2 — `ConcurrentModificationException` in `SnapshotTracker.restoreValues`.** Same stack as zxing's G1
(`SnapshotTracker.kt:335` ← `:132` ← `ManagedStrategy.restoreMemorySnapshot` ← `runInvocation(ManagedStrategy.kt:250)`),
which the zxing verifier reduced (`repos/zxing/tests/ToolGapTimeoutSnapshotRestoreTest.kt`): after an invocation
timeout, the restore iterates the snapshot while a test thread that outlived the timeout still records into it. Here the
`jmm` run of `HprofHeapGraphReadTest` (okio 3.18.2) crashed after 89.6 s in scenario 1, consistent with an over-long
first invocation. Not re-run.

**G3 — timeouts.** L26: Shark record reads (`HprofHeapGraphSharedIndexTest` `jmm` did not finish the custom scenario
in 400 s; `HprofHeapGraphReadTest` `sc`/`classic` timed out), the tracker and watcher random tests under `sc`/`jmm`,
and `GraphContextTest` `jmm`.

## Notes on the passes

- **Shark (unreleased).** The only concurrent-read result is a `classic` PASS of `HprofHeapGraphSharedIndexTest`
  (4 scenarios, 400 invocations, none exhausted). It is weak: it tests `main` after `91f6932f` (unreleased), the shark
  classes were compiled against okio 2.2.2 but ran with okio-jvm 3.18.2 because of G1, and okio 3's `Buffer` and
  `SegmentPool` are different code from the okio 2.x that Shark declares (`libs.okio2`). `sc`/`jmm` never finished.
  `GraphContextTest` passed `sc` (9 scenarios, 3073 invocations) and timed out under `jmm`; `classic` was not run.
- **Tracker/watcher random tests** pass `classic` only (`sc`/`jmm` TIMEOUT); the evidence for F1 is in the custom
  scenarios.

## Runs made by the verifier

Logs in `out/verify-logs/`. 6 `hunt-*` calls of the budget of 10; no jcstress (not needed for an interleaving bug), no
herd.

| # | Call | Result |
|---|---|---|
| 1 | `hunt-run FindingTrackerClearWindowTest classic 120` | FAIL, 20.7 s (`isRetained(0): false`, `isStronglyReachable(0): true`) |
| 2 | `hunt-run FindingTrackerClearWindowTest sc 120` | FAIL, 29.9 s, same results |
| 3 | `hunt-run FindingTrackerClearWindowTest jmm 120` | FAIL, 29.1 s, same results |
| 4 | `hunt-run ObjectWatcherRacesTest classic 150` | FAIL, 38.8 s, scenario 2 (`retainedObjectCount(): 0`, `hasWatchedObjects(): true`) |
| 5 | `hunt-compile repos/leakcanary tests/FindingTrackerClearWindowFixedTest.kt` | compiled (only this file; `out/classes` kept) |
| 6 | `hunt-run FindingTrackerClearWindowFixedTest classic 120` | PASS, 84.0 s, 5000 invocations, no failure |

The upstream sparse clone (`upstream/`) and the downloaded files (`upstream-dl/`) were deleted at the end.
