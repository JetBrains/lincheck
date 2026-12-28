# Verification — jetty/jetty.project (org.eclipse.jetty:jetty-util:12.1.16, JDK 17)

| Agent candidate | Verdict | What was re-checked |
|---|---|---|
| F1 `ConcurrentPool.acquire()` returns `null` while an idle entry stays in the pool (BUG-SC) | **REAL-BUG** (BUG-SC, low) | Interleaving re-derived from `ConcurrentPool.java:179-233, 254-269, 518-548, 582-615`; contract `Pool.java:51` read with `Pool.java:264-269`; no weaker wording found in `Pool`/`ConcurrentPool`; callers read (`CompressionPool`, upstream `ArrayByteBufferPool`, `AbstractConnectionPool`, `HttpDestination`); `classic` re-run FAIL with the same trace; `sc` re-run shows the G1 hang; upstream issues, branches and history checked; explanation and story corrected, story checked |
| G1 (tool gap) `AtomicBiInteger.compareAndSet(long, int, int)` modelled as `AtomicLong.compareAndSet(expect, update)` | **LINCHECK-FALSE-POSITIVE** (tool), confirmed; same root cause as **L22** | New library-free `tests/ToolGapAtomicSubclassCasTest.kt`: `sc` FAIL, `jmm` FAIL (`compareAndSet(0, 0)`, `write=0`), `classic` PASS; root cause located in the Lincheck sources at 64b0c39d; checked against `LINCHECK-OPEN-DEFECTS.md` |

## F1. `ConcurrentPool.acquire()` returns `null` while an idle entry stays in the pool

**Source.** `acquire()` (`ConcurrentPool.java:179-233`) reads `entries.size()` once (line 184), starts at
`startIndex(size)` (line 188; 0 for `FIRST`, line 239) and makes `size` tries (line 190), each one
`entries.get(index)` on the `CopyOnWriteArrayList` (line 194) followed by `entry.tryAcquire()` (line 209).
An `IndexOutOfBoundsException` is caught (line 217); the size is re-read (line 221) and the loop stops only if it is 0
(lines 225-226); the index wraps (lines 228-229); after the last try it returns `null` (line 232).
`tryAcquire()` fails for a removed entry (`getHi < 0`, lines 524-525) and for one at its max multiplex count
(lines 532-534); it takes an idle one with the CAS at line 541.
`remove(Entry)` marks the entry removed with the CAS of `tryRemove()` (line 612, hi = -2 for an in-use entry with
multiplex 1) and then calls `entries.remove(holder)` (line 264), which publishes a shorter array: every later entry
moves one index down. The index and the try counter of a running scan do not change.
So: pool `[e1 in use, e2 idle, e3 idle]`; thread 2's scan fails on e1 at index 0; thread 1 acquires e2 (line 541) and
removes it (lines 612, 264), e3 moves from index 2 to index 1; thread 2 fails on e2 at index 1 (in use, or removed when
it reads slot 1 of the array it fetched before the removal), then `get(2)` on `[e1, e3]` throws, the size is 2, the
index wraps to 0, but the three tries are used up: `null`. The agent's explanation is right; the only correction is
that the exception is `ArrayIndexOutOfBoundsException` (thrown by `CopyOnWriteArrayList.elementAt`, caught as its
superclass at line 217).

**Evidence.** `FindingConcurrentPoolAcquireSkipsTest.classic` re-run: FAIL
(`out/verify-logs/FindingConcurrentPoolAcquireSkipsTest.classic.log`), results `acquire(0): 1 | acquire(1): 2,
remove(1): true || acquire(2): null | size(): 2`. Its trace is the one above, line by line: thread 2 reads
`Array<Object>#1` and is switched out before reading slot 1 (`ConcurrentPool.java:194`); thread 1 runs
`state.compareAndSet(0, 0, 1): true` (line 541) on e2, `state.compareAndSet(1, -2, 0): true` (line 612),
`setArray(Array<Object>#2)`; thread 2 reads `Holder#2`, `state.get(): -8589934592` (hi -2, line 522-525),
`entries.get(2): threw ArrayIndexOutOfBoundsException` (line 194), `entries.size(): 2` (line 221), returns `null`.
Every sequential order gives thread 2 entry 2 or entry 3 (e3 is never acquired by anyone).
The test is sound: one pool call per operation, entries removed by the thread that acquired them (as
`AbstractConnectionPool.activate()` and `deactivate()` do upstream), per-thread slots, sequential specification = the
test class. The finding test cannot run under `sc`/`jmm` because of G1: the `sc` re-run hangs
(`out/verify-logs/FindingConcurrentPoolAcquireSkipsTest.sc.log`: `acquire(1): <hung> | acquire(2): <hung>`, with
`AtomicBiInteger#10.value write=0 compareAndSet(0, 0)` at line 541), which is a checker artefact, not part of F1.
The agent's remark about the logs is right: `out/logs/ConcurrentPoolTest.sc.log` and `.jmm.log` are byte-identical to
the `.v1.` copies and come from version 1 (6 scenarios of slot-less `acquire()`); `ConcurrentPoolTest.classic.log` is
version 2, whose scenario 3 fails the same way as F1. Version 1's classic failure is a wrong test (composite
operations), as the agent says. No relaxed-memory pattern is involved, so no herd or jcstress run is needed.

**Contract.** `Pool.java:51` (`acquire()`): "@return an entry from the pool or null if none is available."
What "available" means is in the same file, `Pool.java:266-267` (`Entry.enable`): "The entry may be enabled and not
acquired, in which case it is immediately available to be acquired, potentially by another thread".
e3 is enabled with `acquire = false` before the scenario and nobody acquires it until thread 2's `acquire()` has
returned, so it is "available" during the whole call, and `null` is not allowed by the sentence at line 51.
I looked for anything weaker or stronger: `Pool` and `ConcurrentPool` (class Javadoc lines 37-47, `OPTIMAL_MAX_SIZE`
lines 51-57, `StrategyType` lines 384-416: the strategy "primarily determines where iteration over the pool entries
begins") say nothing about missing entries, spurious failure, best effort or retries; the only comment on concurrent
removal during the scan (lines 222-224) covers the case of an empty pool. Jetty 10's `Pool.acquire()` has the same
sentence and the same loop. The client's `AbstractConnectionPool.acquire(boolean)` repeats the promise
("@return an idle connection or {@code null} if no idle connections are available", upstream
`AbstractConnectionPool.java:225`). `HttpDestination.process` (upstream lines 360-363) accepts a `null` when a
connection "has been stolen by thread T2", i.e. when none is available — not this case.
So there is a quote that the outcome violates, and nothing that allows it.

**Effect on Jetty's callers (severity).** All of them treat `null` as "none pooled, make one":
- `CompressionPool.acquire()` (`compression/CompressionPool.java:73-84`) goes through `Pool.acquire(creator)`
  (`Pool.java:62-90`): `reserve()` a new entry and create a new `Deflater`/`Inflater`, or, if the pool is full, an
  unpooled one that is ended on release.
- `ArrayByteBufferPool.acquire(int, boolean)` (jetty-io, upstream jetty-12.1.x `ArrayByteBufferPool.java:247-252`)
  allocates a fresh buffer (`new ReservedBuffer`), which is pooled on release if there is room.
- `AbstractConnectionPool.acquire(boolean)` (upstream `AbstractConnectionPool.java:229-239`) calls `tryCreate` (opens a
  connection if demand exceeds pending supply and the pool has room) and activates again. The removal that causes
  the miss is followed by a retry by the remover: `activate()` (upstream lines 318-376) `continue`s after removing a
  closed, expired or over-used connection (`remove(connection)` then `continue` at 331-334, 343-348, 360-365), and
  `HttpDestination.remove(Connection)` / `release(Connection)` call `send(true)` / `send(!released)` after a removal
  (upstream `HttpDestination.java:513-521`, 489), which processes the queued requests and finds the idle entry.
  So a queued request is not stranded (code reading, not run).
The effect is one extra buffer, compressor or connection (bounded by the pool's max size; extra connections idle
out), no failed or stuck request. Severity **low**: the rubric's "core operation returns a wrong result" would say
high, but the brief asks for the effect on the callers, which is an extra allocation only. The agent's "a request that
stays queued although an idle connection exists" is not supported by the client code; the explanation now says so.

**Checker artefacts.** None. The classic checker models the CASes, the volatile `array` of `CopyOnWriteArrayList`
and its `synchronized` remove; the failure needs only two thread switches. No static state (the companion warm-up runs
before the checker and creates its own pool), no objects shared across invocations, no hashing (keys of the pooled
objects are not hashed; L31 is irrelevant).

**Upstream.** Not found. GitHub issue search (GET) for "ConcurrentPool acquire null", "Pool acquire
IndexOutOfBoundsException", "pool acquire miss idle entry", "acquire null entries removed concurrently",
"ConcurrentPool scan": nothing about it. `acquire()` is unchanged on the default branch `jetty-12.1.x`
(file identical to the 12.1.16 sources jar and to tag `jetty-12.1.16`) and on `jetty-13.0.x`; the same loop is in
Jetty 10's `Pool.acquire()`. Related, fixed: #12289/#12290 (index-based iteration in `sweep()` racing with
`remove(Entry)` threw `ArrayIndexOutOfBoundsException`; now `removeIf`), and the "remove by reference, not by index"
comment at lines 200-203 — the maintainers treat index races with concurrent removal as bugs, but have not addressed
the scan miss. Latest release `jetty-12.1.16` (2026-12-04), the version tested.

## G1. Lincheck defect: an `AtomicLong` subclass's `compareAndSet(long, int, int)` is modelled as `AtomicLong.compareAndSet(long, long)`

**Reproducer.** `tests/ToolGapAtomicSubclassCasTest.kt`, no library code: `class PackedLong : AtomicLong(0L)` with
`fun compareAndSet(expect: Long, hi: Int, lo: Int) = compareAndSet(expect, (hi shl 32) or lo)`; operations
`cas() = a.compareAndSet(0L, 0, 1)` and `get()`; scenario `cas(); get()` in the initial part, then `cas() || get()`.
- `sc`: FAIL, `cas(): true, get(): 0 | cas(): true || get(): 0` (`out/verify-logs/ToolGapAtomicSubclassCasTest.sc.log`);
  the graph shows `Read^req Volatile PackedLong#2.value compareAndSet(0, 0)` and
  `Write Volatile PackedLong#2.value write=0 compareAndSet(0, 0)` (events `T0:6`-`T0:8` and `T0:21`-`T0:23`).
- `jmm`: FAIL, the same results and `write=0` events (`out/verify-logs/ToolGapAtomicSubclassCasTest.jmm.log`).
- `classic`: PASS (`out/verify-logs/ToolGapAtomicSubclassCasTest.classic.log`); expected `true, 1 | false || 1`.
The single-threaded initial part already fails, so it cannot be a concurrency effect. In Jetty this makes
`tryAcquire()`'s CAS (`ConcurrentPool.java:541`, `compareAndSet(encoded, 0, newMultiplexCount)`) write `encoded`'s hi
(0) instead of `encode(0, 1)`; the entry still looks idle, the next `acquire()` takes it again and spins in
`Holder.acquired()` (lines 714-715): the agent's v1 logs (`acquire(): ok, acquire(): <hung>` in the initial part) and
my `sc` re-run of the finding test show it.

**Root cause (Lincheck 64b0c39d).**
- `ManagedStrategy.beforeMethodCall` asks `getAtomicMethodDescriptor(receiver, className, methodName)`
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/ManagedStrategy.kt:1792`).
- `getAtomicMethodDescriptor` returns `atomicMethods[methodName]` for every receiver that `isAtomic`
  (`common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:108-110`); `isJavaAtomic` is
  `receiver is AtomicLong` etc., subclasses included (`AtomicMethods.kt:482-491`); the table maps the bare name
  `"compareAndSet"` to `COMPARE_AND_SET` (`AtomicMethods.kt:788`). Neither the descriptor nor the declaring class of the
  called method is looked at, so `PackedLong.compareAndSet(long, int, int)` becomes the atomic CAS.
- `MemoryTracker.trackAtomicMethodMemoryAccess` interprets the arguments by position: for `COMPARE_AND_SET`,
  `expectedValue = params[argOffset]`, `newValue = params[argOffset + 1]` with `argOffset = 0` for an atomic receiver
  (`lincheck/src/jvm/main/org/jetbrains/lincheck/strategy/managed/MemoryTracker.kt:105-109`), i.e. `expect` and `hi`;
  `lo` is ignored. The call's result is then replaced by the modelled one (`ManagedStrategy.kt:1823-1830, 1844-1845`).
- The call is an `ATOMIC` analysis section because it has a descriptor (`ShadowStack.kt:122-123`), so the subclass's
  body and its real `compareAndSet(long, long)` are not analysed.
- (`AtomicMethods.getSetValue`, lines 147-180, uses the same positional reading for object links.)
The classic strategy runs without a memory tracker, so the real body runs and the result is right.

**Known?** This is defect **L22** of `LINCHECK-OPEN-DEFECTS.md` ("An `AtomicInteger` subclass that declares its own
`get(int)`", partly fixed): its root cause is exactly the name-only match in `getAtomicMethodDescriptor`
(`AtomicMethods.kt:108-110`), and it states as an untested hypothesis that "the same name-only lookup applies to the
other atomic classes … a subclass method that shares a name with a modelled method of a different signature is
misread the same way". G1 confirms that hypothesis for `AtomicLong` and for `compareAndSet` with a different arity,
with a new symptom (a CAS that writes the wrong value, leading to a hang). Not a new defect; L22's "Seen in" should add
jetty, and its regression test should include a CAS overload. By the same lookup, `AtomicBiInteger`'s
`compareAndSet(int, int, int, int)` and `set(int, int)` are misread too (hypothesis from the code; not run).

## Runs made (6 of 10 `hunt-*` calls; no jcstress, no herd)

| # | Call | Result |
|---|---|---|
| 1 | `bin/hunt-compile repos/jetty repos/jetty/tests/ToolGapAtomicSubclassCasTest.kt` | compiled |
| 2 | `HUNT_LOG_DIR=repos/jetty/out/verify-logs bin/hunt-run repos/jetty FindingConcurrentPoolAcquireSkipsTest classic 120` | FAIL (10.6 s), F1 reproduced |
| 3 | `… hunt-run repos/jetty ToolGapAtomicSubclassCasTest sc 120` | FAIL (8.5 s) |
| 4 | `… hunt-run repos/jetty ToolGapAtomicSubclassCasTest jmm 120` | FAIL (9.3 s) |
| 5 | `… hunt-run repos/jetty ToolGapAtomicSubclassCasTest classic 120` | PASS (8.4 s) |
| 6 | `… hunt-run repos/jetty FindingConcurrentPoolAcquireSkipsTest sc 120` | FAIL (15.5 s): hang caused by G1 |

Upstream files read (GET, `raw.githubusercontent.com`, branch `jetty-12.1.x` unless noted) are kept in
`verify-upstream/`: `ConcurrentPool.java` (and the `jetty-12.1.16` and `jetty-13.0.x` copies), `Pool.java`,
`Pool-10.0.x.java`, `AbstractConnectionPool.java`, `ArrayByteBufferPool.java`, `HttpDestination.java`,
`ConcurrentPoolTest-upstream.java`.
`story` check: `python3 publish/build_findings_report.py --check-story repos/jetty/stories/F1.json` → 10 steps,
0 problems.
