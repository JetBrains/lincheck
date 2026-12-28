# halo-dev/halo — verification of the third run's candidates

Classes from the v2.28.0-beta.3 release jar (tag commit `822e106e`), JDK 21 (`HUNT_JAVA_HOME` on every call).
Sources read in `sources/`; JDK 21 `ConcurrentSkipListMap.java` from `upstream-dl/jdk/` (the same lines as the frames
of the traces, JDK 21.0.13). Newest stable release: **v2.27.4** (`5a63f78a`, 2026-12-04). Default branch: `main`,
read at `9d444ed9` (2026-12-12).

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 index loses a concurrent insert under a key being emptied (BUG-SC) | **REAL-BUG** (BUG-SC, critical) | source and JDK lines; classic re-run FAIL; real threads on the real JDK reproduce it for `SingleValueIndex` and `MultiValueIndex`; not a Lincheck model of `ConcurrentSkipListMap`; in v2.27.4 and on `main` |
| F2 unchanged-key update hides the extension from a query (BUG-SC) | **REAL-BUG** (BUG-SC, medium) | source; classic re-run FAIL; real threads reproduce it with the query between `removeKey` and `addKey`; in v2.27.4 and on `main` |
| F3 two inserts pass the unique check (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source; classic re-run FAIL; real threads reproduce it without any `compute` retry; reachability (plugin unique indexes only); in v2.27.4 and on `main` |
| F4 one request handed to two workers (BUG-SC) | **REAL-BUG** (BUG-SC, high) | source; classic re-run FAIL (sc/jmm FAIL by the agent); contract from the `processing` protocol and upstream tests; reachability (`NotificationTrigger`, 10 workers); identical in v2.27.4 and on `main` |
| F5 `addImmediately` reads the clock before the lock (BUG-SC) | **BY-DESIGN** | source; classic re-run FAIL; the only effect is a second queue entry, which the queue's design allows and whose harm is F4's |
| F6 (new) session index loses a login racing a logout (agent: WRONG-TEST, corrected test not run) | **REAL-BUG** (BUG-SC, high) | ran the corrected test (classic/jmm TIMEOUT, sc false hang); new real-thread test: 10,886 of 400,000 rounds lose the session; lighter classic test FAIL; identical in v2.27.4 and on `main` |
| Tool gap: `LabelIndex` classic timeout | not a shown defect (closest L26) | reduced to a bare `LabelIndex`: still TIMEOUT, no hang report |
| Tool gap (new): sc "execution has hung" in the session test | genuine false hang (L26) | thread dump inside Lincheck's lock tracking |

## F1. A write that empties a key's set loses a concurrent insert under the same key

**Source.** Confirmed line by line. `DefaultIndices.insert/update/delete` take only the write lock of the extension's
name (`DefaultIndices.java:59-62`, `83-86`, `106-109`), so writes of n1 and n2 run in parallel. `SingleValueIndex`
holds `ConcurrentSkipListMap<K, Set<String>>` with mutable `ConcurrentHashMap.newKeySet()` values (line 39, 546).
`removeKey` (`521-524`) mutates the set inside `computeIfPresent` and returns `null` when it is empty; `addKey`
(`544-552`) mutates the set inside `compute` and returns the same object. JDK 21 `ConcurrentSkipListMap`:
`computeIfPresent` applies the function (1487) and then calls `doRemove(key, v)` (1492); `doRemove` re-reads the
node (768-772) and CASes it to `null` if `value.equals(v)` (778-780); `compute` CASes `v` to the returned value
(1524-1526), which succeeds for the same object. The trace of the re-run shows exactly this order: T1 switched out at
`b.next` in `doRemove` (768), T2's whole insert, then T1's `n.val` (772), `equals` true (778), CAS (780).
`MultiValueIndex.commit` has the same code (`MultiValueIndex.java:342-345`, `350-360`), `LabelIndex` too
(`LabelIndex.java:277-283`, `295-301`; not shown, its tests time out).

**Is it Lincheck's model of `ConcurrentSkipListMap`?** No. Lincheck does not model CSLM: it runs the JDK's own
bytecode, and the non-atomicity is the JDK's documented behaviour ("The function is *NOT* guaranteed to be applied
once atomically", `ConcurrentSkipListMap.java:1470-1471`, `1502-1503`). To rule out any checker effect, the verifier
wrote `tests/RealThreadIndexRaceTest.kt`: two real threads, the unmodified `DefaultIndices` (its own Caffeine lock
cache) and the real JDK map; the key type's `compareTo` pauses thread 1 at its first comparison inside
`ConcurrentSkipListMap.doRemove` (an emulated preemption; nothing else replaced). Result: `equal(k1)=[]`,
`keyOf(n2)=k1` for `SingleValueIndex`, `equal(k1)=[]` for `MultiValueIndex` (expected `[n2]`). The race is Halo's
in-place mutation of a value inside a non-atomic `compute`.

**Contract.** halo-dev/docs `docs/developer-guide/plugin/api-reference/server/extension.md:110`
"查询或排序的字段必须注册为索引" (fields that are queried or sorted must be registered as indexes) and `:169-175`
(the list API's `labelSelector`/`fieldSelector`: "该请求查询 label `type=staff` 且名称为 `halo` 的对象", the request
returns the objects with that label and name). Queries are answered from these indexes
(`DefaultIndexEngine.java:81-95`); an extension that has key k1 must be found by a query on k1.

**Evidence.** classic FAIL (re-run, 30.8 s): `equal(1)=[]`, `equal(2)=[n1]`, `keyOf(2)=k1`. Agent's MultiValueIndex
classic FAIL. Real-thread test above. sc/jmm TIMEOUT (agent). No memory-model aspect.

**Severity: critical.** The forward index loses n2 for good (the inverted index still maps it), until n2 is written
again; an index snapshot (`dump`, `SingleValueIndex.java:377-384`) taken meanwhile stores the loss. Writers run in
parallel on `Schedulers.boundedElastic()` (`ReactiveExtensionClientImpl.java:75`, `406`, `432`); e.g. the GC deleting
the last reply of a comment while a new reply is created (by reading).

**Upstream.** Not found (issues and PRs searched: SingleValueIndex, computeIfPresent, ConcurrentSkipListMap, index
concurrent, unique index, 索引 并发). Present in v2.27.4 (`SingleValueIndex.java:370-373`, `393-400`;
`MultiValueIndex.java:232-245`; `DefaultIndices.java:59-62`) and on `main` (all four index files identical to the
beta).

## F2. An update that keeps the key hides the extension from a concurrent query

**Source.** Confirmed. `UpsertTransactionalOperation.commit` runs `removeKey(previousKey)` then `addKey(newKey)`
without comparing them (`SingleValueIndex.java:438-445`); between the two, k1 is absent (521-524, 544-552). `equal`
takes no lock (57-60). The re-run trace is the agent's: the query copies the old set while T1's whole update empties
it. `LabelIndex` re-adds all labels on every upsert (`LabelIndex.java:216-217`); `MultiValueIndex` skips unchanged
keys (`MultiValueIndex.java:336-338`).

**Contract.** As F1 (`extension.md:110`, `169-175`): n1 matches the query before, during and after the write.
Halo promises no snapshot isolation in writing, so this rests on the evident contract that a write that does not touch
the indexed value keeps the object visible, as a database index does. Every reconciler status write re-indexes the
extension (and its labels).

**Evidence.** classic FAIL (re-run, 33.7 s): `equal(1)=[]` concurrent with `update(1, 1)`, `[n1]` afterwards.
Real-thread test: T1's `update(n1, k1)` paused at the start of `addKey`, a query on another thread returns `[]`.
Not dependent on CSLM's `compute`.

**Severity: medium** (a query is wrong for a while). **Upstream:** not found; same code in v2.27.4
(`SingleValueIndex.java:287-294`, `358-401`) and on `main`.

## F3. Two inserts with the same key both pass the unique check

**Source.** Confirmed. The check is `index.get(newKey)` in `prepare` (`SingleValueIndex.java:429-434`), under the
per-name lock only (`DefaultIndices.java:59-69`); the commit-time check `!v.add(primaryKey) && spec.isUnique()`
(548-549) only rejects the same name twice. The classic trace goes through a `compute` retry (T2's `doPut` fails
after T1's insert), but that is incidental.

**Contract.** `IndexSpecBuilder.java:15-21` (api) "Sets whether the index is unique."; `Index.java:30-37`
"Whether the index is unique."; upstream `SingleValueIndexTest.java:172-186` (`shouldHandleDuplicateKeysOnInsert`)
expects `DuplicateKeyException`.

**Evidence.** classic FAIL (re-run, 50.4 s): both inserts `ok`, `equal(1)=[n1, n2]`. Real-thread test: T1 paused
after its `prepare`, before its `compute`; T2's whole insert ran in between; both `ok`, `equal(k1)=[n1, n2]`. So
the race needs no non-atomic `compute`.

**Severity: high** (a core operation returns a wrong result: the second insert must throw). Reachability: core's
only unique index is `metadata.name` (`DefaultIndicesManager.java:136-140`), keyed by the locked name; plugins can
declare unique single-value indexes through the public `IndexSpecs`, and the store has no other per-field uniqueness.
`MultiValueIndex` checks inside `compute` (`MultiValueIndex.java:354`) and is not affected.
**Upstream:** not found; same code in v2.27.4 (`SingleValueIndex.java:278-283`, `397`) and on `main`.

## F4. One request is handed to two workers at the same time

**Source.** Confirmed. `add` queues an earlier entry beside a queued later one (`DefaultQueue.java:67-83`, the old
entry stays). `take` (92-106) removes an entry from the `DelayQueue` outside the lock and does `processing.add`
(result ignored) and `dirty.remove` (100-101); nothing stops a second worker from getting the request while it is
processing. `done` clears `processing` (115) while the other worker still runs. `DefaultController.Worker` loops
take/reconcile/done (`DefaultController.java:165-196`) and re-queues with a delay after a failure (225).

**Contract.** The `processing` protocol: `add` refuses a request that is processing and marks it dirty
(`DefaultQueue.java:78-81`), `done` re-queues a dirty one (116-118); upstream
`DefaultDelayQueueTest.shouldNotAddRepeatedlyIfNotDone` (77-94). The design is client-go's workqueue, documented as
"Stingy: a single item will not be processed multiple times concurrently" (https://pkg.go.dev/k8s.io/client-go/util/workqueue).
No Halo document states it in words; the code and tests make it evident.

**Evidence.** classic FAIL (re-run, 13.6 s): `work()` returns `r (while another worker reconciles r)`; sc and jmm FAIL
(agent's logs). A plain interleaving.

**Severity: high.** Needs `workerCount > 1` (default 1, `ControllerBuilder.java:40`); core `NotificationTrigger` uses
10 (`NotificationTrigger.java:69`) and notifies before it persists its finalizer (41-58), so two concurrent
reconciles of one `Reason` can notify twice (by reading). **Upstream:** not found; `DefaultQueue.java`,
`RequestQueue.java`, `DefaultController.java` identical in the beta, v2.27.4 and `main`.

## F5. `addImmediately` reads the clock before the lock — BY-DESIGN

The race is real (classic re-run FAIL, 15.0 s: both calls `true`, two entries): the `DelayedEntry` constructor reads
the clock (`RequestQueue.java:37`) before `add` locks (`DefaultQueue.java:47-48`, 53), so the call that locks second
looks earlier and is queued beside the first (67-83). But the resulting state, two entries for one request, is one
the queue reaches sequentially by design (upstream `shouldAddIfHavingLaterEntryInQueue`, 111-122, leaves two
entries), every caller ignores the boolean (`ExtensionWatcher.java:23-56`, `DefaultController.java:225`), and
reconcilers are re-run anyway when a request is dirty. Alone it costs one redundant reconcile; with several workers
the two entries feed F4, whose fix (do not hand out a processing request) makes it harmless. No contract quote →
BY-DESIGN. Same code in v2.27.4 and on `main`. The agent's `explanations/F5.md` and `stories/F5.json` were not reviewed.

## F6. A login racing the logout of another session of the same user drops the new session from the index

Added by the verifier from the agent's corrected test.

**Source.** `InMemoryReactiveIndexedSessionRepository` is the default session store (`SessionConfiguration`).
`updateIndex` adds the id to the set returned by `indexSessionIdMap.computeIfAbsent(...)` after that call returns
(lines 103-105); `removeIndex` removes the other id and drops an empty set inside `computeIfPresent` (81-84).
`ConcurrentHashMap.computeIfAbsent` returns an existing value without locking the bin; the set itself is never locked.
If the removal runs between the two steps, the new id goes into an orphaned set; `findByIndexNameAndIndexValue` reads
only the map (62).

**Contract.** Spring Session 4.2.0 `ReactiveFindByIndexNameSessionRepository.java:41-48` (Halo implements it through
`ReactiveIndexedSessionRepository`): "Find a Map of the session id to the Session of all sessions that contain the
specified index name index value." `SessionInvalidationListener.java:33-41` deletes the sessions it returns after a
password change; `DeviceEndpoint.java:120` lists them.

**Evidence.** The agent's corrected `FindingSessionIndexLostEntryTest` compiled and ran: jmm TIMEOUT, sc "execution has
hung" (tool, below), classic TIMEOUT (Reactor-heavy, 5,000 invocations). The verifier's
`tests/SessionIndexRealThreadTest.kt`:
- `realThreads`: two real threads through the public `save`/`deleteById`, user u_i with session a_i; one thread saves
  b_i while the other deletes a_i. `findByPrincipalName(u_i)` missed b_i in **10,886 of 400,000 rounds** (both
  sequential orders checked to give `{b}` first);
- `classicLight`: the same scenario with `updateIndex`/`removeIndex` called directly, 1,000 invocations: classic FAIL,
  `sessionsOfUser() = []`; the trace shows T1 inside `add("s2")` (line 105) switched out before its CAS, T2's
  `remove("s1")` (82), `isEmpty() = true` (83) and the bin cleared (CHM 1837), then T1's CAS into the orphaned set.

**Severity: high** (a core query misses a live session; the "log out everywhere" after a password change leaves it).
The loss heals when the session is saved again (`save` re-runs `updateIndex`, line 48). Same pattern as keycloak's F1.
**Upstream.** Not found (findByPrincipalName, InMemoryReactiveIndexedSessionRepository, session/password searches);
the file is identical in the beta, v2.27.4 and `main`.

## Tool gaps

- **`LabelIndex` classic timeout (agent).** Reduced to `tests/ToolGapLabelIndexTest.kt`: the agent's scenario on a
  bare `LabelIndex` (no `DefaultIndices`, no Caffeine). Still TIMEOUT at 120 s (5,000 invocations), with no hang
  report and no failure. Lincheck's per-invocation hang detector stays silent, so no execution hangs; the run is
  consistent with exploration cost (stream collectors in `prepare`, a `Comparator` built per `compareTo`, two maps per
  label). The "Failed to get object field offset" warnings for the `LabelEntry` record also appear in runs that finish
  (F1, F6 `classicLight`). Not shown to be a Lincheck defect; closest catalogued entry L26 (performance, though L26 is
  about the experimental strategy). F1's pattern in `LabelIndex` stays unshown.
- **sc false hang (verifier).** `FindingSessionIndexLostEntryTest.sc`: "The execution has hung", the tested thread in
  `ConcurrentHashMap.computeIfAbsent` → `Injections.lock` → `LinkedHashMap.getOrDefault`, the other thread finished
  and idle. The code cannot block there, so the report is false; it is not L33 (no `retransformClasses`). The same
  test also times out under classic and jmm, so this is most likely L26's slowness tripping the hang detector. No
  smaller reproducer (budget).

## Runs (12 `hunt-*` calls, logs in `out/verify-logs/`)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile` (with `RealThreadIndexRaceTest`, `ToolGapLabelIndexTest`) | 14 files |
| 2 | `hunt-run-class FindingSessionIndexLostEntryTest 120` | jmm TIMEOUT, sc FAIL (false hang), classic TIMEOUT |
| 3 | `hunt-run RealThreadIndexRaceTest realThreads` | FAIL (F1 single, F1 multi, F2, F3 shown), 1.0 s |
| 4 | `hunt-run FindingIndexLostEntryTest classic` | FAIL, 30.8 s |
| 5 | `hunt-compile` (with `SessionIndexRealThreadTest`) | 15 files |
| 6 | `hunt-run SessionIndexRealThreadTest realThreads` | FAIL, 10,886 / 400,000 rounds, 14.3 s |
| 7 | `hunt-run FindingIndexUpdateGapTest classic` | FAIL, 33.7 s |
| 8 | `hunt-run FindingUniqueIndexTest classic` | FAIL, 50.4 s |
| 9 | `hunt-run FindingQueueDuplicateTakeTest classic` | FAIL, 13.6 s |
| 10 | `hunt-run FindingQueueAddClockTest classic` | FAIL, 15.0 s |
| 11 | `hunt-run ToolGapLabelIndexTest classic` | TIMEOUT, 120 s |
| 12 | `hunt-run SessionIndexRealThreadTest classicLight` | FAIL, 46.7 s |

No herd or jcstress: every confirmed finding is a plain interleaving. The verifier edited `explanations/F1-F4.md`
(evidence paragraphs, F3's simpler order, F4's reachability), wrote `explanations/F6.md` and `stories/F6.json` (all five
stories pass `--check-story`), added F6 to `findings.json`, and updated the header of
`tests/FindingSessionIndexLostEntryTest.kt`. `upstream-dl/` deleted.
