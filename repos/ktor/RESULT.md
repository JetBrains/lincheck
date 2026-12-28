# ktorio/ktor — io.ktor:ktor-utils-jvm:3.6.1, io.ktor:ktor-io-jvm:3.6.1, io.ktor:ktor-events-jvm:3.6.1

Scout pass: 12 `hunt-*` calls (2 fetch, 3 compile, 7 `hunt-run-class`), JDK 17, no `lib-first/`
(a static check of every method and field reference of the fetched jars against kotlin-stdlib 2.2.0 and
kotlinx-coroutines 1.7.3 found nothing unresolved: `out/tools/checkrefs.py`).
Sources of ktor-server-core 3.6.1 (not fetched as an artifact) were read from the GitHub tag; copies of the cited
files are in `upstream/`.

## Scope
Four structures, chosen by reading all of `sources/` for shared memory that is not volatile, atomic or locked on
both sides (GUIDE §3a):

1. `io.ktor.util.pipeline.Pipeline` **as ktor-server-core publishes it**: `RoutingNode.buildPipeline` caches the
   freshly built pipeline of a route in a plain field and request threads race on it. `Pipeline` keeps its
   interceptor count and phase contents in plain fields. This is the only place found where relaxed memory can
   change behaviour; it became finding F1. The publishing class needs a running `Application`, so the tests keep its
   publication protocol in an 18-line stand-in (`RouteNodeStandIn`) and use the real `Pipeline` for everything else.
2. `io.ktor.utils.io.pool.DefaultPool`: lock-free stack of slot indices whose links are a plain `IntArray`.
   By reading, every read of `next[i]` that matters is ordered after the write by the volatile `top`
   (write `next[i]`, CAS `top`; read `top`, read `next[i]`, CAS `top`, and the version in `top` rejects a stale read).
3. `io.ktor.events.Events`, the only user of `io.ktor.util.collections.CopyOnWriteHashMap` and
   `io.ktor.util.internal.LockFreeLinkedListHead/Node` in ktor (GitHub code search). The list writes the links of
   a new node with `lazySet` before the CAS that publishes it.
4. `io.ktor.utils.io.ByteChannel`: plain kotlinx-io buffers handed from the writer to the reader under a monitor and
   a volatile counter. Only the non-suspending parts of the operations were used.

Left out: `ConcurrentMap`, `ConcurrentSet`, `Attributes(concurrent = true)` (thin wrappers of `ConcurrentHashMap`),
`createLRUCache` (`Collections.synchronizedMap`), `CopyOnWriteHashMap` on its own (one CAS loop, covered through
`Events`), `SingleInstancePool` ("None of borrowed objects could be used after the pool gets disposed otherwise it
can result in undefined behaviour"), `SuspendFunctionGun` (one object per pipeline execution), the suspending
paths of `ByteChannel` (need more than 1 MiB of data or a coroutine library under the checker), concurrent
`Pipeline.execute` on a safely published pipeline (by reading: the lazily cached list is published by a volatile
write and the two plain flags end up `true`/equal in every execution), and ktor-network's `LockFreeMPSCQueue` and
`ActorSelectorManager` (read on GitHub: only volatile and atomic accesses, the queue is documented as "NOT
linearizable", the selector needs NIO).

## Results
Options: custom scenarios with up to 3000 executions each (`EventsTest`), 3 custom + 8 random scenarios × 1000
(`DefaultPoolTest`), 2 custom + 3 random × 300 (`ByteChannelTest`), 10 000 for the finding scenario; litmus programs
with caps of 1500 / 3000 executions.

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| CachedPipelinePublicationLitmusTest | io.ktor.util.pipeline.Pipeline published through a plain field, as io.ktor.server.routing.RoutingNode does | litmus programs A (`isEmpty`), B (`execute`, call pipeline), C (`execute`, receive pipeline) | not applicable (litmus) | PASS (A, B, C exhausted) | TIMEOUT 300 s (A exhausted: weak outcome; B stopped by checker errors after 30 executions: weak outcome; C: no result) | BUG-JMM-WEAK candidate (F1) |
| FindingCachedPipelinePublicationTest | same, programs A and B, stops at the first weak execution | — | not applicable (litmus) | PASS (A, B exhausted) | FAIL | BUG-JMM-WEAK candidate (F1) |
| DefaultPoolTest | io.ktor.utils.io.pool.DefaultPool | borrow, recycle | not run | not run | PASS | NO-FINDING |
| EventsTest | io.ktor.events.Events (CopyOnWriteHashMap + LockFreeLinkedList) | subscribe, unsubscribe, raise (5 custom scenarios) | not run | not run | PASS | NO-FINDING |
| FindingEventsUnsubscribeTest | io.ktor.events.Events | custom scenario | FAIL | FAIL | FAIL | BUG-SC candidate (F2) |
| ByteChannelTest | io.ktor.utils.io.ByteChannel | write, flush, close (writer) ‖ read, isClosedForRead (reader) | PASS | FAIL | FAIL | WRONG-TEST (see Notes) |
| FindingByteChannelConcurrentFlushTest | io.ktor.utils.io.ByteChannel | write ‖ flush | not run | not run | not run | not run (no calls left; see Notes) |

## Findings

### F1. A route's pipeline is published through the plain field `RoutingNode.cachedPipeline`; a racing request can use it before the builder's writes are visible — BUG-JMM-WEAK (candidate)
- Tests: `tests/CachedPipelinePublicationLitmusTest.kt` (histograms: `out/logs/CachedPipelinePublicationLitmusTest.{sc,jmm}.log`),
  `tests/FindingCachedPipelinePublicationTest.kt` (execution graphs: `out/logs/FindingCachedPipelinePublicationTest.jmm.log`),
  `herd/CachedPipeline*.litmus` (verdicts in `herd/RESULTS.txt`).
- Library code (ktor-server-core 3.6.1, `upstream/ktor-server-core-3.6.1/RoutingNode.kt`; on `main` the field is
  still plain and `buildPipeline` publishes it the same way):
  ```
   47  private var cachedPipeline: ApplicationCallPipeline? = null
   94  // We don't need synchronisation here, because order of intercepting and acquiring pipeline is indeterminate
   95  // If some child already cached its pipeline, it's ok to execute with outdated pipeline
  104  internal fun buildPipeline(): ApplicationCallPipeline = cachedPipeline ?: run {
  106      val pipeline = ApplicationCallPipeline(developmentMode, application.environment)
  115          pipeline.merge(routePipeline)                                  // every ancestor, then the route
  116          pipeline.receivePipeline.merge(routePipeline.receivePipeline)
  117          pipeline.sendPipeline.merge(routePipeline.sendPipeline)
  122          pipeline.intercept(Call) { ... handlers[index].invoke(routingContext) }
  130      cachedPipeline = pipeline
  ```
  `RoutingRoot.executeResult` (`RoutingRoot.kt:110-132`) runs this for every request: `route.buildPipeline()`,
  `if (second.isEmpty) return first` on the receive and send pipelines (`:154`), `routingCallPipeline.execute(...)` (`:132`).
  In ktor-utils, `Pipeline.interceptorsQuantity` (`Pipeline.kt:54`) and the phase contents are plain;
  `Pipeline.interceptors` (`:74`) is volatile.
- Scenario and observed results. Two request threads call `buildPipeline()` of the same route, the second then
  uses the result; "third" is a request after both have finished.

  | Program | second request does | sc (all executions) | jmm |
  |---|---|---|---|
  | A: ancestor with one receive interceptor | `pipeline.isEmpty` | `false` in 3 of 3, exhausted | `false` in 3, **`true` in 1**, exhausted (4 executions) |
  | B: route with one handler, no plugins | `pipeline.execute` | handler runs in 4 of 4 (second and third request), exhausted | 21 completed executions (30 invocations, 22 consistent) before the checker broke: handler runs 3×, **second request runs no interceptor 3×** (third request fine), NullPointerException in the second request 14× (at least 12 thrown by the checker itself, see tool gaps), other exception 1× |
  | C: route with a receive interceptor of its own | `pipeline.execute` | both interceptors run in 4 of 4, exhausted | no result (checker-internal exceptions until the 300 s timeout) |

- Explanation, from the two execution graphs in `out/logs/FindingCachedPipelinePublicationTest.jmm.log`:
  - A (unsafe publication, message passing on two plain accesses):
    ```
    T1:251 Write Plain Pipeline#59.interceptorsQuantity write=1          Pipeline.kt:246
    T1:418 Write Plain RouteNodeStandIn#48.cachedPipeline write=Pipeline#59   (= RoutingNode.kt:130)
    T2:5   Read  Plain RouteNodeStandIn#48.cachedPipeline read=Pipeline#59    rf: T1:418   (= RoutingNode.kt:104)
    T2:7   Read  Plain Pipeline#59.interceptorsQuantity read=0           Pipeline.kt:72    rf: T1:10 = Alloc Pipeline#59
    ```
    The second request sees the reference and the default value of a field written before the reference was stored.
    In the server this is `second.isEmpty` at `RoutingRoot.kt:154`: the route's receive (or send) interceptors are
    skipped for that request.
  - B (stale volatile read behind a plain publication). The log prints the accesses of the delegated property at
    its declaration, `Pipeline.kt:74`; the statements are given on the right.
    ```
    T1:313 Write Volatile Pipeline#46.interceptors write=EmptyList#33    merge → Pipeline.kt:445
    T1:445 Write Plain    Pipeline#46.interceptorsQuantity write=1       intercept → Pipeline.kt:180
    T1:446 Write Volatile Pipeline#46.interceptors write=null            resetInterceptorsList → Pipeline.kt:427
    T1:449 Write Plain    RouteNodeStandIn#40.cachedPipeline write=Pipeline#46
    T2:5   Read  Plain    RouteNodeStandIn#40.cachedPipeline read=Pipeline#46      rf: T1:449
    T2:30  Read  Volatile Pipeline#46.interceptors read=EmptyList#33     Pipeline.kt:418   rf: T1:313
    T2:33  Read  Volatile Pipeline#46.interceptors read=EmptyList#33     Pipeline.kt:423   rf: T1:313
    ```
    `sharedInterceptorsList()` therefore returns the empty list of the last `merge` instead of rebuilding the list,
    `SuspendFunctionGun.execute` returns at `SuspendFunctionGun.kt:135`, and the handler is not called.
    The builder's last volatile write (`T1:446`) precedes the plain publication in program order, but nothing
    orders it before a reader that only saw the plain store.
  - C by reading (not confirmed by the checker): in a receive/send pipeline the builder's last volatile write is the
    first statement of `mergeInterceptors` (`Pipeline.kt:230-233`) and the plain writes of that merge follow it
    (`:245-246`), so a reader that does see `null` in `interceptors` can still rebuild the list from stale phase
    contents in `cacheInterceptors` (`:343-375`) and store it with a volatile write (`:433`, `:439`): the incomplete
    list would stay cached for all later requests.
- Models: JAM21 allows both shapes and the Arm model allows them for the instructions HotSpot emits (`herd/RESULTS.txt`):
  A `CachedPipelinePlain.java.litmus` and `CachedPipelinePlainArm.litmus` Sometimes; B `CachedPipelineStaleVolatile*.java.litmus`
  and `CachedPipelineStaleVolatile*Arm.litmus` (STLR, then STR; LDR, then LDAR) Sometimes; C `CachedPipelineAfterVolatile*` Sometimes.
  Controls: `CachedPipelineStaleVolatileDmb.litmus` (full barrier after the volatile store) Never,
  `CachedPipelineBeforeVolatile.java.litmus` (plain write before a volatile write the reader has seen) Never.
  No relayed visibility is involved: two threads, the reader reads the writer's own stores.
- Contract: `RoutingNode.handle` — "Installs a handler into this route which is called when the route is selected
  for a call." The source comment quoted above states the design assumption (a racing request may use an *outdated*
  pipeline); a half-visible pipeline is not an outdated one. `Pipeline` itself promises nothing about racy publication.
- Hardware: needs the builder's last stores to become visible out of order; x86 (TSO) cannot do that, so jcstress
  was not applicable (and not allowed in scout mode). Allowed on AArch64 by the Arm model.
- Upstream: not found. GitHub pull-request search for `cachedPipeline` returns nothing; the field is still plain on
  `main` (read 2026-11-18). YouTrack was not searched.
- Verified: source lines; sc passes and is exhausted for A, B (and C); jmm finds A in an exhausted exploration and
  B before the exploration breaks; both graphs explained; JAM21 and Arm verdicts.
  Not verified: the real `RoutingNode`/`RoutingRoot` classes (the test replaces lines 47 and 104-131 by a stand-in
  with the same accesses); that route-scoped plugins put interceptors into a route's receive/send pipeline (needed
  for A; B needs only a handler); C; any hardware.
- Confidence: medium. A run against ktor-server-core itself and an observation on an ARM machine would raise it.

### F2. `Events.unsubscribe` returns while the registration is still linked if another thread is removing it; the caller's next `raise` calls the handler — BUG-SC (candidate, low severity)
- Test: `tests/EventsTest.kt` (`FindingEventsUnsubscribeTest`), logs: `out/logs/FindingEventsUnsubscribeTest.{classic,sc,jmm}.log`.
- Scenario and observed results (the same under classic, sc and jmm):

  | Thread 1 | Thread 2 |
  |---|---|
  | subscribe(0): void | |
  | unsubscribe(0): void | unsubscribe(0): void |
  | | raise(): [0] |

  Thread 2 raises after its own `unsubscribe(0)` has returned, and handler 0 is called.
- Explanation (interleaving printed in the classic log): thread 1 marks the node as removed
  (`LockFreeLinkedListNode.remove`, `LockFreeLinkedList.kt:360` CAS on `_next`) and is preempted inside
  `finishRemove` (`:362`) before the node is unlinked. Thread 2's `unsubscribe` (`Events.kt:33-37`) finds the node,
  `remove()` returns `false` at `:355-357` ("was already removed -- don't try to help (original thread will take
  care)"), and `unsubscribe` returns. `raise` (`Events.kt:47-58`) walks the list with `forEach` (`:809-815`), which
  does not skip marked nodes, and calls the handler. All accesses are volatile or CAS: an ordinary interleaving.
- Contract: `Events.unsubscribe` — "Unsubscribe [handler] from an event specified by [definition]"; `Events` has no
  statement about threads (it is built from the two lock-free structures and is the application-wide `monitor`).
  The list documents the caveat that `Events` ignores: "**Note**: Invocation of this operation does not guarantee
  that remove was actually complete if result was `false`. […] Invoke [helpRemove] to make sure that remove was
  completed." (`LockFreeLinkedList.kt:345-347`); `helpRemove` has no caller in ktor (GitHub code search).
- Hardware: plain interleaving; no jcstress run (scout mode).
- Upstream: not found in GitHub pull requests; `Events.kt` and `LockFreeLinkedList.kt` on `main` are identical to 3.6.1.
- Confidence: high that the behaviour is real (three checkers, explained from source); whether it is a bug depends on
  whether `Events` is meant to be linearizable — BY-DESIGN if no threading contract is assumed.

## Tool gaps and limitations met
- A thread created from a named `Thread` subclass and started/joined through a variable of that subclass type
  (`class T : Thread(); val t = T(); t.start(); t.join()`) breaks `explore` under sc and jmm:
  `NullPointerException` at `ExecutionImpl.add(Execution.kt:199)` from `EventStructureStrategy.onThreadStart`, then
  "Concurrent test has hung" after one execution (`out/logs-attempt1/`). With `kotlin.concurrent.thread { }` (a
  `Thread`-typed variable) the same programs run. Probable cause, by reading only: `isThreadJoinCall`
  (`ThreadTransformers.kt:195-199`) matches a call site only when its owner is `java.lang.Thread`, and the compiler
  emits the subclass as owner. Not reduced to a reproducer; the second attempt also stopped starting threads in the
  warm-up, so the attribution is not isolated.
- Exceptions raised inside checked code after a weak read break the checker, so programs B and C could not be
  explored to the end under jmm (`out/logs/CachedPipelinePublicationLitmusTest.jmm.log`):
  `NullPointerException` at `getArrayAccessMemoryLocation(MemoryLocation.kt:69)` inside `java.util.List.of` when
  the JDK builds an `IndexOutOfBoundsException` (the program then sees an NPE instead);
  "Check failed" at `EventStructure.addObjectAllocationEvent(EventStructure.kt:1328)` for the exception that
  `Thread.getStackTrace` allocates under Kotlin's parameter null check, followed by "Expected to replay event …"
  and "Concurrent test has hung"; `ArrayIndexOutOfBoundsException` from `ArrayElementMemoryLocation.read(MemoryLocation.kt:301)`
  when a read targets an index past the end of a stale array; `NullPointerException` at
  `ObjectTrackerKt.getObjectNumber(ObjectTracker.kt:249)` for the monitor of a `Throwable` in `Throwable.getCause`.
  Program C logged 1494 + 274 such errors and produced no histogram in 300 s.
- `explore` reports a histogram only; to get the execution graph of one outcome the block has to throw for it
  (`stopOnException = true`), which cost a compile and a run.
- A PASS log carries no exploration statistics (`DefaultPoolTest`: 5 s, `EventsTest`: 127 s — whether the scenarios
  were exhausted is unknown).
- `ByteChannelTest`: classic (300 executions per scenario) did not reach the interleaving that sc and jmm report.
- Harmless warnings: `Failed to get object field offset for field arg$1` (lambda captures),
  `Irreducible CFG detected for io.ktor.utils.io.ByteChannel::flush / awaitContent`.
- Queueing: one call (`EventsTest`) waited about nine minutes for a slot, outlived the 600 s limit of my shell and was
  continued by it in the background; nothing else was started meanwhile.

## Notes
- `ByteChannelTest` — WRONG-TEST, not fixed (no calls left). Failing scenario (sc and jmm, same results):
  writer `write(1): true; close()` ‖ reader `isClosedForRead(): false; read(): 1; isClosedForRead(): false`,
  then `read(): -1; isClosedForRead(): true`. `close()` flushes (`ByteChannel.kt:146`) and only then sets the closed
  state (`:149`, comment "It's important to flush before we have closedCause set"); the reader ran between the two
  steps (sc graph: `flushBufferSize` written by the writer, read and zeroed by the reader, `_closedCause` still
  `null`, then the writer's CAS). The KDoc promises only "Flush all pending bytes […] and initiate channel close",
  so a specification with an atomic `close` was too strong. The first custom scenario of the class (two
  write+flush pairs against two reads, the hand-over of the plain buffers) comes before the failing one and Lincheck
  stops at the first failing scenario (`LinChecker.kt:97-121`), so it was explored (up to 300 executions) without a
  failure under jmm and sc; the three random scenarios were not reached.
- `FindingByteChannelConcurrentFlushTest` is written and compiled but **not run**. By reading only: the
  `ByteWriteChannel` KDoc says "Operations on this channel cannot be invoked concurrently, unless explicitly
  specified otherwise in the description. Exceptions are [close] and [flush].", while `ByteChannel.flushWriteBuffer`
  (`ByteChannel.kt:132-142`) reads and empties the writer's kotlinx-io buffer without any synchronization with the
  writer, and `ByteChannel`'s own KDoc says "Sequential (non-concurrent) byte channel implementation".
  Upstream treats a concurrent flush as a caller bug: PR #4632 and #4670 (KTOR-8105, "concurrent flush attempts
  corrupting segment pool") changed the callers and left "TODO this can be dangerous if there is another thread
  writing to this" in `SocketBase.close`. Related and fixed after 3.6.1: PR #5979 (KTOR-7729, merged 2026-11-07)
  removed the flush from the `readBuffer` getter (`ByteChannel.kt:68` in 3.6.1) because `availableForRead` called
  from another thread moved bytes into the reader's buffer.
- `CachedPipelinePublicationLitmusTest` ran twice. Attempt 1 (Thread subclasses) failed under sc and jmm with the
  tool gap above; its three logs are in `out/logs-attempt1/`, and `out/logs/CachedPipelinePublicationLitmusTest.classic.log`
  is also from that attempt (the `classic` method is a single run of the programs on real threads, not a model check).
  Attempt 2 is what the table reports.
- The litmus programs first let a "sibling route" merge the same ancestors, so that the ancestors' own interceptor
  lists are already cached and the exploration stays small; without it the builders also race on the ancestors.
- Program B's outcome codes: `11` handler ran for the second and the third request; `1` (= 0·10 + 1) second request
  ran nothing; `81`/`91` exception in the second request.
- `DefaultPoolTest` recycles only instances that the test borrowed before the scenario, each at most once (guarded by
  an `AtomicIntegerArray`), as the contract of `recycle` requires.
- `EventsTest` runs `raise` in parallel with at most one modification: the traversal is not a snapshot, and
  `raise` is documented only as "calls all handlers" in subscription order.
