# JMM bug hunt — instructions for the third run (the 100 most popular JVM repositories)

Read `GUIDE.md`, `GUIDE-ADDENDUM.md` and `GUIDE-RUN2.md` completely: they define the method, the tools, the triage
rules and the lessons of the first two runs. This file adapts them to the third run.
**Where they differ, this file wins, then `GUIDE-RUN2.md`, then the addendum, then the guide.**

The first two runs picked repositories *because* they ship concurrent data structures. This run takes the 100
most-starred GitHub repositories with JVM code (`selection/run3/`), whatever they are: libraries, servers, desktop
tools, Android apps. So **finding** the concurrent primitives is half of the work, and "this repository has nothing
worth testing" is a legitimate, documented result.

## 1. The machine, the budget, the Lincheck build

- The machine and the rules of `GUIDE-RUN2.md` §1 stay: 8 CPUs, 31 GB, up to eight agents, six `hunt-*` slots;
  JVMs only through the scripts; nothing in the background, no `sleep` loops, no `kill`; a tool timeout of
  600000 ms for every script call and a checker timeout of 120 s. `gh` works from any directory.
- **Budget: at most 18 `hunt-*` calls** (fetch, `hunt-javac` and compile included; `hunt-herd` is free), at most
  **4 structures**, at most **one `hunt-jcstress` run**. Plan the calls before you start.
- **Lincheck**: the third run used an experimental build. Use the public revision pinned by `setup.sh`
  for new runs, and record the actual checker revision when comparing outcomes with the archived results.

## 2. Finding the concurrent primitives

Scope: the repository's **own production JVM code** (Java, Kotlin, Scala, Groovy, Clojure on the JVM) — not tests,
samples, generated code, or JavaScript/ClojureScript/native code. A vendored copy of a well-known library (a JCTools,
Agrona, Disruptor or ConcurrentLinkedHashMap copy) counts: say whether the earlier runs' finding is present in it
(`data/findings.json`).

1. **Survey.** Grep the production sources for the building blocks and rank the files by how many they use:
   ```bash
   P='synchronized|volatile|@Volatile|Atomic[A-Z]|FieldUpdater|VarHandle|Unsafe|ReentrantLock|ReadWriteLock|StampedLock|Condition|\.wait\(|notify|LockSupport|Semaphore|CountDownLatch|CompletableFuture|ConcurrentHashMap|CopyOnWrite|BlockingQueue|ConcurrentLinked|kotlinx.atomicfu|Mutex|lazySet|setRelease|getAcquire'
   grep -rlE --include='*.java' --include='*.kt' --include='*.scala' --include='*.clj' "$P" <dirs> \
     | grep -viE '/(test|tests|testFixtures|androidTest|sample|samples|example|examples|demo|benchmark|jmh)/' \
     | xargs grep -cE "$P" | sort -t: -k2 -nr | head -40
   ```
   Then read the top files and look for classes that **implement their own coordination**: locks, latches, queues,
   ring buffers, pools, caches with their own eviction or loading, registries, futures and state machines built on
   CAS, counters and id generators, rate limiters, memoizers and lazy initialisation (double-checked locking),
   listener lists, event buses, work queues, copy-on-write structures, check-then-act sequences on concurrent maps.
2. **Inventory.** Write the list to `RESULT.md` (`## Inventory`, see §4) and `findings.json` (`inventory`): one row
   per class with its kind, its mechanism and whether you tested it (the test class) or why not. Keep it to the
   classes with their own logic — at most about 30 rows for a big repository; a class that only delegates to a JDK
   concurrent collection is not a row.
3. **Pick at most 4 to test**, most valuable first: (a) relaxed accesses and lock-free code (`GUIDE.md` §3a);
   (b) own lock-based coordination (wait/notify, conditions, latches, pools, bounded buffers); (c) check-then-act and
   lazy initialisation on shared state; (d) anything whose documentation promises thread safety. Skip code whose
   test would need a running server, database, network, Android runtime or GUI that cannot be replaced by a small
   fake, and say so in the inventory.
4. Applications are tested **at the class level**: build the class under test directly, with fakes or direct
   executors for its collaborators — no Spring context, no database, no real network or threads.
5. A repository with nothing worth testing is a result: `"structures": []`, and a `RESULT.md` whose inventory and
   scope show that the search was real (what was grepped, what was found, why none of it qualifies).

## 3. Getting the code

**Published artifacts first.** When the code is released, test the newest release:

- Maven Central through `hunt-fetch` (newest version: `curl -s https://repo1.maven.org/maven2/<group/as/path>/<artifact>/maven-metadata.xml`).
  Other public repositories through `HUNT_REPOS="<url>" bin/hunt-fetch …`: Google Maven
  `https://dl.google.com/dl/android/maven2/`, Jenkins `https://repo.jenkins-ci.org/public/`, Clojars
  `https://repo.clojars.org/`, JitPack `https://jitpack.io/`. Record the command (the script does it).
- Huge dependency closures (Spark, Flink, Keycloak, …): `HUNT_INTRANSITIVE=1` and add the few jars class loading
  asks for.
- **Android libraries** ship as `.aar`: download it with `curl` (GET) into `repos/<slug>/upstream-dl/`, extract its
  `classes.jar` into `repos/<slug>/lib/<artifact>-<version>.jar`, and the sources jar (if any) into `sources/`;
  write the URLs into `coordinates.txt`.

**Upstream sources otherwise** (applications, unpublished modules): the commit pinned in your brief.

```bash
cd ./repos/<slug>
git clone -q --depth 1 --filter=blob:none --sparse https://github.com/<owner>/<repo>.git upstream
git -C upstream rev-parse HEAD             # record it; if the branch moved since the brief, use this commit
git -C upstream ls-tree -r --name-only HEAD | grep -E '\.(java|kt|scala|clj)$' > upstream-files.txt
git -C upstream sparse-checkout set --no-cone '<dir>/**/*.java' '<dir>/**/*.kt'   # only the parts you need
```

`upstream/` and `upstream-dl/` are not committed. Copy the files you test, **unmodified** and with their package
directories, into `java-src/`, `kotlin-src/` or `scala-src/`, fetch their library dependencies with `hunt-fetch`, and
compile them with **`bin/hunt-javac repos/<slug>`** (one call; it compiles Kotlin and Scala too, see the script's
header; Scala needs `org.scala-lang:scala-library` in `lib/`). A dependency that is not published and whose behaviour
does not matter to the test (a logger, an annotation, `android.util.Log`, `TextUtils.isEmpty`) may be replaced by a
minimal stub under `java-src/` — list every stub in `RESULT.md`; never stub something whose behaviour the tested
code relies on (threads, handlers, loopers, locks, clocks you do not control). Clojure namespaces load from the
classpath at run time: put the `.clj` files under `tests/resources/` and call them through
`clojure.java.api.Clojure.var`. Write `github:<owner>/<repo>@<commit>` as the first line of `coordinates.txt`, then
the dependency coordinates. Delete `upstream/` when you are done (the commit is enough to get it back).

Never modify the library's code: a fix you want to try goes into a test-only copy named `*Fixed*`, and only after
the finding is shown on the original.

## 4. Deliverables

As in `GUIDE-RUN2.md` §3 (`tests/`, `out/logs/`, `herd/`, `jcstress/`, `coordinates.txt`, `RESULT.md`,
`findings.json`, and for every `BUG-*` candidate `explanations/<key>.md` and `stories/<key>.json`), with these
additions:

- `RESULT.md` gets a section `## Inventory` right after `## Scope`:
  `| Class | Kind | Mechanism | Tested |` — kind: lock, queue, buffer, pool, cache, map, registry, future,
  state machine, counter, id generator, rate limiter, lazy init, listeners, event bus, scheduler, other;
  mechanism: the building blocks it uses (`synchronized`, CAS on `AtomicReference`, `volatile` flag + plain array,
  `ReentrantLock` + `Condition`, …); tested: the test class, or `no: <reason>`.
- `findings.json` gets three fields at the top level:
  ```json
  "source": "maven | upstream | mixed",
  "commit": "<the upstream commit read or compiled, or the release tag's commit if you looked it up, else null>",
  "inventory": [{"fqn": "pkg.Class", "kind": "queue", "mechanism": "ReentrantLock + Condition",
                 "tested": "tests/XTest.kt | no: needs a running Spring context"}]
  ```
  and `artifacts` lists what was tested (Maven coordinates, AAR URLs, or `github:<owner>/<repo>@<commit>`).

## 5. Final message

Three lines, as before: `RESULT: <slug> structures=<n> candidates=<n> (keys with class) toolgaps=<n> inventory=<n>`,
one line saying what could not be tested and why, one line with anything the lead must know.

## 6. Checker pitfalls found during this run

Check these before you blame the library (each was found by an earlier agent of this run; the reproducers are in
the named directories):

- **`kotlin.*` is not instrumented** (kotlin): the stdlib's `lazy {}` (synchronized) hangs under `classic`, and
  `lazy(LazyThreadSafetyMode.PUBLICATION)` fails falsely under `sc`/`jmm` (`repos/kotlin/tests/ToolGapLazyTest.kt`).
  When the code under test relies on a `kotlin.*` class for its synchronisation, test a verbatim copy of that class
  under another package, and say so.
- **Coroutines launched from plain code** through a kotlinx dispatcher make `sc`/`jmm` diverge on replay, even
  when one thread launches and runs them (`Expected to replay event … CombinedContext …`; v2rayng,
  `tests/ToolGapCoroutineHandoffTest.kt`, the part of L19 its fix leaves open), and
  `runBlocking` inside an operation crashes them (magisk, `tests/ToolGapRunBlockingMinTest.kt`); `classic` handles
  both. A finite `withTimeoutOrNull` starts kotlinx.coroutines' `DefaultExecutor` thread, which hangs all checkers.
- **A non-local `return` out of an inlined `useLines`** makes the instrumented class fail verification; the class
  then runs uninstrumented and `sc`/`jmm` report impossible outcomes (magisk, `tests/ToolGapVerifyErrorMinTest.kt`).
  A `VerifyError` in the log means the run is not evidence.
  Kotlin's `withLock { return helper() }` does the same (okhttp, `tests/ToolGapWithLockReturnTest.kt`).
- **`Failed to retransform classes in batch`** in the log means passes in that run do not count (okhttp,
  `tests/ToolGapBatchRetransformTest.kt`): when one class of the batch fails verification, every class retried
  before it stays uninstrumented, so races in them are invisible and the checker reports "exploration exhausted".
  A failure found in such a run is still evidence; a pass is not.
- **`exhausted=true` with `completed=0`** (or a tiny number of executions) is not a pass: the exploration stopped
  without checking anything (termux `ToolGapLooperTest`, mall). Look at the execution counts of every pass you report.
- **The classic checker's await-loop heuristic misses interleavings** (mall, `tests/ToolGapAwaitLoopTest.kt`): a
  bounded scanning loop whose counter is loaded after the loop's first block (`StringTokenizer.skipDelimiters`) is
  taken for a busy-wait, a thread switch is forced on every pass, and `classic` reports "exploration exhausted"
  without reaching the bug. When `classic` passes a suspected interleaving bug and `sc` fails, look for such loops
  in the frames before you call the `sc` failure a tool gap.
- **A timed `Object.wait(t)` returns at once without releasing the monitor** under every checker (gkd,
  `tests/ToolGapTimedWaitTest.kt`, reported, not yet verified): a `while (!cond) lock.wait(t)` loop is reported as a
  livelock or hangs. Keep timed waits out of the operations, or record the structure as untestable for that reason.
- **A byte-array view `VarHandle`** (`MethodHandles.byteArrayViewVarHandle`) crashes all three checkers
  (selenium, `tests/ToolGapByteArrayViewVarHandleTest.kt`). Netty 4.2 writes its buffers this way: a test that
  reaches Netty buffer code needs `HUNT_JVM_ARGS="-Dio.netty.varHandle.enabled=false"`.
- **The classic checker reports false hangs** when a lock holder runs several loops (selenium,
  `tests/ToolGapLockedLoopHangTest.kt`; the open remainder of L32): a waiter's `AbstractQueuedSynchronizer` loop
  (every `park` wakes spuriously under `classic`) is counted against `loopBound` across switches, and a lock holder
  with six or more loops of 10+ iterations makes it cross 50. A `classic` "hang" with a lock holder in a loop is not
  evidence; raise `loopBound` (not only `loopIterationsBeforeThreadSwitch`, which must stay below it).
- **The classic checker never lets one thread finish a loop of 10+ iterations while another stays paused** (shizuku,
  `tests/ToolGapLoopSwitchTest.kt`; open part of L24 (b)): it forces a switch on every 10th iteration, so a race
  that needs a whole `HashMap` bucket walk or list scan in one go is missed. A `classic` pass on code with such a
  loop in the parallel part counts only after a re-run with `loopIterationsBeforeThreadSwitch` raised (e.g. 100,
  with `loopBound` above it).
- **The clock** is a constant inside operations but the real one in the test constructor (keycloak,
  `tests/ToolGapNanoTimeInConstructorTest.kt`), and `java.time` (`Instant.now()`, `Clock.System.now()`) is not
  intercepted at all, which breaks replay under `sc`/`jmm` (spotube). Neither is `java.text`: a `SimpleDateFormat`
  constructor inside an operation writes the real clock into a `Date` (spring-cloud-alibaba,
  `tests/ToolGapClockReplayMinTest.kt`). Read clocks only inside operations, or inject a fake clock; build date
  formats before the run. Guarantees (`ignore()` etc.) match the receiver's runtime class, not the declared one.
- **A blocking operation hangs the linearizability check** (nacos, `tests/ToolGapWaitSpecHangTest.kt`): without a
  `sequentialSpecification`, Lincheck checks results by running the test class itself sequentially, and an order
  that calls a blocking `get()` before its `set()` waits forever in Lincheck's own thread (a TIMEOUT with no report).
  Give such tests a sequential specification whose operations never block.
- **A `ReentrantLock` created before the run hangs `classic`** (nacos, `tests/ToolGapOutsideLockTest.kt`): the waiter
  really parks while the holder is suspended. Create locks inside the test instance (per invocation) when you can.
- **A contended `ReentrantLock.tryLock` reports a false hang under `sc`/`jmm`** (conductor,
  `tests/ToolGapUntimedTryLockLitmusTest.kt`; a regression of fix the experimental change): a thread that read the lock as free
  waits instead of returning `false`. For code that uses `tryLock`, only `classic` is evidence.
- **The minimizer moves other threads' actors into the init/post part**, which runs on one Java thread (conductor,
  `tests/ToolGapMinimizerThreadIdentityTest.kt`): for code whose behaviour depends on the calling thread (re-entrant
  or owner locks, thread-id clients, `ThreadLocal`s) the minimized report is false. Use
  `minimizeFailedScenario = false` for such tests.
- **Any `java.security.Principal` method crashes the checkers** ("File operations are not supported in Lincheck";
  vhr, `tests/ToolGapPrincipalGetNameTest.kt`): Lincheck takes `Principal.getName()`, `toString()` and `equals()` for
  file operations. Code that calls them (Spring Security's `Authentication.getName()`) must run them in an ignored
  section or outside the operations.
- **`Thread.interrupt()` does not wake a parked or awaiting thread under `sc`/`jmm`** (apktool,
  `tests/ToolGapInterruptParkMinTest.kt`): a false deadlock, and JDK thread pools cannot be shut down. Keep
  interrupts out of the operations, or use `classic` only.
- **`sc`/`jmm` can pass a real-time-order violation** (apollo, `tests/ToolGapScRealTimeOrderTest.kt`; the part of
  L23 that the experimental change left open): real-time order is checked on one interleaving per execution, and two interleavings
  that differ only in the order of unobserved writes count as one. An `sc` pass of a scenario whose only possible
  violation is real-time order is not evidence; run `classic` too, or add a post-part read that observes the writes.
- **A thread that signals and then waits is woken by its own signal under `sc`/`jmm`** (canal,
  `tests/ToolGapConditionSelfSignalTest.kt`; `Condition` and `wait`/`notify` alike): `jmm` reports a false livelock,
  and `sc` ends with `exhausted=true completed=0` (all executions inconsistent; termux's ping-pong shape too). Use
  `classic` for ping-pong handshakes.
- **Reflection inflation breaks replay** under `sc`/`jmm` (androidutilcode, `tests/ToolGapReflectionInflationMinTest.kt`):
  on JDK 17 the 16th `Method.invoke` of a method generates an accessor class, and the replay runs different code
  ("Check failed", "Expected to replay event …"). For code that calls methods reflectively (event buses, injectors),
  run with `HUNT_JVM_ARGS="-Dsun.reflect.inflationThreshold=2147483647"`.
- `hunt-compile` now starts from an empty `out/classes` when it compiles all tests; `HUNT_INTRANSITIVE=1 hunt-fetch`
  now applies to every coordinate (it used to apply to the first only), and `hunt-fetch` prints coursier's errors.
