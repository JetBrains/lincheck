# termux/termux-app — github:termux/termux-app@29e2f153cbc2434c7a448b16125cd800889ccf15

Upstream sources at the pinned commit (the sparse clone's `HEAD` was that commit; it is not published as a library).
`terminal-emulator/src/main/java/com/termux/terminal/ByteQueue.java` is copied unmodified into `java-src/` and compiled
with `bin/hunt-javac`; it uses only `java.lang`, so nothing was fetched and nothing is stubbed.
JDK 17. 16 of the 18 `hunt-*` calls used (1 `hunt-javac`, 5 `hunt-compile`, 10 runs); no jcstress, no herd.

## Scope
Termux is an Android application. Its production JVM code is the `src/main` trees of four Gradle modules, 180 Java
files: `app/` (33), `termux-shared/` (120), `terminal-emulator/` (19) and `terminal-view/` (8). `upstream-files.txt`
lists them, together with the 22 test files.
The survey grep of `GUIDE-RUN3.md` §2 over their `src/main` trees finds no relaxed accesses (`lazySet`, `VarHandle`,
`Unsafe`, field updaters), no lock-free structure and one atomic: the `AtomicBoolean` of `TerminalSession`.
Everything else is `synchronized` methods, `volatile` flags and Android main-thread code.

The one place where the app coordinates threads itself is the terminal I/O path of `TerminalSession`.
Three threads per session (`TermSessionInputReader`, `TermSessionOutputWriter`, `TermSessionWaiter`) exchange bytes
with the main thread through two `ByteQueue`s, and since commit `5b507a89` (2026-12-10, PR #5230, issue #5229) the
reader wakes the main thread through a compare-and-set flag. Two structures were tested:

- `com.termux.terminal.ByteQueue`: "A circular byte buffer allowing one producer and one consumer thread."
  (ByteQueue.java:3). It is a bounded buffer with `synchronized` + `wait()`/`notify()`, blocking and non-blocking
  reads, and `close()`.
  - `ByteQueueTest` checks linearizability of non-blocking operations: writes in the "producer" group, `read(buf, false)`
    in the "consumer" group, and `close()` with no group. `TerminalSession` calls `close()` from the main thread, which is
    the consumer of one queue and the producer of the other (`cleanupResources`, TerminalSession.java:256-266). The
    test class constructor moves the head to the last slot of an 8-byte queue, so writes wrap around and a two-byte
    write is split by the end of the array. No scenario writes more than 8 bytes, so no operation blocks in any order.
  - `ByteQueueBlockingTest` checks the blocking side as litmus programs. It runs a handoff of 5 bytes through a queue
    of 2 with blocking reads, and the two ways `TerminalSession` closes a queue while the other side may be waiting.
    The checks: no deadlock (a lost `notify` would leave a thread waiting), bytes in order, nothing duplicated. After
    `close()`, only a prefix may have been delivered: `read` returns -1 once the queue is closed and drops what is left
    (ByteQueue.java:32), and `write` returns "false if it was closed before" (ByteQueue.java:57).
- The `MSG_NEW_INPUT` wakeup protocol of `com.termux.terminal.TerminalSession` (`NewInputWakeupTest`). The reader
  writes to the queue and then posts a message only if it wins `mNewInputMessagePending.compareAndSet(false, true)`
  (TerminalSession.java:144-152). The handler clears the flag *before* it drains the queue (lines 353-357: "Reset
  before reading so input written concurrently after the queue is drained can schedule the next wakeup and only one
  `MSG_NEW_INPUT` remains queued at a time."). `TerminalSession` itself cannot be built off-device: the reader half is
  an anonymous `Thread` that `initializeEmulator()` starts after the native `JNI.createSubprocess`, and the main-thread
  half is an `android.os.Handler`. `GUIDE-RUN3.md` §3 forbids stubbing handlers. So the test **transcribes the 6
  protocol lines verbatim** (quoted in the test header) around the real `ByteQueue` and a real `AtomicBoolean`. The
  Looper is played by a FIFO message queue in the test, which the main thread drains until a quit message that the
  test sends after the reader has finished. Property: every byte the reader wrote reaches the terminal, and at most
  one `MSG_NEW_INPUT` is queued at a time. As in the app, the receive buffer is as large as the queue (64 KiB each,
  lines 45 and 349). A control variant, which clears the flag *after* reading, must lose a wakeup, and every checker
  must find that. This shows that the test reaches the interleaving that matters.

Left out (details in the inventory): everything that needs the Android runtime (`Service`, `Handler`/`Looper`,
`View`, `SharedPreferences`, `Bitmap`), native code (pty, local sockets, `stat`), real processes, or static singletons
(addendum B3). The remaining `synchronized` classes guard every access to their state with one monitor. They have
no lock-free part and no relaxed access, so a test would only exercise the JDK monitor.

## Inventory
| Class | Kind | Mechanism | Tested |
|---|---|---|---|
| `com.termux.terminal.ByteQueue` | buffer | `synchronized` + `wait()`/`notify()`, blocking and non-blocking `read`, `close` | `tests/ByteQueueTest.kt`, `tests/ByteQueueBlockingTest.kt` |
| `com.termux.terminal.TerminalSession` (`MSG_NEW_INPUT` wakeup, lines 47, 144-152, 352-357) | other (wakeup flag protocol) | `AtomicBoolean` CAS flag + `ByteQueue` + `android.os.Handler` message | `tests/NewInputWakeupTest.kt` (transcription: the class needs the native pty and an Android `Handler`) |
| `com.termux.terminal.TerminalSession` (`mShellPid`, `mShellExitStatus`, `isRunning`, `getExitStatus`) | state machine | `synchronized` writes in `cleanupResources`, plain reads in `write`/`getPid` | no: main thread only ("All terminal emulation and callback methods will be performed on the main thread.", line 26); the waiter thread gets `mShellPid` through `Thread.start` |
| `com.termux.terminal.TerminalBuffer` (terminal bitmaps, sixel) | map | `synchronized` methods over a `HashMap` (lines 560-740) | no: every method `synchronized`, main thread only, needs `android.graphics.Bitmap` |
| `com.termux.terminal.ITermImage` | state machine | `synchronized` methods (lines 115-357) | no: every state access `synchronized`, main thread only, `android.util.Base64` |
| `com.termux.shared.shell.StreamGobbler` | other (reader thread, suspend/resume) | `volatile` flags (lines 92-93) + `synchronized` timed `wait`/`notifyAll` | no: a `Thread` subclass reading a process stream; suspend/resume is never called in the repository; polling with timed waits |
| `com.termux.shared.shell.command.runner.app.AppShell` | other (process runner) | `new Thread` (line 146), two `StreamGobbler`s joined (lines 224-225) | no: runs a real `Process`; results handed over through `join()` |
| `com.termux.shared.shell.command.ExecutionCommand` | state machine | `synchronized` `setState`/`setStateFailed`/`shouldNotProcessResults` (lines 264-340) | no: every state access under one monitor; Android `Intent`/`Uri` fields |
| `com.termux.shared.shell.command.result.ResultData` | state | `synchronized` `setStateFailed` | no: data holder |
| `com.termux.shared.errors.Error` | state | `synchronized` setters, plain getters | no: data holder, not described as thread-safe |
| `com.termux.shared.file.filesystem.FileAttributes` | lazy init | `volatile` double-checked locking (lines 67-69, 233-262) | no: the JDK's correct volatile DCL (copied from `UnixFileAttributes`); needs native `stat` |
| `com.termux.shared.settings.properties.SharedProperties` | cache | `synchronized (mLock)` on every access | no: one lock around everything ("Operations are done under synchronization locks and should be thread safe."); needs `Context` and a file |
| `com.termux.shared.termux.terminal.io.BellHandler` | lazy init + rate limiter | non-volatile static DCL (lines 14, 19-29), `synchronized doBell` | no: static singleton (B3), `Handler(Looper.getMainLooper())`, `Vibrator`; all its fields are final or default-valued, so the racy DCL publishes nothing unsafely |
| `com.termux.shared.termux.shell.TermuxShellManager` | id generator / counter | `static synchronized` counters (lines 99-121), unsynchronized reset in `onAppExit` (lines 92-96) | no: static state (B3); trivially `synchronized` |
| `com.termux.shared.termux.settings.preferences.TermuxAppSharedPreferences` | counter | `synchronized` get-and-increment (lines 204-221) | no: Android `SharedPreferences` |
| `com.termux.shared.termux.shell.am.TermuxAmSocketServer` | registry | `static synchronized` start/stop/state (lines 102-160) | no: static, local sockets |
| `com.termux.shared.net.socket.local.LocalSocketManager`, `LocalServerSocket` | other (server) | `synchronized` start/stop, listener and client threads | no: JNI local sockets, real threads |
| `com.termux.app.TermuxService` | registry (sessions, tasks) | `synchronized` methods, `Handler.post` (line 509) | no: Android `Service` |
| `com.termux.app.event.SystemEventReceiver` | lazy init | `static synchronized getInstance` | no: Android `BroadcastReceiver`; correct (`synchronized`) |
| `com.termux.app.fragments.settings.*PreferencesDataStore` (12 classes) | lazy init | `static synchronized getInstance` | no: Android `PreferenceDataStore`, UI thread |
| `com.termux.shared.termux.extrakeys.ExtraKeysView` | scheduler | `ScheduledExecutorService` for key auto-repeat (line 541) | no: Android `View`, real thread pool |
| `com.termux.shared.termux.crash.TermuxCrashUtils` | other | `static synchronized` inner notifier + `new Thread` (lines 161-169) | no: file I/O, Android notifications |
| `com.termux.view.TerminalView` | other (autofill, cursor blinker) | `synchronized` methods (lines 1121-1286) | no: Android `View` |
| `com.termux.shared.termux.shell.command.environment.TermuxShellEnvironment`, `TermuxAppShellEnvironment` | lazy init | `static synchronized` init | no: Android `Context`, static |

## Results
`hunt-run-class` runs `jmm` first, then `sc` if `jmm` fails, then `classic` if `sc` fails. Checker timeout 120 s
(150 s for the explicit `classic` run).

| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| ByteQueueTest | com.termux.terminal.ByteQueue | write1, write2 (producer); read(1..3, block=false) (consumer); close | not run | not run | PASS | NO-FINDING |
| ByteQueueBlockingTest | com.termux.terminal.ByteQueue | blocking write(5 B) ‖ blocking reads; write + close ‖ blocking read loop; blocking writes ‖ non-blocking read + close | not run | not run | PASS | NO-FINDING |
| NewInputWakeupTest | com.termux.terminal.TerminalSession (`MSG_NEW_INPUT` protocol, transcribed) over com.termux.terminal.ByteQueue | reader: 3 × (write 1 B, CAS, send) ‖ main: (take message, reset, read) until quit | PASS | PASS (queue of 4 only) | TIMEOUT | NO-FINDING |
| ToolGapLooperTest | checker (B1-B4, C1-C4, B5 variants of NewInputWakeupTest) | litmus programs | not run | FAIL | not run | TOOL-GAP (G1) |
| ToolGapWaitNotifyTest | checker (wait/notify, notify vs notifyAll, root vs spawned waker) | litmus programs | not run | PASS | not run | bisection step of G1 (does not reproduce it) |

Details:
- `ByteQueueTest` (`out/logs/com.termux.terminal.ByteQueueTest.jmm.log`): 20 random scenarios and 3 custom scenarios
  (a split write racing with reads; two-byte writes racing with reads across the end of the array; `close()` racing
  with writes). All 23 scenarios were explored exhaustively in 139 invocations, typically 6 per scenario. That is the
  number of orders of four critical sections, because every access to the queue's state is inside its monitor.
  Random scenarios often contain several `close()` calls (it is the only operation without a group), which is why the
  custom scenarios were added. The first run (8 random + 1 custom scenario, also PASS) was overwritten by this one.
- `ByteQueueBlockingTest` (`out/logs/com.termux.terminal.ByteQueueBlockingTest.jmm.log`), 5000 invocations per program:
  the handoff completed 2222 executions, all `1,2,3,4,5` (not exhausted). Main writes then closes: 4106 executions,
  `1,2,3` or `1,2` (not exhausted). Reader writes, main reads non-blocking and closes: 16 executions, exhausted,
  outcomes `1,2|F`, `1,2|TF`, `1,2|TT`, `|F`. No deadlock, no exception.
- `NewInputWakeupTest`: the class was changed between runs (see the tool gap). Final version:
  - classic, 5000 invocations per configuration (`out/logs/com.termux.terminal.NewInputWakeupTest.classic.log`):
    PASS for a queue of 2 (the reader blocks on the full queue) and for a queue of 4. The control was caught in both:
    `1,2|max=1` with a queue of 2 and `1|max=1` with a queue of 4. Each is a byte left in the queue with no message
    pending.
  - sc (`...sc.log`): queue of 4 only, exhaustive. 142 executions, all `1,2,3|max=1`. The control produced
    `1,2|max=1` (6 times) and `1|max=1` (2 times) among 78 executions.
  - jmm (`...jmm.log`): TIMEOUT at 120 s inside the first exploration (protocol, queue of 4, budget 5000 invocations),
    so nothing was printed. The first version of the class (queue of 2) also timed out under `jmm`.

## Findings
None. Both tested structures behave as their contracts and comments say:

- `ByteQueue` is correct for one producer and one consumer under every checker that completed. Every access to its
  state is under its monitor, so the relaxed model cannot add behaviours to it, and the `jmm` passes confirm this.
  `notify()` instead of `notifyAll()` is enough because the reader waits only on an empty queue and the writer only on
  a full one, so at most one thread waits at a time.
  By design: data still in a queue is dropped once it is closed (`read` checks `mOpen` before the stored bytes,
  ByteQueue.java:32).
- The `MSG_NEW_INPUT` protocol of `TerminalSession` loses no wakeup. Here is why. If the reader's `compareAndSet`
  fails, it read `true`, so the handler's `set(false)` comes later in the synchronization order, and so does the
  handler's monitor acquisition in `read`. The reader's `write` released the monitor before its CAS, so that read sees
  the bytes. The order the code comment insists on (clear, then read) is exactly what makes this work, and the control
  shows that the other order loses the last chunk. The protocol also relies on the main thread's `read` draining
  the whole queue: `mReceiveBuffer` (64 KiB, line 349) is as large as `mProcessToTerminalIOQueue` (64 KiB, line 45).
  With a smaller receive buffer, one message would leave bytes behind with no wakeup pending. The PR #5230
  description states the same argument and the same size invariant.

## Tool gaps and limitations met
### G1. The experimental checker completes no execution of a terminating litmus program and reports it exhausted
- Test: `tests/ToolGapLooperTest.kt`, log `out/logs/com.termux.terminal.ToolGapLooperTest.sc.log`.
- Variant B5 is `NewInputWakeupTest`'s program with a queue of 2: three one-byte writes, so the reader can block in
  `ByteQueue.write`'s `wait()`, plus the `AtomicBoolean` flag and the wait/notify message queue. Under `sc` it ends
  with `exhausted=true completed=0`, no failure and no exception. The same program ran 5000 classic invocations with
  the expected outcome every time. A run of `explore` that completes nothing passes every outcome assertion
  vacuously. Under `jmm` the same family of programs times out.
- Bisection, all under `sc` in the same log. Each part alone works: the message queue (B1, B2), plus the flag (B3),
  plus a `ByteQueue` (B4), three writes into a queue of 2 that make the writer wait, without the flag (C1: 5
  executions, which also looks low), the flag with three writes into a queue of 4 (C3: 142) or two writes into a queue
  of 2 (C4: 26). Only the combination of the flag with a writer that can wait on a full queue (B5) completes nothing.
  `ToolGapWaitNotifyTest` rules out the simplest suspects: `notify` and `notifyAll` from a spawned thread or from the
  root thread all work.
- No defect id among those `GUIDE-RUN3.md` §1 lists as fixed or partly fixed matches it. The root cause was not
  isolated further: 40 lines, not 10.
- Effect on the deliverables: `NewInputWakeupTest` checks only the non-blocking configuration under `sc`/`jmm`. The
  blocking configuration is covered by `classic`.

### Other limitations
- `NewInputWakeupTest.jmm` TIMEOUT (120 s), also for the non-blocking configuration that `sc` explores exhaustively in
  142 executions. This looks like the slowness of lock-heavy code under `jmm` (L26, partly fixed); a smaller invocation
  budget was not tried, to save calls. The protocol uses only CAS/volatile and monitor accesses, so `jmm` cannot
  allow more than `sc` there, apart from the test's own plain `StringBuilder`, which is read only after `join()`.
- Every litmus run prints `[WARN] Failed to get object field offset for field arg$N`. These are the captured
  variables of Kotlin lambdas, which are hidden classes where `Unsafe.objectFieldOffset` fails. It had no visible
  effect: B1-B4 and C1-C4 give exactly the expected outcomes.

## Notes
- Kit pitfall (cost one run): `hunt-compile` puts `out/classes` on the compile classpath and never cleans it. After
  `newInputWakeup(Boolean)` became `newInputWakeup(Boolean, Int = 2, Int = 3)`, kotlinc resolved a call
  `newInputWakeup(false)` to the stale binary overload, which wins because it needs no default arguments. The run
  then failed with `NoSuchMethodError`. Fix used: `rm -rf out/classes` before compiling (the final classes are from a
  clean compile). Worth a line in the guide, or a clean step in `hunt-compile`.
- The `jmm` passes of `ByteQueueTest` and `ByteQueueBlockingTest` need no `sc`/`classic` run (`GUIDE.md` §4). The
  checker has verified the real-time order since L23.
- `upstream/` was deleted after the work; `upstream-files.txt` lists the 202 source files of the commit (180 production, 22 test).
- The comments of `tests/NewInputWakeupTest.kt` and `tests/ToolGapWaitNotifyTest.kt` were reworded after the last
  compile (comments only).
