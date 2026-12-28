"""Curated findings and the prose of the report. Text fields are Markdown."""

SELECTION_TEXT = """
“Repositories with concurrent data structures” has no canonical ranking, so the selection is a rule plus a
judgment, both stated here.

1. **Pool.** About 180 popular JVM repositories (Java, Kotlin, Scala, Clojure) were collected: the well-known
   concurrency libraries, and the most-starred frameworks, databases, brokers and clients.
   Star counts come from the GitHub API on 2026-11-18.
2. **Eligibility.** A repository qualifies when it ships hand-written thread-safe data structures or
   synchronization primitives — not just uses of `java.util.concurrent` — that live on the heap and can be
   exercised in isolation from a published artifact. This is the judgment part: it was made from knowledge of the
   code bases and from the idiom counts in the table below, and confirmed for every selected repository by
   reading its sources. The notes on repositories that were left out are assessments, not audits.
3. **Two groups, ranked by stars.**
   **Group A (17):** libraries and language runtimes whose subject is concurrency or whose concurrent
   collections are a product in themselves — all of them with at least 2,000 stars.
   **Group B (23):** the most-starred remaining projects that embed their own concurrent structures.

The split exists because a pure star ranking would fill the list with large frameworks and push out the
libraries the question is really about: JCTools, the reference lock-free queue library of the JVM, has fewer
stars than forty projects that merely contain a concurrent cache.
"""

METHOD_TEXT = """
## What ran

Every data structure is tested by a Lincheck test class that declares its operations and runs **the same
scenarios under three checkers**:

| Method | Checker | Memory model | Role |
|---|---|---|---|
| `jmm` | experimental event-structure checker | relaxed Java memory model (`MemoryModel.RelaxedJava`) | the subject of this study; runs first |
| `sc` | experimental event-structure checker | sequential consistency | runs when `jmm` fails: it must pass before a `jmm` failure says anything about relaxed memory |
| `classic` | Lincheck's model checker (`LincheckSettings { modelChecking() }`) | sequential consistency, real memory | the mature reference; runs when `sc` fails, to tell a real interleaving bug from a checker problem |

The relaxed model distinguishes the access modes of the JVM — plain, opaque, release (`lazySet`,
`putOrdered*`, `setRelease`), acquire, volatile — and final fields.
A random scenario is two threads with two operations each, one operation before and one after; a test class
ran 8–30 of them with up to 600–3,000 explored executions each. Most findings, though, came from **hand-written
scenarios** aimed at a suspicion formed while reading the code: a few operations, explored exhaustively in
seconds.
The specification is the structure itself, executed sequentially (Lincheck's default), so a test cannot disagree
with the library about corner cases such as a rounded-up capacity.

Each test binds operations to the thread roles the documentation prescribes — a single-consumer queue is polled
by one thread only — and leaves out what the documentation calls approximate or weakly consistent.

## From a failing run to a finding

A failing `jmm` run is a candidate. It becomes a finding only when all of this holds:

1. **The same test passes under `sc`.** Otherwise the failure is an ordinary interleaving bug — reported in its
   own class when the classic checker confirms it — a wrong test, or a gap of the checker
   (see [Lincheck notes](lincheck.html)).
2. **A minimized scenario** reproduces it: one custom scenario, a handful of operations.
3. **The execution is explained from the library's source**: which lines perform the racing accesses, in which
   access modes, and which reads observed what. The checker prints the execution graph with the write every
   read took its value from.
4. **The documentation is quoted**: the outcome has to contradict something the library promises.
   A real weak outcome that the documentation allows is listed as *by design*, not as a bug.
5. **A second model agrees.** The racing accesses are distilled to a litmus test of a few lines and run with
   [herd7](https://github.com/herd/herdtools7) under **JAM21**, the published formal model of Java's access
   modes (Liu, Bender, Palsberg, *Compiling Volatile Correctly in Java*, ECOOP 2022). Where the checker's model
   is weaker than JAM21 — it is, in two places described in the [Lincheck notes](lincheck.html#model) — the
   failure is listed as *allowed by the model only* and not counted.
6. **Hardware.** Store-buffering patterns are re-run with [jcstress](https://github.com/openjdk/jcstress) on the
   x86-64 machine of this study. Patterns that need a thread's stores or loads to take effect out of order cannot
   show up on x86; for those, the instruction sequences HotSpot's C2 emits on AArch64 are written as a litmus
   test and run under **Arm's own architecture model** (`aarch64.cat`), which says whether a conforming ARMv8
   core may produce the outcome. The mapping from Java access modes to instructions was read from HotSpot's
   sources and is listed below.
7. **Upstream**: issue tracker, default branch and newer releases are checked for an existing report or fix.

## How Java accesses were written as AArch64 instructions

From `aarch64.ad`, `macroAssembler_aarch64.cpp` and `vm_version_aarch64.cpp` of openjdk/jdk17u:

| Java access | AArch64 instructions |
|---|---|
| plain read / write; `setOpaque`, `getOpaque` | `LDR` / `STR` |
| volatile read, `getAcquire` | `LDAR` |
| volatile write | `STLR` |
| `lazySet`, `putOrdered*`, `setRelease` | `DMB ISH` then `STR` |
| `compareAndSet` with LSE atomics (the default where the CPU has them) | `CASAL` |
| `compareAndSet` without LSE (ARMv8.0 cores, `-XX:-UseLSE`) | `LDAXR … STLXR` loop, no trailing barrier |

The last two rows matter: an LSE atomic orders its store before every later access of the thread, an
exclusive pair does not, so several findings are possible only on cores without LSE atomics.

## Who did what

The work was done by AI agents. A lead agent built the harness, calibrated it on JCTools, wrote the guide, and
went through every candidate: it checked the log of every run, re-read the cited source lines for most findings,
re-ran the litmus tests that decide a classification, ran hardware checks and missing checker runs where they
mattered, checked upstream facts through the GitHub API, and reclassified what did not hold up.
Each finding page says, under “Lead verification”, what the lead confirmed itself and what it accepted from the
investigating agent's notes; tests were re-run by the lead only where a page says so.
One agent per repository chose the structures, wrote and ran the tests and did the first triage, following the
guide below. Twelve repositories got a full investigation; because the machine had two cores, the other
twenty-eight got a **scouting pass** limited to about ten script calls and three or four structures.
The per-repository notes are published as the agents wrote them, with the lead's verdicts above them.
"""

LIMITS_TEXT = """
- **Bounded search, not proof.** A test class that passes has passed a handful of small scenarios, and for most
  passing runs it is not known whether the scenarios were explored exhaustively. Nothing here certifies a
  structure as correct, and structures that were not selected inside a repository were not looked at.
- **Uneven depth.** Twelve repositories got a full investigation, twenty-eight a scouting pass of about ten
  script calls. A repository without findings was tested less than its place in the list suggests.
- **The model is the Java memory model, not a machine.** It allows outcomes that no current JVM on current
  hardware produces. The classification keeps these apart: *store buffering* findings were reproduced on x86;
  *weak ordering* findings were checked against a second model of Java's access modes and against the Arm
  architecture model, and were **not run on ARM hardware**; what only the checker's model allows is listed
  separately and not counted.
- **One machine.** Hardware reproduction ran on a 2-core x86-64 virtual machine with OpenJDK 17. No ARM, POWER
  or RISC-V hardware was available.
- **An experimental checker.** The relaxed-memory strategy is new; its modelling gaps and internal errors are
  listed in the [Lincheck notes](lincheck.html), and more may exist. Every finding therefore rests on an
  explanation from the library's source, not on the checker's verdict alone — and sequential consistency was
  checked by the experimental strategy against the causal order of operations, which is weaker than the classic
  checker's real-time order.
- **Protocols written out.** Some structures cannot be created without a running system (a thread pool, a
  consumer with a broker, a routing tree). Their tests run the real data structure and write out the few calls
  the surrounding class makes on it; the finding pages say so where this is the case.
- **Contracts are read, not negotiated.** A finding says that an outcome contradicts a sentence of the
  documentation or an invariant the code states. Whether the maintainers call it a bug is theirs to decide; no
  issue was filed and nobody upstream was contacted.
- **Released artifacts.** The latest release on Maven Central on 2026-11-18 was tested, or the newest one the
  installed JDKs can load (exceptions are stated on the repository pages), on OpenJDK 17 or 21. Unreleased fixes
  are noted where they were found.
- **Selection.** Which repositories “have concurrent data structures” is partly a judgment, see
  [Selection](selection.html).
"""

LINCHECK_TEXT = """
The relaxed-memory mode is the experimental event-structure strategy of Lincheck. The study switched it on with
two options of `ModelCheckingOptions` that were then `internal`. Today the memory model is part of the public
`LincheckSettings` API, and choosing a memory model other than sequential consistency selects the event-structure
strategy by itself:

```kotlin
val settings = LincheckSettings {
    modelChecking {
        memoryModel = LincheckSettings.MemoryModel.RelaxedJava
        printExecutionGraph = true   // add the execution graph to the failure report
    }
    scenarioGeneration {
        randomScenarios = 0
        addCustomScenario {
            parallel {
                thread { actor(MyQueueTest::offer, 1) }
                thread { actor(MyQueueTest::poll) }
            }
        }
    }
}
Lincheck.runConcurrentTest(settings, MyQueueTest::class)
```

The kit's tests use exactly this through two small helpers (`harness/src/JmmHunt.kt`): `model(Model.SC)` and
`model(Model.JMM)` set the memory model and turn on the execution graph, and `checkOrFail` prints the report.

What worked well on real libraries:

- **Speed on small scenarios.** A hand-written scenario of a lock-free structure is explored exhaustively in
  seconds. Lock-based code and retry loops are a different matter, see below.
- **The execution graph.** For every read it names the write the value came from (`rf`), the access mode and the
  source line. Every finding in this report was understood from that graph alone.
- **Real findings.** The first relaxed-memory failure the checker reported, on JCTools, was reproduced on x86
  hardware the same day, and so were those in RxJava, Netty, cats-effect and Caffeine later.
- **Agreement with the hardware model.** Where the checker and the Arm architecture model could be compared on
  the same instruction sequence, the split between “possible with an LL/SC compare-and-set” and “impossible
  with LSE atomics” that the model predicts for the Disruptor finding was observed by an independent upstream
  report on Arm hardware.

What got in the way is listed below, in three groups: gaps that were turned into probes (G1–G9, four of them
patched for this study), issues the per-repository tests ran into, and places where the checker's model differs
from the published model of Java's access modes or from hardware (M1–M7).
The common root of the first two groups is that the strategy substitutes read results from its own record of
writes and replays executions by object identity, so an API it does not model, or an object it has not seen
being allocated, does not merely lose precision — it produces wrong values or internal errors, also under
sequential consistency, also in a single thread.
The third group decided most of the triage effort: more failing runs were rejected because the model is weaker
than JAM21 or than any hardware than were accepted as findings.
"""

PROBES_TEXT = """
The issues were found and re-checked with 65 small probes (`ApiCoverageTest.kt` and `FenceProbeTest.kt`): each one
reads a location, lets a helper thread write it through one JVM API, joins the thread and reads again, so that
exactly one outcome is correct under any memory model.
On the unpatched build 48 of the 65 probes pass; on the patched build 59 do.
The six that still fail are the open issues G5–G8.
"""

REPRODUCE_TEXT = """
The kit contains the harness, scripts, tests, result notes, jcstress and litmus tests, and selection data.

1. **Build the public Lincheck revision and harness** with `./setup.sh`.
2. **Record the tested revision** from `lincheck-libs/LINCHECK_COMMIT`. Archived experiments used varying builds.
3. **Fetch a library and run a test**:

```bash
bin/hunt-fetch   repos/jctools org.jctools:jctools-core:4.0.7
bin/hunt-compile repos/jctools
bin/hunt-run     repos/jctools FindingMpscOfferFullTest sc      # PASS
bin/hunt-run     repos/jctools FindingMpscOfferFullTest jmm     # FAIL, report in out/logs/
bin/hunt-jcstress repos/jctools JCToolsMpscOfferFull            # the same outcome on real hardware
bin/hunt-herd    repos/jctools/herd/*.litmus                    # Arm architecture model
```

A `jmm` method of a finding test is expected to **fail**: the failure report is the evidence.
"""

SUMMARY_TEXT = """
<h3>Highlights</h3>

**Reproduced on x86.**
[RxJava](findings/{rxjava-unicast-subject}.html)'s `UnicastSubject` can keep a disposed observer for good.
[cats-effect](findings/{cats-effect-lost-wakeup}.html)'s work-stealing pool can put a worker to sleep while a
freshly scheduled fiber waits (13% of jcstress samples on the pool's own protocol).
[Caffeine](findings/{caffeine-put-get}.html)'s `put`/`getIfPresent` are not linearizable across two entries
when monitors are biased, the default locking mode of JDK 11–14.
[JCTools](findings/{jctools-mpsc-offer}.html) and [Netty](findings/{netty-mpscint-offer}.html) queues report
“full” where their Javadoc says they cannot.

**Needs weaker ordering than x86 has.**
The JDK's own [`ConcurrentSkipListMap`](findings/{jdk-skiplist-stale-get}.html) lets two threads each replace
a value and then miss the other's replacement — by the models, on ARM cores without LSE atomics and on POWER.
[Cassandra](findings/{cassandra-accumulator-add}.html)'s `Accumulator` treats a failed
compare-and-set as a volatile write; [Quasar](findings/{quasar-array-queue-wedge}.html) lost an ordered store
in its port to `VarHandle`; the [Disruptor](findings/{disruptor-add-gating}.html) lost a fence in 4.0.0 —
which an upstream report, opened while this study ran, shows on Arm hardware.

**Wrong under any memory model.**
[ZIO](findings/{zio-ringbuffer-offerall}.html)'s bounded `Queue.offerAll` can corrupt the queue so that every
later `offer` spins forever.
[HikariCP](findings/{hikaricp-double-close}.html): closing a connection handle twice wipes the statement
tracking of the connection's next borrower.
[Clojure](findings/{clojure-range-truncated}.html): a non-integer `range` walked by two threads can end after
32 elements.
[Neo4j](findings/{neo4j-readonly-checker}.html): a database made read-only can keep being reported writable.
[Redisson](findings/{redisson-semaphore-lost-wakeup}.html): `RSemaphore.acquireAsync()` can wait although a
permit is available.
[resilience4j](findings/{resilience4j-window-of-one}.html): a count-based lock-free window of size one throws
on the second call, in one thread.
"""

META = dict(
    title="Hunting relaxed-memory bugs in 40 JVM repositories with Lincheck",
    date="2026-11-18",
    commit="017abd2f",
    footer="Generated on 2026-11-18 from the results of the study. Lincheck 3.8-SNAPSHOT at JetBrains/lincheck "
           "commit 017abd2f plus a 46-line patch (see Lincheck notes). Machine: x86-64, 2 CPUs, OpenJDK 17.0.21 "
           "(OpenJDK 21 where a library requires it).",
    lede="Lincheck's experimental model checker can explore executions under the relaxed Java memory model. "
         "This report tests the concurrent data structures of 40 popular JVM repositories with it, and keeps only "
         "the failures that survive verification: explained from the library's source, checked against its "
         "documentation, and confirmed on hardware or by two formal models.",
    summary=SUMMARY_TEXT,
    findings_note="each one explained from the library's source",
    fail_breakdown="Test classes written to demonstrate a finding fail on purpose; see [Method](method.html) for "
                   "what turns a failing run into a finding.",
    findings_lede="Every finding below was explained from the library's source and checked against its documentation. "
                  "Relaxed-memory findings also passed the same test under sequential consistency and were confirmed "
                  "on hardware or by two formal models; the others fail under the classic checker on real memory.",
    by_design=[],
    selection_text=SELECTION_TEXT,
    lincheck_text=LINCHECK_TEXT,
    probes_text=PROBES_TEXT,
    method_text=METHOD_TEXT,
    limits_text=LIMITS_TEXT,
    reproduce_text=REPRODUCE_TEXT,
)


# Finding groups, in page order: (class, heading, introduction).
# Categories of the confirmed findings, in the order of the report (the SPEC-ONLY reports follow them): (key in data/findings.json `category`,
# class badge, title, introduction, text shown when the category is empty).
CATEGORIES = [
    ("relaxed-x86", "BUG-JMM-SB", "Relaxed-memory bugs reproduced on x86 hardware",
     "The test passes under sequential consistency and fails under the relaxed model, and a jcstress run on the "
     "x86-64 machine of this study shows the same outcome on real hardware. The mechanism is store buffering: "
     "each of two threads writes one location and then reads the other's, and both read the old value.",
     None),
    ("relaxed-arm", "BUG-JMM-WEAK", "Relaxed-memory bugs that need weaker ordering than x86 has: allowed on Arm",
     "The test passes under sequential consistency and fails under the relaxed model; x86 cannot produce the "
     "outcome. JAM21, the published model of Java's access modes, allows it, and so does the Arm architecture "
     "model (herd7) for the instructions HotSpot emits on AArch64: the outcome can happen on Arm hardware. "
     "For three of them only when the CAS or the monitor enter is an LL/SC pair (ARMv8.0 cores, or `-XX:-UseLSE`); "
     "the others also with the LSE atomics HotSpot uses by default — each card says which. None of them was run on "
     "Arm hardware in this study. The correctness review withdrew four entries of this group: two whose Arm litmus "
     "tests had left out barriers and accesses HotSpot really performs, and two for which JAM21 and the Arm model "
     "disagree (see Verdicts).",
     None),
    ("relaxed-jcstress", "BUG-JMM-WEAK",
     "Relaxed-memory bugs that need weaker ordering than x86 has: forbidden by the x86 and Arm models, "
     "confirmed by jcstress",
     "Executions the checker's model allows and the x86 and Arm models forbid, which a jcstress run nevertheless "
     "produced.",
     "None. No jcstress run of the study produced an outcome that the x86 and Arm models forbid. The only "
     "weak-ordering finding with a jcstress test, F10, could not be run: the test needs three cores and the machine "
     "had two (and on x86 the outcome is impossible anyway)."),
    ("interleaving", "BUG-SC", "Bugs under any memory model: concurrent interleavings",
     "No relaxed memory is needed: the classic checker, which runs the code on real memory, fails too (or the test "
     "fails with real threads). Two or more threads have to interleave. They were found on the way, because every "
     "test also ran under sequential consistency.",
     None),
    ("single-thread", "BUG-SINGLE-THREAD", "Bugs under any memory model: single-thread bugs",
     "A single thread is enough: the bug needs no concurrency to reproduce, and a plain JUnit run without any "
     "checker shows it. They were found while writing the concurrent tests.",
     None),
]

# Badges for the verification matrix: (css class, icon, label).
PASS = ("good", "✓", "pass")
FAIL = ("critical", "✕", "fail")
OBSERVED = ("critical", "●", "observed")
ALLOWED = ("serious", "▲", "allowed")
NOT_POSSIBLE = ("good", "✓", "not possible")
NOT_OBSERVED = ("", "–", "not observed")

FINDINGS = [
    dict(
        key="jctools-mpsc-offer",
        slug="jctools",
        title="`MpscArrayQueue.offer` reports “full” although a completed `poll` made room",
        one_line="A consumer's `poll()` sees the queue empty and a producer's later `offer()` sees it full — on a "
                 "queue of capacity 2. Store buffering between the two index updates; reproduced on x86.",
        cls="BUG-JMM-SB",
        structure="org.jctools.queues.MpscArrayQueue",
        version="org.jctools:jctools-core:4.0.7",
        confidence="high",
        checks=dict(classic="PASS", sc="PASS", jmm="FAIL"),
        hardware_reproduced=True,
        evidence_short="reproduced with jcstress on x86-64 (4.67% of 136.7 M samples)",
        upstream="Not found in the tracker. [#21](https://github.com/JCTools/JCTools/issues/21) (2014) reports the "
                 "same symptom from a different cause and ended with the strong guarantee being kept for `offer`.",
        summary="""
`MpscArrayQueue` is the bounded multi-producer / single-consumer queue of JCTools.
Under sequential consistency it is linearizable. On real hardware, and under the Java memory model,
a producer can be told that the queue is full after the consumer has already returned from the `poll`
that freed a slot — and, in the same execution, the consumer can be told the queue is empty after the
producer has already returned from an `offer`.
""",
        scenario=dict(
            init=["offer(0): true"],
            threads=[["poll(): 0", "poll(): **null**"], ["offer(1): true", "offer(2): **false**"]],
            post=[],
        ),
        why_impossible="""
The queue has capacity 2 and starts with one element.
`poll(): null` says the queue was empty at that point, so `offer(1)` had not taken effect yet;
therefore both offers come after both polls, and `offer(2)` finds one element in a queue of two.
It must return `true`. No order of the four operations explains `null` together with `false`.
""",
        explanation="""
The consumer publishes its progress with an *ordered* store — `putOrderedLong`, the `lazySet` of
`sun.misc.Unsafe` — and the producer reads it with a volatile load:

```java
// MpscArrayQueue.poll()                              (consumer)
spRefElement(buffer, offset, null);
soConsumerIndex(cIndex + 1);          // line 408: ordered store, no StoreLoad barrier
...
// next poll(): slot empty, so compare the indices
if (cIndex != lvProducerIndex()) {    // volatile load of the producer index
```

```java
// MpscArrayQueue.offer()                             (producer)
} while (!casProducerIndex(pIndex, pIndex + 1));      // CAS of the producer index
...
// next offer(): cached limit reached, so look at the consumer
final long cIndex = lvConsumerIndex();                // line 297: volatile load
producerLimit = cIndex + mask + 1;
if (pIndex >= producerLimit) {
    return false; // FULL :(                          // line 302
```

Each thread writes its own index and then reads the other's. An ordered store stays in the CPU's store
buffer while the thread goes on, so the consumer can read the old producer index *and* the producer can
read the old consumer index: the store-buffering (Dekker) pattern. A volatile store of the consumer index
would close it, at the price of a full barrier on every `poll`.
""",
        contract="""
`MessagePassingQueue.offer` documents the result as

> @return true if element was inserted into the queue, false iff full

and reserves the weaker behaviour for a separate method, `relaxedOffer`:
“this method may return false without the queue being full”.
The multi-consumer sibling even carries an extra check with the comment
“Extra check required to ensure [Queue.offer == false iff queue is full]”.
So `offer` returning `false` for a queue that is not full is outside the documented contract.
Whether the maintainers treat it as a bug or tighten the wording is their call: the design
(ordered stores for the indices) is deliberate, and the window is a few nanoseconds wide.
A caller that parks a producer on `offer() == false` and relies on the consumer to wake it
after the next `poll` is the kind of code that can be hurt.
""",
        verification="""
- `classic` (interleavings over real memory) and `sc` (event structures, sequential consistency) pass the
  scenario; `jmm` fails it. The execution graph shows the consumer's second `poll` reading producer index 1
  and the producer's second `offer` reading consumer index 0.
- jcstress on the machine of this study (x86-64, 2 cores, OpenJDK 17), all configurations of the `quick` mode:
""",
        hardware_table=[
            ("false, false", "805,162", "0.59%", "linearizable"),
            ("false, true", "41,200,520", "30.14%", "linearizable"),
            ("true, false", "88,313,111", "64.60%", "linearizable"),
            ("true, true", "6,383,228", "4.67%", "poll() saw empty and offer() saw full"),
        ],
        fix="""
Either publish the consumer index with a volatile store in `poll` (a full barrier per operation), or keep the
code and document `offer` like `relaxedOffer`: it may fail while a concurrent or just-finished `poll` is
still becoming visible.
""",
        matrix=[
            ("Lincheck `classic` (interleavings, real memory)", PASS, "No interleaving produces the outcome."),
            ("Lincheck `sc` (event structures, sequential consistency)", PASS, "Same, with the experimental checker."),
            ("Lincheck `jmm` (relaxed Java memory model)", FAIL, "The outcome is an execution of the relaxed model."),
            ("JAM21 with herd7 (`MpscOfferFull.java.litmus`)", ALLOWED,
             "An independent implementation of the access-mode model agrees: release write then volatile read "
             "in one thread, volatile write then volatile read in the other."),
            ("jcstress on x86-64", OBSERVED, "6,383,228 of 136,702,021 samples (4.67%)."),
        ],
        tests=["FindingMpscOfferFullTest.kt"],
        jcstress=["JCToolsMpscOfferFull.java"],
        litmus=["MpscOfferFull.java.litmus"],
        logs=["FindingMpscOfferFullTest.jmm.log"],
    ),
    dict(
        key="jctools-mpmc-peek",
        slug="jctools",
        title="`MpmcArrayQueue.peek` returns `null` for a queue that is never empty",
        one_line="A concurrent `poll` clears its slot with a plain store after the index CAS; `peek` can see the "
                 "cleared slot and still validate against the old index.",
        cls="BUG-JMM-WEAK",
        structure="org.jctools.queues.MpmcArrayQueue",
        version="org.jctools:jctools-core:4.0.7",
        confidence="high",
        checks=dict(classic="PASS", sc="PASS", jmm="FAIL"),
        hardware_reproduced=False,
        evidence_short="impossible on x86 (0 of 205 M jcstress samples); allowed by the Arm architecture model "
                       "when the CAS is an LL/SC pair, impossible with LSE `CASAL`",
        upstream="Not found. [#295](https://github.com/JCTools/JCTools/pull/295) (2020) added the index re-check "
                 "of `peek` for a different scenario.",
        summary="""
`MpmcArrayQueue.peek()` promises `null` only for an empty queue.
With two elements in the queue, one thread polling once and another peeking, the relaxed-memory checker
finds an execution in which `peek()` returns `null`.
""",
        scenario=dict(
            init=["offer(1): true", "offer(2): true"],
            threads=[["poll(): 1"], ["peek(): **null**"]],
            post=[],
        ),
        why_impossible="""
Two elements are present before the threads start and only one is removed: at every moment the queue
holds at least one element, so `peek()` has to return `1` or `2`.
""",
        explanation="""
`poll` claims a slot by CAS-ing the consumer index and only afterwards clears the slot — with a *plain* store:

```java
// MpmcArrayQueue.poll()
while (seq > expectedSeq ||
    !casConsumerIndex(cIndex, cIndex + 1));           // line 264
final long offset = calcCircularRefElementOffset(cIndex, mask);
final E e = lpRefElement(buffer, offset);
spRefElement(buffer, offset, null);                   // line 268: plain store
```

`peek` loads the element and then validates that no consumer has claimed the slot in the meantime:

```java
// MpmcArrayQueue.peek()
e = lvRefElement(buffer, offset);                     // line 306: volatile load
if (lvConsumerIndex() == cIndex)                      // line 307
    return e;
```

The validation assumes that whoever sees the cleared slot also sees the index CAS that preceded it.
A plain store creates no happens-before edge to its readers, so the Java memory model does not give that:
the reader may observe `null` in the slot and the *old* consumer index afterwards, and returns `null`.

The `AtomicReferenceArray`-based twin of the queue, `MpmcAtomicArrayQueue`, clears the slot with `lazySet`
(a release write; the source says “no weaker form available”). A volatile read that sees a release write
also sees everything the writer did before it, including the CAS — and that class passes the same test
under the relaxed model. The difference between the two classes is exactly the plain store.
""",
        contract="""
`MessagePassingQueue.peek`:

> @return a message from the queue if one is available, `null` iff empty

and the implementation comments in the same file insist on the strict reading:
“strict empty check, this ensures [Queue.poll() == null iff isEmpty()]”.
(`relaxedPeek`, which has the same code shape, is allowed to return `null` spuriously.)
""",
        verification="""
In the execution graph `peek` reads the slot from the plain store of `poll` (`rf: T0:117`) and then reads
consumer index 0 from the initial state.

The outcome needs the two stores of the polling thread — the index CAS and the later plain store — to become
visible to the peeking thread out of order. x86 never does that. On AArch64 it depends on how the CAS is
compiled: HotSpot emits no barrier after a CAS; with an `LDAXR`/`STLXR` pair the Arm architecture model allows
the later plain store to be observed first, with the single-instruction `CASAL` of ARMv8.1 LSE it does not.
So the window exists on ARMv8.0 cores (Cortex-A53/A57/A72 class) and with `-XX:-UseLSE`, and is closed on
current server cores. Whether a particular core really lets the store overtake is beyond what a model can say.
""",
        hardware_table=[],
        fix="""
Treat a `null` element as “claimed by a consumer, retry” in `peek` (the slot's sequence said it was full, so a
`null` can only come from a concurrent `poll`), or clear the slot with an ordered store as the atomic twin does.
""",
        matrix=[
            ("Lincheck `classic`", PASS, "No interleaving produces the outcome."),
            ("Lincheck `sc`", PASS, "Same, with the experimental checker."),
            ("Lincheck `jmm`", FAIL, "The outcome is an execution of the relaxed model."),
            ("Lincheck `jmm` on the twin `MpmcAtomicArrayQueue`", PASS,
             "30 random scenarios pass when the slot is cleared with `lazySet` instead of a plain store."),
            ("JAM21 with herd7 (`MpmcPeek.java.litmus`)", ALLOWED,
             "Volatile write then plain write in one thread; volatile reads of both, in the opposite order, in the other."),
            ("JAM21, slot cleared with a release write (`MpmcPeekAtomicTwin.java.litmus`)", NOT_POSSIBLE,
             "The model separates the two classes exactly as the checker does."),
            ("jcstress on x86-64", NOT_OBSERVED, "0 of 205,244,948 samples — x86 keeps a thread's stores in order."),
            ("Arm architecture model, CAS as `LDAXR`/`STLXR` (`MpmcPeek-llsc.litmus`)", ALLOWED,
             "ARMv8.0 cores without LSE atomics, or HotSpot with `-XX:-UseLSE`: the plain store may be seen before "
             "the exclusive store."),
            ("Arm architecture model, CAS as `CASAL` (`MpmcPeek-casal.litmus`)", NOT_POSSIBLE,
             "With LSE atomics (HotSpot's default where the CPU has them) the atomic's store is ordered before "
             "every later access of the thread."),
        ],
        tests=["FindingMpmcPeekNullTest.kt"],
        jcstress=["JCToolsMpmcPeekNull.java"],
        litmus=["MpmcPeek.java.litmus", "MpmcPeekAtomicTwin.java.litmus", "MpmcPeek-llsc.litmus", "MpmcPeek-casal.litmus"],
        logs=["FindingMpmcPeekNullTest.jmm.log"],
    ),
]

from pathlib import Path as _Path
import importlib.util as _ilu


def _load(name):
    spec = _ilu.spec_from_file_location(name, _Path(__file__).with_name(name + ".py"))
    module = _ilu.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


_more = _load("findings_more")
FINDINGS += _more.build(PASS, FAIL, OBSERVED, ALLOWED, NOT_POSSIBLE, NOT_OBSERVED)
QUEUE_FAMILY = _more.QUEUE_FAMILY
BY_DESIGN = _more.BY_DESIGN
SPEC_ONLY = _more.SPEC_ONLY
UNVERIFIED = _more.UNVERIFIED

# Second run and correctness review: title, lede, review and reproduce texts.
_load("run2_texts").apply(META, first_run_only=(_Path(__file__).resolve().parents[2] / "FIRST_RUN_ONLY").exists())

SPEC_ONLY_TITLE = "Allowed by the model of Java's access modes, produced by no hardware: SPEC-ONLY"
SPEC_ONLY_INTRO = (
    "Outcomes that need weaker ordering than x86 has, that the checker's model and JAM21 allow, but that the x86 and "
    "Arm models forbid for the instructions HotSpot emits, and that jcstress did not reproduce. They are not counted "
    "as bugs, and they are not checker errors either: the language-level model allows them, and it is today's "
    "compilers and CPUs that do not produce them. They are listed because each one looked like a bug in the "
    "checker's report.")
