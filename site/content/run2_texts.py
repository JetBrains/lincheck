"""Texts of the report that depend on the state of the work: the correctness review, the status, reproduction.

`apply(meta, first_run_only)` puts them into META; with `first_run_only` (the flag file FIRST_RUN_ONLY of the kit)
the report covers the first run of 40 repositories only, without it both runs (90 repositories).
"""

REVIEW_TEXT = """
The question for every reported issue was: *is this a genuine concurrency or memory-model bug of the library, or
a false report caused by Lincheck itself* — a false positive, an implausible trace, wrong behaviour of its model?

**Confirmed findings.** A finding is only called a bug on evidence that does not depend on the part of Lincheck
that could be wrong:

- *Store buffering* findings were reproduced with jcstress on x86-64 hardware, on the real classes.
  The checker's memory model plays no role in that result.
- *Weak-ordering* findings cannot occur on x86. For each, the racing accesses were distilled into litmus tests and
  run with herd7 under two models that share no code with Lincheck: JAM21, the published formal model of Java's
  access modes, and the Arm architecture model with the instructions HotSpot emits for each access.
  Both have to allow the outcome.
- *Plain-interleaving* findings fail under the classic model checker (which runs the code on real memory and has
  years of use behind it), or in a single thread, or with real threads. No memory-model reasoning is involved.

The demonstrating runs of all findings were repeated on 2026-11-25 with Lincheck
[`64b0c39d`](https://github.com/JetBrains/lincheck/commit/64b0c39de2c1c72b0ccf19fb3d4bb8567aeac391), which contains
the fixes of 18 of the defects below: all 95 runs of the 83 findings of the study ended as recorded, with the same
kind of failure as in the study (`review/rerun-64b0c39d.md` in the kit). None of the confirmed findings was an
artefact of a fixed defect. The review of that re-run added F89, which the study had classified as `BY-DESIGN`.

**Rejected reports.** What did not survive is listed below with the reason. The reports for which Lincheck is at
fault fall into two kinds:

- *tool*: the checker does not model an API (fences, `putOrdered*`, function-update methods of atomics, …) or
  fails inside itself, and the failure is an artefact. These reproduce under sequential consistency too, or
  disappear with the corresponding fix.
- *model*: the relaxed model accepts an execution that JAM21 forbids **and** that the hardware models (x86-TSO,
  Arm) forbid for the instructions HotSpot emits. The checker treats plain accesses by the letter of JLS §17.4 —
  happens-before consistency and nothing else — and orders volatile accesses only among themselves; JAM21 is
  stronger on both counts. Whether to follow it there is a decision for the model's authors; neither defect
  (L10, L11) is fixed yet — see `LINCHECK-OPEN-DEFECTS.md` in the kit.

JAM21 alone does not decide a verdict. The review turned up a family of executions that JAM21 forbids and
real x86 produces — store buffering where each thread reads back its own release store with a volatile read
(`repos/_model/herd/SbRfiReleaseVolatile.*`: JAM21 *Never*, x86-TSO and the Arm model *Sometimes*; measured at
11.87% with jcstress in the first run) — because it treats two volatile reads in a row as a fence, which no
HotSpot back end emits. There the checker agrees with the hardware and JAM21 is the outlier.

`SPEC-ONLY` is deliberately a separate verdict: there JAM21 *agrees* with the checker, and it is today's compilers
and CPUs that happen not to produce the execution. Those reports are not counted as bugs and not as checker errors.
"""

# The exception of the second run (GUIDE-ADDENDUM.md §B1): JAM21 forbids, the hardware model allows.
MODELS_DISAGREE_TEXT = """\
  Both have to allow the outcome, with one exception, in the second run: where JAM21 forbids an outcome only by
  the rule for two volatile accesses in a row described below, and the Arm model allows it for HotSpot's
  instructions, the hardware model decides. Those findings are marked *models disagree* (rsocket's
  `UnboundedProcessor` and failsafe's time-based circuit-breaker counts).
"""

VERDICT_BASIS = {
    "BUG-JMM-SB": "the outcome was reproduced with jcstress on x86-64 hardware, independently of the checker's memory model",
    "BUG-JMM-WEAK": "the outcome is allowed by JAM21 and by the Arm architecture model (herd7), two implementations "
                    "that share no code with Lincheck",
    "BUG-SC": "a plain interleaving error, shown without any memory-model reasoning",
    "BUG-SINGLE-THREAD": "a sequential error: one thread is enough, no concurrency and no memory-model reasoning is involved",
}

REVIEW_SUMMARY = """
Every finding and every rejected candidate was reviewed for one question: genuine bug of the library,
or false report caused by Lincheck? The verdicts, the false positives with the defect behind each, and the fixes
are on the [Verdicts](verdicts.html) page.
"""

STATUS_NOTE = ("The second run (100 more repositories) was intentionally skipped in this pass: this report covers the "
               "first run of 40 repositories and its correctness review. No further repositories were tested. "
               "Updated on 2026-11-26: the status of the Lincheck defects and the re-run of the reproducers on "
               "Lincheck 64b0c39d, severities, and a finer classification of the findings.")

REPRODUCE_TEXT = """
Everything needed to re-run the study is on the `lincheck-bug-hunt` branch — the branch root *is* the reproduction
kit: the scripts, the harness, the tests of all repositories with the agents' notes, the jcstress and litmus tests,
the repository lists with versions and commits, and the machine-readable lists of findings and verdicts (`data/`).

```bash
./setup.sh                                  # tools, Lincheck (JetBrains/lincheck at the pinned commit), harness
./setup.sh --lincheck-ref develop           # ... or any commit hash, tag or branch of JetBrains/lincheck
./setup.sh --lincheck-src ~/src/lincheck    # ... or a local checkout
python3 scripts/run_findings.py F01         # fetch the library, compile, run the reproducer of F01
python3 scripts/run_findings.py --repo jctools      # all findings of one repository
python3 scripts/run_findings.py             # all of them (about an hour on 8 cores)
```

`setup.sh` downloads coursier and the Kotlin 2.2.0 compiler, fetches Lincheck from
[JetBrains/lincheck](https://github.com/JetBrains/lincheck) — by default the commit the kit was last verified with,
[`64b0c39d`](https://github.com/JetBrains/lincheck/commit/64b0c39de2c1c72b0ccf19fb3d4bb8567aeac391) — builds it,
records the commit in `lincheck-libs/LINCHECK_COMMIT` and compiles the harness against it. It needs Linux x86-64,
JDK 17 (JDK 21 for a few repositories), `git`, `curl`, `unzip` and `python3`; the litmus tests need `herd7` 7.58.
The study itself ran on Lincheck `017abd2f` with a patch of four fixes that are now part of Lincheck; the harness and
the tests have since moved from `ModelCheckingOptions` to the `LincheckSettings` API, so revisions of Lincheck
older than the pinned one may not compile with them.

By hand, for one repository:

```bash
bin/hunt-fetch    repos/jctools $(cat repos/jctools/coordinates.txt)   # jars -> lib/, sources -> sources/
bin/hunt-compile  repos/jctools                                        # tests/*.kt -> out/classes
bin/hunt-run      repos/jctools FindingMpscOfferFullTest sc            # PASS under sequential consistency
bin/hunt-run      repos/jctools FindingMpscOfferFullTest jmm           # FAIL under the relaxed model
bin/hunt-jcstress repos/jctools JCToolsMpscOfferFull                   # the same outcome on real x86 hardware
bin/hunt-herd     repos/jctools/herd/*.litmus                          # JAM21 (*.java.litmus) and the Arm model
```

A reproducer is expected to **fail**: the failure report with the execution graph is the evidence.
`data/findings.json` records for every finding which test method fails under which checker, and
`scripts/run_findings.py` compares a run against it.
"""


SELECTION2_TEXT = """
The second run took 50 more repositories, with the same eligibility rule as the first: hand-written thread-safe
structures that live on the heap and can be exercised from a published artifact. They come from the candidates
the first run had left out — the repositories below the cut of group B, and those below the 2,000-star line that
ship their own concurrent structures — plus three that were not in the pool: apache/groovy, bucket4j/bucket4j
and the `utils` module of aws/aws-sdk-java-v2. They are grouped by kind (groups C–K below), not ranked.
Star counts come from the GitHub API on 2026-12-08; every artifact is the newest release on Maven Central on
that day. The starting points in the last column were given to the testing agent as hints, not as facts:
every class name was confirmed against the fetched sources.
"""

METHOD2_TEXT = """
## The second run

The second run used the same kit, harness and checkers on Lincheck
[`64b0c39d`](https://github.com/JetBrains/lincheck/commit/64b0c39de2c1c72b0ccf19fb3d4bb8567aeac391), with the
`LincheckSettings` API, on an x86-64 machine with 8 CPUs (OpenJDK 17.0.21, OpenJDK 21.0.13 where a library needs
it). What changed is the review, in three stages:

1. **Testing agent.** One agent per repository, with a budget of 18 runs and at most 4 structures, tested the
   structures and took every candidate through the verification steps of the first run: a minimized test with one
   scenario under all three checkers, an explanation from the library's source lines and access modes, the quoted
   contract, herd7 litmus tests (JAM21 and the Arm model) for weak-ordering candidates and one jcstress run for
   store buffering, and the upstream status. For every bug candidate it also wrote a plain-language explanation
   and the steps of the failing execution as data, from which the findings report draws the state diagrams.
2. **Verifier.** For every repository with a bug candidate, a second agent that had not seen the work re-derived
   each candidate from the source, looked for the documentation it violates and for the checker artefacts of the
   first run, re-ran the demonstrating tests and corrected the explanation and the diagram
   (`repos/<slug>/VERIFY.md`, `verdicts.json`).
3. **Lead.** The lead re-read the racing code of every candidate the verifier confirmed and decided the verdict
   (`review/lead_run2.md`).

The verdicts and the evidence they require are those of the first run.
"""


SUMMARY2_TEXT = """
**Needs weaker ordering than x86 has.**
[rsocket](findings/{rsocket-f1}.html)'s `UnboundedProcessor` can complete its subscriber and discard a frame
emitted before `onComplete`: JAM21 forbids it only by a rule that no HotSpot back end has, and the Arm model allows
it for the code C2 emits.
[Micrometer](findings/{micrometer-f5}.html)'s composite counter can throw `NullPointerException` from `increment()`
while a registry is linked in, because the new map of children is published through a plain field.
[Groovy](findings/{groovy-f1}.html)'s `ConcurrentReaderHashMap` and
[high-scale-lib](findings/{high-scale-lib-f2}.html)'s `NonBlockingHashMap` can miss a key that is present, and
[H2](findings/{h2-f3}.html)'s LIRS cache throws from `peek` while an entry is evicted.

**Wrong under any memory model.**
Scala's own [`TrieMap`](findings/{scala-r1}.html), and its Java port [ctrie](findings/{ctrie-f2}.html): `clear()`
can take effect twice and erase a `put` that has already returned. The first run tested `TrieMap` with too few
executions to see it.
[Pekko](findings/{pekko-f1}.html)'s bounded node mailbox declares that it supports several consumers; under a
balancing pool it delivers some messages twice and loses others (1,518 of 2,000,000 in a real actor system).
[Logback](findings/{logback-f1}.html): an appender attached while another thread logs receives no events.
[HBase](findings/{hbase-f1}.html)'s `IdLock` tells a thread that has released an id that it still holds it, which
breaks the mutual exclusion of procedure rollback.
[JGroups](findings/{jgroups-f1}.html)'s `ConcurrentBlockingRingBuffer` can erase, on a full buffer, an element that
`offer` reported as added.
[Micrometer](findings/{micrometer-f4}.html): a registry added to a composite while another thread creates a meter
never gets that meter, a race fixed in 2017 and brought back in 2019.
[airlift](findings/{airlift-f2}.html)'s `DecayCounter` deadlocks when two counters merge into each other.

**Wrong in one thread.**
[Groovy](findings/{groovy-f2}.html)'s `ConcurrentReaderHashMap.putAll` copies nothing when the argument is smaller
than the resize threshold.
[failsafe](findings/{failsafe-f3}.html)'s bulkhead loses a permit for good after a `tryAcquirePermit` that timed out.

**Copies.** Several bugs live in copies of code that was tested before: two JDK `ConcurrentLinkedDeque` bugs in
[Undertow](findings/{undertow-f1}.html) and [Ignite](findings/{ignite-f1}.html), the first run's DataCarrier bugs in
the [SkyWalking Java agent](findings/{skywalking-java-f3}.html), its Resilience4j window bug in
[Lettuce](findings/{lettuce-f2}.html), and POOL-419, fixed in `GenericObjectPool` only, in
[commons-pool](findings/{commons-pool-f1}.html)'s keyed pool.

**Lincheck.** The second run met seven defects of Lincheck that the first had not (L31 to L37): a value-based hash
code of 1 that becomes 0, loops longer than 50 iterations and classes instrumented inside an execution reported as
hangs, timed parks that wait for an unpark, a validation function that runs without a join, calls that throw
`IllegalAccessError` for a return type the caller cannot name, and a crash on `IdentityHashMap`'s null-key
sentinel.
"""


SELECTION3_TEXT = """
The third run took the 100 most-starred GitHub repositories whose code is Java, Kotlin, Scala, Groovy or Clojure
(`selection/run3/select.py`, stars from the GitHub API on 2026-12-12), after leaving out the repositories that hold
no program code of their own: tutorials, lists, interview notes and similar (24, listed in `REPORT.md`). Unlike the
first two runs it did not ask whether a repository ships concurrent data structures: applications count too, and
their testing agent first listed the repository's own concurrent code, then tested the most valuable parts.
13 of the 100 had been tested in the first two runs and keep those results; the other 87 were tested anew.
Applications that publish no artifacts were compiled from their sources at the commit below.
"""

METHOD3_TEXT = """
## The third run

The third run used the same kit and checkers with an experimental Lincheck build,
on an x86-64 machine with 8 CPUs
(OpenJDK 17.0.21, OpenJDK 21.0.13 where a project needs it), following `GUIDE-RUN3.md`. The review has the three
stages of the second run, with two additions:

1. **Testing agent.** Before testing, the agent listed the repository's concurrent code in an inventory
   (`## Inventory` in `repos/<slug>/RESULT.md`, 1,960 entries in all) and chose what to test from it
   (331 structures). Applications without published artifacts were compiled from their sources
   (`java-src/`, `kotlin-src/`, `bin/hunt-javac`).
2. **Verifier.** It also ran the classic model checker on every candidate, relaxed-memory ones included, and
   recorded the result (`checkers.classic`): an interleaving or single-thread bug must fail under it, a
   relaxed-memory one must pass.
3. **Lead.** As in the second run (`review/lead_run3.md`, overrides in `review/lead_run3.json`).

Candidates with one cause and one fix were merged into one finding (`merged_keys` in `data/findings.json`).
Code copied or inherited from another project is attributed to it (Spring Framework, Spring Cloud Gateway,
Spring Security, X-Core).
"""


SUMMARY3_TEXT = """
**Needs weaker ordering than x86 has.** 14 findings, each allowed by the Arm model for the code a compiler emits.
[fastjson](findings/{fastjson-f2}.html) drops a loosely matched JSON key, and
[`JSONPath.eval`](findings/{fastjson-f3}.html) throws `NullPointerException`, while another thread initialises a
table published through a plain field.
[GraalVM](findings/{graal-f1}.html)'s lazily materialized `TruffleString` can show zero bytes to a second thread.
[Ghidra](findings/{ghidra-f3}.html)'s `AsyncReference` throws from `addChangeListener`,
[Mindustry](findings/{mindustry-f1}.html)'s pathfinder throws on the main thread, and the Earlybird skip list of
[twitter/the-algorithm](findings/{the-algorithm-f2}.html) throws `ArrayIndexOutOfBoundsException`.

**Wrong under any memory model.** 135 interleavings, 13 of them critical.
[Conductor](findings/{conductor-f1}.html)'s local lock lets `deleteLock` remove a lock another thread holds, so two
threads hold the lock of one workflow.
[EventBus](findings/{eventbus-f1}.html) can start a second background runner and deliver `BACKGROUND` events
concurrently and out of order.
[Flink](findings/{flink-f1}.html)'s `TaskMailbox` throws from an urgent `put` while the mailbox thread grows its
batch.
[Halo](findings/{halo-f6}.html) and [Keycloak](findings/{keycloak-f1}.html) both drop a new session from a user's
sessions when the login races with the logout of another session of the same user.
[ExoPlayer](findings/{exoplayer-f2}.html) loses a `cancel()` and downloads the whole resource;
[Glide](findings/{glide-f1}.html)'s disk cache throws from `put` and the next `get` when `clear()` runs during the `put`;
[xxl-job](findings/{xxl-job-f1}.html)'s time ring never triggers a job pushed while the ring thread takes out the
same second.
Two first concurrent lookups break fastjson's [serializer lookup](findings/{fastjson-f1}.html) for good.

**Wrong in one thread.**
[OkHttp](findings/{okhttp-f1}.html)'s `Dispatcher` runs the idle callback while a call is running (since 5.2.0);
[libGDX](findings/{libgdx-f1}.html)'s `Timer.Task.cancel()`, called by a task of the same frame, does not stop the
task; two static caches of [OpenAPI Generator](findings/{openapi-generator-s1}.html) leave part of the input out
of the key, so one generator gets a name computed under another generator's settings.

**Copies.** Five findings live in code copied or inherited from another project: Spring Framework's
`ConcurrentLruCache` in [Druid](findings/{alibaba-druid-f2}.html), Spring Cloud Gateway's in-memory route
repository in [JeecgBoot](findings/{jeecgboot-f3}.html), Spring Security's concurrent session control in
[vhr](findings/{vhr-f1}.html), and X-Core's `ReferenceList` in [Telegram](findings/{telegram-f2}.html).

**Lincheck.** The third run met 31 defects of Lincheck that had not been catalogued (L38 to L68), among them an
identity hash code that is 0 in analysed code, classes left uninstrumented because of one method with unreachable
code or one that grows above 64 KB, most of `kotlin.*` left uninstrumented, and interrupts that do not wake a
parked thread.
"""


def apply(meta, first_run_only):
    meta.update(
        first_run_only=first_run_only,
        lede="Lincheck's experimental model checker can explore executions under the relaxed Java memory model. "
             "This report tests the concurrent data structures of 40 popular JVM repositories with it and keeps only "
             "the failures that survive verification: explained from the library's source, checked against its "
             "documentation, and confirmed on hardware or by two formal models. Every reported issue carries a "
             "verdict: a real bug, or a false report caused by Lincheck.",
        status_note=STATUS_NOTE,
        review_summary=REVIEW_SUMMARY,
        summary2="",
        summary3="",
        review_text=REVIEW_TEXT,
        verdict_basis=VERDICT_BASIS,
        reproduce_text=REPRODUCE_TEXT,
        footer="Generated from the results of the study: first run 2026-11-18, correctness review 2026-11-19; "
               "re-run on Lincheck 64b0c39d 2026-11-25, updated 2026-11-26. The study ran on Lincheck 3.8-SNAPSHOT "
               "at JetBrains/lincheck commit 017abd2f plus a 46-line patch (see Lincheck notes). Machine: x86-64, "
               "2 CPUs, OpenJDK 17.0.21 (OpenJDK 21 where a library requires it).",
    )
    if not first_run_only:
        meta.update(
            title="Hunting relaxed-memory bugs in 177 JVM repositories with Lincheck",
            lede="Lincheck's experimental model checker can explore executions under the relaxed Java memory model. "
                 "This report tests the concurrent code of 177 popular JVM repositories with it, 40 in a first run, "
                 "50 in a second and, in a third, 87 more of the 100 most-starred GitHub repositories with JVM "
                 "code, and keeps only the failures that survive verification: explained "
                 "from the library's source, checked against its documentation, and confirmed on hardware, by two "
                 "formal models, or by an interleaving on real memory. Every reported issue carries a verdict: a "
                 "real bug, or a false report caused by Lincheck.",
            review_text=REVIEW_TEXT.replace("  Both have to allow the outcome.\n", MODELS_DISAGREE_TEXT).replace(
                "artefact of a fixed defect.", "artefact of a fixed defect. The second run used that commit from the start."),
            selection2_text=SELECTION2_TEXT,
            selection3_text=SELECTION3_TEXT,
            summary2=SUMMARY2_TEXT,
            summary3=SUMMARY3_TEXT,
            method_text=meta["method_text"] + METHOD2_TEXT + METHOD3_TEXT,
            footer="Generated from the results of the study: first run 2026-11-18, correctness review 2026-11-19, "
                   "re-run on Lincheck 64b0c39d 2026-11-25; second run of 50 more repositories on Lincheck 64b0c39d "
                   "2026-12-08; third run of the 100 most-starred repositories with JVM code, 87 tested anew, on the "
                   "experimental Lincheck build "
                   "2026-12-12. The first run ran on Lincheck 3.8-SNAPSHOT at JetBrains/lincheck commit 017abd2f "
                   "plus a 46-line patch (see Lincheck notes), on x86-64 with 2 CPUs; the later ones on x86-64 with 8 "
                   "CPUs. OpenJDK 17.0.21 (OpenJDK 21 where a project requires it).",
        )
