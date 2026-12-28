# JMM bug hunt — working guide

You are testing the concurrent data structures of ONE open-source JVM repository with Lincheck's
experimental model checker, which can explore executions under the **relaxed Java memory model (JMM)**,
not only under sequential consistency (SC).
The goal is to find real concurrency bugs — above all bugs that exist *only* under relaxed memory —
and to separate them rigorously from wrong tests, by-design weak semantics and tool gaps.
A false "bug" is worse than no bug: every claim will be re-verified.

Everything lives under `.` (called `$H` below).
The reference example to imitate is `$H/repos/jctools/` (tests, jcstress test, `RESULT.md`).

## 1. Hard rules

- Work **only** inside your repo directory `$H/repos/<slug>/`. Never edit `$H/bin`, `$H/harness`,
  `$H/lincheck-patched`, `$H/lincheck-libs`, other repos' directories, or anything outside `$H`.
- The machine has 2 CPUs and 3.8 GB RAM, shared with other agents.
  Start JVMs **only** through the `$H/bin/hunt-*` scripts (they queue on two shared slots).
  Never run Gradle, Maven, `java`, `kotlinc` or `javac` directly, never run things in the background,
  never use `sleep` loops. A script call may wait a few minutes for a slot: that is normal, do not retry.
- Do not `git clone` the repository (disk is small). Read sources from the unpacked sources jars
  (`sources/`), fetch more artifacts with `hunt-fetch` if a class lives in another module.
- Network: Maven Central through `hunt-fetch`; read-only access to GitHub is fine when you need upstream
  sources, documentation, or want to check whether a finding is already known:
  `curl https://raw.githubusercontent.com/<owner>/<repo>/<ref>/<path>` and
  `cd /work && gh api -X GET <endpoint>` (the `gh` wrapper only works from that directory).
  **GET requests only**: never create or edit issues, comments, pull requests, or anything else upstream.
- Never use `pkill`, `killall` or `kill` (a pattern that matches your own shell kills it).
  If a run hangs, its timeout ends it.
- Budget: about 4–6 test classes for the repo, most valuable first (§3a). Stop when the interesting
  structures are covered; do not pad with trivial wrappers.
- **CPU time is the scarce resource** (two cores for about ten agents; every script call queues, often for
  several minutes). Batch: write all test classes first, compile once, then run. Keep runs short: the default
  options below, a 240-second timeout, and no re-runs "to be sure". For a structure where you already suspect a
  specific interleaving, start with one custom scenario (seconds) instead of random scenarios (minutes).

## 2. Tools

```bash
H=.
$H/bin/hunt-fetch  repos/<slug> group:artifact:version [more...]   # jars -> lib/, sources -> sources/
$H/bin/hunt-compile repos/<slug>                                    # tests/*.kt -> out/classes
$H/bin/hunt-run    repos/<slug> <TestClass> <method> [timeoutSec]   # one @Test method, fresh JVM
$H/bin/hunt-run-class repos/<slug> <TestClass> [timeoutSec]         # jmm; then sc, classic only if needed
$H/bin/hunt-jcstress repos/<slug> <TestRegexp>                      # real-hardware repro, see §6
$H/bin/hunt-javac  repos/<slug>                                     # java-src/**.java -> lib/local-src.jar
```

- Run the scripts from `$H` (paths above are relative to it).
- `hunt-run` prints one line `HUNT_RESULT class=… method=… status=PASS|FAIL|TIMEOUT|CRASH millis=…`
  and writes the full log to `repos/<slug>/out/logs/<TestClass>.<method>.log`.
  A FAIL log contains the Lincheck report: scenario, results, and the **execution graph**.
- Tests are Kotlin files in `repos/<slug>/tests/` (default package is fine; use a package only when you
  must reach package-private classes of the library). JDK is 17. Kotlin is 2.2.
- JDK 17 is the default. JDK 21 is installed too: when the library's class files need it, prefix every
  script call with `HUNT_JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64` and say so in `RESULT.md`.
  Do not install anything.
- Jars in `repos/<slug>/lib-first/` are put on the classpath *before* Lincheck's own dependencies
  (kotlin-stdlib 2.2.0, kotlinx-coroutines-core 1.7.3, atomicfu 0.27.0, ASM, ByteBuddy, slf4j-api);
  `hunt-fetch` never copies those artifacts into `lib/`. Use `lib-first/` only when the library under test
  needs a newer version of one of them.
- `hunt-javac` is for code that has no published artifact: put the upstream `.java` files, unmodified,
  under `repos/<slug>/java-src/<package dirs>/` and they are compiled into `lib/local-src.jar`.
- Extra JVM flags: `HUNT_JVM_ARGS="--add-opens java.base/java.lang=ALL-UNNAMED" $H/bin/hunt-run …`.
  Heap: `HUNT_XMX=900m` (default; do not raise above 1200m).

## 3a. Where to look first

Relaxed memory only matters where shared memory is accessed without a volatile/atomic/locked access on
*both* sides. Spend the budget on code like this, in roughly this order:

1. relaxed-order writes and reads: `lazySet`, `putOrdered*`, `setRelease`, `setOpaque`, `setPlain`,
   `getPlain`, `getOpaque`, `getAcquire`, `weakCompareAndSetPlain`;
2. non-volatile, non-final fields or array slots that one thread writes and another reads without a
   common lock — racy caches, counters, "benign" races, hand-rolled lazy initialisation and
   double-checked locking, publication of mutable objects through a plain field or array slot;
3. flag-then-check protocols between two threads ("set my flag, then look at yours": wakeups, drain
   loops, emptiness/fullness checks, spin locks, sequence locks, optimistic reads);
4. lock-free structures built only from volatile/CAS accesses — worth one test each (they can still have
   plain interleaving bugs), but they cannot differ between `sc` and `jmm`.

Useful starting grep over `sources/`:
`grep -rlE "lazySet|putOrdered|setRelease|setOpaque|getAcquire|getOpaque|getPlain|weakCompareAndSet|sun.misc.Unsafe|VarHandle|FieldUpdater" sources | head -50`

## 3. Writing a test

```kotlin
import org.jetbrains.lincheck.datastructures.*          // ModelCheckingOptions, Operation, Param, IntGen
import org.jetbrains.lincheck.jmmhunt.*                  // Model, model(), checkOrFail(), explore()
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")  // small ranges make operations collide
class SomeMapTest {
    private val map = SomeConcurrentMap<Int, Int>()       // fresh instance per invocation

    @Operation fun put(@Param(name = "key") k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)

    private fun options() = ModelCheckingOptions()
        .iterations(12).invocationsPerIteration(1500)
        .threads(2).actorsPerThread(2).actorsBefore(1).actorsAfter(1)

    @Test fun classic() = options().check(this::class.java)                      // mature checker, real memory
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)     // event structure, SC
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)   // event structure, relaxed JMM
}
```

Always provide exactly these three methods (`classic`, `sc`, `jmm`) with the *same* options.

Rules that keep the test honest:

1. **Respect the documented threading contract.** Single-producer / single-consumer / single-writer roles
   become `@Operation(nonParallelGroup = "producer")` etc. Calling an SPSC queue's `poll` from two threads
   is a wrong test, not a bug. Read the class Javadoc before writing anything, and quote the sentence
   that states the contract in `RESULT.md`.
2. **Only test what is promised.** Methods documented as approximate, weakly consistent, "best effort",
   "may return stale", statistics, `size()` of lock-free collections, iterators — leave them out, or test
   them only against what the documentation promises. If the documentation promises nothing about
   thread safety, the class is out of scope.
3. **Sequential specification.** By default Lincheck uses the test class itself, run sequentially,
   as the specification — keep that default; it cannot disagree with the library on corner cases
   such as rounded-up capacities. Write an explicit `.sequentialSpecification(X::class.java)` only when
   the default is impossible, and then double-check it on single-threaded scenarios.
4. **Determinism.** No wall-clock time, no real randomness, no GC/weak references, no thread pools the
   test does not control. For time-based structures inject a manual clock/ticker that the test advances
   through an `@Operation` or keeps constant.
5. **Results must be comparable.** Return `Int`, `Boolean`, `String`, `null` or lists of them — not
   library objects without `equals`.
6. **Blocking operations.** Operations that may block forever make scenarios hang; prefer the non-blocking
   variants (`offer`/`poll`/`tryAcquire`). `Condition.await`-based blocking of JDK queues is not usable (§5).
7. **Keep scenarios small.** 2 threads × 2 operations (+1 before, +1 after) is the default. Go to three
   threads or 3 operations per thread only for a specific suspicion; reduce `iterations` when a run nears the
   timeout. A scenario you specifically care about goes in as a custom scenario:
   ```kotlin
   .addCustomScenario {
       initial { actor(SomeMapTest::put, 1, 1) }
       parallel { thread { actor(SomeMapTest::remove, 1) }; thread { actor(SomeMapTest::get, 1) } }
   }
   ```
   (`.iterations(0)` runs only the custom scenarios.)

For assertion-style checks that are not linearizability — "a reader never sees a half-built object",
"no wakeup is lost" — use the litmus runner; the block creates the object, starts threads, joins them and
returns what you want to assert on:

```kotlin
@Test fun jmm() {
    val e = explore(Model.JMM) {
        val box = Holder()
        var seen: Int? = null
        val writer = kotlin.concurrent.thread { box.publish() }
        val reader = kotlin.concurrent.thread { seen = box.read() }
        writer.join(); reader.join()
        seen
    }
    println(e)                       // outcome histogram, exceptions, failure with execution graph
    check(e.exhausted) { "not exhausted" }
    check(e.failure == null && e.exceptions.isEmpty() && 0 !in e.distinctValues)
}
```

Capture every outer value the block needs in a local `val` before the lambda (do not read fields of the
JUnit test instance inside the block).

## 4. What the three checkers tell you

| `classic` | `sc` | `jmm` | Meaning |
|---|---|---|---|
| PASS | PASS | PASS | No finding. |
| PASS | PASS | FAIL | **Relaxed-memory candidate.** Analyze the graph (§5), classify (§6). |
| FAIL | FAIL | FAIL | Fails under plain interleavings: wrong test/spec, by-design non-linearizable operation, or an ordinary concurrency bug. Read the docs, decide which. |
| PASS | FAIL | any | **Tool gap** in the event-structure checker (an API it does not model), or `classic` simply did not hit the interleaving. Look at the failing scenario: if it fails in a *single-threaded* part, it is a tool gap for sure. |
| — | TIMEOUT / "hung" | — | Shrink the scenario; if it persists, record as a tool limitation. |

Run order: `hunt-run-class` runs `jmm` first and stops if it passes — every interleaving is also an execution
of the relaxed model, so a `jmm` pass needs no `sc` run (write "not run" in the table). If `jmm` does not pass
it runs `sc`, and `classic` if `sc` does not pass either.
Never trust a `jmm` failure before `sc` has passed for the same class.

## 5. Reading a failure, and known tool gaps

The report prints the scenario with the results of every operation, then the execution graph:

```
T1:7: Read^req Plain Box#2.value at Box.getValue(Box.kt:38)
T1:8: Read^rsp Plain Box#2.value read=0 at Box.getValue(Box.kt:38)
  rf: T0:5                      <- the write this read took its value from
```

- `Tn:k` is event `k` of thread `n`; `T-1:0 Init` holds the state before the test; `Alloc X#n` holds the
  default values of a fresh object, so `rf:` pointing at an `Alloc` means *the read saw a default value*.
- Access mode of every access: `Plain`, `Opaque`, `Release` (`lazySet`, `setRelease`, `putOrdered*`),
  `Acquire`, `Volatile`; `final` marks final fields.
- To understand a `jmm` failure, find the read whose `rf` is not what an interleaving would give:
  a stale value although a newer write finished earlier, a default value of a published object, etc.
  Then name the pattern:
  - **SB (store buffering)**: thread A writes `x` then reads `y`, thread B writes `y` then reads `x`,
    both miss the other's write. Possible whenever one of the writes is not volatile
    (plain or `lazySet`/release). Real on x86.
  - **Unsafe publication / message passing**: a reference is published through a plain write (or a racy
    array slot) and the reader sees default/stale contents of the referenced object. Needs store-store or
    load-load reordering: real on ARM/POWER or after JIT reordering, not observable on x86 hardware.
  - **Stale read / missing volatile**: a plain field read never establishes happens-before, so it may see
    an old value arbitrarily late.
  - **Load buffering, read-read incoherence** on plain fields: allowed by the JMM, needs compiler help.
  - **Relayed visibility (write-to-read causality)**: thread A writes `x` with a plain write; thread B *reads*
    `x` (plain), sees A's value and then publishes something with a volatile, CAS or release write; thread C
    sees B's publication and then reads `x` — and gets the old value. The checker allows this (the
    happens-before rules of JLS §17.4 do not order A's write before anything), but the formal model of Java's
    access modes (JAM21) forbids it and no hardware HotSpot runs on produces it. Recognise it by a *third*
    thread whose only link to the writer is another thread's read. Classify it `JMM-SPEC-ONLY`, never as a bug.

The event-structure checker does not model every JVM API. Known gaps (all reproduce under `sc` too):

- `VarHandle`/`Unsafe` **bitwise** read-modify-writes called through a `VarHandle` (`getAndBitwiseOr…`).
- **Reflection** writes (`Field.set`), method handles that write.
- **`java.util.Arrays`** methods other than `fill` that write into an existing array (`sort`, `setAll`…).
- **`Unsafe.fullFence/loadFence/storeFence`** are not modelled (`VarHandle.*Fence` are):
  a library relying on them looks weaker than it is → treat `jmm` failures there as tool gaps.
- **Off-heap and address-based memory** (`Unsafe.putLong(address, …)`, direct `ByteBuffer`s,
  `byte[]` accessed as wider types): not modelled; such structures are out of scope.
- **Blocking JDK queues** (`LinkedBlockingQueue.take/put`, `ArrayBlockingQueue.take/put`) hang.
  `ReentrantLock`, `Condition`, `synchronized`, `wait/notify`, `park/unpark`, `Semaphore`,
  `CountDownLatch`, `StampedLock` (also optimistic reads), `ConcurrentHashMap`, `CopyOnWriteArrayList`,
  `ConcurrentLinkedQueue`, `LongAdder`, all `Atomic*` (incl. `lazySet`, `updateAndGet`, field updaters),
  `VarHandle` access modes, `sun.misc.Unsafe` field/array accesses incl. `putOrdered*`,
  `System.arraycopy`, `clone()` are fine.
- Native methods, class loading, `System.identityHashCode` (constant under the checker), thread pools.

If you hit a new gap (sc fails in a way real memory cannot), reduce it to a 10-line reproducer in
`tests/ToolGap<Name>Test.kt` and describe it in `RESULT.md` — tool gaps are part of the deliverable.
Do not try to patch Lincheck.

## 6. Verifying a candidate — mandatory before calling anything a bug

For every `jmm`-only failure (and every `classic` failure you believe is a real bug):

1. **Minimize**: turn the failing scenario into a custom scenario (`iterations(0)`), in its own test
   class `tests/Finding<Name>Test.kt` with the three methods. Expect: `classic` PASS, `sc` PASS, `jmm` FAIL
   (or all three FAIL for an SC bug). The `jmm` method of a finding test should *assert the failure*
   only in the final version; while investigating, let it fail.
2. **Explain** the execution from the graph: which library source lines perform the racing accesses,
   with which access modes, and why the model allows the outcome. Quote the lines from `sources/`.
   If you cannot explain it from the library's code, it is not a finding yet.
3. **Check the contract**: quote the Javadoc/README that makes the observed outcome a violation.
   If the documentation allows it (approximate, weakly consistent, "may spuriously fail"), classify as
   by-design.
4. **Check the model, not only the code**: does the library use a fence or access mode the checker does
   not model (§5)? Then it is a tool gap, not a bug.
5. **Reproduce on hardware when the pattern is SB** (or anything that only needs a store buffer):
   write `jcstress/<Name>.java` (package `hunt`, see `repos/jctools/jcstress/`) and run
   `hunt-jcstress repos/<slug> <Name>`; it runs on real x86-64 for about two minutes.
   Report the sample counts. Patterns that need non-TSO reordering will not reproduce on x86 —
   say so, and do not spend time trying.
6. **Check upstream** briefly (issue tracker, changelog, newer release) whether it is known or fixed.
7. **Optional cross-check with herd7** when you can distil the racing accesses to a few lines:
   `$H/bin/hunt-herd repos/<slug>/herd/<Name>.java.litmus` runs a Java access-mode litmus test under JAM21
   (examples: `repos/jctools/herd/*.java.litmus`, `repos/_model/herd/*.java.litmus`; `Sometimes` = allowed,
   `Never` = forbidden). It is instant and does not need a JVM slot. A `Never` for a pattern the checker
   reported means `JMM-SPEC-ONLY` or a checker issue — say so.

Classification vocabulary for `RESULT.md`:

- `BUG-SC` — violates the documented contract under plain interleavings.
- `BUG-JMM-SB` — relaxed-memory violation of the documented contract; store-buffering; state whether
  jcstress reproduced it.
- `BUG-JMM-WEAK` — relaxed-memory violation that needs store-store/load-load reordering or compiler
  reordering (unsafe publication, stale plain read, load buffering); legal under the JMM,
  not reproducible on x86 hardware.
- `JMM-SPEC-ONLY` — allowed by the letter of JLS §17.4 and by the checker, but relies on relayed visibility
  (see §5) or another shape that neither JAM21 nor real hardware exhibits. Listed for the record, not a bug.
- `BY-DESIGN` — real behaviour, but the documentation allows it.
- `WRONG-TEST` — the test was wrong (and you fixed or dropped it); keep a one-line note.
- `TOOL-GAP` — failure caused by the checker.
- `NO-FINDING`.

## 7. Deliverables

In `repos/<slug>/`:

- `tests/*.kt` — the tests; `jcstress/*.java` — hardware reproducers, if any.
- `out/logs/` — produced by the scripts; keep them.
- `RESULT.md` — exactly this structure:

```markdown
# <owner/repo> — <artifact coordinates tested>

## Scope
Which classes were chosen and why; which notable ones were left out and why
(not thread-safe by contract, off-heap, needs a running server, …).

## Results
| Test class | Structure under test (FQN) | Operations | classic | sc | jmm | Verdict |
|---|---|---|---|---|---|---|
| … | … | … | PASS/FAIL/TIMEOUT/not run | … | … | NO-FINDING / BUG-… / BY-DESIGN / TOOL-GAP / WRONG-TEST |

## Findings
### F1. <one-line title> — <classification>
- Test: `tests/Finding….kt`, log: `out/logs/….jmm.log`
- Scenario and observed results (copy the table from the Lincheck report).
- Explanation: the racing accesses with file:line in the library and their access modes; the weak
  behaviour pattern; why the model allows it.
- Contract: the quoted documentation that is violated (or that allows it).
- Hardware: jcstress result (counts) or why it cannot reproduce on x86.
- Upstream: known / fixed / not found.
- Confidence: high / medium / low, and what would raise it.

## Tool gaps and limitations met
…

## Notes
Anything a reviewer must know (wrong tests fixed, classes that could not be loaded, timeouts).
```

Your final message must be a short summary: the results table and one paragraph per finding.
Be exact about what ran and what did not; "TIMEOUT" and "not run" are acceptable results, invented
passes are not.
