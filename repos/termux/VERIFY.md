# termux/termux-app — verification of the tool gaps (step 4a)

No `BUG-*` candidate, so only the agent's one `tool_gaps` entry was re-checked.
Lincheck build: `lincheck-libs/LINCHECK_COMMIT` the third-run Lincheck build; sources read in `./lincheck-src`.

| Tool gap | Verdict | What was re-checked |
|---|---|---|
| G1. `sc` ends with `exhausted=true completed=0` on the `MSG_NEW_INPUT` protocol when the reader can wait on a full `ByteQueue` (`ToolGapLooperTest` B5); `jmm` times out | Genuine Lincheck defect. **Same root cause as canal's G4/G5**, the §6 pitfall "a thread that signals and then waits is woken by its own signal". Not in L01–L37. The `jmm` timeouts are a separate matter: the exploration is large (L26-type slowness), not this defect | New reproducer `tests/ToolGapByteQueueSelfNotifyTest.kt`, run under `sc` and `jmm`. A 10-line monitor program, B5 verbatim over the real `ByteQueue`, B5 over a copy of `ByteQueue`'s monitor protocol, and the same copy without the writer's one notify |

## G1. `sc` completes no execution of B5: the input reader's own `notify` answers its later `wait`

**Where the shape is in B5.** Only one thread both notifies and waits on the same monitor: the input reader.
`ByteQueue.write` notifies when it writes into an empty queue (`if (wasEmpty) notify();`, `ByteQueue.java:103`).
With three one-byte writes into a queue of 2, the reader can later wait on the full queue (`wait()`, line 72).
The main thread reads with `block = false`, so it never waits on the queue. In a JVM, that notify never wakes anybody.
The other monitor is the `FakeLooper` lock. The main thread waits on it (`next()`) but never notifies it.
The reader and the root thread notify it but never wait on it.

**Reproducer.** `tests/ToolGapByteQueueSelfNotifyTest.kt`, log
`out/verify-logs/com.termux.terminal.ToolGapByteQueueSelfNotifyTest.sc.log`. Each program ran 200 times on real
threads in the class initialiser, all with the expected result (`HUNT_JVM` line).

| Program (`sc`) | Completed | Explorations | Inconsistent (all "SeqCst, coherence phase") |
|---|---|---|---|
| `selfNotify(true)`: W `synchronized(m) { notify; while (!ready) wait }`, S `synchronized(m) { ready = true; notify }` | **0** (exhausted) | 2 | 2 |
| `selfNotify(false)`, control without W's `notify` | 2 (exhausted), value 1 | 2 | 0 |
| `protocol(REAL, 2, 3)`: B5 verbatim over the real `ByteQueue` | **0** (exhausted) | 4 | 4 |
| `protocol(COPY, 2, 3)`: over `OneByteQueue`, `ByteQueue`'s monitor protocol for one-byte writes and non-blocking reads | **0** (exhausted) | 4 | 4 |
| `protocol(NO_SELF, 2, 3)`: the same copy without the writer's notify when the queue was empty | **94** (exhausted), all `1,2,3\|max=1` | 175 | 81 |

The copy reproduces the real queue exactly (0 of 4 in both). Removing only the notify that the writer later "waits
on" restores the exploration: 94 executions, every one with the expected outcome. That change cannot alter what a
JVM does, because nobody waits on an empty queue. The 10-line program fails the same way, while its control passes.
So termux's G1 reduces to the canal defect, not to anything specific to `AtomicBoolean`, the looper or `ByteQueue`.

**What Lincheck does wrong.** As canal's verifier found in the event-structure code
(`repos/canal/VERIFY.md`, G4 and G5):
- A wait request may synchronize with any notify of the same monitor, including one that its own thread issued before
  it started waiting.
- Under `sc`, the execution in which the wait reads that notify is rejected at the coherence phase.
- The alternative, in which the wait stays blocked until another thread's notify, is never produced.

termux adds one point: the loss is not limited to the executions that go through such a wait. `selfNotify(true)`
also loses the interleaving where S runs first and W never waits at all, and B5 loses its interleavings where the
main thread drains the queue in time, so the reader never waits.
Once the first exploration is cut at the inconsistent wait, nothing else is generated: `explore` reports the space as
exhausted, and every outcome assertion passes vacuously. The agent's C1 in `ToolGapLooperTest` (writer waits, no
flag: only 5 executions, "also looks low") is the same defect.

**Under `jmm`** (`out/verify-logs/com.termux.terminal.ToolGapByteQueueSelfNotifyTest.jmm.log`): `jmm` does not
reject the self-read. `selfNotify(true)` completes 4 executions (2 for the control): the extra ones are spurious
self-wakeups, which the JLS allows and the loop tolerates. B5 over the real queue completes 299 executions within the
budget of 300, all `1,2,3|max=1`, with no failure (about 480 events each). So in termux's programs, the defect does not
make `jmm` livelock as it does in canal's ping-pong. The `NO_SELF` exploration under `jmm` was cut by the run's
120 s limit after the other three had run. The agent's `jmm` timeouts (`NewInputWakeupTest`, budget 5000) fit the size
of the exploration (the L26 family) and are not this defect.

**Open detail.** `NO_SELF` still has 81 of 175 explorations inconsistent at the coherence phase. These are probably the
main thread's looper waits, answered by a notify that another thread issued before them. The exploration still
completes, but whether executions are missing there was not determined.

**Effect on the agent's results.** The `sc` pass of `NewInputWakeupTest` (queue of 4) is unaffected: three bytes
never fill four slots, so the reader never waits. The blocking configuration counts only under `classic`, as the agent
already did. The `jmm` passes of `ByteQueueBlockingTest` were not re-checked; under `jmm` the self-read is accepted,
not rejected, so it does not remove executions there.

**Catalogue.** Not in `data/lincheck-issues.json`: L14 (blocking `take`/`put`) and L34 (timed park) are different
paths. It is the §6 entry recorded from canal's verified G4; the reproducers there and here are independent.

## Runs (3 of 4 `hunt-*` calls, no jcstress)

| # | Call | Result |
|---|---|---|
| 1 | `hunt-compile repos/termux repos/termux/tests/ToolGapByteQueueSelfNotifyTest.kt` | compiled |
| 2 | `HUNT_LOG_DIR=repos/termux/out/verify-logs hunt-run … ToolGapByteQueueSelfNotifyTest sc 120` | PASS (the test prints, it does not assert), 52 s; table above |
| 3 | `HUNT_LOG_DIR=repos/termux/out/verify-logs hunt-run … ToolGapByteQueueSelfNotifyTest jmm 120` | TIMEOUT at 120 s during the 4th exploration (`NO_SELF`); the first three printed |
