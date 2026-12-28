# Verification — CodePhiliaX/Chat2DB (now OtterMind/Chat2DB) @96428d5a, chat2db-community-server

The verifier re-checked the testing agent's candidates and tool gaps (`RESULT.md`, `findings.json`).
`CodePhiliaX/Chat2DB` redirects to `OtterMind/Chat2DB` (GitHub API: 301 to repository 656227652).
Sources read: `java-src/` (the tested files), and, by GET from `raw.githubusercontent.com` at the pinned commit,
the same files unmodified plus the callers `DbCellValueServiceImpl`, `DbLargeValueTokenServiceImpl`,
`DbCellValueController`, `SqlExecutionConsumer`, `DbDmlExecutionServiceImpl` and the upstream
`FileResultSnapshotStoreTest`. No clone was made.

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| Setup: six hand-delomboked files, the `ConfigUtils` stub, file methods as ignored sections | **sound** | every `java-src/` file diffed against the pinned upstream file; stub references; what the ignored methods touch; when they run in the two traces |
| F1 A release that arrives while the last lease is dropped is lost (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source lines and access modes; classic re-run FAIL, same trace; contract (Javadoc, upstream test, PR #2975); callers and threads; how long the snapshot really stays; upstream `main`, v5.3.9-beta.2, v5.3.8, issues and PRs |
| F2 `release()` deletes a snapshot under a lease taken between its check and its delete (BUG-SC) | **REAL-BUG** (BUG-SC, critical) | source lines; classic re-run FAIL, same trace (switch inside `ConcurrentHashMap.replaceNode`, before the bin is emptied); contract; callers and threads; upstream as F1 |
| G1 `java.nio.file` calls faked and throwing | tool limitation, as gkd's G3; not re-run (per the lead) | first-run logs read: `IllegalStateException: File operations are not supported in Lincheck` from `snapshotDirectory` (line 1018) |
| G2 slow experimental checker on `TaskEventThrottle` | L26; not re-run | first-run logs: `sc`/`jmm` TIMEOUT at 120 s, `classic` PASS in 85 s |

`RunningTaskTest` and `TaskEventThrottleTest` (NO-FINDING) were not re-checked; their pass counts in the logs match
`RESULT.md` (15 executions with 4 of 4 scenarios exhausted; 1220 executions with 3 of 6 exhausted).
The two observations in `RESULT.md` § Notes (`TerminalSession.detach`, `ApplicationExitCoordinator`) are not
candidates and were not checked.

## Setup

**Delombok.** The diffs against the pinned upstream files are one line each and contain only what Lombok generates:
- `@Slf4j`: a `private static final org.slf4j.Logger log` appended to the class line of
  `FileResultSnapshotStore.java:51`, `CursorTextReader.java:19` and `RunningTask.java:19`.
- `@Data` of `ResultSnapshot` (appended to line 133): getters for all fields and setters for the two non-final ones
  (`expiresAt`, `releaseRequested`). `isReleaseRequested()` is written by hand upstream, so Lombok would not generate
  it either.
- `@Data @Builder` of `ResultSnapshotCell` (line 43) and `SnapshotReadChunk` (line 27): accessors, the
  package-private all-arguments constructor and the builder, matching the fields upstream (no `@Builder.Default`).

The generated `equals`, `hashCode` and `toString` are left out. No tested path calls them: snapshots are map values
and are never compared, and `cells.clear()` does not compare values. All other files are byte-identical
(`LeasedCellReader`, `IResultSnapshotStore`, `ResultCursorHold`, `SnapshotCellStorage`, `BusinessException`,
`TaskEventThrottle`, `CancellationToken`, `TaskCancelable`).

**`ConfigUtils` stub.** Its one method, `getEnvBasePath()`, throws. The only reference in `java-src/` is the
no-argument constructor (`FileResultSnapshotStore.java:140`), and the tests use the `Path` constructor (line 143).
So it never runs.

**Ignored file sections.** `snapshotDirectory` (line 1017-1019), `deleteDirectory` (1025-1040) and `writeIndex`
(315-332) run as ignored sections, so there are no thread switches inside them. They touch only the file system;
`writeIndex` also iterates `snapshots.keySet()` without changing it. They run only in the delete branch of
`release()` (lines 513-514), *after* the lease check (499) and the map removal (504). In the F1 trace no thread
reaches them. In the F2 trace they run after both decisive steps. Ignoring a section only removes interleavings and
cannot create an outcome. Both findings are about the lease count and the map, not file contents, so the ignored
sections cannot change their outcome.

**Test fixture.** The tests put one `ResultSnapshot` into the private `snapshots` map by reflection in the test
constructor instead of calling `register()`. `register()` (lines 366-373) creates the same object with real
timestamps, puts it in the map and writes the index. The timestamps are read only by `evictExpired` and
`evictOverCapacity`, which the tests do not call.

## F1. A release that arrives while the last lease is dropped is lost; the snapshot is kept until a later release

**Source.** `release()` reads the snapshot from the map (line 498), then reads the lease count (line 499 →
`ResultSnapshot.hasLease`, `leases.get()`, line 123, volatile). If the count is positive, it sets the flag
(line 501 → `requestRelease`, line 131, volatile write) and returns. `unhold()` drops its lease (line 483 →
`releaseLease`, `updateAndGet`, line 119), then reads the flag (line 484 → line 127) and calls `release` only if the
flag is set and no lease is left. If the whole of `unhold()` runs between lines 499 and 501, `release` acts on count
1 and `unhold` acts on flag `false`. Neither deletes. The agent's explanation and lines are correct.

**Correction.** The snapshot is *not* "never deleted" (the lead's wording) or kept "until the expiry sweep" only.
Any later `release` of it deletes it, because it now has no lease. In the product, that later release comes from the
store's sweep (`evictExpiredSnapshots`, lines 171-177 → `evictExpired`, 518-533). The sweep deletes the snapshot once
its lifetime is over, 30 minutes after registration (`SNAPSHOT_TTL`, line 85, set at line 369). If the snapshot still
has read tokens, the token service's 60-second sweep deletes it earlier, when the last token expires
(`DbLargeValueTokenServiceImpl.java:35` 10 minutes, 228-245, 308). So the effect is a lost release request and a
leak bounded by the 30-minute lifetime. The explanation and the story were corrected to say so.

**Contract.** `ResultSnapshot.java:54-57`: "Set when a release arrives while a lease is still open: the content is
deleted as soon as the last lease is dropped, so a running stream is never cut short."
The upstream test `FileResultSnapshotStoreTest.java:783-785` asserts it: `store.unhold(...)`, then
`assertFalse(store.exists(...), "the deferred release happens as soon as the last lease is gone")`.
PR #2975 says "leases keep content alive while an execution streams or a download runs; a release is deferred rather
than truncating a transfer". The TTL sweep is documented as the fallback for "a snapshot whose owner never came back
for it" (lines 167-170). It is not meant for a snapshot that was explicitly released.

**Reachability.** The store is a Spring singleton (`@Component`, line 50). The paths:
- A download takes its lease in its stream's constructor and drops it in `close()` or at the end of the content, on
  the HTTP request's thread (`DbCellValueServiceImpl.java:346, 350-359, 375`).
- The query execution, on its own thread, re-runs a result set: it drops its lease on the previous snapshot and then
  releases it unconditionally (`SqlExecutionConsumer.java:217-221`). A download of the previous snapshot that ends
  at that moment loses the release. This is the minimized scenario.
- The `isIdle`-filtered releases also reach it if a whole short download fits between `isIdle` and the check at
  line 499: the endpoint `POST /api/rdb/cell/release` (`DbCellValueController.java:48-50` → `releaseTokens` →
  `DbLargeValueTokenServiceImpl.java:308`), the token sweep, and the store's expiry sweep.

**Evidence.** `classic`, re-run by the verifier: FAIL (`out/verify-logs/FindingSnapshotLostReleaseTest.classic.log`,
the same report as the agent's). `hold(); unhold() ‖ release(); exists(): true`. Trace: `release` →
`snapshots.get` → `hasLease(): true` (`leases.get(): 1`) → switch → the whole `unhold()`: `updateAndGet` 1→0,
`isReleaseRequested(): false` → `releaseRequested = true` → `exists(): true`. Both sequential orders give `false`.
The agent's `sc` and `jmm` FAIL with the same result.

**Severity: high.** A release request is lost. The unleased snapshot keeps its in-memory cells (budget 32 MiB,
line 68), its spilled files (up to 1 GiB, line 74) and any database cursor and connection it holds (lines 511-512)
until a later release, at most the 30-minute lifetime. This is a resource leak, so high. It is not critical: no data
is lost and the leak ends by itself.

**Upstream.** Not found. Issue search (`snapshot release`, `snapshot lease`, `unhold`, `snapshotExpired`,
`FileResultSnapshotStore`): nothing relevant. PRs on snapshot leases: #2972, #2975 and #2980 add the feature. #3013
(closed, not merged) touches `ResultSnapshot` and `IResultSnapshotStore` but not the lease methods. `main` head is
the pinned `96428d5a` (2026-11-11). The newest release, v5.3.9-beta.2 (2026-10-29), has `FileResultSnapshotStore.java`
and `ResultSnapshot.java` byte-identical to the pinned commit. The newest stable release, v5.3.8 (2026-10-09), has
the same `hold`/`unhold`/`release` (lines 408-447, without the cursor-hold lines).

## F2. `release()` deletes a snapshot under a lease taken between its lease check and its delete

**Source.** `release()` reads the count (line 499: 0) and then removes the snapshot (line 504). It clears the cells
and the memory count (508-509), discards the cursor readers (510), closes the cursor holds (512), deletes the
directory (513) and rewrites the index (514). It never reads the count again. `hold()` (470-475) reads the map
(471), which still holds the snapshot, and increments the count (473 → `ResultSnapshot.java:115`). Between lines
499 and 504, nothing excludes it. In the `classic` trace the switch falls inside `ConcurrentHashMap.replaceNode` of
line 504, after the bin lock and before `setTabAt(..., null)`. `hold`'s lock-free `get` still finds the node there.
That is a real `ConcurrentHashMap` state and equivalent to a switch between lines 499 and 504.
The agent's explanation and lines are correct.

**Contract.** `ResultSnapshot.java:48-51`: "Number of open writers or readers that need the content to stay on disk,
so a streaming execution or a long download is never cut short by a release."
`IResultSnapshotStore.java:87-92` (`hold`): "Keeps the content alive while a writer or a long download still needs
it." PR #2975: "a release is deferred rather than truncating a transfer". The token service's own comment states the
intent too (`DbLargeValueTokenServiceImpl.java:306-308`): "A snapshot that is still being captured (or is being
downloaded) must survive …".

**Reachability.** A download calls `hold` in its stream's constructor on the request thread
(`DbCellValueServiceImpl.java:346`). Releases of idle snapshots come from other threads:
- the endpoint `POST /api/rdb/cell/release` and the token service's 60-second sweep, both `isIdle` then `release`
  (`DbLargeValueTokenServiceImpl.java:228-245, 286-309`), and `releaseUnusedFor` at the end of an execution (258-260,
  called from `SqlExecutionConsumer.java:67`);
- the store's expiry and capacity sweeps (518-560);
- the execution's re-run release (`SqlExecutionConsumer.java:220`).

`isIdle` does not help, because the window is inside `release()`. The observable product effect is a download whose
lease was taken and which keeps reading after it, and is then cut short: its next `read` → `requireSnapshot` throws
`largeCellValue.snapshotExpired` (lines 562-567). A release that lands entirely *before* the `hold` also makes the
download fail. That order is legal, because `hold` is void and the download never checks it, but there no read after
the lease succeeds.

**Evidence.** `classic`, re-run by the verifier: FAIL (`out/verify-logs/FindingSnapshotReleaseUnderHoldTest.classic.log`,
the same report as the agent's). `release() ‖ hold(), exists(): true; exists(): false`. If `hold` comes first,
`release` defers and the snapshot survives. If `release` comes first, thread 2's `exists` is `false`. The agent's
`sc` and `jmm` FAIL with the same result. The random `ResultSnapshotStoreTest` found it first under all three
checkers.

**Severity: critical.** The store deletes content under an open lease. The lease is the exclusion between readers
and the deleter, and it is broken. The holder loses the data it was promised, and a running download is cut short.
The lead may weigh that the lost data is a copy of a query result: re-running the query gets it back, unless it was
read from a cursor that is now closed. On that view, high ("a core operation throws") is the alternative.

**Upstream.** As F1: not found; present in v5.3.8, v5.3.9-beta.2 and at the `main` head.

## One finding or two

**Two, with the same root cause.**
The racing pairs differ (`release ‖ unhold` for F1, `release ‖ hold` for F2). So do the branches of `release()`
(defer or delete), the effects (a lost release and a bounded leak, against content deleted under a lease) and the
severities.
Each one also has a minimal fix that leaves the other in place:
- F1 alone: re-check `hasLease()` after `requestRelease()` and delete if no lease is left (both are volatile, so
  Dekker-style works).
- F2 alone: `hold` and the delete branch must exclude each other, for example `hold` through
  `snapshots.computeIfPresent` and the removal through `snapshots.compute` that removes only when the count is 0.
  This leaves `unhold`'s decrement-then-read open.

One change fixes both: run `hold`, `unhold` and `release`'s check and act under one lock per snapshot (or one per-key
`compute`), or keep the count and the release flag in one atomic word. If the lead prefers one entry per fix, merge F1
into F2.

## Tool gaps

- **G1** is the `java.nio.file` limitation recorded by gkd (G3): the first-run logs
  (`out/logs/first-run/FindingSnapshotLostReleaseTest.*.log`) show `IllegalStateException: File operations are not
  supported in Lincheck` (`DeterministicFileMethodDescriptor.kt:53`). It is thrown in
  `FileResultSnapshotStore.snapshotDirectory(FileResultSnapshotStore.java:1018)` ← `release` (513) ← `unhold` (485).
  It is not in `data/lincheck-issues.json`. It is a deliberate restriction of the deterministic file model, not a
  mis-modelling. Not reduced or re-run, as instructed. The workaround cannot affect the findings (see Setup).
- **G2** is L26 (the experimental checker is slow on CAS retry loops). First-run logs: `sc` and `jmm` TIMEOUT at
  120 s, `classic` PASS in 85 s, on 12 × 2000 invocations of `TaskEventThrottleTest` with 3 operations per thread.
  Not re-run.

## Runs made by the verifier (2 `hunt-*` calls)

| Call | Result | Log |
|---|---|---|
| `HUNT_LOG_DIR=repos/chat2db/out/verify-logs bin/hunt-run repos/chat2db FindingSnapshotLostReleaseTest classic 120` | FAIL (16.6 s) | `out/verify-logs/FindingSnapshotLostReleaseTest.classic.log` |
| `HUNT_LOG_DIR=repos/chat2db/out/verify-logs bin/hunt-run repos/chat2db FindingSnapshotReleaseUnderHoldTest classic 120` | FAIL (12.8 s) | `out/verify-logs/FindingSnapshotReleaseUnderHoldTest.classic.log` |

No compile was needed: `out/classes` is newer than every test, and `lib/local-src.jar` is newer than every
`java-src/` file. Neither log has a `VerifyError`, a retransformation failure or a file-operation error.
`explanations/F1.md` and `stories/F1.json` were corrected (how long the snapshot stays; the product paths; an
inaccurate `stale` mark removed). `stories/F2.json` was corrected (the removal under a lease is the `bad` step; a
`reads` entry that read nothing was removed). `explanations/F2.md` was left unchanged. Both stories pass
`--check-story` with 0 problems.
