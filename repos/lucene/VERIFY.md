# Verification — apache/lucene (org.apache.lucene:lucene-core:10.6.1), JDK 21

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `BlockingFloatHeap.poll` checks `size > 0` outside the lock: two polls of a one-element heap both return the element, `size` ends at −1 (BUG-SC) | **BY-DESIGN** (internal class, no caller exposes it) | source lines 22–31, 35, 52–67, 98–121, 151–155; class Javadoc and the `@lucene.internal` tag; callers of `poll` in `sources/` and in the full source trees of 9.10.0, 9.12.3, 10.2.2 and 10.6.1; `classic` re-run FAIL; one extra `classic` run for the state after the race; upstream #16033, #16207, #15686, `main`, all 21 release tags from 9.10.0 to 10.6.1 |

Tool gaps of the agent (L35, L16, L26, the HNSW coverage gap): checked from the logs only; none hides a bug candidate
(see the last section).

## F1. `BlockingFloatHeap.poll` checks `size > 0` before it takes the lock

**Source** (`sources/org/apache/lucene/util/hnsw/BlockingFloatHeap.java`), confirmed line by line:
- 35: `private int size;` is a plain field. 34: `lock` is a `ReentrantLock`.
- 104–121 `poll()`: line 105 `if (size > 0)` reads `size` *without* the lock; the lock is taken only at line 108.
  Inside the lock (110–113) nothing checks `size` again:
  110 `result = heap[1]`, 111 `heap[1] = heap[size]`, 112 `size--`, 113 `downHeap(1)`; unlock at 115.
- `offer`, `offer(float[], int)`, `peek`, `size` hold the lock for their whole body (53–65, 79–94, 129–133, 143–147).
- 151–155 `push`: `size++` then `heap[size] = element`; the elements live in `heap[1..size]`, slot 0 is never used.

Failing execution (heap of capacity 2, `offer(5)` before the threads), as in the agent's and my `classic` trace:
1. `offer(5)`: `size` 1, `heap[1]` = 5.0 (152–153).
2. T2 `poll`: line 105 reads `size` 1, passes; it is preempted inside `lock.lock()` before its CAS on the lock state.
3. T1 `poll`: 105 reads 1, locks (108), `result = heap[1]` = 5.0 (110), `heap[1] = heap[1]` (111), `size` 0 (112),
   `downHeap(1)` does nothing (113); returns 5.0.
4. T2 gets the lock (108): `result = heap[1]` — **the stale slot**, still 5.0, the element T1 already returned
   (110); `heap[1] = heap[0]` = 0.0, the unused slot (111); `size` −1 (112); `downHeap(1)` with `size` −1 changes
   nothing (163–180); returns 5.0.

So the second poll returns a duplicate of the removed element (not a value from below the heap), and the heap is
left with `size = −1` and `heap[1] = 0.0`.

State after the race (by the source, then shown by a run):
- `size()` returns −1 (145).
- `offer(7)`: `-1 < maxSize` (55), `push`: `size` 0, `heap[0] = 7` (152–153), `upHeap(0)` does nothing (185–186);
  it returns `heap[1]` = 0.0 (57), a value nobody offered.
- `size()` returns 0 and `poll()` throws "The heap is empty" (105, 119): 7 is lost.
- `offer(9)` puts 9 into slot 1 and the heap works again; 7 stays lost in slot 0.
- `peek()` returns `heap[1]` (131): 0.0 right after the race.

My run `VerifyBlockingFloatHeapAfterPollTest.classic` (new test `tests/VerifyBlockingFloatHeapAfterPollTest.kt`,
same scenario plus a longer post part) shows exactly these values:
`size(): -1 | offer(7): 0.0 | size(): 0 | poll(): null | offer(9): 9.0 | poll(): 9.0`
(`out/verify-logs/VerifyBlockingFloatHeapAfterPollTest.classic.log`).

**Checker artefacts.** None. This is a plain check-then-act interleaving: `classic` (real memory, interleavings
only) reproduces it, and the shape needs no relaxed memory. No objects outside the scenario, no static state.

**Contract.**
- Class Javadoc (`BlockingFloatHeap.java:22-29`): "A blocking bounded min heap that stores floats. The top element is
  the lowest value of the heap. … Implementation is based on {@link org.apache.lucene.util.LongHeap}" and
  `@lucene.internal` (line 29). The word "thread-safe" does not appear; "blocking" and the lock in every method say
  the class is meant to be shared.
- `poll` Javadoc (98–103): "Removes and returns the head of the heap … @throws IllegalStateException if the heap is
  empty".
- `@lucene.internal` renders as "NOTE: This API is for internal purposes only and might change in incompatible ways
  in the next release." (Lucene 10.6.1 source release,
  `build-tools/build-infra/src/main/java/org/apache/lucene/gradle/plugins/java/RenderJavadocPlugin.java:506`).

**Internal-class rule.** The class is documented as internal, so the candidate counts only through a production caller
that exposes the effect. There is none:
- lucene-core 10.6.1 (`sources/`): the only user of `BlockingFloatHeap` is `MultiLeafKnnCollector`
  (`search/knn/MultiLeafKnnCollector.java:37`, `@lucene.experimental`), which calls only
  `globalSimilarityQueue.offer(updatesScratch, len)` (117). The `poll()` at line 114 is `updatesQueue.poll()`, on the
  collector's own unsynchronised `FloatHeap` (field at line 42; `FloatHeap.java:22-31`).
  Nothing in lucene-core creates a `MultiLeafKnnCollector`: `TopKnnCollectorManager` (10.6.1) creates plain
  `TopKnnCollector`s (`TopKnnCollectorManager.java:43-53`).
- The full 10.6.1 source release (all modules): `BlockingFloatHeap` and `MultiLeafKnnCollector` appear only in those
  two core files and their two tests. `TestBlockingFloatHeap` calls `poll` single-threaded only; its
  `testMultipleThreads` shares the heap through `offer` and `peek`.
- Earlier releases: 9.10.0 to 10.2.2 did use one `BlockingFloatHeap` per search, shared by the segment threads
  (`TopKnnCollectorManager`, `new BlockingFloatHeap(k)`; in 9.12.3 and 10.2.2 also
  `join/DiversifyingNearestChildrenKnnCollectorManager`), but only through `offer`: in all 21 release tags from 9.10.0
  to 10.6.1 the collector (`MultiLeafTopKnnCollector` in 9.10.0, `MultiLeafKnnCollector` later) calls only
  `globalSimilarityQueue.offer`, and a full-tree grep of the 9.10.0, 9.12.3, 10.2.2 and 10.6.1 source releases finds
  no production call of `BlockingFloatHeap.poll`.

Verdict: **BY-DESIGN — internal class, no caller exposes it.** The behaviour is real (an element returned twice, a
later `offer` lost); had a production caller polled the shared heap, this would be a REAL-BUG (BUG-SC, critical).

**Upstream** (GET only, 2026-12-08; files under `verify-downloads/`):
- apache/lucene#16033 "Data Race in BlockingFloatHeap" (ThomasKrieger, 2026-05-05, VMLens, reported against 10.3.2):
  **open**; one comment (a volunteer asking to work on it).
- PR #16207 "fix(16033) - Fix data race in BlockingFloatHeap.poll function" (lock before the check, against
  `branch_10x`): closed unmerged 2026-10-29 — "branch_10x … is now decommissioned. Please re-open against main or
  branch_11x" (javanna).
- PR #15686 "Remove unused MultiLeafKnnCollector and BlockingFloatHeap" (merged into `main` 2026-02-09): "These classes
  are no longer used after PR #14226 and #15063 switched KNN queries to optimistic collection strategy."
  Confirmed: `BlockingFloatHeap.java` and `MultiLeafKnnCollector.java` are 404 on `main` and on `branch_11x`
  (`FloatHeap.java` in the same directory is 200 on `main`).
- Present, with the same unlocked check, in every release tag 9.10.0 … 10.6.1 and on `branch_10_6`; the 10.6.1 tag's
  file is identical to `sources/`.
- First release: **9.10.0** (absent in 9.9.2). Added by #12962 "Speedup concurrent multi-segment HNWS graph search"
  (commit d095ed02a2, 2024-02-06); the only later change is #13463 (2024-06-19, `offer(float[], int)`). The unlocked
  check and `@lucene.internal` are there since 9.10.0 (lines 104 and 29 of that version).
- No released version calls `poll` in production code (see above).

**Explanation and story.** `explanations/F1.md` and `stories/F1.json` are accurate (every line number checked against
`sources/`, every value against the logs). I replaced the explanation's "(This consequence follows from the code; the
tests did not run that far.)" with the values of my run. `--check-story`: 8 steps, 0 problems.

## Runs (3 of 10 `hunt-*` calls, all with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`)

| Call | Result |
|---|---|
| `HUNT_LOG_DIR=repos/lucene/out/verify-logs bin/hunt-run repos/lucene FindingBlockingFloatHeapPollTest classic 120` | FAIL in 3.6 s: `offer(5): 5.0 / poll(): 5.0 ∥ poll(): 5.0 / size(): -1`, same interleaving as the agent's log |
| `bin/hunt-compile repos/lucene repos/lucene/tests/VerifyBlockingFloatHeapAfterPollTest.kt` | compiled (only this file) |
| `HUNT_LOG_DIR=repos/lucene/out/verify-logs bin/hunt-run repos/lucene VerifyBlockingFloatHeapAfterPollTest classic 120` | FAIL in 5.0 s: post part `size(): -1, offer(7): 0.0, size(): 0, poll(): null, offer(9): 9.0, poll(): 9.0` |

## Tool gaps reported by the agent (logs read, no runs)

- **L35** (`ReferenceManagerTest`, first version, `out/logs/first-version/ReferenceManagerTest.jmm.log`): the
  validation's message reads refCount 0 while its check used 1; the trace shows `close()` decrementing the old reader
  to 0 (`decrementAndGet(): 0`), so the true final value is the expected one and the 1 can only be a read without a
  join edge. `classic` passes in both versions; the final version passes `jmm` for the custom scenario. No hidden
  candidate.
- **L16** (`HnswConcurrentMergeBuilderTest.jmmCoverage`): a `NullPointerException` in the checker's monitor tracking for
  `InfoStream.class`, thrown in the builder's constructor (`InfoStream.getDefault` from
  `HnswConcurrentMergeBuilder.<init>`), before any concurrent step of the library. No hidden candidate.
- **L26** (timeouts): `BlockingFloatHeapTest` 8 × 1000 and `ReferenceManagerTest` sc/jmm hit 120 s; the one "hung"
  report (`first-version/ReferenceManagerTest.sc.log`) has the busy thread in
  `EventStructure.createBacktrackingPoint`, i.e. the checker, while the other test thread is idle. `classic` passes for
  both classes. No hidden candidate.
- **HNSW coverage** (`HnswCoverageProbeTest` passes): the concurrent HNSW build was never explored with two inserting
  workers, so its pass is no evidence either way. Nothing failed there, so nothing is hidden; the structure is simply
  untested.
- The agent's first-version `IndexReaderClosedByChildTest` failure (all three checkers) is a wrong test as the agent
  says: `getDocCount` also runs the child's `ensureOpen`, which throws "this IndexReader is closed", and the test
  mapped that message to `closed`.
