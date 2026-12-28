# square/okio (now lysine-dev/okio) — com.squareup.okio:okio-jvm:3.18.2

## Scope
JDK 17. Compiled with `HUNT_KOTLINC_ARGS=-Xskip-metadata-version-check`; the tests reach okio's `internal`
declarations (`Segment`, `SegmentPool`, the `Throttler(allocatedUntil)` constructor, `byteCountOrWaitNanos`)
with `@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")`.

okio has little code of the kinds in `GUIDE.md` §3a. No `lazySet`/`VarHandle`/`Unsafe` and one `@Volatile` field
(`Timeout.cancelMark`). Everything else is either lock-based or not thread-safe by contract.
Three structures were chosen:

- `okio.Throttler`: shared by "Multiple Sources and Sinks ... throttled as a group" (`Throttler.kt:26-28`). All
  settings are guarded by `lock`, but the default arguments of `bytesPerSecond` (`Throttler.kt:61-62`) are plain
  reads outside the lock (category 2 of §3a). This gave F1.
- `okio.Pipe`: the main concurrent class. Producer and consumer threads, `fold` "safe ... while concurrently
  writing this pipe's sink" (`Pipe.kt:166-167`), `cancel` "may be called by any thread at any time"
  (`Pipe.kt:251`). Purely lock-based, so tested for plain interleaving bugs.
  Producer and consumer operations are bound to the non-parallel groups `producer`/`consumer`, and `fold` is a
  consumer operation (`Pipe.kt:166`). Only custom scenarios: a `read()` of an empty, open pipe blocks forever,
  and so would the sequential specification.
- `okio.SegmentPool`: "a thread-safe static singleton" (`commonMain/okio/SegmentPool.kt:20`). It is a lock-free
  stack per bucket with a `LOCK` sentinel: `AtomicReference.getAndSet`/`set` and plain `Segment` fields
  (category 4). Tested on the real object with a litmus block. The bucket is chosen by thread id among
  `highestOneBit(2·CPUs−1)` buckets (`SegmentPool.kt:57-58, 126`), so the test runs with
  `HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1`: one bucket that every thread shares. Dropped segments and fresh
  allocations under contention are by design (`SegmentPool.kt:35-38`), so the block checks only the invariants
  listed in `tests/SegmentPoolTest.kt`. `byteCount` is "For testing only ... a snapshot"
  (`commonMain/okio/SegmentPool.kt:26`) and is checked only after the threads are joined.

Left out:
- `AsyncTimeout`: it starts its own watchdog thread and is time-based (the brief says skip).
- `Timeout`: its settings are plain fields that are not meant for concurrent use. `cancel()` writes the volatile
  `cancelMark`, which only `awaitSignal`/`waitUntilNotified` read, and both wait on the wall clock.
- `FileHandle`: lock-based reference counting of the handle and its streams (`FileHandle.kt:47-53, 286-293,
  407-415, 433-441`), correct by reading. A `read` racing with `close` can reach `protectedRead` after
  `protectedClose`, because the closed check (line 70) and the read (line 72) are separate steps. Asynchronous
  close is not specified, so this was not pursued.
- `internal.DefaultSocket` needs a real `java.net.Socket`.
- `Buffer`, `RealBufferedSource`/`RealBufferedSink` and file handles' streams are not thread-safe
  ("the individual sources and sinks produced by a file handle are not safe for concurrent use",
  `FileHandle.kt:32-33`).
- `ByteString`'s lazily computed `hashCode` and `utf8` are single-read racy caches of an `int` and of a `String`
  (`internal/ByteString.kt:42-46, 250-254`). They are safe under the JMM by construction.

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ThrottlerTest | okio.Throttler | `configureLarge`/`configureSmall` (all three settings), `setRate(r)` (rate only), `probe` (reads the settings under the lock); 8 random scenarios, 2×2 +1+1, 1000 invocations | FAIL | TIMEOUT | TIMEOUT | BUG-SC (F1) |
| FindingThrottlerRateOnlyTest | okio.Throttler | custom: `bytesPerSecond(1000, 300000, 400000)` ∥ `bytesPerSecond(2000)` | FAIL | FAIL | FAIL | BUG-SC (F1) |
| PipeTest | okio.Pipe | 3 custom scenarios: `write(2), closeSink()` ∥ `fold()` then `folded()`; `read(), read()` ∥ `cancel()`; `write(2), closeSink()` ∥ `read(), closeSource()` | PASS (re-run, 96 s; first run TIMEOUT at 120 s in scenario 3) | TIMEOUT | FAIL (false hang, tool) | NO-FINDING (TOOL-GAP under jmm) |
| SegmentPoolTest | okio.SegmentPool (real singleton, 1 bucket) | litmus: pool {2→1}; `take()` ∥ `recycle(3), take()`; drain; recycle/take once more | not run | not run | PASS (exhausted, 8 consistent executions) | NO-FINDING |

Calls: 1 fetch, 1 compile, 4 `hunt-run-class`, 1 `hunt-run` (PipeTest classic re-run with a 400 s timeout; log in
`out/logs/rerun/`). No herd and no jcstress run: F1 is an interleaving bug, so there is no relaxed-memory shape to
check and no store buffering.

## Findings
### F1. `Throttler.bytesPerSecond(rate)` throws `IllegalArgumentException` for a valid call while another thread reconfigures — BUG-SC
- Test: `tests/FindingThrottlerRateOnlyTest.kt`, logs: `out/logs/FindingThrottlerRateOnlyTest.{classic,sc,jmm}.log`.
  `tests/ThrottlerTest.kt` (random scenarios, `out/logs/ThrottlerTest.classic.log`) found and minimized the same
  failure on its own: `setRate(1)` ∥ `configureLarge()`.
- Scenario and results (fresh `Throttler`, limits 8192/262144):

  | Thread 1 | Thread 2 |
  |---|---|
  | configure(): void | setRate(): IllegalArgumentException |

  `configure()` = `bytesPerSecond(1_000, 300_000, 400_000)`, `setRate()` = `bytesPerSecond(2_000)`.
  In both sequential orders `setRate()` returns normally, because it keeps either (8192, 262144) or
  (300000, 400000).
- Explanation: the default arguments `waitByteCount: Long = this.waitByteCount` and
  `maxByteCount: Long = this.maxByteCount` (`Throttler.kt:61-62`) are evaluated by the caller in
  `bytesPerSecond$default` before the body. These are two plain field reads, and they come before
  `lock.withLock` (line 64). The other call writes `this.waitByteCount` (line 70) and `this.maxByteCount`
  (line 71) under the lock. The classic interleaving (`ThrottlerTest.classic.log`,
  `FindingThrottlerRateOnlyTest.classic.log`) is: T1 writes rate and `waitByteCount = 300000`; T2 reads
  `waitByteCount ➜ 300000` and `maxByteCount ➜ 262144`, then blocks on the lock; T1 writes `maxByteCount = 400000`
  and unlocks; T2 runs `require(maxByteCount >= waitByteCount)` (line 67) on (300000, 262144) and throws.
  The jmm graph shows the same two reads (`rf: T0:20`, T1's write at line 70, and `rf: T-1:0`, the initial
  value). This is a plain interleaving bug: no reordering is needed. The same two reads can also make a rate-only
  call silently restore the old limits over a concurrent `bytesPerSecond(rate, wait, max)`: it reads both
  defaults before the other call and writes after it. That outcome is not linearizable either, but no run
  demonstrated it (ThrottlerTest stopped at the exception).
- Contract: the class is for sharing: "Multiple Sources and Sinks can be attached to a single Throttler and they
  will be throttled as a group" (`Throttler.kt:26-28`). Its settings are guarded by a public `lock`
  (line 52). `bytesPerSecond` changes them under that lock and signals waiters (lines 64-73), and the upstream
  tests change the rate with the rate-only overload while worker threads use the throttler (`ThrottlerTest.kt:97-110`
  on `main`, copy in `upstream/ThrottlerTest.kt`). No sentence says explicitly that two threads may call
  `bytesPerSecond` at the same time, so the contract is evident rather than documented.
- Hardware: not needed. It is an interleaving (a thread switch between `Throttler.kt:70` and `:71` of T1),
  reproduced by the classic checker on the real class.
- Upstream: not found. The lysine-dev/okio issue search for "Throttler" returned 11 items, none about concurrent
  configuration. Searches for "waitByteCount" and "maxByteCount" found only #525 and #526 (the wait computation)
  and #278 (unrelated). The default branch `main` (fetched 2026-12-08, `upstream/Throttler-main.kt:62-63`) still
  reads both defaults outside the lock. The rate-change issue #1822 (PR #1880, merged 2026-10-21) is about
  applying a new rate at once. On `main`, `bytesPerSecond` now also resets `allocatedUntil`
  (`upstream/Throttler-main.kt:70`), but the default arguments are unchanged.
- Confidence: high that the behaviour is real on any JVM. Medium that the maintainers count two concurrent
  `bytesPerSecond` calls as supported use; the single-configurator use of their own tests is not affected.
  Quoting a maintainer statement on concurrent reconfiguration would raise it. The fix would be to read
  the defaults inside the lock, for example with nullable parameters.

### F2. `PipeTest.jmm` reports "The execution has hung" for `write(2)` ∥ `fold()` — LINCHECK-FALSE-POSITIVE (tool)
- Log: `out/logs/PipeTest.jmm.log`. Results `write(2): <hung>`, `fold(): <hung>`.
- The thread dump shows thread 1 inside `InstrumentationImpl.retransformClasses`, called from
  `Injections.beforeMethodCall` at `okio.Segment.writeTo(Segment.kt:169)` ← `Buffer.write` ← `Pipe$sink$1.write
  (Pipe.kt:81)`, while it holds the pipe lock. Thread 2 is parked on that lock. The checker is lazily
  instrumenting a class in the middle of the execution, and the time this takes is reported as a hang.
- No real hang is possible in this scenario. The pipe holds 16 bytes and the scenario writes 2, so `write` never
  waits. `fold` never waits either (`Pipe.kt:170-219` has no `awaitSignal`). The classic checker passes all
  three scenarios (`out/logs/rerun/PipeTest.classic.log`).

## Tool gaps and limitations met
- Lazy class retransformation inside an execution of the experimental checker was reported as a hang
  (F2, `PipeTest.jmm`). This is consistent with the lazy-instrumentation note under L20 in
  `LINCHECK-OPEN-DEFECTS.md`. Not reduced to a reproducer (scout mode).
- Lock-heavy code is slow under the experimental checker (L26). `ThrottlerTest.sc`/`.jmm` (random scenarios with
  four lock-based operations) and `PipeTest.sc` (scenario 1 not finished) hit the 120 s timeout. The classic run
  of `PipeTest` needed 96 s on the re-run.
- No problem with the static `SegmentPool` singleton under `jmm`, against the expectation of addendum B3. The
  litmus pre-initialises it outside the checked code and drains it at the end of every execution, and the
  exploration finished (exhausted) without errors.

## Notes
- `SegmentPoolTest` must be run with `HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1`. It checks
  `availableProcessors() == 1` and fails otherwise. Without the flag the threads use different buckets and
  nothing contends.
- `ThrottlerTest` and `FindingThrottlerRateOnlyTest` use the internal constructor `Throttler(0L)` so that no wall
  clock is read. In 3.18.2, `bytesPerSecond` does not touch `allocatedUntil`, so the public constructor behaves
  the same for F1.
- An instance copy of `SegmentPool` was drafted as a fallback in case the real singleton broke the checker. It
  was not needed and was removed before running; the compiled `out/classes` still contain its classes.
- Upstream files used for the checks are in `upstream/` (`Throttler.kt` and `ThrottlerTest.kt` of
  lysine-dev/okio `main`).
