# apache/lucene — org.apache.lucene:lucene-core:10.6.1

All script calls ran with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`: lucene-core 10.6.1 is compiled for JDK 21.

## Scope

lucene-core has almost no relaxed-order accesses. The starting grep finds one, `this.numDocs.getOpaque()` in
`BaseCompositeReader.numDocs()` (`BaseCompositeReader.java:152`): a lazily cached `int` whose recomputation is
harmless, as the comment above it says. Everything else uses volatile fields, atomics, monitors and
`java.util.concurrent` locks, with plain fields published through them. I chose four structures where plain shared
state meets those primitives (`GUIDE.md` §3a, items 2 and 3):

1. `org.apache.lucene.util.hnsw.BlockingFloatHeap`: a heap guarded by a `ReentrantLock`, whose `poll()` reads the plain
   field `size` before it takes the lock (`BlockingFloatHeap.java:105`).
2. `org.apache.lucene.index.IndexReader` refcounting and the "closed by child" flag. Closing a child sets the parent's
   plain `closedByChild` and then makes a "fake write" `parent.refCount.addAndGet(0)` (`IndexReader.java:176-185`).
   The parent's `ensureOpen()` reads `refCount` before `closedByChild` (`IndexReader.java:270-280`). This is a
   hand-rolled message-passing protocol. The tests use `MultiReader` parents and children without leaves, so they
   need no directory.
3. `org.apache.lucene.search.ReferenceManager`, the base of `SearcherManager` and `ReaderManager`:
   `acquire()`/`release()` against `maybeRefreshBlocking()` and `close()`. The test subclass manages real
   `IndexReader`s (leafless `MultiReader`s), the way `ReaderManager` does.
4. Concurrent HNSW construction, `org.apache.lucene.util.hnsw.HnswConcurrentMergeBuilder`. Two workers share one
   fixed-size `OnHeapHnswGraph` and the striped `HnswLock`. A node writes its own neighbour arrays with plain writes
   (`OnHeapHnswGraph.addNode`, lines 138-166, and `selectAndLinkDiverse`: "here we don't need to lock, because
   there's no incoming link", `HnswGraphBuilder.java:539`). It becomes reachable either through a neighbour's array,
   written under that neighbour's write lock (`HnswGraphBuilder.java:471`), or through the entry-node CAS. The test
   runs both workers through the builder's own `TaskExecutor`, using a test-controlled executor.

Contracts: "`IndexReader` instances are completely thread safe, meaning multiple threads can call any of its methods,
concurrently" (`IndexReader.java:61-62`). `ReferenceManager` is a "Utility class to safely share instances of a
certain type across multiple threads ... This class ensures each reference is closed only once all threads have
finished using it" (`ReferenceManager.java:27-29`). `HnswGraphBuilder.addGraphNodeInternal`: "this implementation is
thread safe when the graph size is fixed (e.g. when merging)" (`HnswGraphBuilder.java:304`). `BlockingFloatHeap` is
"A blocking bounded min heap" (`BlockingFloatHeap.java:23`) with every method guarded by its lock; see F1.

Left out:
- `SetOnce`: one `AtomicReference` CAS and a volatile `get`. The `Wrapper` is published by the CAS, so nothing is
  relaxed.
- `ConcurrentApproximatePriorityQueue`: package-private, documented as approximate ("trades a bit more of ordering for
  better concurrency", `ConcurrentApproximatePriorityQueue.java:24`), and lock-only.
- `LRUQueryCache`: needs readers, queries and weights. Every cache access runs under a `ReentrantReadWriteLock`, and
  reads use `tryLock` and skip the cache when the lock is busy, which is best effort by design.
- `LiveFieldValues`: two volatile map references over `ConcurrentHashMap`s, so nothing is relaxed.
- `DocumentsWriterDeleteQueue`, `DocumentsWriterStallControl` and the rest of the `IndexWriter` machinery:
  package-private, synchronized/volatile, and need the writer and a directory.
- Lock factories and `FSDirectory`: they use the file system.

## Results

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| `FindingBlockingFloatHeapPollTest` | `org.apache.lucene.util.hnsw.BlockingFloatHeap` | `offer(5)`; `poll` ∥ `poll`; `size` (custom) | FAIL | FAIL | FAIL | BUG-SC (F1) |
| `BlockingFloatHeapTest` | `org.apache.lucene.util.hnsw.BlockingFloatHeap` | `offer`, `offer(float[], 2)`, `peek`, `size` in parallel, `poll` from one thread at a time; first version 8 random × 1000, final 3 × 250 | PASS (first version) | TIMEOUT (first version); not run (final) | TIMEOUT (first version); PASS (final) | NO-FINDING |
| `IndexReaderClosedByChildTest` | `org.apache.lucene.index.IndexReader` (via `MultiReader`) | `closeChild`, `parentTryIncRef` ∥ `parentRefCount`, `useParent` (custom) | not run | not run | PASS | NO-FINDING (first version WRONG-TEST) |
| `ReferenceManagerTest` | `org.apache.lucene.search.ReferenceManager` | `search` (acquire, `ensureOpen`, release), `refresh` (`maybeRefreshBlocking`), `close`; `@Validate` refcounts; 1 custom + 2 random × 200 | PASS | TIMEOUT | TIMEOUT (custom and random scenario 2 passed) | NO-FINDING (first version: TOOL-GAP L35) |
| `org.apache.lucene.util.hnsw.HnswConcurrentMergeBuilderTest` | `org.apache.lucene.util.hnsw.HnswConcurrentMergeBuilder` / `OnHeapHnswGraph` / `HnswLock` | `build` (graph check) ∥ `help` (runs the forked worker task), 3 points, batch size 1, 60 invocations (custom) | not run | not run | PASS, not covering | NO-FINDING (inconclusive) |
| `org.apache.lucene.util.hnsw.HnswCoverageProbeTest` (probe) | same | `build` ∥ `help` returning the graph size before and after the forked task | — | — | PASS | coverage probe: no concurrent worker reached |

The `jmm` runs that passed stopped `hunt-run-class` there: `sc` and `classic` were not run.

## Findings

### F1. `BlockingFloatHeap.poll` checks `size > 0` outside the lock: two concurrent polls of a one-element heap both return the element and leave `size` at −1 — BUG-SC

- Test: `tests/FindingBlockingFloatHeapPollTest.kt`. Logs: `out/logs/FindingBlockingFloatHeapPollTest.{classic,sc,jmm}.log`.
  Explanation: `explanations/F1.md`. Story: `stories/F1.json`.
- Scenario and observed results (identical under all three checkers):

  ```
  | offer(5): 5.0 |             |
  | poll(): 5.0   | poll(): 5.0 |
  | size(): -1    |             |
  ```

  Expected: one `poll` returns 5.0 and the other throws `IllegalStateException("The heap is empty")` (the test maps
  this to `null`). Then `size()` returns 0.
- Explanation: `poll()` reads `size` without the lock (`BlockingFloatHeap.java:105`, a plain read) and takes the lock
  afterwards (line 108). Inside the lock it never checks `size` again (lines 110-113). Thread 2 reads `size = 1` and
  passes the check. Thread 1 then runs a whole `poll`: it returns 5.0 and leaves `size` at 0. Thread 2 takes the lock,
  returns `heap[1]` (still 5.0), copies `heap[size] = heap[0]`, the unused slot, into `heap[1]`, and decrements `size`
  to −1. The classic trace shows exactly this interleaving. By the code (not run): the next `offer` increments `size`
  to 0 and stores its value in slot 0 (lines 152-153), where `size()` and `poll()` never see it.
  This is a check-then-act race under plain interleavings. Relaxed memory is not needed.
- Contract: `poll` "Removes and returns the head of the heap ... @throws IllegalStateException if the heap is empty"
  (`BlockingFloatHeap.java:98-103`). The class is "A blocking bounded min heap" (line 23) whose methods all hold its
  `ReentrantLock`, and it was built to be shared: `MultiLeafKnnCollector` keeps "the global queue of the highest
  similarities collected so far across all segments" in it (`MultiLeafKnnCollector.java:36-37`). No sentence says
  "thread-safe" explicitly, and the class is `@lucene.internal` (line 29). Lucene-core 10.6.1 never calls `poll()`: the
  collector only calls `offer(float[], int)`, and nothing in lucene-core creates a `MultiLeafKnnCollector`. Impact is
  low.
- Hardware: not applicable (interleaving bug). The single-poller test (`BlockingFloatHeapTest`) passes `jmm`: with one
  poller, the unlocked `size` read can only be stale against a concurrent `offer`, and that is linearizable as
  "poll before offer".
- Upstream: known. apache/lucene#16033 "Data Race in BlockingFloatHeap" (opened 2026-05-05, found with VMLens) is still
  open. Fix PR #16207 (lock before the check) was closed without merging on 2026-10-29. PR #15686 (merged 2026-02-09)
  removed the class from `main`. It is unchanged in `branch_10_6` and the 10.6.1 release (checked with GET requests on
  2026-12-08).
- Confidence: high for the behaviour (all three checkers, explained line by line); the impact is low, as described
  above.

## Tool gaps and limitations met

- **L35, `@Validate` without a post part** (false failure). The first `ReferenceManagerTest` had a custom scenario
  without a `post` part. `jmm` reported `Validation function refCounts has failed`:
  "reader of generation 1 has refCount 0, expected 0". The validation function read that reader's `refCount` twice:
  first 1 (rf: the initial write), then 0 (rf: the `decrementAndGet` of `close()`). Its happens-before frontier stops
  at `T1:280`, before the decrement at `T1:291`, and the graph has no `ThreadJoin` event before the validation
  (`out/logs/first-version/ReferenceManagerTest.jmm.log`). With a post part in the custom scenario, the custom scenario
  passes `jmm`.
- **L16, monitor of an unregistered object** (crash). `InfoStream.getDefault()` is `static synchronized`. When the
  HNSW builder is created inside `explore { }`, locking `InfoStream.class` throws `NullPointerException` in
  `ObjectTrackerKt.getObjectNumber`, called from `EventStructureMonitorTracker.acquireMonitor`
  (`out/logs/first-version/org.apache.lucene.util.hnsw.HnswConcurrentMergeBuilderTest.jmmCoverage.log`). In the
  operation-based tests the builder is created in the test constructor, and no crash occurs.
- **L26, slow lock-heavy code** (timeouts). `BlockingFloatHeapTest` with 8 × 1000 ran into the 120 s timeout under
  `sc` and `jmm` in scenario 2; 3 × 250 passes `jmm` in 44 s. `ReferenceManagerTest` (a `ReentrantLock`, two monitors
  and a `CopyOnWriteArrayList`) times out under `sc` and `jmm` in its third scenario. In the first version, `sc`
  reported "The execution has hung", but its thread dump is inside `EventStructure.createBacktrackingPoint`: the
  checker itself was busy, the library was not hung.
- **Exploration coverage of the HNSW build** (false pass). `HnswConcurrentMergeBuilderTest` passes `jmm` with 60
  invocations in 113 s, but `HnswCoverageProbeTest` shows that none of its 60 explored executions ran the helper
  thread's worker while `build()` was running. Run sequentially, `help()` can only return −1 or 33. Any explored
  execution with a concurrently inserting helper would have returned another value and failed the probe. The probe
  passed twice: once when it polled the executor queue once
  (`out/logs/first-version/org.apache.lucene.util.hnsw.HnswCoverageProbeTest.jmm.log`), and once when it polled up to
  40 times (`out/logs/org.apache.lucene.util.hnsw.HnswCoverageProbeTest.jmm.log`). A passing run prints no exploration
  statistics (L27). So the HNSW pass says nothing about concurrent insertion. More invocations did not fit in the
  timeout (one invocation takes about 2 s; the 512 `ReentrantReadWriteLock`s of `HnswLock` are allocated per
  invocation).
- **Untracked fields** (warnings only). The runs print `[WARN] Failed to get object field offset for field node`/`level`
  for the `OnHeapHnswGraph.EntryNode` record (addendum B3) and for `arg$1`…`arg$3`, the captured fields of the
  `TaskExecutor` and `IndexReader` lambdas. These are final fields published by a CAS or by the creating thread, so
  not tracking them should not change the verdicts.

## Notes

- Wrong test fixed: the first `IndexReaderClosedByChildTest.useParent()` called `parent.getDocCount("f")`, which also
  calls `getDocCount` on the child (`BaseCompositeReader.java:236-244`). It therefore saw the child's own
  `refCount == 0` and failed under all three checkers (`useParent(): closed` after `parentRefCount(): 1`; logs in
  `out/logs/first-version/`). The final version calls `parent.storedFields()`, which runs only the parent's
  `ensureOpen()` (`BaseCompositeReader.java:171-173`).
- `IndexReaderClosedByChildTest` has no random scenarios, on purpose. Two `useParent()` calls in one thread against
  `closeChild()` can read `closedByChild` "new, then old", a plain read-read incoherence. JAM21 allows it, the checker
  allows it, and no hardware shows it (addendum B1.2). Its one custom scenario is the shape where the "fake write" must
  work: `parentRefCount()` returns 2, a value written only after `closeChild()` returned, so `useParent()` must report
  `closedByChild`. That scenario passes `jmm`.
- The `BlockingFloatHeapTest` options in the test file (3 × 250) are not the ones that produced its `classic` PASS
  (8 × 1000, `out/logs/first-version/BlockingFloatHeapTest.classic.log`).
- The tests run their class initialisers (`IndexWriter`, `RamUsageEstimator`, the whole HNSW build) in a companion
  `init` block before Lincheck starts.
- Budget: 18 of 18 `hunt-*` calls: 1 fetch, 4 compiles and 13 runs. One run was lost to my mistake: the first HNSW
  run used the class name without its package (`ClassNotFoundException`, `CRASH` logs in `out/logs/first-version/`).
  No jcstress or herd runs: the only candidate is an interleaving bug.
