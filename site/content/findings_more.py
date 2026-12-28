"""Findings whose detailed write-up is the investigating agent's section of repos/<slug>/RESULT.md.

Each entry adds what the lead verification established: the class, a short summary, the checks that were
re-done, and the files that carry the evidence. `section` names the agent's finding ("F1", …) in RESULT.md.
"""


def build(PASS, FAIL, OBSERVED, ALLOWED, NOT_POSSIBLE, NOT_OBSERVED):
    sb = "Lincheck `classic` / `sc` / `jmm`"

    def checkers(classic, sc, jmm):
        return dict(classic=classic, sc=sc, jmm=jmm)

    return [
        # ---------------------------------------------------------------- reproduced on x86 --------------
        dict(
            key="netty-mpscint-offer", slug="netty", section="F1", cls="BUG-JMM-SB",
            title="`MpscIntQueue.offer` reports “full” although a completed `poll` made room",
            one_line="Netty's port of the JCTools MPSC queue has the same store-buffering window as the original; "
                     "its Javadoc says `offer` fails “because the queue is full”.",
            structure="io.netty.util.concurrent.MpscIntQueue",
            version="io.netty:netty-common:4.2.21.Final",
            confidence="high", checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=True,
            evidence_short="reproduced with jcstress on x86-64 (10.41% of 246.1 M samples)",
            upstream="Not found in the tracker; the file is identical on branch 4.2.",
            summary="""
`MpscIntQueue` (new in Netty 4.2) publishes the consumer index with `lazySet` and re-reads it in `offer` only
when its cached limit is reached. A consumer can find the queue empty and a producer can find it full in the same
execution, exactly as in JCTools (see the first finding). Netty's own allocator only asserts or ignores the
result, and no allocator bug is claimed.
""",
            lead_note="""
Confirmed from the jcstress log and the source (`MpscIntQueue.java` lines 141–173 and 176–198).
Counted as a bug of the documented contract — “false if the value could not be added because the queue is
full” — not of the algorithm, whose ordered store is deliberate.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass the scenario, `jmm` fails it."),
                ("jcstress on x86-64", OBSERVED, "25,621,094 of 246,136,578 samples (10.41%)."),
            ],
            tests=["FindingMpscIntQueueOfferFullTest.kt"], jcstress=["NettyMpscIntQueueOfferFull.java"],
            logs=["FindingMpscIntQueueOfferFullTest.jmm.log"],
        ),
        dict(
            key="rxjava-unicast-subject", slug="rxjava", section="F2", cls="BUG-JMM-SB",
            title="`UnicastSubject` keeps a disposed observer: `hasObservers()` stays `true`",
            one_line="`subscribe` publishes the observer with `lazySet` and then checks `disposed`; a concurrent "
                     "`dispose()` can be missed in both directions, and the observer is never cleared.",
            structure="io.reactivex.rxjava3.subjects.UnicastSubject",
            version="io.reactivex.rxjava3:rxjava:3.1.12",
            confidence="high", checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=True,
            evidence_short="reproduced with jcstress on x86-64 (18,957 of 141.8 M samples; 0.36% with aligned actors)",
            upstream="Not found; the code is unchanged on the `3.x` and `4.x` branches.",
            summary="""
When the only observer disposes while it is being subscribed, the subject can end up holding the observer for
good: `hasObservers()` returns `true` and the observer cannot be collected, although `dispose()` has returned.
Under sequential consistency one of the two threads always sees the other. The source line carries the comment
`// full barrier in drain` — but the `disposed` check comes before `drain()`.
The twin class `UnicastProcessor` uses a volatile `set` at the same place and is not affected.
""",
            lead_note="""
Confirmed from the source (`UnicastSubject.java` lines 284–291 and 537–549, `UnicastProcessor.java` line 482) and
the jcstress logs. The distilled pattern — release write then volatile read in one thread, volatile write then
release write of the same variable in the other, with the first thread's write surviving — is allowed by JAM21;
with the volatile `set` of `UnicastProcessor` it is not.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass the scenario, `jmm` fails it; the `sc` litmus run is exhaustive (10 executions)."),
                ("JAM21 with herd7 (`UnicastSubjectStaleObserver.java.litmus`)", ALLOWED, "The observer write survives both clears."),
                ("JAM21, volatile `set` as in `UnicastProcessor`", NOT_POSSIBLE, "`UnicastProcessorVolatileSet.java.litmus`."),
                ("jcstress on x86-64, public API", OBSERVED, "18,957 of 141,764,209 samples; 158,744 of 44,210,708 with the two actors aligned."),
            ],
            tests=["FindingUnicastSubjectStaleObserverTest.kt", "UnicastSubjectDisposeLitmusTest.kt"],
            jcstress=["RxUnicastSubjectStaleObserver.java", "RxUnicastSubjectStaleObserverAligned.java"],
            litmus=["UnicastSubjectStaleObserver.java.litmus", "UnicastProcessorVolatileSet.java.litmus"],
            logs=["FindingUnicastSubjectStaleObserverTest.jmm.log"],
        ),
        dict(
            key="cats-effect-lost-wakeup", slug="cats-effect", section="F1", cls="BUG-JMM-SB",
            title="cats-effect work-stealing pool: a worker goes to sleep although a fiber was just scheduled, and nobody is woken",
            one_line="The scheduling worker publishes its queue tail with `lazySet` and then *reads* the pool state; the last "
                     "searching worker updates the state and then reads the queues. Each can miss the other.",
            structure="cats.effect.unsafe.WorkStealingThreadPool / WorkerThread / LocalQueue",
            version="org.typelevel:cats-effect_2.13:3.7.1",
            confidence="high for the access sequence and the hardware outcome; medium that upstream calls it a bug",
            checks=checkers("n/a (litmus)", "PASS", "FAIL"), hardware_reproduced=True,
            evidence_short="reproduced with jcstress on x86-64 (13.34% of 95.5 M samples) on the real `LocalQueue` with the "
                           "pool's two state accesses written out",
            upstream="Not found; `series/3.x` still reads the state with `state.get()`.",
            summary="""
The pool keeps one invariant to avoid sleeping on pending work: a worker that schedules a fiber wakes a parked
worker unless some worker is still searching, and the last searching worker re-checks all queues before it
parks. This is a Dekker-style handshake — *write the queue, read the state* against *write the state, read
the queues* — and it needs each write to be visible to the other side's read.
`WorkerThread.schedule` publishes the tail of its local queue with `lazySet` (a release store) and then calls
`notifyShouldWakeup`, which is `state.get()`: a volatile read, with no store-load barrier before it.
The parking worker does `state.getAndAdd(…)` and then reads the queue tails. Under the relaxed model — and on
any x86 CPU — the submitter can read the old state (“someone is searching, no wake-up needed”) while the
searcher reads the old tail (“nothing to do”) and parks.

The fiber is not lost: it runs when the scheduling worker gets back to its own queue or when anything else
wakes a worker. Until then a core sleeps on pending work. tokio, from which the pool is ported, reads the state
at this point with a read-modify-write (`fetch_add(0, SeqCst)`), and the control test with `getAndAdd(0)`
passes under the relaxed model.
""",
            lead_note="""
Confirmed from the sources (`WorkerThread.scala` lines 146–150 and 461–478, `WorkStealingThreadPool.scala`
lines 360–363, 373–390 and 442–448, `LocalQueue.scala` lines 196–224 and 718–722), by re-running the litmus
files, and on hardware: the lead compiled and ran the agent's jcstress draft, and the lost wake-up appears in
all 28 configurations.
Two limits. The pool cannot be created without starting its threads, so the tests run the real `LocalQueue`
and write out the pool's two accesses to `state` with the library's constants; the pool itself was not run.
And the property is the pool's own invariant, stated in its comments, not a documented guarantee.
""",
            matrix=[
                ("Lincheck litmus under `sc` / `jmm`", FAIL, "Exhaustive: 3 outcomes under `sc`, 4 under `jmm` — the fourth is the lost wake-up."),
                ("Control: state read with `getAndAdd(0)`, as tokio does", PASS, "Exhaustive under `jmm`: 3 outcomes."),
                ("JAM21 with herd7 (`WstpLostWakeup.java.litmus`)", ALLOWED, "`Never` with the read-modify-write and with a volatile tail store."),
                ("jcstress on x86-64", OBSERVED, "12,747,782 of 95,535,753 samples (13.34%)."),
                ("Arm architecture model (`WstpLostWakeup-lse`, `-llsc`)", ALLOWED, "Both encodings."),
            ],
            tests=["WstpLostWakeupLitmusTest.kt", "WstpWakeupRmwControlLitmusTest.kt", "HuntSupport.kt"],
            jcstress=["CatsEffectWstpLostWakeup.java"],
            litmus=["WstpLostWakeup.java.litmus", "WstpLostWakeupTokio.java.litmus", "WstpLostWakeupVolatileTail.java.litmus",
                    "WstpLostWakeup-lse.litmus", "WstpLostWakeup-llsc.litmus"],
            logs=["cats.effect.unsafe.WstpLostWakeupLitmusTest.jmm.log"],
        ),
        dict(
            key="caffeine-put-get", slug="caffeine", section="F1", cls="BUG-JMM-SB",
            title="Caffeine `put` / `getIfPresent`: two threads each overwrite one entry and both miss the other's completed `put`",
            one_line="The value is published with a release store inside `synchronized (entry)`, relying on the unlock "
                     "as a memory barrier — which it is not when the monitor is biased to the writing thread, the "
                     "default locking mode of JDK 11–14.",
            structure="com.github.benmanes.caffeine.cache.BoundedLocalCache",
            version="com.github.ben-manes.caffeine:caffeine:3.3.1",
            confidence="high that it happens with biased locking; whether it is a bug is the maintainer's call",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=True,
            evidence_short="reproduced with jcstress on x86-64 only with `-XX:+UseBiasedLocking` (0.08% of 10.6 M samples; "
                           "0 of 11.1 M without)",
            upstream="Not found. In [#1820](https://github.com/ben-manes/caffeine/issues/1820) the maintainer explains the "
                     "design: “the memory barrier when the synchronized mutex is unlocked handles that”.",
            summary="""
Keys 1 and 2 are present. Thread 1 runs `put(1, 2); getIfPresent(2)`, thread 2 runs `put(2, 2); getIfPresent(1)`,
and both reads return the old value. In any sequential order one of the reads follows the other thread's
completed `put`. A `ConcurrentHashMap` cannot produce this outcome, and the maintainer describes the cache as
“built on top of ConcurrentHashMap and acts only to bound it”
([#1939](https://github.com/ben-manes/caffeine/issues/1939)); the `Cache` Javadoc itself promises thread safety,
not linearizability.

The entry's value is written with `setRelease` and read with `getAcquire`. What is meant to order a thread's
store before its following load is the monitor exit of `synchronized (entry)`. The Java memory model orders
nothing between the monitors of two different objects, so the checker finds the store-buffering execution.
Whether hardware shows it depends on how HotSpot releases the monitor: a stack lock is released with a locked
instruction (a full barrier on x86); a lock biased to the current thread is released without any atomic
instruction. Biased locking is the default up to JDK 14, opt-in in JDK 15–17 and gone in JDK 18; Caffeine 3
runs on Java 11 and later.
""",
            lead_note="""
Re-tested by the lead in a documented configuration, because the agent's hardware reproduction used an executor
that drops the maintenance task: `executor(Runnable::run)`, each thread inserts and overwrites its own key and
reads the other one (`CaffeinePutGetSBCallerRuns`). The outcome appears in all 14 jcstress configurations with
`-XX:+UseBiasedLocking` and in none of the 14 without, on the same JDK 17.0.21 build.
It also needs each entry to stay biased to its writer (entries locked by a second thread lose the bias, and
HotSpot disables biasing for a class after repeated revocations) and the cache to be less than half full
(otherwise the read buffer adds an atomic instruction to every `put`).
The Arm model gives the same split for HotSpot's JDK 17 code: allowed with a biased monitor, impossible with a
stack lock, whose unlock is a releasing CAS followed by an acquiring load.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass the scenario, `jmm` fails it (`classic` run by the lead)."),
                ("JAM21 with herd7 (`PutGetSb.java.litmus`)", ALLOWED, "Release store and acquire load in both threads."),
                ("jcstress on x86-64, `-XX:+UseBiasedLocking` (default of JDK 11–14)", OBSERVED,
                 "8,385 of 10,617,274 samples, in all 14 configurations."),
                ("jcstress on x86-64, `-XX:-UseBiasedLocking` (default since JDK 15)", NOT_OBSERVED,
                 "0 of 11,133,194 samples: the unlock is a locked instruction."),
                ("Arm architecture model, biased monitor (`PutGetSb-biased.litmus`)", ALLOWED, "No barrier between the store and the load."),
                ("Arm architecture model, stack lock (`PutGetSb-stacklock-llsc`, `-casl`)", NOT_POSSIBLE,
                 "The unlock's releasing store is ordered before the acquiring load."),
            ],
            tests=["FindingBoundedCacheStoreBufferingTest.kt", "CaffeineSupport.kt"],
            jcstress=["CaffeinePutGetSBCallerRuns.java", "CaffeinePutGetSBOwnEntries.java", "CaffeinePutGetSB.java"],
            litmus=["PutGetSb.java.litmus", "PutGetSb-biased.litmus", "PutGetSb-stacklock-llsc.litmus",
                    "PutGetSb-stacklock-casl.litmus"],
            logs=["FindingBoundedCacheStoreBufferingTest.jmm.log", "jcstress.CaffeinePutGetSBCallerRuns.log"],
        ),
        dict(
            key="disruptor-capacity-check", slug="disruptor", section="F2", cls="BUG-JMM-SB",
            title="`SingleProducerSequencer.hasAvailableCapacity` lets the producer wrap a gating sequence that is being added",
            one_line="The public capacity check refreshes the cached gating minimum without the StoreLoad fence that "
                     "`next()` uses; the next publish overwrites an event the new consumer has not read.",
            structure="com.lmax.disruptor.SingleProducerSequencer",
            version="com.lmax:disruptor:4.0.0",
            confidence="high", checks=checkers("n/a (litmus)", "PASS", "FAIL"), hardware_reproduced=True,
            evidence_short="reproduced with jcstress on x86-64 (3.00% of 116.9 M samples)",
            upstream="Known: open pull request [#525](https://github.com/LMAX-Exchange/disruptor/pull/525) of 2026-11-13 "
                     "describes this scenario.",
            known_upstream=True,
            summary="""
Adding a gating sequence to a live ring buffer relies on a Dekker-style handshake: the producer publishes its
cursor with a full fence before reading the gating sequences, the joining thread installs its sequence before
reading the cursor. `hasAvailableCapacity(int)` takes the path without the fence and still stores what it read
in the producer's cache, so a following `tryPublishEvent` trusts a stale “no gate” and overwrites the slot the
new consumer is about to read.
""",
            lead_note="""
Confirmed from the source (`SingleProducerSequencer.java` lines 91–118) and the jcstress log.
Independently reported upstream five days before this study; the pull request was checked through the GitHub API.
""",
            matrix=[
                ("Lincheck litmus under `sc` / `jmm`", FAIL, "0 of 16 executions violate the property under `sc`, 3 of 21 under `jmm`."),
                ("JAM21 with herd7 (`AddGatingCapacityCheck.java.litmus`)", ALLOWED, "Plain store buffering."),
                ("jcstress on x86-64", OBSERVED, "3,511,514 of 116,870,215 samples (3.00%)."),
            ],
            tests=["FindingAddGatingSequencesTest.kt", "DisruptorTestSupport.kt"],
            jcstress=["DisruptorAddGatingCapacityCheck.java"], litmus=["AddGatingCapacityCheck.java.litmus"],
            logs=["FindingAddGatingSequencesCapacityCheckTest.jmm.log"],
        ),
        # ---------------------------------------------------------------- weak ordering ------------------
        dict(
            key="jdk-skiplist-stale-get", slug="jdk", section="F1", cls="BUG-JMM-WEAK",
            title="JDK `ConcurrentSkipListMap`: two threads each replace a value and then read the other key — and both get the old value",
            one_line="`put` on an existing key ends with a CAS of the value; `get` is an acquire fence followed by plain "
                     "loads. Nothing orders a thread's CAS store before its own later plain loads.",
            structure="java.util.concurrent.ConcurrentSkipListMap",
            version="OpenJDK 17.0.21 (the code is the same on openjdk/jdk master)",
            confidence="high for the models; medium-low for hardware; whether it is a defect is the maintainers' call",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86 and with LSE atomics; allowed by JAM21, by the Arm architecture model when the CAS "
                           "is an LL/SC pair, and by herd's POWER model",
            upstream="No report found on GitHub; the bug tracker of the JDK was not searched.",
            summary="""
Keys 1 and 2 are present. Thread 1 runs `put(1, 10); get(2)`, thread 2 runs `put(2, 20); get(1)`, and both
`get`s return the old values. Each `get` follows the same thread's `put`, so in every sequential order one of
them comes after both replacements. The outcome is store buffering between a volatile CAS and plain loads:
`doPut` replaces the value with `VAL.compareAndSet` and returns; `doGet` executes `VarHandle.acquireFence()`,
which orders earlier *loads*, and then reads `head`, the index, `next` and `val` in plain mode.

The public Javadoc promises safe concurrent execution, not linearizability. The class comment promises more:
“This class provides concurrent-reader-style memory consistency, ensuring that read-only methods report status
and/or values no staler than those holding at method entry.” One of the two `get`s is staler than that.

Where it can happen, by the models: not on x86, where the CAS is a locked instruction, and not on ARM cores
with LSE atomics, where HotSpot uses `CASAL`. On ARMv8.0 cores (or with `-XX:-UseLSE`) the CAS is an
`LDAXR`/`STLXR` pair with no barrier after it, and on POWER an `lwarx`/`stwcx.` pair; both models allow the
outcome. Operations that end with the value CAS are affected (`put` on an existing key, `replace`, `compute`,
`merge`, `replaceAll`); inserts and removes update a `LongAdder` afterwards, whose volatile reads close the
window. With the G1 collector a reference CAS on an old-generation node that crosses regions is followed by a
full barrier, which hides the outcome for long-lived maps.
""",
            lead_note="""
Confirmed from the JDK source (`ConcurrentSkipListMap.java` lines 269–271, 536–570, 644–651), from HotSpot's
sources for the instruction selection and the G1 barrier (`g1BarrierSetC2.cpp` lines 457–476), and by
re-running every litmus file, the POWER one with `herd7 -model ppc.cat`. Nothing was run on ARM or POWER
hardware. The same mechanism — a CAS followed by a plain load, on cores without LSE atomics — was observed on
an Arm machine by the upstream Disruptor report cited in that finding.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass the scenario, `jmm` fails it (`classic` run by the lead)."),
                ("One replacing thread: `put(1, 10); get(2)` against `remove(2); get(1)` (lead run)", FAIL,
                 "`jmm` returns 2 and 1; `sc` and `classic` pass."),
                ("JAM21 with herd7 (`CslmSbCasPlain.java.litmus`)", ALLOWED, "Also with one replacing thread (`CslmSbOneSided`)."),
                ("Arm architecture model, CAS as `LDAXR`/`STLXR`", ALLOWED, "`CslmSbCasPlain-llsc.litmus`: `STLXR; DMB ISHLD; LDR`."),
                ("Arm architecture model, CAS as `CASAL`", NOT_POSSIBLE, "`CslmSbCasPlain-casal.litmus`."),
                ("POWER model (`CslmSbCasPlainPower.ppc-litmus`)", ALLOWED, "`lwarx`/`stwcx.`, `isync`, `lwsync`, `lwz`."),
                ("x86-64", NOT_POSSIBLE, "The CAS is `lock cmpxchg`; jcstress was not run."),
            ],
            tests=["FindingSkipListStaleGetTest.kt", "FindingSkipListStaleGetOneSidedTest.kt"],
            litmus=["CslmSbCasPlain.java.litmus", "CslmSbOneSided.java.litmus", "CslmSbCasPlain-llsc.litmus",
                    "CslmSbCasPlain-casal.litmus", "CslmSbCasPlainPower.ppc-litmus", "CslmSbInsertBothSides.java.litmus"],
            logs=["FindingSkipListStaleGetTest.jmm.log", "FindingSkipListStaleGetOneSidedTest.jmm.log"],
        ),
        dict(
            key="guava-immutable-network", slug="guava", section="F1", cls="BUG-JMM-WEAK",
            title="`ImmutableNetwork` with parallel edges publishes a lazily built `HashMultiset` through a data race",
            one_line="Two threads asking the same immutable network whether two nodes are connected can get `true` and "
                     "`false` — or a `NullPointerException`: the cache field is a plain `@LazyInit` field holding a mutable object.",
            structure="com.google.common.graph.ImmutableNetwork (UndirectedMultiNetworkConnections, DirectedMultiNetworkConnections)",
            version="com.google.guava:guava:33.8.0-jre",
            confidence="high for the model, medium for ARM hardware",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86 hardware without compiler reordering; allowed by JAM21 and by the Arm architecture model",
            upstream="Not found; `master` has the identical files.",
            summary="""
`ImmutableNetwork` is “contractually guaranteed to be unmodifiable and thread-safe”. For networks with
parallel edges the adjacency multiset is built lazily and stored in a plain field. A second thread can read
the reference through the race and then read the multiset's internals — a `HashMap`, mutable counters —
before the writes that filled them: unsafe publication. Under the relaxed model the explored outcomes of two
concurrent `hasEdgeConnecting(1, 2)` calls on a connected pair are `true/true`, `true/false`, `false/true` and
`NullPointerException`; random scenarios also hit `ConcurrentModificationException`. Under sequential
consistency only `true/true` exists. The control — a network without parallel edges — passes.
""",
            lead_note="""
Confirmed from the source (`UndirectedMultiNetworkConnections.java` lines 59–73, the same code twice in
`DirectedMultiNetworkConnections.java`) and the exhaustive litmus logs (3 executions under `sc`, 15 under `jmm`).
The shape is the textbook message-passing race on plain accesses: allowed by JAM21 and, for plain stores and
dependent plain loads, by the Arm model. On x86 it would take the JIT to emit the publishing store early.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass, `jmm` fails; outcome sets are exhaustive."),
                ("Arm architecture model (`NetworkCachePublish*.litmus`)", ALLOWED, "Plain stores of one thread may become visible out of order."),
                ("Control: network without parallel edges", PASS, "`ImmutableSimpleNetworkTest` passes under `jmm`."),
            ],
            tests=["FindingImmutableNetworkUnsafeCacheTest.kt", "ImmutableNetworkTest.kt"],
            litmus=["NetworkCachePublish.java.litmus", "NetworkCachePublish.litmus", "NetworkCachePublishAddr.litmus"],
            logs=["FindingImmutableNetworkUnsafeCacheTest.jmm.log", "ImmutableNetworkOutcomesLitmusTest.jmm.log"],
        ),
        dict(
            key="cassandra-accumulator-add", slug="cassandra", section="F1", cls="BUG-JMM-WEAK",
            title="`Accumulator.add`: after three concurrent adds have returned, one item is not visible until a later add",
            one_line="The method treats a *failed* `compareAndSet` as a volatile write and returns without having "
                     "published its plain array store; `size()` stays one short.",
            structure="org.apache.cassandra.utils.concurrent.Accumulator",
            version="org.apache.cassandra:cassandra-all:5.0.9",
            confidence="high for the model; not tested on ARM hardware",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86 (a failing `lock cmpxchg` still drains the store buffer); allowed by the Arm "
                           "architecture model, also with `CASAL`",
            upstream="This defect not found (GitHub pull requests and the project's JIRA searched); the file is identical on trunk. "
                     "Related and fixed in 2021: CASSANDRA-16807 and CASSANDRA-16883, “Weak visibility guarantees of Accumulator …”, "
                     "are about the documented weakness — an item may stay invisible until all concurrent adds have "
                     "completed — and changed the callers to wait for it. Here the item is still invisible after all adds completed.",
            summary="""
`Accumulator` documents that an added item “will be visible once all concurrent adds … complete”.
Each adder stores its item with a plain array write and then “piggybacks” on a CAS of `presentCount` to get
volatile-write semantics. The flag that records “I have done my volatile write” is also set when the CAS
*failed* — and a failed CAS is only a read. Two adders can then each miss the other's slot, and the later item
is never counted: `size()` returns 2 after three completed adds.
""",
            lead_note="""
Confirmed from the source (`Accumulator.java` lines 60–90; `volatileWrite = true` at line 88 follows the CAS
whatever its result). The agent called it store buffering; on x86 it cannot happen because a failing
`lock cmpxchg` is still a locked instruction, so it is listed under weak ordering. The distilled pattern is
allowed by JAM21 and by the Arm model with `CASAL`, where a failed CAS is just an acquiring load.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass the three-adder scenario, `jmm` fails it."),
                ("JAM21 with herd7 (`AccumulatorLostAdd.java.litmus`)", ALLOWED, "Plain store, volatile read, plain load against plain store, volatile write, plain load."),
                ("Arm architecture model (`AccumulatorLostAdd-casal.litmus`)", ALLOWED, "A failed `CASAL` orders nothing before it."),
                ("jcstress on x86-64", NOT_OBSERVED, "Not run: needs three actors on a two-core machine, and x86 cannot produce it."),
            ],
            tests=["FindingAccumulatorLostAddTest.kt"], jcstress=["CassandraAccumulatorLostAdd.java"],
            litmus=["AccumulatorLostAdd.java.litmus", "AccumulatorLostAdd-casal.litmus"],
            logs=["FindingAccumulatorLostAddTest.jmm.log"],
        ),
        dict(
            key="disruptor-add-gating", slug="disruptor", section="F1", cls="BUG-JMM-WEAK",
            title="`addGatingSequences` on a live ring buffer: the joining thread reads a stale cursor after its CAS",
            one_line="Since 4.0.0 `Sequence.get()` is a plain read followed by an acquire fence, although its Javadoc "
                     "says “volatile read”; the handshake that protects a newly added consumer lost one of its two fences.",
            structure="com.lmax.disruptor.SequenceGroups / Sequence",
            version="com.lmax:disruptor:4.0.0",
            confidence="high: an upstream pull request shows the outcome on ARM hardware",
            checks=checkers("n/a (litmus)", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86; allowed by the Arm architecture model when the CAS is an LL/SC pair, "
                           "impossible with LSE `CASAL`; allowed by herd's POWER model",
            upstream="Found independently upstream while this study ran: pull request "
                     "[#529](https://github.com/LMAX-Exchange/disruptor/pull/529), opened on 2026-11-18, describes the same "
                     "race and reports the forbidden outcome 5,881 and 7,249 times in jcstress runs on an Arm CI machine "
                     "with `-XX:-UseLSE` — the split the architecture model predicts.",
            known_upstream=True,
            summary="""
The producer does its half of the handshake correctly: `cursor.setVolatile(next)` — a full fence — and then a
read of the gating sequences. The joining thread installs its sequence with a volatile CAS and then reads the
cursor through `Sequence.get()`. Before 4.0.0 that was a volatile read; now it is a plain read, which nothing
orders after the CAS. Both sides can miss each other: the new consumer starts from a stale cursor while the
producer, seeing no gate, overwrites the event the consumer is about to process.
""",
            lead_note="""
Confirmed from the source (`Sequence.java` lines 85–118, `SequenceGroups.java` lines 40–56,
`SingleProducerSequencer.java` lines 96–119) and by re-running the litmus files: JAM21 allows the outcome and
forbids it when the cursor read is volatile; the Arm model allows it for `LDAXR`/`STLXR` and forbids it for `CASAL`.
""",
            matrix=[
                ("Lincheck litmus under `sc` / `jmm`", FAIL, "No violating execution under `sc`; violating executions under `jmm` for both sequencers."),
                ("JAM21 with herd7 (`AddGatingDekker.java.litmus`)", ALLOWED, "And `Never` with a volatile cursor read (`AddGatingDekkerVolatileGet`)."),
                ("Arm architecture model, CAS as `LDAXR`/`STLXR`", ALLOWED, "`AddGatingDekker-llsc.litmus`."),
                ("Arm architecture model, CAS as `CASAL`", NOT_POSSIBLE, "`AddGatingDekker-casal.litmus`."),
                ("x86-64", NOT_POSSIBLE, "The CAS is a locked instruction; no jcstress test was written."),
                ("ARM hardware (upstream pull request #529, not this study)", OBSERVED,
                 "jcstress on `ubuntu-24.04-arm`, Java 21, `-XX:-UseLSE`."),
            ],
            tests=["FindingAddGatingSequencesTest.kt", "DisruptorTestSupport.kt", "SequenceLitmusTest.kt"],
            litmus=["AddGatingDekker.java.litmus", "AddGatingDekkerVolatileGet.java.litmus", "AddGatingDekker-llsc.litmus",
                    "AddGatingDekker-casal.litmus", "AddGatingDekkerPower.ppc-litmus"],
            logs=["FindingAddGatingSequencesTest.jmm.log"],
        ),
        dict(
            key="spring-subscriber-error", slug="spring", section="F1", cls="BUG-JMM-WEAK",
            title="`SubscriberInputStream.read()` can turn the publisher's `onError` into a clean end of stream",
            one_line="`error` and `done` are plain fields written in one order and read in the other; a reader can see "
                     "`done` without the error and return -1.",
            structure="org.springframework.core.io.buffer.SubscriberInputStream",
            version="org.springframework:spring-core:7.0.10",
            confidence="high for the model, medium-low for ARM hardware",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86; allowed by the Arm architecture model",
            upstream="Not found; the lines are unchanged on `main`.",
            summary="""
The stream adapter behind `DataBufferUtils.subscriberInputStream` stores a failure in two plain fields —
first `error`, then `done` — and publishes them with a release CAS on a work counter. A reader that took its
snapshot of the counter earlier reads `done` and then `error` with nothing ordering the publisher's two stores
before its two loads: it can see `done == true` with `error == null`, report a normal end of stream and mark
itself closed. A truncated body is then taken for a complete one.
""",
            lead_note="""
Confirmed from the source (`SubscriberInputStream.java` lines 87–89, 146–155, 207–218) and by re-running the
litmus files (JAM21 and the Arm model both answer Sometimes). The second outcome the agent reports — an
exception without a cause — needs two reads of one plain field to disagree and is not counted.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass, `jmm` fails."),
                ("JAM21 with herd7 (`SubscriberErrorLost.java.litmus`)", ALLOWED, "Message passing through two plain fields."),
                ("Arm architecture model (`SubscriberErrorLost.litmus`)", ALLOWED, "The two plain stores are unordered."),
            ],
            tests=["FindingSubscriberErrorLostTest.kt"],
            litmus=["SubscriberErrorLost.java.litmus", "SubscriberErrorLost.litmus"],
            logs=["FindingSubscriberErrorLostTest.jmm.log"],
        ),
        dict(
            key="agrona-m2m-peek", slug="agrona", section="F3", cls="BUG-JMM-WEAK",
            title="`ManyToManyConcurrentArrayQueue.peek` returns `null` for a non-empty queue, or an element that is not the head",
            one_line="`peek` loads the element with a plain load between two volatile loads of `head`; the validation "
                     "can pass although the slot was cleared, or refilled, in between.",
            structure="org.agrona.concurrent.ManyToManyConcurrentArrayQueue",
            version="org.agrona:agrona:2.7.1",
            confidence="high for the model, low-to-medium for ARM hardware",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86; allowed by the Arm architecture model, also with LSE `CASAL`",
            upstream="Not found. Upstream holds that offer/poll are “concurrently safe but not sequentially consistent” "
                     "([#216](https://github.com/aeron-io/agrona/issues/216)); a non-head element goes beyond that.",
            summary="""
With `[1, 2]` in the queue, one thread polls and offers `3` while another peeks. Under sequential consistency
`peek` returns `1` or `2`. Under the relaxed model it can also return `null`, or `3` — an element that was
never at the head. `peek` validates its plain load of the slot by re-reading `head`, but a plain load is not
ordered before the later volatile load, so it can observe the slot after another thread's `poll` and `offer`
while both `head` reads still agree. This is the same idea as the JCTools `peek` finding, with the weak access
on the reader's side — which is why LSE atomics do not close it.
""",
            lead_note="""
Confirmed from the source (`ManyToManyConcurrentArrayQueue.java` lines 120–185) and by reading and re-running
the litmus files: all Sometimes, including the `CASAL` variants and the one that writes the release store as
`DMB ISH; STR`, which is what HotSpot emits.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass both scenarios, `jmm` fails them; the litmus outcome sets are exhaustive."),
                ("JAM21 with herd7 (`PeekNull.java.litmus`, `PeekNotHead.java.litmus`)", ALLOWED, "Both outcomes."),
                ("Arm architecture model (`PeekNull-casal`, `PeekNotHead-casal`, `PeekNotHead-dmb`)", ALLOWED, "The reader's plain load may be satisfied after its second acquiring load."),
            ],
            tests=["FindingManyToManyPeekNotHeadTest.kt", "FindingManyToManyPeekNullTest.kt", "ManyToManyPeekLitmusTest.kt"],
            litmus=["PeekNull.java.litmus", "PeekNotHead.java.litmus", "PeekNull-casal.litmus", "PeekNotHead-casal.litmus",
                    "PeekNotHead-dmb.litmus"],
            logs=["FindingManyToManyPeekNotHeadTest.jmm.log", "FindingManyToManyPeekNullTest.jmm.log"],
        ),
        dict(
            key="skywalking-buffer-handoff", slug="skywalking", section="F2", cls="BUG-JMM-WEAK",
            title="DataCarrier `Buffer` hands elements to the consumer through unsynchronized plain array slots",
            one_line="No lock, volatile or atomic access lies between producer and consumer; the consumer can obtain "
                     "an element and read default values of its fields.",
            structure="org.apache.skywalking.apm.commons.datacarrier.buffer.Buffer",
            version="org.apache.skywalking:apm-datacarrier:8.8.1 (same file in library-datacarrier-queue 8.9.0–9.6.0 and in apache/skywalking-java)",
            confidence="high for the model, medium-low in practice",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86 without compiler reordering; plain message passing, allowed by JAM21 and by the Arm architecture model",
            upstream="Not found. The OAP server replaced the class by an `ArrayBlockingQueue` in 9.7.0; the agent repository still has it.",
            summary="""
The lock-free buffer of SkyWalking's in-process queue writes an element into an array slot with a plain store
and the consumer thread takes it with plain loads. Nothing orders the producer's initialisation of the element
before the consumer's use of it. The lock-based replacement in OAP 10.1.0 passes the same scenario under all
three checkers. The finding concerns releases up to 9.6.0 and the Java agent, which still ships the class.
""",
            lead_note="""
Confirmed from the source that no synchronization lies between producer and consumer (`Buffer.java`: `save` stores
into a plain array slot, `obtain` reads the slot twice). Accepted for the default-value outcome, which is the
plain message-passing shape (allowed by JAM21 and the Arm
model, see the `repos/_model` litmus tests). The other outcome groups the agent lists — a `null` element from
two disagreeing reads of one slot, duplicate delivery after `join` — exist only in the model and are not counted.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass, `jmm` fails."),
                ("Control: `ArrayBlockingQueueBuffer` of 10.1.0", PASS, "The same scenario passes under all three checkers."),
                ("JAM21 and the Arm architecture model (`BufferHandoff*.litmus`, added in the correctness review)", ALLOWED,
                 "The store of the element's field and the store of the reference may become visible out of order."),
            ],
            tests=["FindingBufferUnsafeHandoffTest.kt", "AgentBufferHandoffLitmusTest.kt"],
            litmus=["BufferHandoff.java.litmus", "BufferHandoff-arm.litmus"],
            logs=["FindingBufferUnsafeHandoffTest.jmm.log"],
        ),
        dict(
            key="quasar-array-queue-wedge", slug="quasar", section="F1", cls="BUG-JMM-WEAK",
            title="Quasar `SingleConsumerArrayObjectQueue`: the consumer's `null` lands on top of a newly enqueued element",
            one_line="The port from `Unsafe` to `VarHandle` turned the ordered store of `head` into `setOpaque`; the plain "
                     "store that clears the slot may now become visible after the producer has reused the slot.",
            structure="co.paralleluniverse.strands.queues.SingleConsumerArrayObjectQueue",
            version="co.paralleluniverse:quasar-core:0.8.0",
            confidence="high for the model, low-to-medium for ARM hardware",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86 (a thread's stores stay in order); allowed by JAM21 and by the Arm "
                           "architecture model; impossible with the release store of 0.7.x",
            upstream="Not found. `master` is identical to 0.8.0; the project has had no commits since November 2018.",
            summary="""
A bounded channel with one consumer. `poll` clears the consumed slot with a plain store and then advances
`head`; a producer that sees the new `head` stores its element into the same slot with a volatile store.
After both threads have finished, the consumer's volatile read of the slot returns `null`: the element was
enqueued successfully, nobody removed it, and the queue reports empty. From the code (not run): the slot then
stays `null` while the indices say it is occupied, so nothing is delivered any more and, once the other slots
fill up, every `enq` fails — the channel stops in both directions.

Until 0.7.10 the store of `head` was `putOrderedLong`, a release store, which keeps the earlier plain store
before it. Commit `a477a0eb6a` (“Unsafe -> VarHandle”, 2018-10-31) replaced it by `HEAD.setOpaque`, which
promises nothing about ordering with other accesses; the old call is still there as a comment.
""",
            lead_note="""
Confirmed from the source (`SingleConsumerArrayQueue.java` lines 66–86 and 258–260,
`SingleConsumerArrayObjectQueue.java` lines 41–66 and 73–86), the logs, the upstream commit (checked through the
GitHub API) and by re-running the litmus files: JAM21 and the Arm model allow the outcome for the 0.8.0 code and
forbid it when the `head` store is a release store, as it was in 0.7.x. HotSpot's C2 compiles an opaque store
to a plain `STR` on AArch64.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass the scenario, `jmm` fails it (`classic` run by the lead)."),
                ("JAM21 with herd7 (`ScArrayClearVsEnq.java.litmus`)", ALLOWED, "The two stores of the consumer are unordered."),
                ("JAM21, `head` stored with `setRelease` (`ScArrayClearVsEnqRelease`)", NOT_POSSIBLE, "The 0.7.x access mode."),
                ("Arm architecture model (`ScArrayClearVsEnq-c2.litmus`)", ALLOWED, "`STR slot; STR head` against `LDAR head; CASAL tail; STLR slot`."),
                ("Arm architecture model, 0.7.x store (`ScArrayClearVsEnq-c2-putOrdered`)", NOT_POSSIBLE, "`DMB ISH` before the `head` store."),
            ],
            tests=["ScArrayClearVsEnqTest.kt"],
            litmus=["ScArrayClearVsEnq.java.litmus", "ScArrayClearVsEnqRelease.java.litmus", "ScArrayClearVsEnq-c2.litmus",
                    "ScArrayClearVsEnq-c2-putOrdered.litmus"],
            logs=["ScArrayClearVsEnqTest.jmm.log"],
        ),
        dict(
            key="quasar-ticker-duplicate", slug="quasar", section="F2", cls="BUG-JMM-WEAK",
            title="Quasar ticker channel (`CircularObjectBuffer`): the consumer receives one message twice",
            one_line="A sequence-lock read without a fence: the slot is loaded with a plain load and validated by a "
                     "later volatile load of `tail`, which nothing orders after it.",
            structure="co.paralleluniverse.strands.queues.CircularObjectBuffer",
            version="co.paralleluniverse:quasar-core:0.8.0",
            confidence="high for the model, medium-low for ARM hardware",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86 (loads are not reordered); allowed by JAM21 and by the Arm architecture model",
            upstream="Not found; the project has had no commits since November 2018.",
            summary="""
With capacity 1 and one producer: `enq(1)`, then `poll()` in parallel with `enq(2)`, then `poll()` again — and
both polls return 2. The documentation of ticker channels promises that “no message will be received more than
once”. The consumer copies the slot first and checks afterwards, by reading `tail`, that the producer has not
lapped it; a plain load is not ordered before a later volatile load, so it can observe the slot's new content
together with the old `tail`. This is not a regression of the VarHandle port: the outcome is allowed with a
release store of the slot as well.
""",
            lead_note="""
Confirmed from the source (`CircularBuffer.java` lines 60–83 and 119–131, `CircularObjectBuffer.java` lines 32–50
and 64–66) and by re-running the litmus files (JAM21 and the Arm model: Sometimes, with either slot store).
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass the scenario, `jmm` fails it (`classic` run by the lead)."),
                ("JAM21 with herd7 (`CircularSeqlock.java.litmus`)", ALLOWED, "Also with a release store (`CircularSeqlockRelease`)."),
                ("Arm architecture model (`CircularSeqlock-c2.litmus`)", ALLOWED, "`LDR slot` may be satisfied after the later `LDAR tail`."),
            ],
            tests=["CircularBufferSeqlockTest.kt"],
            litmus=["CircularSeqlock.java.litmus", "CircularSeqlockRelease.java.litmus", "CircularSeqlock-c2.litmus"],
            logs=["CircularBufferSeqlockTest.jmm.log"],
        ),
        dict(
            key="pulsar-bitset-get-grow", slug="pulsar", section="F1", cls="BUG-JMM-WEAK",
            title="Pulsar `ConcurrentBitSet.get` can throw `ArrayIndexOutOfBoundsException` while another thread's `set` grows the bit set",
            one_line="The optimistic read runs `java.util.BitSet` code over plain fields before it validates the stamp; "
                     "seeing the new `wordsInUse` with the old `words` array throws before validation is reached.",
            structure="org.apache.pulsar.common.util.collections.ConcurrentBitSet",
            version="org.apache.pulsar:pulsar-common:5.0.1",
            confidence="high for the model, low-to-medium for ARM hardware",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86; allowed by JAM21 and by the Arm architecture model",
            upstream="Not found. The class got its present form in PR #22361 (fix of #22360, “ConcurrentBitSet is not "
                     "thread safe”); the file is identical on `master` and the maintained branches.",
            summary="""
“A BitSet that is protected by a StampedLock to provide thread-safe access.” Every read method calls the
`BitSet` code in optimistic mode and validates the stamp afterwards. `BitSet.get` reads `wordsInUse` and then
`words`; a growing `set` stores `words` and then `wordsInUse`, both plain. If the reader sees the later store
without the earlier one — the writer's two stores, or the reader's two loads, taking effect out of order — it
indexes the old one-word array with the new bound. The `StampedLock` documentation warns that fields read in
optimistic mode “may be wildly inconsistent”; here the inconsistency throws before `validate` can reject it.
Under sequential consistency the reader never throws (exhaustive: 110 executions); under the relaxed model it
does in 2 of 126.
""",
            lead_note="""
Confirmed from the sources (`ConcurrentBitSet.java` lines 51–63; `BitSet.java` of JDK 17.0.21, lines 336–341,
352–358, 631–632) and by re-running the litmus files, which include the lock's own fences: JAM21 and the Arm
model both answer Sometimes. The plain-interleaving sibling of this finding is listed separately.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass, `jmm` fails; the litmus outcome sets are exhaustive."),
                ("JAM21 with herd7 (`BitSetGetGrow.java.litmus`, `BitSetGetGrowLockSeen`)", ALLOWED, "Message passing over plain accesses."),
                ("Arm architecture model (`BitSetGetGrow-arm.litmus`)", ALLOWED, "`CASAL; DMB ISHST; STR; STR; STLR` against `LDAR; LDR; LDR`."),
            ],
            tests=["FindingBitSetGetDuringGrowTest.kt", "BitSetGetDuringGrowLitmusTest.kt"],
            litmus=["BitSetGetGrow.java.litmus", "BitSetGetGrowLockSeen.java.litmus", "BitSetGetGrow-arm.litmus",
                    "BitSetGetGrowLockSeen-arm.litmus"],
            logs=["BitSetGetDuringGrowLitmusTest.jmm.log", "FindingBitSetGetDuringGrowTest.jmm.log"],
        ),
        dict(
            key="zio-hub-slide-poll", slug="zio", section="F2", cls="BUG-JMM-WEAK",
            title="ZIO `Hub` (bounded, sliding): `poll` racing with `slide` returns `null`",
            one_line="`slide` invalidates a slot with a CAS of its stamp and then clears it with a plain store; `poll` "
                     "loads the slot with a plain load and checks the stamp afterwards.",
            structure="zio.internal.BoundedHubPow2 (same code in BoundedHubArb)",
            version="dev.zio:zio_2.13:2.1.27",
            confidence="high for the model, low-to-medium for ARM hardware",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86; allowed by JAM21 and by the Arm architecture model, with either CAS encoding",
            upstream="Not found; the hub sources on `series/2.x` are identical.",
            summary="""
Two values are published, then a `slide` (what a sliding hub does when it is full) runs in parallel with a
subscriber's `poll`. Sequentially the poll returns the first value or, after the slide, the second. Under
the relaxed model it can return `null` — neither a published value nor the caller's default — because the
plain load of the slot is not ordered before the later volatile load of the stamp that is meant to validate
it. In `zio.Hub` the single `poll` treats `null` as “empty” and polls again. The bulk `pollUpTo`, which is behind
`takeAll` and `takeUpTo`, has the same pair of reads and returns a chunk that contains the `null`:
`pollUpTo(1)` racing with `slide` yields `[null]` under the relaxed model.
""",
            lead_note="""
Confirmed from the source (`BoundedHubPow2.scala` lines 165–190 and 219–223) and by re-running the litmus
files. The agent had written the bulk test but had no run left; the lead compiled and ran it, and ran the
classic checker on both tests. The shape is the one of the JCTools and Agrona `peek` findings; since the weak
access is the reader's plain load, LSE atomics do not close it.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass the scenario, `jmm` fails it (`classic` run by the lead)."),
                ("Bulk form, `slide` against `pollUpTo(1)` (lead run)", FAIL,
                 "`jmm` returns the chunk `[null]`; `sc` and `classic` pass."),
                ("JAM21 with herd7 (`HubSlidePoll.java.litmus`)", ALLOWED, "Plain load, then volatile load, against CAS, then plain store."),
                ("Arm architecture model (`HubSlidePoll-casal`, `HubSlidePoll-llsc`)", ALLOWED, "Both encodings of the CAS."),
            ],
            tests=["FindingBoundedHubSlidePollTest.kt", "FindingBoundedHubSlidePollUpTo1Test.kt"],
            litmus=["HubSlidePoll.java.litmus", "HubSlidePoll-casal.litmus", "HubSlidePoll-llsc.litmus"],
            logs=["FindingBoundedHubSlidePollTest.jmm.log", "FindingBoundedHubSlidePollUpTo1Test.jmm.log"],
        ),
        dict(
            key="sentinel-rulemanager-publication", slug="sentinel", section="C2", cls="BUG-JMM-WEAK",
            title="Sentinel `RuleManager.getRules` can return no rules while a rule push replaces one rule by another",
            one_line="The new rule map is filled and then published through a plain field under `synchronized`; "
                     "request threads read it without the lock and can see the map before its last bucket.",
            structure="com.alibaba.csp.sentinel.slots.block.RuleManager",
            version="com.alibaba.csp:sentinel-core:1.8.10",
            confidence="high for the model; on ARM only where the monitor's CAS is not an LSE atomic",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86; allowed by JAM21; the Arm model allows it when the monitor is entered with an "
                           "LL/SC pair, not with LSE `CASAL`",
            upstream="Not found; the file is the same on the `1.8` branch. Up to 1.8.6 the rule map was a volatile field.",
            summary="""
“Load FlowRules, former rules will be replaced.” While a push replaces the rule of a resource, a request can
find neither the former nor the new rule and is not flow-controlled. `updateRules` builds a new `HashMap` and
stores it into the plain field `simpleRules` inside `synchronized`; `getRules` reads the field with no lock.
The monitor orders nothing for a reader that does not take it, so the reader may see the new map before the
stores that filled it. This is a regression of the refactoring that introduced `RuleManager` in 1.8.7.
""",
            lead_note="""
Confirmed from the source (`RuleManager.java` lines 32–35, 88–92, 173–177) and by re-running the litmus files.
The read the checker picked (the list's `size`) is protected on AArch64 by the barrier HotSpot emits at the end
of the `HashMap.Node` constructor; the variant that survives is the last bucket store, which comes after that
barrier and is separated from the publication only by the monitor's CAS.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass the scenario, `jmm` fails it (`classic` run by the lead)."),
                ("JAM21 with herd7 (`RuleManagerPublish.java.litmus`)", ALLOWED, "Unsafe publication through a plain field."),
                ("Arm architecture model, monitor entered with `LDAXR`/`STLXR`", ALLOWED, "`RuleManagerPublish-arm-llsc.litmus`."),
                ("Arm architecture model, monitor entered with `CASAL`", NOT_POSSIBLE, "`RuleManagerPublish-arm-casal.litmus`."),
            ],
            tests=["RuleManagerTests.kt", "SentinelSupport.kt"],
            litmus=["RuleManagerPublish.java.litmus", "RuleManagerPublish-arm-llsc.litmus", "RuleManagerPublish-arm-casal.litmus"],
            logs=["RuleManagerPublicationTest.jmm.log"],
        ),
        dict(
            key="ktor-cached-pipeline", slug="ktor", section="F1", cls="BUG-JMM-WEAK",
            title="Ktor routing: the first two requests of a route can race on its cached pipeline, and one of them skips the handler",
            one_line="`RoutingNode.buildPipeline` publishes the pipeline through a plain field right after a volatile "
                     "write; a reader of the plain field is not ordered after that write and sees a stale interceptor list.",
            structure="io.ktor.server.routing.RoutingNode.cachedPipeline / io.ktor.util.pipeline.Pipeline",
            version="io.ktor:ktor-utils-jvm:3.6.1 (ktor-server-core 3.6.1 read; its `RoutingNode` replaced by a stand-in)",
            confidence="medium: the real `Pipeline` under the checker, the routing node as a stand-in with the same accesses",
            checks=checkers("n/a (litmus)", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86; allowed by JAM21 and by the Arm architecture model",
            upstream="Not found on GitHub (the project's issue tracker was not searched); the field is still plain on `main`.",
            summary="""
The source says: “We don't need synchronisation here … it's ok to execute with outdated pipeline.” The plain
field does allow a request to use an *outdated* pipeline — and also a half-visible one. The builder merges
the ancestors' pipelines, which caches an empty interceptor list, then installs the route's handler, which
resets that cache with a volatile write, and then stores the pipeline into `cachedPipeline`. A second request
that reads the plain field may see the new pipeline while the last volatile write is not yet visible to it:
it executes the cached empty list, and “a handler … which is called when the route is selected for a call”
is not called. Under sequential consistency the handler runs in every execution (exhaustive); under the
relaxed model there are executions in which the second request runs no interceptor at all.
""",
            lead_note="""
Confirmed from the sources (`RoutingNode.kt` lines 45–48 and 102–132 of ktor-server-core 3.6.1, `Pipeline.kt`
lines 54 and 72–74) and by re-running the litmus files. The test uses the real `Pipeline` and an 18-line
stand-in for the routing node, because the node needs a running application; the exploration under the
relaxed model was cut short by checker errors after it had found the outcome. A weaker variant, in which a
plain counter of the pipeline is read as its default, may be masked on HotSpot by the barrier at the end of
constructors that write final fields; the handler variant has no allocation between the two stores.
""",
            matrix=[
                ("Lincheck litmus under `sc` / `jmm`", FAIL, "`sc`: the handler runs in 4 of 4 executions; `jmm`: executions in which it does not."),
                ("JAM21 with herd7 (`CachedPipelineStaleVolatileTwoWrites.java.litmus`)", ALLOWED, "Two volatile writes, then a plain publication."),
                ("Arm architecture model (`CachedPipelineStaleVolatileTwoWritesArm.litmus`)", ALLOWED, "`STLR; STLR; STR` against `LDR; LDAR; LDAR`."),
                ("Arm architecture model, full barrier after the volatile store", NOT_POSSIBLE, "`CachedPipelineStaleVolatileDmb.litmus`."),
            ],
            tests=["FindingCachedPipelinePublicationTest.kt", "CachedPipelinePublicationLitmusTest.kt"],
            litmus=["CachedPipelineStaleVolatileTwoWrites.java.litmus", "CachedPipelineStaleVolatileTwoWritesArm.litmus",
                    "CachedPipelineStaleVolatileDmb.litmus", "CachedPipelinePlain.java.litmus", "CachedPipelinePlainArm.litmus"],
            logs=["FindingCachedPipelinePublicationTest.jmm.log"],
        ),
        dict(
            key="druid-expreval-asstring", slug="druid", section="F1", cls="BUG-JMM-WEAK",
            title="Druid `ExprEval.asString()` can return `null` for the shared boolean results `TRUE` and `FALSE`",
            one_line="A two-field cache in plain fields — value first, then the “cached” flag — on two static instances "
                     "that every query thread shares.",
            structure="org.apache.druid.math.expr.ExprEval (LongExprEval.TRUE / FALSE)",
            version="org.apache.druid:druid-processing:37.0.0 (unchanged in 39.0.0)",
            confidence="high for the model; medium that it counts as a bug; low for ARM hardware",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86; allowed by JAM21 and by the Arm architecture model",
            upstream="The race was acknowledged for cached constants, which are no longer shared; the static `TRUE`/`FALSE` of "
                     "the same change were not touched (the agent's reading of pull requests #15552 and #15694).",
            summary="""
`asString()` is `if (!stringValueCached) { stringValue = …; stringValueCached = true; } return stringValue;`
on two plain fields. A second thread can see the flag without the value — the writer's two stores, or the
reader's two loads, taking effect out of order — and return `null` where every sequential execution returns
the string. `ExprEval` is not documented as thread-safe, but `ExprEval.ofLongBoolean` hands the same two
static instances to all threads: the logical operators, `like` and `regexp_like` return them, and `concat`
and expression dimension selectors call `asString()` on them. Expressions themselves are documented as
immutable and shareable.
""",
            lead_note="""
Confirmed from the source (`ExprEval.java` lines 374–379, 684–689, 732–743, 902–905) and by re-running the
litmus files; with a volatile flag both models answer Never. The checker ran on a fresh instance of the same
class, not on the static one, and no end-to-end run through a shared expression was made.
""",
            matrix=[
                (sb, FAIL, "`classic` and `sc` pass, `jmm` fails."),
                ("JAM21 with herd7 (`ExprEvalAsString.java.litmus`)", ALLOWED, "`Never` with a volatile flag."),
                ("Arm architecture model (`ExprEvalAsStringArm.litmus`)", ALLOWED, "Two plain stores against a branch and two plain loads."),
            ],
            tests=["ExprEvalAsStringTest.kt"],
            litmus=["ExprEvalAsString.java.litmus", "ExprEvalAsStringVolatileFlag.java.litmus", "ExprEvalAsStringArm.litmus"],
            logs=["ExprEvalAsStringTest.jmm.log"],
        ),
        dict(
            key="questdb-mcsequence-cache", slug="questdb", section="F2", cls="BUG-JMM-WEAK",
            models_disagree=True,
            title="QuestDB `MCSequence`: a subscriber can claim a cursor through the plain `cache` field and read the slot before the publisher's write is visible",
            one_line="The models disagree on this one: the Arm model allows it when the CAS is an LL/SC pair, JAM21 "
                     "forbids it because of that CAS, and the JLS orders nothing here.",
            structure="io.questdb.mp.MCSequence (with MPSequence and RingQueue)",
            version="org.questdb:questdb:9.3.5 (the sequence classes are identical in 10.2.0)",
            confidence="medium-low: JAM21 forbids the outcome; the Arm model allows it only without LSE atomics",
            checks=checkers("PASS", "PASS", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86 and with LSE atomics; allowed by the Arm architecture model when the CAS is an "
                           "LL/SC pair; forbidden by JAM21",
            upstream="The reordering was raised in issue #1881 in 2022 and closed for lack of a reproduction (the agent's "
                     "reading); the code is unchanged.",
            summary="""
A subscriber of a multi-consumer sequence reads a slot value that nobody published: it consumed cursor 1 and
read the slot as it was before the publisher wrote it. `MCSequence.next()` reads `cache` with a plain read,
then `value` with a volatile read, and claims the cursor with a CAS of `value`; the caller then reads the
slot with plain reads. The subscriber learns that the cursor is published only through the plain read of
`cache`, which no happens-before edge connects to the publisher's writes. QuestDB's own regression test
`testDoneMemBarrier` asserts that subscribers never see such anomalies.

This is the one finding on which the two reference models disagree, and it is listed with that caveat.
JAM21 answers Never: it treats the successful CAS between the two plain reads as ordering them (with a
volatile read and a volatile write in place of the CAS it answers Sometimes). The Arm model answers Sometimes
for the code HotSpot emits on cores without LSE atomics — `LDR cache; LDAR value; LDAXR/STLXR; LDR slot`, where
nothing orders the first load before the last — and Never with `CASAL`.
""",
            lead_note="""
Confirmed from the source (`MCSequence.java` lines 66–88) and by re-running the litmus files. Reading `cache`
with an acquire read makes both models answer Never. Whether a core really satisfies the slot load before
the earlier `cache` load across an exclusive pair is a hardware question this study cannot answer.
""",
            matrix=[
                (sb, FAIL, "`sc` passes both scenarios, `jmm` fails them; `classic` passes the two-thread one (run by the lead)."),
                ("JAM21 with herd7 (`McCacheRelay2.java.litmus`)", NOT_POSSIBLE, "The CAS between the two plain reads orders them in this model."),
                ("JAM21, volatile read and write instead of the CAS", ALLOWED, "`McCacheRelay2VolReadVolWrite.java.litmus`."),
                ("Arm architecture model, CAS as `LDAXR`/`STLXR`", ALLOWED, "`McCacheRelay2-llsc.litmus`."),
                ("Arm architecture model, CAS as `CASAL`", NOT_POSSIBLE, "`McCacheRelay2-casal.litmus`."),
                ("Acquire read of `cache`", NOT_POSSIBLE, "`McCacheRelay2AcquireTwin`: Never in both models."),
            ],
            tests=["SeqMcCacheRelayTest.kt", "QuestdbRings.kt"],
            litmus=["McCacheRelay2.java.litmus", "McCacheRelay2VolReadVolWrite.java.litmus", "McCacheRelay2-llsc.litmus",
                    "McCacheRelay2-casal.litmus", "McCacheRelay2AcquireTwin.java.litmus"],
            logs=["SeqMcCacheRelayTest.jmm.log"],
        ),
        dict(
            key="hdr-packed-context-publication", slug="hdrhistogram", section="F2", cls="BUG-JMM-WEAK",
            title="HdrHistogram `ConcurrentPackedLongArray`: an `add` that races with a resize can be lost",
            one_line="The resized storage is published through a plain field; a writer that reads it may add to a leaf "
                     "before the resizer's ordered “zero” store of that leaf is visible.",
            structure="org.HdrHistogram.packedarray.ConcurrentPackedLongArray",
            version="org.hdrhistogram:HdrHistogram:2.2.2",
            confidence="high for the models; low for ARM hardware (the window is a few instructions)",
            checks=checkers("PASS", "TIMEOUT", "FAIL"), hardware_reproduced=False,
            evidence_short="impossible on x86; allowed by JAM21 and by the Arm architecture model, also with LSE atomics",
            upstream="Not found; the files are identical on `master`.",
            summary="""
“Lossless atomic accumulation in the presence of multiple writers.” When the storage is full, a writer builds a
new context, stores it into the field `arrayContext` with a plain write, flips the writer-reader phaser and
re-adds the old values. Another writer reads the field with a plain read. While building the context the
resizer zeroes each new leaf with `lazySet`; for the leaf it initialises last, only volatile reads lie between
that store and the plain publication. A writer can therefore see the new context, add 256 to the leaf with a
CAS that still reads the earlier value, and have its add overwritten by the late zero: `get(0)` returns 257
instead of 513. The phaser's own Javadoc example declares the swapped reference volatile.
""",
            lead_note="""
Confirmed from the source (`AbstractPackedLongArray.java` lines 22–32 for the plain field) and by re-running
the litmus files: the last-leaf shape is allowed by JAM21 and by the Arm model with and without LSE atomics,
and forbidden with a volatile reference. The agent's first test hits a leaf after whose zero store the resizer
still performs CASes; both models forbid that execution, and it is not used as evidence. The `sc` run of the
second scenario timed out; the classic checker passes it.
""",
            matrix=[
                ("Lincheck `classic` / `jmm`", FAIL, "`classic` passes the scenario, `jmm` fails it; `sc` timed out after 300 s."),
                ("JAM21 with herd7 (`PackedCtxLostAddLastLeaf.java.litmus`)", ALLOWED, "`Never` with a volatile reference (`PackedCtxLostAddVolatileCtx`)."),
                ("Arm architecture model (`PackedCtxLostAddLastLeaf-lse`, `-llsc`)", ALLOWED, "`DMB ISH; STR` … `LDAR` … `STR`, against `LDR; LDADDAL`."),
            ],
            tests=["FindingPackedArrayLastLeafLostAddTest.kt", "HdrSupport.kt"],
            litmus=["PackedCtxLostAddLastLeaf.java.litmus", "PackedCtxLostAddVolatileCtx.java.litmus",
                    "PackedCtxLostAddLastLeaf-lse.litmus", "PackedCtxLostAddLastLeaf-llsc.litmus"],
            logs=["FindingPackedArrayLastLeafLostAddTest.jmm.log"],
        ),
        # ---------------------------------------------------------------- plain interleaving -------------
        dict(
            key="zio-ringbuffer-offerall", slug="zio", section="F1", cls="BUG-SC",
            title="ZIO bounded `Queue`: `offerAll` can move the queue's tail backwards, after which every `offer` spins forever",
            one_line="The bulk offer reads `head` and `tail` one after the other and treats only “exactly zero free "
                     "slots” as full; a `poll` and an `offer` in between make the free count negative.",
            structure="zio.internal.RingBuffer (behind zio.Queue.bounded, dropping and sliding)",
            version="dev.zio:zio_2.13:2.1.27",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving; the classic checker also shows the resulting livelock",
            upstream="Not found; `RingBuffer.scala` on `series/2.x` is identical.",
            summary="""
A queue of capacity 2 holds two elements. One thread calls `offerAll` with one element; another polls one
element and offers a new one. If both of those complete between the two index reads of `offerAll`, it
computes `available = capacity − (tail − head) = −1`, takes `min(1, −1)` as the number of elements to
enqueue, skips the slot check because the range is empty, and its CAS moves `tail` from 3 back to 2.
The queue now reports one element while it stores two, and the damage is permanent: the next `offer` finds a
slot whose sequence number is ahead of `tail`, concludes that it is late, re-reads `tail` — and does that
forever. `zio.Queue.offerAll` reaches this code for every bounded queue of capacity two or more.
""",
            lead_note="""
Confirmed by re-deriving the interleaving, and the state after it, from the source (`RingBuffer.scala` lines
278–308 for `offerAll`, 208–224 for the spinning branch of `offer`), and the path from the public API
(`Queue.scala` lines 195–211, `MutableConcurrentQueue.scala` lines 30–32). No relaxed memory is involved: all
accesses are volatile. The window is two adjacent reads, so it is rare; the result is unrecoverable.
""",
            matrix=[(sb, FAIL, "All three checkers fail the scenario with the same results."),
                    ("Lincheck `classic`, scenario extended by one `offer`", FAIL, "“The execution has hung”: the last `offer` never returns.")],
            tests=["FindingRingBufferOfferAllTest.kt", "FindingRingBufferOfferAllHangTest.kt"],
            logs=["FindingRingBufferOfferAllTest.classic.log", "FindingRingBufferOfferAllHangTest.classic.log"],
        ),
        dict(
            key="neo4j-readonly-checker", slug="neo4j", section="F4", cls="BUG-SC",
            title="Neo4j `DatabaseReadOnlyChecker`: after a database is made read-only, `isReadOnly()` can keep answering `false`",
            one_line="The cached flag and the update id it belongs to are two volatile fields written one after the "
                     "other; two first checks that straddle a refresh can leave the old flag next to the new id.",
            structure="org.neo4j.dbms.database.readonly.DatabaseReadOnlyChecker.Default",
            version="org.neo4j:neo4j-common:2026.10.2",
            confidence="high", checks=checkers("FAIL", "FAIL (stub)", "FAIL (stub)"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker on the real classes",
            upstream="Not found. `synchronized` was removed from the method in 2021 (“Unsynchronize "
                     "DatabaseReadOnlyChecker isReadOnly”); the file on the default branch is identical.",
            summary="""
`isReadOnly()` recomputes its answer when the global update id has changed, then stores the answer and the id.
Thread 1 reads id 0 and computes `false`. The database is made read-only (id 1); thread 2 computes `true`
and stores it; thread 1 stores its stale `false` on top, then its id 0; thread 2 stores id 1 last. The cache
now says “checked at id 1: writable”, and every later call returns `false` without recomputing, until the
next refresh. The mirror image keeps a writable database read-only.

The comment above the method knows about a race — “a database checker will observe an earlier update, but a
later readOnly value … the race is benign” — but this is the opposite pairing, a later id with an earlier
value, and nothing falls through to a recomputation.
""",
            lead_note="""
Confirmed by re-deriving the interleaving from the source (`DatabaseReadOnlyChecker.java` lines 44–71). The
classic checker fails on the checker obtained from the real `DefaultReadOnlyDatabases`; the experimental
checker could only be run against a 15-line stub of that class, because the real one uses records and stream
lambdas it cannot handle (see Lincheck notes). The window is two first-time checks inside a few instructions
around a configuration change; how a running server is affected was not examined.
""",
            matrix=[("Lincheck `classic`, real `DefaultReadOnlyDatabases`", FAIL, "The trace is the interleaving above."),
                    ("Lincheck `classic` / `sc` / `jmm`, stub `ReadOnlyDatabases`", FAIL, "All three checkers, same results.")],
            tests=["ReadOnlyCheckerTests.kt", "ReadOnlyCheckerStubTest.kt"],
            logs=["FindingReadOnlyCheckerLostUpdateTest.classic.log"],
        ),
        dict(
            key="hikaricp-double-close", slug="hikaricp", section="F1", cls="BUG-SC",
            title="HikariCP: closing a connection handle a second time wipes the statement tracking of the connection's next borrower",
            one_line="`close()` clears the list of open statements before it checks whether the handle is already closed, "
                     "and that list is shared by all handles of the pooled connection.",
            structure="com.zaxxer.hikari.pool.ProxyConnection / PoolEntry.openStatements (FastList)",
            version="com.zaxxer:HikariCP:7.1.0",
            confidence="high", checks=checkers("FAIL", "checker error", "checker error"), hardware_reproduced=True,
            evidence_short="shown on a plain JVM in one thread (statement leak) and by the classic checker "
                           "(`ArrayIndexOutOfBoundsException`)",
            upstream="Not found as such. In [#1299](https://github.com/brettwooldridge/HikariCP/issues/1299) a commenter "
                     "(not the maintainer) answers “Yes” to whether a second `close()` is a no-op that cannot affect the next owner; #634 and #955 "
                     "report the stack trace of the second symptom and were closed without this cause; "
                     "#1604, a question about `close()` called from several threads, is open and unanswered since 2020.",
            summary="""
Owner 1 borrows a connection, closes it, and keeps the handle. Owner 2 borrows the same pooled connection and
creates a statement. Owner 1 closes its handle again — which JDBC defines as a no-op — and owner 2's statement
is no longer tracked: when owner 2 closes its connection, the statement stays open on the physical connection
until that is retired. No interleaving inside a method is needed; a single thread reproduces it.

`ProxyConnection.close()` begins with `closeStatements()` and only then tests whether the handle is closed.
For a closed handle the loop in `closeStatements()` is skipped, but its final `openStatements.clear()` runs,
and `openStatements` is one list per pooled connection, handed to every handle. The tracking methods are
`synchronized` on the handle, so the two owners do not exclude each other: if the stale `clear()` lands
inside owner 2's `statement.close()`, between finding the element and decrementing the size, the size becomes
−1 and `FastList.remove` throws `ArrayIndexOutOfBoundsException`.
""",
            lead_note="""
Confirmed from the source (`ProxyConnection.java` lines 186–232 and 239–256; `PoolEntry.java` lines 53, 71
and 101) and from the upstream issue, read through the GitHub API. The evidence is the classic checker and a
plain single-threaded run; the experimental checker cannot run a `HikariDataSource` (see Lincheck notes), so
there is no `sc`/`jmm` verdict, and none is needed: no relaxed memory is involved. The tests use stand-in
JDBC classes instead of a real driver.
""",
            matrix=[("Plain JVM, one thread", OBSERVED, "With the second `close()`: one statement left open; without it: none."),
                    ("Lincheck `classic`, two owners", FAIL, "Statement left open; and `ArrayIndexOutOfBoundsException: Index -1` out of `statement.close()`.")],
            tests=["FindingStaleCloseStatementLeakTest.kt", "FindingStaleCloseFastListTest.kt", "HuntStubs.kt"],
            logs=["FindingStaleCloseStatementLeakTest.classic.log", "FindingStaleCloseFastListTest.classic.log"],
        ),
        dict(
            key="clojure-range-truncated", slug="clojure", section="F1", cls="BUG-SC",
            title="Clojure: a non-integer `range` walked by two threads can end after its first 32 elements",
            one_line="`Range.forceChunk` publishes the chunk before the reference to the rest of the sequence; a thread "
                     "that arrives in between reads “no more elements” and caches it.",
            structure="clojure.lang.Range",
            version="org.clojure:clojure:1.12.6",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving of volatile accesses, shown by the classic checker",
            upstream="The identical race was fixed in the sibling `LongRange` in 2016 (CLJ-1914, “Avoid race in concurrent "
                     "range realization”) by swapping the two assignments; `Range` was not touched and is identical on master.",
            summary="""
`(range 0.0 33.0)` has 33 elements. Two threads walk the same fresh sequence object: one counts 33, the other
32 — and every later walk through the second path keeps returning 32. Sequences are documented as
“persistent and immutable … thread safe”.
`forceChunk()` assigns `_chunk` and then `_chunkNext`. All other methods test `_chunk != null` to decide that
the chunk has been realized and then read `_chunkNext`, where `null` means that the sequence ends here. Both
fields are volatile, so no memory-model effect is involved: a thread only has to run between the two
assignments. `next()` then stores the truncated successor in `_next`, which makes the loss permanent for that
sequence object. Integer ranges use `LongRange`, where upstream fixed this race by assigning `_chunkNext` first.
""",
            lead_note="""
Confirmed from the source (`Range.java` lines 31–33 and 111–165) and from the upstream commit, whose patch was
read through the GitHub API: it swaps the two assignments in `LongRange.forceChunk()` and adds a regression
test that uses an integer range only.
The classic checker passes the scenario with its default settings, because the 32-iteration loop that fills
the chunk forces thread switches before the racing writes; with the loop bound raised to 40 it fails.
""",
            matrix=[(sb, FAIL, "All three checkers fail the scenario (`classic` with `loopIterationsBeforeThreadSwitch(40)`).")],
            tests=["FindingRangeTruncatedTest.kt", "ClojureSupport.kt"],
            logs=["FindingRangeTruncatedTest.classic.log"],
        ),
        dict(
            key="rocketmq-adaptive-lock", slug="rocketmq", section="F1", cls="BUG-SC",
            title="RocketMQ `AdaptiveBackOffSpinLockImpl`: two threads can be inside the critical section when the lock switches its implementation",
            one_line="`lock()` checks the gate before it announces itself; a thread in between is invisible to the swap, "
                     "locks the old lock, and everyone else gets the new one.",
            structure="org.apache.rocketmq.store.lock.AdaptiveBackOffSpinLockImpl",
            version="org.apache.rocketmq:rocketmq-store:5.5.1",
            confidence="high; the lock is opt-in (`useABSLock`, off by default)",
            checks=checkers("FAIL", "not run", "not run"), hardware_reproduced=None,
            evidence_short="plain interleaving of volatile accesses, shown by the classic checker",
            upstream="Not found; the file is identical on `develop`, and the protocol is unchanged since the lock was added in 5.3.2.",
            summary="""
The adaptive lock in front of the commit-log append switches between a spin lock and a `ReentrantLock`.
`swap()` closes a gate, waits until no thread is counted as inside — “Ensures that no threads are in contention
locks as well as in critical zones” — replaces the lock and reopens the gate. `lock()` waits for the gate and
*then* increments the counter. A thread that has passed the gate and not yet incremented is not counted: the
swap proceeds, the thread locks the old implementation, and any other thread acquires the new one while it is
still inside. Its `unlock()` then releases the wrong lock: `IllegalMonitorStateException` when the new one is
the `ReentrantLock`, or — read, not run — an unconditional release of a spin lock somebody else holds.
The exception also skips the counter's decrement, after which the next swap waits forever with the gate closed.
""",
            lead_note="""
Confirmed from the source (`AdaptiveBackOffSpinLockImpl.java` lines 80–100 and 140–166). The agent showed the
exception in two scenarios; its test for the loss of mutual exclusion was compiled but not run, and the lead
ran it: the second thread finds the first inside the critical section. The experimental checker was not run on
this class, because `lock()` reads the wall clock; no relaxed memory is involved.
""",
            matrix=[("Lincheck `classic`: `lock(); …; unlock()` in two threads", FAIL, "`IllegalMonitorStateException` out of `unlock()`."),
                    ("Lincheck `classic`: threads counted inside the critical section (lead run)", FAIL,
                     "`enterCriticalSection(): 0` against `swap(); enterCriticalSection(): 1`.")],
            tests=["AdaptiveLockUnlockSwapTest.kt", "AdaptiveLockSwapTest.kt", "AdaptiveLockTwoInsidePollTest.kt"],
            logs=["AdaptiveLockTwoInsidePollTest.classic.log", "AdaptiveLockUnlockSwapTest.classic.log"],
        ),
        dict(
            key="hdr-packed-array-livelock", slug="hdrhistogram", section="F1", cls="BUG-SC",
            title="HdrHistogram `ConcurrentPackedLongArray.increment` never returns when two threads consolidate the same tree node",
            one_line="A retry loop whose flag is reset outside the loop: once a competing thread has zeroed the slot, "
                     "the loser's `success` stays `false` forever.",
            structure="org.HdrHistogram.packedarray.ConcurrentPackedLongArray (AbstractPackedArrayContext.consolidateEntry)",
            version="org.hdrhistogram:HdrHistogram:2.2.2",
            confidence="high", checks=checkers("FAIL (hung)", "FAIL (hung)", "FAIL (hung)"), hardware_reproduced=None,
            evidence_short="plain interleaving; all three checkers report the hang",
            upstream="Not found; the file is identical on `master`.",
            summary="""
`increment(0)` twice, then `increment(0)` in parallel with `increment(8)`, and the second never returns. Index 8
needs a new leaf under a tree node that the other walk passes; expanding the node leaves a previous version
that the expanding thread and walking threads may all consolidate — the class comment allows that explicitly.
The copy loop reads a slot of the previous version, copies it, and zeroes it with a CAS:
`do { idx = get(slot); if (idx != 0) { …; success = cas(slot, idx, 0); } } while (!success);`
with `success = true` set before the loop. If another consolidator zeroes the slot first, the CAS fails; every
later read returns 0, the `if` is skipped, and `success` is never assigned again. The array promises that a
thread incurs “no more than a capped fixed number” of non-wait-free operations. Read, not run: through
`PackedConcurrentHistogram` the spinning writer would also block every later interval sample of a `Recorder`.
""",
            lead_note="Confirmed from the source (`AbstractPackedArrayContext.java` lines 455–471). All accesses are volatile.",
            matrix=[(sb, FAIL, "All three checkers report “The execution has hung”.")],
            tests=["FindingPackedArrayExpandLivelockTest.kt", "HdrSupport.kt"],
            logs=["FindingPackedArrayExpandLivelockTest.classic.log"],
        ),
        dict(
            key="hdr-shift-loses-record", slug="hdrhistogram", section="F3", cls="BUG-SC",
            title="HdrHistogram `ConcurrentHistogram`: a `recordValue` that races with `shiftValuesLeft` is counted in no bucket",
            one_line="The writer reads the volatile field `activeCounts` three times in one expression and can combine "
                     "the old array with the new offset.",
            structure="org.HdrHistogram.ConcurrentHistogram",
            version="org.hdrhistogram:HdrHistogram:2.2.2",
            confidence="high for the integer API as tested",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found as such; issue #117 (open since 2017) reports a symptom a lost count would produce, and the "
                     "maintainer wrote there that more than one race was probably left (the agent's reading).",
            summary="""
“A ConcurrentHistogram guarantees lossless recording of values into the histogram even when the histogram is
updated by multiple threads, and supports auto-resize and shift operations that may result from or occur
concurrently with other recording operations.” After the race the total count is 3 and the buckets hold 2.
`activeCounts.atomicIncrement(normalizeIndex(index, activeCounts.getNormalizingIndexOffset(), activeCounts.length()))`
takes the receiver before the shift swaps the arrays and the offset after it; the increment lands in a slot
of the old array that the shift then overwrites. A second race in the same pair of operations leaves the
maximum below a recorded value (`FindingShiftStaleMaxTest`): the maximum is updated outside the writer
critical section, and the shift resets it before shifting.
""",
            lead_note="""
Confirmed from the sources (`ConcurrentHistogram.java` lines 114–118 and 226–231, `AbstractHistogram.java`
lines 557–566 and 887–896).
""",
            matrix=[(sb, FAIL, "All three checkers fail both scenarios with the same results.")],
            tests=["FindingShiftLosesRecordTest.kt", "FindingShiftStaleMaxTest.kt", "HdrSupport.kt"],
            logs=["FindingShiftLosesRecordTest.classic.log", "FindingShiftStaleMaxTest.classic.log"],
        ),
        dict(
            key="redisson-semaphore-lost-wakeup", slug="redisson", section="F1", cls="BUG-SC",
            title="Redisson: a release message can miss an asynchronous waiter, and `RSemaphore.acquireAsync()` waits although a permit is available",
            one_line="The pub/sub handler looks at the listener queue *before* it sets the latch; a waiter that queues "
                     "its listener in between is never run.",
            structure="org.redisson.RedissonLockEntry / org.redisson.pubsub.SemaphorePubSub (same two statements in LockPubSub)",
            version="org.redisson:redisson:4.8.0",
            confidence="high for the interleaving; medium-high for the stranded future (no server in the test)",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="This interleaving not found. The neighbouring case was fixed in 2024 "
                     "([#5762](https://github.com/redisson/redisson/issues/5762), “miss release messages and wait a defined "
                     "timeout before a next attempt or hang”); the files are unchanged on `master`.",
            summary="""
“Acquires a permit. Waits if necessary until a permit became available.” After a failed attempt the waiter
does `if (latch.tryAcquire()) retry(); else entry.addListener(retry)`, and `addListener` queues the listener
and re-checks the latch. The message handler does `tryRunListener(); latch.release(n)`. If the handler polls
the still empty queue, the waiter then runs all three of its steps, and only then the handler releases the
latch, the result is a latch with a permit and a queued listener that nothing will run until another message
arrives. `RSemaphore.acquireAsync()` has no timer on this path; `RLock.lockAsync()` falls back to a timer
bounded by the lease time. Swapping the handler's two statements would close the window.
""",
            lead_note="""
Confirmed from the source (`SemaphorePubSub.java` lines 39–43, `RedissonLockEntry.java` lines 60–72,
`RedissonSemaphore.java` lines 225–231) and the upstream issue. The test drives the real entry and handler;
the effect on a semaphore backed by a server is read from the callers.
""",
            matrix=[(sb, FAIL, "All three checkers fail the scenario with the same results."),
                    ("Control: the handler's two statements swapped (latch first)", PASS,
                     "Passes under `jmm`; exhaustive, 16 executions.")],
            tests=["LockEntryHandoffTests.kt", "RedissonFindingsSuite.kt"],
            logs=["by-class/org.redisson.pubsub.FindingLockEntryLostWakeupTest.classic.log"],
        ),
        dict(
            key="sentinel-rulemanager-exception", slug="sentinel", section="C3", cls="BUG-SC",
            title="Sentinel `RuleManager.getRules` throws `NullPointerException` or `UnsupportedOperationException` on request threads",
            one_line="The cache of regex rule matches is a plain `HashMap` field that is read outside the lock, written "
                     "inside it and replaced by an immutable empty map when a push removes all regex rules.",
            structure="com.alibaba.csp.sentinel.slots.block.RuleManager",
            version="com.alibaba.csp:sentinel-core:1.8.10",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; the file is the same on the `1.8` branch.",
            summary="""
`getRules` checks `regexCacheRules.containsKey(resource)` and then calls `get` on the field again, without a
lock. Three interleavings break it:

- a rule push that removes all regex rules swaps in `Collections.emptyMap()` between the two calls: `get`
  returns `null` and `addAll(null)` throws;
- a request that passed the `regexRules.isEmpty()` check before such a push goes on to `put` into the
  immutable empty map;
- with no push at all, another request resolves a new resource, the cache grows, and `HashMap.resize` empties
  the old table between `containsKey` and `get`.
""",
            lead_note="""
Confirmed from the source (`RuleManager.java` lines 88–107 and 172–180). The first two fail under all three
checkers; the third fails under `sc` and `jmm`, and its pass under the classic checker is inconclusive (see
the Lincheck notes on loops in the initial part).
""",
            matrix=[(sb, FAIL, "All three checkers fail the minimized scenario."),
                    ("Resize variant: `sc` / `jmm`", FAIL, "Two requests, no push.")],
            tests=["RuleManagerTests.kt", "SentinelSupport.kt"],
            logs=["FindingRuleManagerRegexCacheNpeTest.classic.log"],
        ),
        dict(
            key="grpc-okhttp-idle-manager", slug="grpc", section="F1", cls="BUG-SC",
            title="gRPC OkHttp server: the max-connection-idle timer can close a connection with an active call — or never fire again",
            one_line="`MaxConnectionIdleManager` keeps plain state for a single thread, as in the Netty transport; the OkHttp "
                     "server runs its timer task on a shared scheduler thread without the transport lock.",
            structure="io.grpc.internal.MaxConnectionIdleManager as used by io.grpc.okhttp.OkHttpServerTransport",
            version="io.grpc:grpc-core:1.85.1 (grpc-okhttp 1.85.1 read, not run)",
            confidence="high that the interleavings exist; medium for practical impact",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker on the real manager with the transport's calls written out",
            upstream="Not found; both files are unchanged on `master`.",
            summary="""
`ServerBuilder.maxConnectionIdle`: “connections being idle for longer than which will be gracefully
terminated”. Two interleavings of the timer task with the transport break that in opposite directions:

- **An active connection is closed.** The task sees the connection idle, re-arms itself and then clears
  `shutdownDelayed`. A stream that starts in between sets `shutdownDelayed = true`, which the task overwrites;
  the re-armed task then finds “not delayed” and sends GOAWAY although a call is active.
- **An idle connection is never closed.** The task sees the connection active and exits, leaving re-arming to
  `onTransportIdle`. `onTransportIdle` re-arms only if the task's future is done — which it is not while the
  task body is still returning. Neither side arms a timer.

In grpc-netty the same class runs on the channel's event loop together with the transport, so the race does
not exist there.
""",
            lead_note="""
Confirmed from the source of the manager (`MaxConnectionIdleManager.java` lines 39–110) and from the call
sites in `OkHttpServerTransport.java` at tag `v1.85.1` (line 254 for the scheduler; lines 464–467, 816–819
and 1094–1097 for the calls under the transport lock, which the timer task does not take).
The tests drive the real manager with a hand-written scheduler and future; `OkHttpServerTransport` and a real
`ScheduledThreadPoolExecutor` were not run.
""",
            matrix=[(sb, FAIL, "All three checkers fail both scenarios with the same results.")],
            tests=["MaxConnectionIdleOkHttpTests.kt"],
            logs=["MaxConnectionIdleActiveCloseTest.classic.log", "MaxConnectionIdleLostTimerTest.classic.log"],
        ),
        dict(
            key="cassandra-queue-remove", slug="cassandra", section="F3", cls="BUG-SC",
            title="`ManyToOneConcurrentLinkedQueue.remove(Object)` racing with `offer` loses that offer and every later one",
            one_line="Removing the last node while a producer links behind it detaches the tail from the head: all "
                     "following offers succeed and are never seen by `poll`.",
            structure="org.apache.cassandra.net.ManyToOneConcurrentLinkedQueue",
            version="org.apache.cassandra:cassandra-all:5.0.9",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker on real memory",
            upstream="Not found; unchanged on trunk. Cassandra's own code calls only `remove()`, but it hands this queue "
                     "to its Netty event loops (`SocketFactory.java` lines 105–111 and 130–136), and Netty's "
                     "`SingleThreadEventExecutor.execute` calls `taskQueue.remove(task)` from the submitting thread when "
                     "the loop is shutting down — so the race is reachable, at shutdown only.",
            summary="""
`remove(Object)` reads `next.next` of the node it is about to unlink, then rewrites two links. If a producer
appends behind that node in between, the new node — and the tail pointer that moved to it — are cut off from
the head. From then on every `offer` returns `true` and appends to the detached chain.
""",
            lead_note="""
Confirmed by re-deriving the interleaving from the source (`ManyToOneConcurrentLinkedQueue.java` lines 126–148
and 195–230) and from the classic checker's trace. No relaxed memory is involved.
""",
            matrix=[(sb, FAIL, "All three checkers fail the scenario; the classic checker prints the interleaving.")],
            tests=["FindingManyToOneRemoveLosesOffersTest.kt"],
            logs=["org.apache.cassandra.net.FindingManyToOneRemoveLosesOffersTest.classic.log"],
        ),
        dict(
            key="reactor-unicast-npe", slug="reactor", section="F3", cls="BUG-SC",
            title="`Sinks.many().unicast().onBackpressureError()`: `tryEmit*` throws `NullPointerException` on a concurrent cancel or subscribe",
            one_line="The sink's state and its subscriber reference are two volatile fields updated in two steps; "
                     "an emitter can read `SUBSCRIBED` and then a `null` subscriber.",
            structure="reactor.core.publisher.SinkManyUnicastNoBackpressure",
            version="io.projectreactor:reactor-core:3.8.8",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker with line-exact traces",
            upstream="Not found; `main` is identical to 3.8.8.",
            summary="""
`subscribe` moves the state to `SUBSCRIBED` before it stores the subscriber; `cancel` moves it to `CANCELLED`
before it clears the subscriber. `tryEmitNext` and `tryEmitComplete` read the state and the subscriber
separately. The source asserts “actual subscriber can not be null in SUBSCRIBED state” — an assertion that
only runs with `-ea` and does not hold.
""",
            lead_note="""
Confirmed from the source (`SinkManyUnicastNoBackpressure.java` lines 77–90, 99–104, 112–130, 166–180).
""",
            matrix=[(sb, FAIL, "All three checkers fail both scenarios (cancel, subscribe).")],
            tests=["FindingSinkUnicastCancelNpeTest.kt", "FindingSinkUnicastSubscribeNpeTest.kt", "SinkSupport.kt"],
            logs=["FindingSinkUnicastCancelNpeTest.classic.log"],
        ),
        dict(
            key="netty-skiplist-contains", slug="netty", section="F2", cls="BUG-SC",
            title="`ConcurrentSkipListIntObjMultimap.containsKey` reports a key as absent although it is mapped during the whole call",
            one_line="The multimap inserts an equal key in front of the existing node, but the lookup inherited from "
                     "`ConcurrentSkipListMap` steps over a deleted node without looking back.",
            structure="io.netty.util.concurrent.ConcurrentSkipListIntObjMultimap",
            version="io.netty:netty-common:4.2.21.Final",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; identical on branch 4.2. Netty's allocator does not call `get`/`containsKey` on it.",
            summary="""
Key 1 is mapped to `{1}`, then `{2, 1}`, then `{2}` — never to nothing — and a concurrent `containsKey(1)`
returns `false`. In the JDK original a key has one node; here a second node for the same key is linked in
front of the first, so a reader standing on the old node when it is removed walks past the new one.
""",
            lead_note="""
Confirmed from the source (`ConcurrentSkipListIntObjMultimap.java` lines 568–580 and 644–660) and the classic trace.
""",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingSkipListContainsKeyTest.kt"],
            logs=["FindingSkipListContainsKeyTest.classic.log"],
        ),
        dict(
            key="resilience4j-window-of-one", slug="resilience4j", section="F3", cls="BUG-SC",
            title="`LockFreeFixedSizeSlidingWindowMetrics` with a window of one: the second `record` throws `NullPointerException`",
            one_line="A single thread is enough. A circuit breaker configured with a count-based lock-free window of "
                     "size 1 fails on its second call.",
            structure="io.github.resilience4j.core.metrics.LockFreeFixedSizeSlidingWindowMetrics",
            version="io.github.resilience4j:resilience4j-core:2.4.0",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="sequential; also shown through the public `CircuitBreaker` API without any checker",
            upstream="Not found for the count-based class. The time-based sibling had the same problem and was closed by rejecting size 1.",
            summary="""
With one node in the window, `head.next` is `null`; after appending the new node the code moves the head to
that `null` and the next call dereferences it. The configuration is legal: “The slidingWindowSize must be
greater than 0”. Found because the checker's very first single-threaded scenario failed.
""",
            lead_note="""
Confirmed from the source (`LockFreeFixedSizeSlidingWindowMetrics.java` lines 86–125) and the Javadoc of
`CircuitBreakerConfig` (line 636). The test's `publicApiReproducer` method shows it without Lincheck.
""",
            matrix=[(sb, FAIL, "All three checkers fail a one-thread scenario."),
                    ("Public API reproducer", OBSERVED, "`CircuitBreakerStateMachine.onSuccess` throws on the second call.")],
            tests=["FindingLockFreeCountWindowOfOneTest.kt"],
            logs=["FindingLockFreeCountWindowOfOneTest.classic.log"],
        ),
        dict(
            key="resilience4j-ratelimiter-config", slug="resilience4j", section="F2", cls="BUG-SC",
            title="`AtomicRateLimiter`: concurrent `changeLimitForPeriod` and `changeTimeoutDuration` lose one of the two changes",
            one_line="Each method builds the new configuration from a snapshot taken outside its update loop and "
                     "installs it whole.",
            structure="io.github.resilience4j.ratelimiter.internal.AtomicRateLimiter",
            version="io.github.resilience4j:resilience4j-ratelimiter:2.4.0",
            confidence="high", checks=checkers("PASS (missed)", "checker error", "not run"), hardware_reproduced=True,
            evidence_short="lost update in 1.65% of 143.9 M jcstress samples on x86-64",
            upstream="Not found; the code is identical on master.",
            summary="""
A classic lost update, visible on any hardware. Neither Lincheck checker shows it — the classic one has no
switch point at `updateAndGet`, the experimental one stops on an internal error (see Lincheck notes) — so the
evidence is the source and a jcstress run.
""",
            lead_note="""
Confirmed from the source (`AtomicRateLimiter.java` lines 88–110) and the jcstress log: `2, 7` in 1,173,709
samples and `5, 0` in 1,202,757, against `5, 7` in 141,553,262.
""",
            matrix=[("jcstress on x86-64", OBSERVED, "2,376,466 of 143,929,728 samples lose one change."),
                    ("Lincheck `classic`", PASS, "False negative: no switch point at `updateAndGet`.")],
            tests=["FindingRateLimiterConfigLostUpdateTest.kt"], jcstress=["RateLimiterConfigLostUpdate.java"],
        ),
        dict(
            key="spring-subscriber-close", slug="spring", section="F3", cls="BUG-SC",
            title="`SubscriberInputStream.close()` during a blocked single-byte `read()` never cancels the subscription",
            one_line="`close()` leaves the cancellation to the blocked reader; the array `read` does it, the "
                     "single-byte `read` does not.",
            structure="org.springframework.core.io.buffer.SubscriberInputStream",
            version="org.springframework:spring-core:7.0.10",
            confidence="high", checks=checkers("FAIL", "not run", "not run"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; unchanged on `main`.",
            summary="""
The documentation promises: “If the InputStream is closed, the Flow.Subscription is cancelled, and stored
buffers released.” When `close()` cannot take the lock because a reader is parked, it only wakes the reader.
The `CLOSED` branch of `read(byte[], int, int)` cancels the subscription; the `CLOSED` branch of `read()` lacks
that line, so the publisher keeps emitting into a stream that discards everything.
""",
            lead_note="""
Confirmed from the source (`SubscriberInputStream.java` lines 220–223 against 271–275, and 349–361).
""",
            matrix=[("Lincheck `classic`", FAIL, "One context switch.")],
            tests=["FindingSubscriberCloseNoCancelTest.kt"],
            logs=["FindingSubscriberCloseNoCancelTest.classic.log"],
        ),
        dict(
            key="skywalking-lost-shutdown", slug="skywalking", section="F4", cls="BUG-SC",
            title="DataCarrier: a `close()` that follows `begin()` quickly is lost and the consumer thread never stops",
            one_line="The consumer thread sets its own `running` flag to `true` as its first statement, overwriting a "
                     "shutdown that arrived before it got there.",
            structure="org.apache.skywalking.oap.server.library.datacarrier.consumer.ConsumerThread",
            version="org.apache.skywalking:library-datacarrier-queue:10.1.0",
            confidence="high", checks=checkers("n/a (litmus)", "FAIL", "not run"), hardware_reproduced=True,
            evidence_short="196 of 200 runs with real threads on this machine",
            upstream="Not found.",
            summary="""
`DataCarrier.consume(…)` followed by `shutdownConsumers()` — “shutdown all consumer threads, if consumer
threads are running” — leaves the thread polling forever when the two calls are close together, because
starting a thread takes longer than reaching `close()`.
""",
            lead_note="""
Confirmed from the source (`ConsumerThread.java`: `running = true` is the first statement of `run()`, `shutdown()`
sets it to `false`) and the stress log (`FindingLostShutdownTest.stress.log`).
""",
            matrix=[("Real threads, no checker", OBSERVED, "Shutdown lost in 196 of 200 runs."),
                    ("Lincheck litmus under `sc`", FAIL, "First explored execution.")],
            tests=["FindingLostShutdownTest.kt"], logs=["FindingLostShutdownTest.sc.log"],
        ),
        dict(
            key="skywalking-buffer-lost-element", slug="skywalking", section="F1", cls="BUG-SC",
            title="DataCarrier `Buffer.save` returns `true` for more elements than the ring holds; one is never obtained",
            one_line="“Is the slot free?” and “take the slot” are two steps, and the index wraps around.",
            structure="org.apache.skywalking.apm.commons.datacarrier.buffer.Buffer",
            version="org.apache.skywalking:apm-datacarrier:8.8.1 (same file in library-datacarrier-queue 8.9.0–9.6.0 and in apache/skywalking-java)",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found. The class left the OAP server in 9.7.0; the agent repository still has it.",
            summary="""
A producer is told `true` — “The data will be consumed” is what a `true` stands for — and its element is
silently overwritten by another producer that was handed the same index after a wrap-around.
""",
            lead_note="Confirmed from the source (`Buffer.save`: `i = index.getAndIncrement(); if (buffer[i] != null) …; buffer[i] = data`) "
                      "and the classic trace.",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingBufferLostElementTest.kt"], logs=["FindingBufferLostElementTest.classic.log"],
        ),
        dict(
            key="skywalking-pool-factory", slug="skywalking", section="F3", cls="BUG-SC",
            title="`ConsumerPoolFactory.get` returns `null` for a registered pool while another pool is being created",
            one_line="A `HashMap` is written under `synchronized` and read without it; a reader meets the table "
                     "mid-resize.",
            structure="org.apache.skywalking.oap.server.library.datacarrier.consumer.ConsumerPoolFactory",
            version="org.apache.skywalking:library-datacarrier-queue:10.1.0",
            confidence="high that it happens, low that it matters",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not fixed; the module is no longer on `master`. A pull request of 2020 that made the pool map a "
                     "`ConcurrentHashMap` ([#5618](https://github.com/apache/skywalking/pull/5618), “Fix thread safety violation”) "
                     "was closed without being merged.",
            summary="""
The thirteenth registration resizes the map; `HashMap.resize` publishes the new, still empty table before it
moves the entries, and an unlocked `get` finds nothing. The class documents no thread-safety contract beyond
being a global registry with a synchronized writer.
""",
            lead_note="Confirmed from the source (`ConsumerPoolFactory`: `createIfAbsent` is synchronized, `get` reads the "
                      "`HashMap` without the lock) and the classic log.",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingPoolFactoryGetTest.kt"], logs=["FindingPoolFactoryGetTest.classic.log"],
        ),
        dict(
            key="zio-unbounded-hub-unsubscribe", slug="zio", section="F3", cls="BUG-SC",
            title="ZIO unbounded `Hub`: a `poll` racing with `unsubscribe` of the same subscription makes another subscriber lose a value",
            one_line="Both count the same node down — `unsubscribe` as “not taken yet”, `poll` as “taken” — so the "
                     "value is cleared while another subscriber still has to receive it.",
            structure="zio.internal.UnboundedHub",
            version="dev.zio:zio_2.13:2.1.27",
            confidence="high for the interleaving; medium that upstream counts it as a bug of the hub",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; the source on `series/2.x` is identical.",
            summary="""
“A subscriber will receive all values published to hub while it is subscribed.” Subscriber 1 never polls;
subscriber 2 polls while it is being unsubscribed; afterwards subscriber 1 finds nothing. The internal class
does not say whether one subscription may be polled and unsubscribed concurrently, but the public wrapper does
exactly that: `take` checks the shutdown flag and then polls, while `shutdown` sets the flag and unsubscribes.
The bounded hubs close the window and pass the same scenario.
""",
            lead_note="""
Confirmed from the source (`UnboundedHub.scala` lines 203–231 and 271–303) and the wrapper's call pattern
(`Hub.scala` lines 248–259 and 266–271). A reproduction through `zio.Hub` itself was not attempted.
""",
            matrix=[(sb, FAIL, "All three checkers fail the scenario."),
                    ("Control: `BoundedHubPow2`", PASS, "The same scenario passes.")],
            tests=["FindingUnboundedHubPollUnsubscribeTest.kt"],
            logs=["FindingUnboundedHubPollUnsubscribeTest.classic.log"],
        ),
        dict(
            key="sentinel-property-listener", slug="sentinel", section="C4", cls="BUG-SC",
            title="Sentinel `DynamicSentinelProperty`: a listener added while the value is updated ends with the old value",
            one_line="`addListener` reads the value, `updateValue` delivers the new one, and the stale `configLoad` "
                     "arrives last — the rule manager behind the listener drops the rules that were just pushed.",
            structure="com.alibaba.csp.sentinel.property.DynamicSentinelProperty",
            version="com.alibaba.csp:sentinel-core:1.8.10",
            confidence="high for the interleaving; the class does not state a threading contract",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found. The listener set was made a `CopyOnWriteArraySet` after an earlier concurrency report (#2497).",
            summary="""
“After the listener is added, updateValue(Object) will inform the listener if needed.” `addListener` is
`listeners.add(l); l.configLoad(value)` and `updateValue` is `value = v; for (l : listeners) l.configUpdate(v)`,
with `value` a plain field. The argument of `configLoad` is read before `updateValue` runs and delivered after
it. Under the relaxed model there is a second outcome that sequential consistency excludes: each side misses
the other's write and the listener is never told the new value (store buffering; allowed by JAM21, not run
on hardware).
""",
            lead_note="Confirmed from the source (`DynamicSentinelProperty.java` lines 25–59).",
            matrix=[(sb, FAIL, "All three checkers fail the stale-load scenario."),
                    ("Store-buffering variant: `sc` / `jmm`", FAIL, "`sc` passes, `jmm` fails; JAM21: Sometimes (`PropertyListenerSB.java.litmus`).")],
            tests=["PropertyListenerTests.kt"], litmus=["PropertyListenerSB.java.litmus"],
            logs=["PropertyListenerStaleLoadTest.classic.log"],
        ),
        dict(
            key="ec-multireader-trim", slug="eclipse-collections", section="F1", cls="BUG-SC",
            title="Eclipse Collections `MultiReaderHashBag.trimToSize()` rehashes the bag without the write lock",
            one_line="Every other mutator of the read-write-locked wrapper takes the write lock; this one calls the "
                     "delegate directly.",
            structure="org.eclipse.collections.impl.bag.mutable.MultiReaderHashBag",
            version="org.eclipse.collections:eclipse-collections:13.0.0",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; the method (added in 12.0) is unchanged on `master`.",
            summary="""
“MultiReaderHashBag provides a thread-safe wrapper around a HashBag, using a ReentrantReadWriteLock.”
`trimToSize()` replaces the backing arrays and re-inserts the entries while readers hold the read lock and
writers the write lock: a concurrent `occurrencesOf(1)` returns 0 for an element that is in the bag, and a
concurrent `add` loses its update of the entry counter for good — `sizeDistinct()` reports one element for a
bag with two.
""",
            lead_note="Confirmed from the source (`MultiReaderHashBag.java` lines 130–133 against lines 199–205).",
            matrix=[(sb, FAIL, "All three checkers fail the reader scenario."),
                    ("Writer scenario under `sc`", FAIL, "An ordinary lost update of the entry counter; the `classic` run "
                     "reports a hang that is an artefact of the checker, and the `jmm` report is not used as evidence.")],
            tests=["FindingMultiReaderHashBagTrimToSizeTest.kt", "FindingMultiReaderHashBagTrimVsAddTest.kt"],
            logs=["FindingMultiReaderHashBagTrimToSizeTest.classic.log"],
        ),
        dict(
            key="ec-syncstack-minoptional", slug="eclipse-collections", section="F2", cls="BUG-SC",
            title="Eclipse Collections `SynchronizedStack.minOptional()` throws `NoSuchElementException` when the stack is emptied concurrently",
            one_line="The synchronized view does not override the method; the inherited default calls `isEmpty()` and "
                     "`min()` in two separate critical sections.",
            structure="org.eclipse.collections.impl.stack.mutable.SynchronizedStack",
            version="org.eclipse.collections:eclipse-collections:13.0.0",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; `master` still has no override.",
            summary="""
“If the container is empty Optional.empty() is returned.” A `pop` between the emptiness check and `min()`
makes the method throw instead. The other synchronized wrappers override these methods with one critical
section; `maxOptional`, `minByOptional` and `maxByOptional` of the stack have the same gap (read, not run).
""",
            lead_note="Confirmed from the source: `SynchronizedStack.java` contains no `minOptional` or `maxOptional`.",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingSynchronizedStackMinOptionalTest.kt"],
            logs=["FindingSynchronizedStackMinOptionalTest.classic.log"],
        ),
        dict(
            key="ec-chm-tostring", slug="eclipse-collections", section="F3", cls="BUG-SC",
            title="Eclipse Collections `ConcurrentHashMap.toString()` throws `NoSuchElementException` when the map is emptied concurrently",
            one_line="It checks `isEmpty()` and then calls `next()` on a fresh iterator without `hasNext()`; `remove` "
                     "unlinks the entry before it decrements the size.",
            structure="org.eclipse.collections.impl.map.mutable.ConcurrentHashMap",
            version="org.eclipse.collections:eclipse-collections:13.0.0",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Gone on `master`: the override was removed in July 2026 for another reason; not in a release.",
            summary="With one key the only sequential answers are `{1=1}` and `{}`; the method throws instead.",
            lead_note="Confirmed from the source (`ConcurrentHashMap.java` lines 1380–1394: `isEmpty()`, then `iterator.next()` "
                      "without `hasNext()`; lines 1130–1132: the bucket CAS precedes `addToSize(-1)`).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingConcurrentHashMapToStringTest.kt"],
            logs=["FindingConcurrentHashMapToStringTest.classic.log"],
        ),
        dict(
            key="vertx-outbound-queue-close", slug="vertx", section="F2", cls="BUG-SC",
            title="Vert.x `OutboundMessageQueue`: a write that races with `close()` is neither written nor disposed",
            one_line="A writer outside the event loop checks the closed flag and then adds; `close()` releases the queue "
                     "once in between, and the drain the writer schedules returns at once.",
            structure="io.vertx.core.internal.concurrent.OutboundMessageQueue (over MessagePassingQueue.MpSc)",
            version="io.vertx:vertx-core:5.2.3",
            confidence="high for the interleavings; medium on the contract (internal API, implied)",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker; the control program passes",
            upstream="Not found; the check-then-add is unchanged on `master`. `MessagePassingQueue.clear()` was rewritten on "
                     "`master` on 2026-11-04 for another purpose.",
            summary="""
The queue fronts a connection: messages are either written by the event loop or handed to `handleDispose` when
the queue is closed — in a connection, that is what completes or cancels the write's promise. A message added
between the writer's check of `eventuallyClosed` and its `add` arrives after `close()` has released the queue;
the scheduled `drain()` begins with `if (closed) return;`, so nothing ever touches the message again.
A second interleaving, in the inner queue's `clear()`, makes `close()` dispose `null` instead of the message.
""",
            lead_note="""
Confirmed from the source (`OutboundMessageQueue.java` lines 78–90, 123–128, 152–160). The inner queue's
`clear()` and the effect inside a real connection are taken from the agent's reading.
""",
            matrix=[(sb, FAIL, "All three checkers fail `closeVsWrite` and the minimized `clearVsAdd`."),
                    ("Control: two writers, no close", PASS, "`writeVsWrite` passes under all three.")],
            tests=["OutboundMessageQueueLitmusTest.kt", "FindingMessageQueueClearTest.kt"],
            logs=["OutboundMessageQueueLitmusTest.classic.log"],
        ),
        dict(
            key="vertx-taskqueue-close", slug="vertx", section="F3", cls="BUG-SC",
            title="Vert.x `TaskQueue.close()` racing with a running task throws `NullPointerException` or reports a thread without its task",
            one_line="The fields that describe the running task are documented as protected by a lock, and the runner "
                     "writes them after leaving it.",
            structure="io.vertx.core.impl.TaskQueue",
            version="io.vertx:vertx-core:5.2.3",
            confidence="high that it happens; medium that it is hit in practice",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; the file is identical on `master`.",
            summary="""
`close()` returns “the queue state at close time”: the active thread and its task, which the caller
interrupts and completes. It reads `currentThread` and `currentTask` under the lock, `currentTask` twice; the
runner sets and clears the pair outside the lock. `close()` can therefore see a thread without a task, a task
without a thread, or a task that turns `null` between its two reads.
""",
            lead_note="Confirmed from the source (`TaskQueue.java` lines 38–40, 76–97, 230–238).",
            matrix=[(sb, FAIL, "All three checkers fail; the outcome sets are exhaustive (13 executions under `sc`).")],
            tests=["TaskQueueCloseLitmusTest.kt"], logs=["TaskQueueCloseLitmusTest.classic.log"],
        ),
        dict(
            key="kafka-wakeup-lost", slug="kafka", section="F1", cls="BUG-SC",
            title="Kafka consumer `WakeupTrigger`: a `wakeup()` that arrives just after a timed wait gives up is lost",
            one_line="`wakeup()` completes the waiting future and forgets the wake-up; the call that timed out never "
                     "looks at the future again, and the next call is not told either.",
            structure="org.apache.kafka.clients.consumer.internals.WakeupTrigger (as used by AsyncKafkaConsumer)",
            version="org.apache.kafka:kafka-clients:4.4.0",
            confidence="high for the interleaving; the consumer itself was not run",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving of volatile accesses, shown by the classic checker",
            upstream="Not found on GitHub; `WakeupTrigger.java` is "
                     "identical on `trunk`. Two sibling lost-wake-up cases were fixed upstream as bugs "
                     "(KAFKA-15555 in 2023; pull request #21586, merged in March 2026 and part of the tested 4.4.0). "
                     "The project's JIRA has no issue for this case (searched for `WakeupTrigger` on 2026-11-19).",
            summary="""
`KafkaConsumer.wakeup()`: “The thread which is blocking in an operation will throw WakeupException. If no
thread is blocking in a method which can throw WakeupException, the next call to such a method will raise it
instead.” `commitSync(timeout)` registers its future with the trigger, waits with a timeout, and clears the
trigger in `finally`. A `wakeup()` between the wait's last look at the future and the `finally` completes the
future exceptionally and, because that succeeded, records nothing for the next call. The timed-out call
leaves with a `TimeoutException`; the wake-up is gone.
""",
            lead_note="""
Confirmed from the source (`WakeupTrigger.java` lines 40–63 and 137–146, `AsyncKafkaConsumer.java` lines
1814–1826). The test runs the real `WakeupTrigger` and repeats the three calls `commitSync` makes on it; the
timed wait is represented by its last read of the future. A consumer with a broker was not run.
""",
            matrix=[(sb, FAIL, "All three checkers fail the scenario with the same interleaving.")],
            tests=["FindingWakeupLostAtTimeoutTest.kt"], logs=["FindingWakeupLostAtTimeoutTest.classic.log"],
        ),
        dict(
            key="kafka-wakeup-double", slug="kafka", section="F2", cls="BUG-SC",
            title="Kafka consumer `WakeupTrigger`: one `wakeup()` can raise `WakeupException` in two consecutive calls and leave a third pending",
            one_line="The function passed to `AtomicReference.getAndUpdate` completes a future — and `getAndUpdate` "
                     "re-applies its function when the compare-and-set fails.",
            structure="org.apache.kafka.clients.consumer.internals.WakeupTrigger",
            version="org.apache.kafka:kafka-clients:4.4.0",
            confidence="high for the interleaving; the window is narrow",
            checks=checkers("PASS (missed)", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the experimental checker under sequential consistency",
            upstream="Not found on GitHub or in the project's JIRA (searched for `WakeupTrigger` on 2026-11-19).",
            summary="""
`getAndUpdate`: “The function should be side-effect-free, since it may be re-applied when attempted updates
fail due to contention among threads.” The function in `wakeup()` calls `completeExceptionally` on the active
future. If the woken call finishes and the next call registers its own future before the waker's
compare-and-set, the function runs again on the new future and wakes that call too; after a second failure it
installs a pending wake-up for a third.
""",
            lead_note="""
Confirmed from the source (`WakeupTrigger.java` lines 40–63). The classic checker passes the scenario because
it has no switch point inside `getAndUpdate` (see Lincheck notes); the evidence is the `sc` run of the
experimental checker, which involves no relaxed memory.
""",
            matrix=[("Lincheck `sc` / `jmm`", FAIL, "Both fail with the same execution."),
                    ("Lincheck `classic`", PASS, "False negative: no switch point inside `getAndUpdate`.")],
            tests=["WakeupTriggerTest.kt"], logs=["WakeupTriggerTest.sc.log"],
        ),
        dict(
            key="elasticsearch-cache-ghost", slug="elasticsearch", section="F1", cls="BUG-SC",
            title="Elasticsearch `Cache`: an entry invalidated while it is being loaded stays in the LRU list, uncounted by `get` and unannounced",
            one_line="`computeIfAbsent` makes the entry visible before it links it into the LRU list; an `invalidate` in "
                     "between removes the mapping but skips the unlink and the removal notification.",
            structure="org.elasticsearch.common.cache.Cache",
            version="org.elasticsearch:elasticsearch:9.5.6",
            confidence="high for the interleaving; the consequences were read, not run",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; the code is unchanged on `main`.",
            summary="""
`computeIfAbsent(1)` in parallel with `invalidate(1)`; afterwards `get(1)` returns `null`, `count()` returns 1,
and the removal listener was never called. “A removal notification will be issued for invalidated entries.”
The loader's thread completes the entry's future and only then promotes the entry. `invalidate` removes the
mapping and calls `delete`, whose `unlink` does nothing for an entry that is still in state `NEW`; the
promotion then links the entry at the head of the LRU list and increments the count. The ghost stays counted
until the LRU evicts it. `put` racing with `invalidate` gives the same outcome under the classic checker, and
two racing `put`s of one key leave a count of 2.
""",
            lead_note="""
Confirmed from the source (`Cache.java` lines 282–292, 494–503, 852–860, 884–892, 904–914). The test reads
`count()` only after both operations have returned, so it does not assume a linearizable `count()`.
""",
            matrix=[(sb, FAIL, "All three checkers fail the `computeIfAbsent` scenario; the `put` variants ran under `classic` only.")],
            tests=["FindingCacheGhostEntryTest.kt", "HuntSupport.kt"],
            logs=["FindingCacheGhostEntryTest.classic.log"],
        ),
        dict(
            key="redisson-lru-orphan", slug="redisson", section="F2", cls="BUG-SC",
            title="Redisson local cache `LRUCacheMap`: racing `put`s can leave an entry that no eviction will ever reach",
            one_line="The eviction queue and the map are updated in two steps; an entry can end up in the map and in no "
                     "queue, or in the queue and not in the map.",
            structure="org.redisson.cache.LRUCacheMap (AbstractCacheMap, FastRemovalQueue)",
            version="org.redisson:redisson:4.8.0",
            confidence="high for the behaviour; medium that upstream treats the bound as hard",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; the files are unchanged on `master`. Upstream tests assert the size bound after concurrent traffic. "
                     "A different defect inside `FastRemovalQueue` (#7285) was fixed in 4.7.1, before the tested version.",
            summary="""
A cache of size 1. `put` queues its new entry before it stores it; an eviction by another thread in between
claims the fresh entry from the queue and then fails to remove it from the map, where the old entry still
sits. The fresh entry is stored afterwards — in the map, in no queue. From then on the cache holds one entry
more than its limit, per occurrence. `putIfAbsent` racing with `remove` leaves the mirror image, a queued
entry that is no longer mapped, on which a later eviction is wasted.
""",
            lead_note="Confirmed from the source (`AbstractCacheMap.put`, lines 191–199: eviction, then `onValueCreate(entry)`, then "
                      "`map.put`; `LRUCacheMap.onMapFull`: `queue.poll()`, then `map.remove(key, value)`). The interleavings "
                      "are those of the classic traces.",
            matrix=[(sb, FAIL, "All three checkers fail the three scenarios.")],
            tests=["LruCacheMapTests.kt", "RedissonFindingsSuite.kt"],
            logs=["by-class/FindingLruOrphanedEntryTest.classic.log"],
        ),
        dict(
            key="druid-awaitable-counter", slug="druid", section="F3", cls="BUG-SC",
            title="Druid `ConcurrentAwaitableCounter.awaitCount(n)` can stay blocked although `increment()` was called `n` times",
            one_line="Waiters queue in a FIFO synchronizer with the count they last read; one with an older count can "
                     "end up behind one with a newer count and is never re-evaluated.",
            structure="org.apache.druid.concurrent.ConcurrentAwaitableCounter",
            version="org.apache.druid:druid-processing:37.0.0",
            confidence="high", checks=checkers("FAIL (hung)", "FAIL (hung, litmus)", "not conclusive"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker and by the experimental checker's litmus run",
            upstream="Not found.",
            summary="""
“Await until the increment is called on this counter object the specified number of times.” Thread 1 runs
`awaitCount(1); increment()`, thread 2 runs `increment(); awaitCount(2)`, and both hang. Thread 1 reads count 0
and is about to queue; thread 2 increments, reads count 1 and queues first; thread 1 then queues behind it.
The synchronizer lets only the first queued thread retry, and that one waits for a second increment — which
thread 1 would make after its own wait. In Druid, `HttpPostEmitter.flush` waits this way for batches: the
flush of an older batch can return only when a newer one has been emitted, or time out (read, not run).
""",
            lead_note="""
Confirmed from the source (`ConcurrentAwaitableCounter.java` lines 52–60 and 92–100) and the acquire loop of
`AbstractQueuedLongSynchronizer` in JDK 17. The agent's `sc` and `jmm` runs of the Lincheck-style class passed
within their budget, which raised the question whether the checkers disagree; the lead ran the litmus form
under `sc`, and it reports the hang after 72 executions. So both checkers find it.
""",
            matrix=[("Lincheck `classic`", FAIL, "“The execution has hung”, with the interleaving."),
                    ("Litmus form under `sc` (lead run)", FAIL, "“Concurrent test has hung” after 72 completed executions.")],
            tests=["ConcurrentAwaitableCounterTest.kt", "ConcurrentAwaitableCounterLitmusTest.kt"],
            logs=["ConcurrentAwaitableCounterTest.classic.log", "ConcurrentAwaitableCounterLitmusTest.sc.log"],
        ),
        dict(
            key="druid-nullable-aggregator", slug="druid", section="F2", cls="BUG-SC",
            title="Druid `NullableNumericAggregator.get()` returns the delegate's start value while the first non-null row is being aggregated",
            one_line="`aggregate()` clears the “result is null” flag before it aggregates; a query thread in between "
                     "reads `Long.MIN_VALUE` from a `longMax` metric.",
            structure="org.apache.druid.query.aggregation.NullableNumericAggregator",
            version="org.apache.druid:druid-processing:37.0.0",
            confidence="high that it happens; whether a transient wrong value matters is the maintainers' call",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found. Upstream added synchronization to other aggregators in 2024 to meet the same contract.",
            summary="""
`Aggregator`: “ingestion threads call aggregate() simultaneously with query threads calling the various "get"
methods. Instances of this class must be thread-safe.” The nullable wrapper promises `null` until a non-null
value was aggregated and the aggregated value afterwards; between its two statements a reader gets neither,
but the delegate's identity value.
""",
            lead_note="Confirmed from the source (`NullableNumericAggregator.java` lines 56–78).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["NullableNumericAggregatorTest.kt"], logs=["NullableNumericAggregatorTest.classic.log"],
        ),
        dict(
            key="hdr-autoresize-highest-trackable", slug="hdrhistogram", section="F5", cls="BUG-SC",
            title="HdrHistogram `ConcurrentHistogram`: two auto-resizing records leave `highestTrackableValue` too low, and the encoded histogram cannot be decoded",
            one_line="After `resize` has released its lock, the caller recomputes `highestTrackableValue` from a plain "
                     "field and stores it with a plain write.",
            structure="org.HdrHistogram.ConcurrentHistogram (AbstractHistogram.handleRecordException)",
            version="org.hdrhistogram:HdrHistogram:2.2.2",
            confidence="high", checks=checkers("FAIL", "checker error", "checker error"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; a neighbouring update of the same field was moved under the lock in 2014.",
            summary="""
`record(4)` in parallel with `record(8)` on an auto-resizing histogram: afterwards `getHighestTrackableValue()`
is 7 although 8 is recorded, and encoding the histogram and decoding it again throws
`ArrayIndexOutOfBoundsException`, because the decoder sizes the new histogram from that value.
""",
            lead_note="Confirmed from the source (`AbstractHistogram.java` lines 568–577). The experimental checker stops "
                      "on an out-of-bounds read inside itself on this path, so the evidence is the classic checker.",
            matrix=[("Lincheck `classic`", FAIL, "The trace shows the stale store after the other thread's resize.")],
            tests=["FindingAutoResizeStaleHighestTrackableTest.kt", "HdrSupport.kt"],
            logs=["FindingAutoResizeStaleHighestTrackableTest.classic.log"],
        ),
        dict(
            key="tomcat-stringcache-reset", slug="tomcat", section="F2", cls="BUG-SC",
            title="Tomcat `StringCache.toString` racing with `reset()` throws `NullPointerException` — or returns the string of another entry",
            one_line="The lookup tests the static cache array once and then re-reads the field four times; `reset()` "
                     "nulls it under a lock the lookup never takes.",
            structure="org.apache.tomcat.util.buf.StringCache",
            version="org.apache.tomcat:tomcat-util:11.0.29",
            confidence="high for the exception; the wrong string needs a retraining inside the window",
            checks=checkers("FAIL", "checker error", "checker error"), hardware_reproduced=None,
            evidence_short="plain interleaving of volatile accesses, shown by the classic checker",
            upstream="Not found on GitHub (the project's bug tracker was not searched); the code is unchanged on `main`.",
            summary="""
The cache is static and sits behind every `CharChunk.toString()` and `ByteChunk.toString()`; it is off by
default, and `reset()` is exposed as a management operation. `find` is
`pos = findClosest(name, ccCache, ccCache.length); if (pos < 0 || compare(name, ccCache[pos].name) != 0) return null; else return ccCache[pos].value;`
— four reads of the volatile field. A `reset()` between them makes the lookup dereference `null`. If the
cache is retrained in the same window, the lookup compares against the old array and returns
`ccCache[pos].value` from the new one: the string of a different key, without comparing again. The second
outcome was shown with a training threshold of 0; with the default it is very unlikely.
""",
            lead_note="Confirmed from the source (`StringCache.java` lines 244–248, 395–398, 483–486, 653–660). The "
                      "experimental checker stops with an internal error on this class, so the evidence is the classic checker.",
            matrix=[("Lincheck `classic`", FAIL, "`NullPointerException` in 10 invocations; the wrong string in 12 (cache size 4, threshold 0).")],
            tests=["StringCacheTests.kt"],
            logs=["StringCacheResetTest.classic.log", "StringCacheRetrainTest.classic.log"],
        ),
        dict(
            key="metrics-sliding-window-ticks", slug="metrics", section="F2", cls="BUG-SC",
            title="Dropwizard Metrics `SlidingTimeWindowMovingAverages`: two overlapping ticks can wipe almost the whole window",
            one_line="A CAS decides which thread performs a tick, but the tick's body — advancing the bucket index and "
                     "cleaning old buckets — runs unprotected on plain fields.",
            structure="com.codahale.metrics.SlidingTimeWindowMovingAverages (through Meter)",
            version="io.dropwizard.metrics:metrics-core:4.2.40",
            confidence="high for the interleavings; not run on a real clock",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="A data race in this class was reported and closed as “not planned” by the stale-issue bot, without a maintainer's decision (#3347); the overlap of two ticks "
                     "and the reset are not mentioned there.",
            summary="""
“They include strictly only the events in the sliding time window, every event having the same weight.”
`tickIfNecessary` wins a CAS on `lastTick` and then sets `currentBucketIndex` and cleans old buckets. Two ticks
for consecutive seconds can both win their CAS, and their bodies interleave. In the first 15 minutes of a
meter the older tick can store its bucket index last, and a following mark is missing from the one-minute
rate. Later the older tick can call `cleanBucketRange(oldest, newOldest)` with an `oldestBucketIndex` the newer
tick has already advanced; the range then wraps around and resets 899 of the 900 buckets.
""",
            lead_note="""
Confirmed from the source (`SlidingTimeWindowMovingAverages.java` lines 100–110 and 140–160). The first
scenario fails under all three checkers, the second under the classic checker only: after 15 minutes every
tick stores a `java.time.Instant` allocated inside the JDK, which the experimental checker cannot replay.
""",
            matrix=[(sb, FAIL, "All three checkers fail the stale-index scenario."),
                    ("Lincheck `classic`, meter older than 15 minutes", FAIL, "The one-minute rate is 10 instead of 15.")],
            tests=["SlidingTimeWindowMeterTests.kt", "MetricsSupport.kt"],
            logs=["SlidingWindowMeterTickOverlapTest.classic.log", "SlidingWindowMeterWipedWindowTest.classic.log"],
        ),
        dict(
            key="metrics-shared-registries-default", slug="metrics", section="F3", cls="BUG-SC",
            title="Dropwizard Metrics `SharedMetricRegistries.setDefault` can return a registry that is not the default",
            one_line="It publishes the default's name before it registers the registry; a `tryGetDefault()` in between "
                     "creates a fresh registry under that name.",
            structure="com.codahale.metrics.SharedMetricRegistries",
            version="io.dropwizard.metrics:metrics-core:4.2.40",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found.",
            summary="""
“Like all Metrics classes, SharedMetricRegistries is fully thread-safe.” `setDefault(name, registry)` is
`if (defaultRegistryName.compareAndSet(null, name)) { add(name, registry); return registry; }`, and `add` is a
`putIfAbsent` whose result is ignored. A concurrent `tryGetDefault()` reads the name and calls
`getOrCreate(name)`, which installs a new empty registry. The caller of `setDefault` keeps reporting into a
registry nobody else sees.
""",
            lead_note="Confirmed from the source (`SharedMetricRegistries.java` lines 36–47, 70–77, 97–104).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario with the same results.")],
            tests=["SharedMetricRegistriesDefaultTest.kt"],
            logs=["com.codahale.metrics.SharedMetricRegistriesDefaultTest.classic.log"],
        ),
        dict(
            key="pulsar-bitset-scan-clear", slug="pulsar", section="F2", cls="BUG-SC",
            title="Pulsar `ConcurrentBitSet.nextSetBit` throws `ArrayIndexOutOfBoundsException` when a concurrent `clear` empties the highest word",
            one_line="The scan loop of `java.util.BitSet` re-reads `wordsInUse`; run in optimistic mode, it walks off "
                     "the array before the stamp is validated.",
            structure="org.apache.pulsar.common.util.collections.ConcurrentBitSet",
            version="org.apache.pulsar:pulsar-common:5.0.1",
            confidence="high", checks=checkers("FAIL", "checker error", "checker error"), hardware_reproduced=None,
            evidence_short="plain interleaving; the classic checker reports the real exception",
            upstream="Not found; the file is identical on `master` and the maintained branches.",
            summary="""
`set(64)`, then `clear(64)` in parallel with `nextSetBit(0)`: the reader gets
`ArrayIndexOutOfBoundsException: Index 2 out of bounds for length 2`. `BitSet.nextSetBit` loops with
`if (++u == wordsInUse) return -1; word = words[u];`. The `clear` sets `wordsInUse` to 0 between two
iterations, the counter never equals it, and the loop leaves the array. From reading, `safeLength`,
`previousSetBit`, `toByteArray` and `toString` have the same exposure.
""",
            lead_note="""
Confirmed from the sources (`ConcurrentBitSet.java` lines 115–119, `BitSet.java` lines 722–731) and the
classic checker's log.
""",
            matrix=[(sb, FAIL, "All three checkers fail the scenario; `sc` and `jmm` print it as an internal error at the same read.")],
            tests=["FindingBitSetScanDuringClearTest.kt"],
            logs=["FindingBitSetScanDuringClearTest.classic.log"],
        ),
        dict(
            key="pulsar-bitset-clone", slug="pulsar", section="F3", cls="BUG-SC",
            title="Pulsar `ConcurrentBitSet.clone()` writes the shared `words` field without the write lock and can discard a completed `set`",
            one_line="`BitSet.clone()` is not read-only — it trims the array first — and it runs in optimistic mode or "
                     "under the read lock.",
            structure="org.apache.pulsar.common.util.collections.ConcurrentBitSet",
            version="org.apache.pulsar:pulsar-common:5.0.1",
            confidence="high for the interleaving", checks=checkers("FAIL", "checker error", "checker error"),
            hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found. PR #22361, which introduced the locking, states that “modifications must use the write lock”.",
            summary="""
`clone()` in parallel with `set(1)`, then `get(1)` returns `false`. `BitSet.clone()` begins with
`if (!sizeIsSticky) trimToSize();`, and `trimToSize` replaces `words` by a shorter copy. The cloning thread
computes the copy, the other thread sets its bit in the old array under the write lock, and the cloning thread
then installs the copy without the bit.
""",
            lead_note="""
Confirmed from the sources (`ConcurrentBitSet.java` lines 394–405, `BitSet.java` lines 1097–1099 and
1116–1119). The evidence is the classic checker's trace; the experimental checker stops earlier on
`Object.clone()` (see Lincheck notes).
""",
            matrix=[("Lincheck `classic`", FAIL, "The trace shows the trimmed copy installed after the other thread's `set`.")],
            tests=["FindingBitSetCloneTrimTest.kt"],
            logs=["FindingBitSetCloneTrimTest.classic.log"],
        ),
        dict(
            key="quasar-arrayqueue-duplicate", slug="quasar", section="F5", cls="BUG-SC",
            title="Quasar `ArrayQueue`: one element is delivered to two consumers and a later one is lost",
            one_line="`poll` advances `head` before it clears the slot; a second consumer can read the stale slot "
                     "after a producer has claimed it for the next lap.",
            structure="co.paralleluniverse.strands.queues.ArrayQueue",
            version="co.paralleluniverse:quasar-core:0.8.0",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker for capacities 1 and 2",
            upstream="Not found; the project has had no commits since November 2018.",
            summary="""
`ArrayQueue` is the queue behind bounded channels with several consumers. Three threads are enough: a consumer
wins the `head` CAS and stops before clearing the slot, a producer claims the same slot for the next lap and
stops before writing it, and a second consumer reads the old content and wins its own `head` CAS. The old
element is returned twice; the producer's element is then written behind `head` and never delivered.
""",
            lead_note="""
Confirmed by re-deriving the interleaving from the source (`ArrayQueue.java` lines 55–97).
""",
            matrix=[(sb, FAIL, "All three checkers fail both scenarios (capacity 1 and capacity 2).")],
            tests=["ArrayQueueStaleSlotTest.kt", "ArrayQueueStaleSlotCap2Test.kt"],
            logs=["ArrayQueueStaleSlotTest.classic.log"],
        ),
        dict(
            key="quasar-ticker-lost-message", slug="quasar", section="F4", cls="BUG-SC",
            title="Quasar ticker channel with several producers: `poll()` returns `null` and a message is lost without overflow",
            one_line="`lastWritten` counts completed enqueues instead of naming the last written position, so the "
                     "consumer reads a slot whose producer has not written it yet — and skips it for good.",
            structure="co.paralleluniverse.strands.queues.CircularObjectBuffer",
            version="co.paralleluniverse:quasar-core:0.8.0",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; the project has had no commits since November 2018.",
            summary="""
Two producers, capacity 2, nothing overflows. Producer 1 claims position 0 and stops; producer 2 completes
position 1; the consumer's loop “wait for enq to complete” falls through, it reads the empty slot 0 and moves
on. Several producers is the default for `Channels.newChannel(n, OverflowPolicy.DISPLACE)`.
""",
            lead_note="""
Confirmed from the source (`CircularBuffer.java` lines 60–83 and 119–131).
""",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["CircularBufferTwoProducersTest.kt"],
            logs=["CircularBufferTwoProducersTest.classic.log"],
        ),
        dict(
            key="reactor-best-effort-error", slug="reactor", section="F2", cls="BUG-SC",
            title="`Sinks.many().multicast().directBestEffort()`: a subscriber arriving during `tryEmitError` gets `onComplete`",
            one_line="The sink is marked terminated before the error is stored.",
            structure="reactor.core.publisher.SinkManyBestEffort",
            version="io.projectreactor:reactor-core:3.8.8",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Known: open pull request [#4480](https://github.com/reactor/reactor-core/pull/4480) of 2026-11-12.",
            known_upstream=True,
            summary="A late subscriber is told the sequence completed normally although it failed.",
            lead_note="Confirmed from the source (`SinkManyBestEffort.tryEmitError`, lines 169–183: `SUBSCRIBERS.getAndSet(this, "
                      "TERMINATED)` precedes `this.error = error`); the upstream pull request was checked through the GitHub API.",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingSinkBestEffortErrorReplayTest.kt", "SinkSupport.kt"],
            logs=["FindingSinkBestEffortErrorReplayTest.classic.log"],
        ),
        dict(
            key="jdk-deque-pollfirst", slug="jdk", section="F2", cls="BUG-SC",
            title="JDK `ConcurrentLinkedDeque.pollFirst()` removes an element that is no longer the first",
            one_line="The “recheck for linearizability” and the CAS that takes the item are not atomic.",
            structure="java.util.concurrent.ConcurrentLinkedDeque",
            version="OpenJDK 17.0.21 (the file is the same on openjdk/jdk master)",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Known since 2020: JDK-8256833. It is the example of Lincheck's own README; unfixed.",
            known_upstream=True,
            summary="Re-found by the scenario below; listed for completeness.",
            lead_note="Accepted as reported.",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingDequePollFirstTest.kt"], logs=["FindingDequePollFirstTest.classic.log"],
        ),
        dict(
            key="ec-syncstack-getlast", slug="eclipse-collections", section="F4", cls="BUG-SC",
            title="Eclipse Collections `SynchronizedStack.getLast()` reads the delegate without the lock",
            one_line="`getLast()` returns `null` for a stack that is being popped.",
            structure="org.eclipse.collections.impl.stack.mutable.SynchronizedStack",
            version="org.eclipse.collections:eclipse-collections:13.0.0",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Known and fixed on `master`: pull request [#1980](https://github.com/eclipse-collections/eclipse-collections/pull/1980), "
                     "merged on 2026-10-11; not in a release.",
            known_upstream=True,
            summary="Found independently; the upstream fix confirms it.",
            lead_note="Confirmed from the source (`SynchronizedStack.java` lines 682–686); the pull request was checked through the GitHub API.",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingSynchronizedStackGetLastTest.kt"], logs=["FindingSynchronizedStackGetLastTest.classic.log"],
        ),
        dict(
            key="metrics-registry-getoradd", slug="metrics", section="F5", cls="BUG-SC",
            title="Dropwizard Metrics `MetricRegistry.counter(name)` throws “… is already used for a different type of metric”",
            one_line="`getOrAdd` reads, registers, and after a lost race reads again; a `remove` in between makes the "
                     "second read miss.",
            structure="com.codahale.metrics.MetricRegistry",
            version="io.dropwizard.metrics:metrics-core:4.2.40",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Known: issue [#982](https://github.com/dropwizard/metrics/issues/982), labelled `bug`, closed without a fix.",
            known_upstream=True,
            summary="Two threads ask for the same counter while a third removes it; one of the two gets an exception.",
            lead_note="Confirmed from the source (`MetricRegistry.java` lines 514–530); the issue was checked through the GitHub API.",
            matrix=[(sb, FAIL, "All three checkers fail the three-thread scenario.")],
            tests=["MetricRegistryTests.kt"], logs=["MetricRegistryGetOrAddVsRemoveTest.classic.log"],
        ),
        dict(
            key="sentinel-leaparray-rollover", slug="sentinel", section="C5", cls="BUG-SC",
            title="Sentinel `LeapArray.currentWindow` loses a count when the window rolls over",
            one_line="The reset of an old bucket updates its start time before it clears the counter; the lock-free "
                     "fast path lets another thread count in between.",
            structure="com.alibaba.csp.sentinel.slots.statistic.base.LeapArray",
            version="com.alibaba.csp:sentinel-core:1.8.10",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Reported upstream as [#2949](https://github.com/alibaba/Sentinel/issues/2949) (open, not acknowledged by a "
                     "maintainer). [#2230](https://github.com/alibaba/Sentinel/issues/2230), cited in the first report, is a different problem (a double reset).",
            known_upstream=True,
            summary="One count in the old window, then two counts at the start of the next: the sum is 1 instead of 2.",
            lead_note="Confirmed from the source (`LeapArray.currentWindow`: lock-free return of a current bucket, reset of a "
                      "deprecated one under `tryLock`; `WindowWrap.resetTo` sets the start time first); the upstream issues "
                      "were checked through the GitHub API.",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["LeapArrayRollOverTest.kt"], logs=["LeapArrayRollOverTest.classic.log"],
        ),
        dict(
            key="resilience4j-time-window", slug="resilience4j", section="F4", cls="BUG-SC",
            title="`LockFreeSlidingTimeWindowMetrics` loses a recorded call when a thread advances the window from a stale tail",
            one_line="Two concurrent records both report one call in the window.",
            structure="io.github.resilience4j.core.metrics.LockFreeSlidingTimeWindowMetrics",
            version="io.github.resilience4j:resilience4j-core:2.4.0",
            confidence="high", checks=checkers("FAIL", "checker error", "not run"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker on random scenarios",
            upstream="Known: issue [#2574](https://github.com/resilience4j/resilience4j/issues/2574), open, with a fix proposed.",
            known_upstream=True,
            summary="Found by the random scenarios of the classic checker before the upstream issue was read.",
            lead_note="Accepted as reported; the upstream issue was checked through the GitHub API. No minimized test.",
            matrix=[("Lincheck `classic`", FAIL, "Random scenarios, 15 × 2000.")],
            tests=["SlidingWindowMetricsTests.kt"],
        ),
        dict(
            key="spring-lru-overshoot", slug="spring", section="F4", cls="BUG-SC",
            title="`ConcurrentLruCache` keeps more than `capacity` entries with nothing left to drain",
            one_line="A removal that overtakes the bookkeeping of its own insertion makes the size count wrong by one.",
            structure="org.springframework.util.ConcurrentLruCache",
            version="org.springframework:spring-core:7.0.10",
            confidence="high that it happens; low severity",
            checks=checkers("FAIL", "not run", "not run"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="This path not found; upstream fixed other overshoot paths as bugs (#37268, #37287, and #37589 in 7.0.11, "
                     "which limits the pending writes). The finding was made on 7.0.10 and was not re-run on 7.0.11.",
            summary="One surplus entry stays until the next cache miss.",
            lead_note="Accepted as reported (classic trace); the lead checked only that the size bookkeeping is done by "
                      "queued tasks (`AddTask`, `RemovalTask`), as the explanation assumes.",
            matrix=[("Lincheck `classic`", FAIL, "One context switch.")],
            tests=["FindingLruOvershootTest.kt"], logs=["FindingLruOvershootTest.classic.log"],
        ),
        dict(
            key="agrona-dynamic-agent", slug="agrona", section="F4", cls="BUG-SC",
            title="`DynamicCompositeAgent`: a `tryRemove` issued after `tryAdd` can be processed first, and the agent stays",
            one_line="The duty cycle reads the add slot and then the remove slot; both requests can land in between.",
            structure="org.agrona.concurrent.DynamicCompositeAgent",
            version="org.agrona:agrona:2.7.1",
            confidence="high that it happens; low severity",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found.",
            summary="""
`tryRemove` returned `true` — “The agent is removed during the next doWork() duty cycle if this operation is
successful” — and two duty cycles later the agent is still a member.
""",
            lead_note="Confirmed from the source (`DynamicCompositeAgent.java` lines 144–160 and 225–335).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingDynamicCompositeAgentLostRemoveTest.kt"],
            logs=["FindingDynamicCompositeAgentLostRemoveTest.classic.log"],
        ),
        dict(
            key="quasar-arrayqueue-cached-head", slug="quasar", section="F6", cls="BUG-SC",
            title="Quasar `ArrayQueue.enq` returns `false` for a queue with a free slot",
            one_line="The producers share a plain cache of `head` and decide on a second read of the field; another "
                     "producer can store an older value in between.",
            structure="co.paralleluniverse.strands.queues.ArrayQueue",
            version="co.paralleluniverse:quasar-core:0.8.0",
            confidence="high that it happens; low severity",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; the project has had no commits since November 2018.",
            summary="A thread polls an element and its own following `enq` reports a full queue.",
            lead_note="Confirmed from the source (`ArrayQueue.java` lines 66–78).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["ArrayQueueCachedIndexTest.kt"],
            logs=["ArrayQueueCachedIndexTest.classic.log"],
        ),
        dict(
            key="zio-hub-pollupto-empty", slug="zio", section="F4", cls="BUG-SC",
            title="ZIO bounded `Hub`: `pollUpTo` returns an empty chunk although a published value is available",
            one_line="The retry branch re-reads the subscriber index into a new `val` that shadows the loop variable.",
            structure="zio.internal.BoundedHubPow2 (same line in BoundedHubArb)",
            version="dev.zio:zio_2.13:2.1.27",
            confidence="high that it happens; low severity (no value is lost)",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found.",
            summary="""
A bulk poll that arrives while a second `publish` has reserved its slot but not yet filled it returns nothing,
although the first value was available during the whole call. `pollUpTo` promises “up to” n values, so the
letter is kept; `takeAll`, which is built on it, says it “removes all the values in the queue”.
""",
            lead_note="Confirmed from the source (`BoundedHubPow2.scala` lines 262–272 and 314–319).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingBoundedHubPollUpToTest.kt"],
            logs=["FindingBoundedHubPollUpToTest.classic.log"],
        ),
        dict(
            key="neo4j-reverse-snapshot", slug="neo4j", section="F5", cls="BUG-SC",
            title="Neo4j `ArrayQueueOutOfOrderSequence.reverseSnapshot()` is stale after `set(number, meta)`",
            one_line="A single thread is enough: two of the paths that change the sequence do not reset the cached "
                     "snapshot.",
            structure="org.neo4j.util.concurrent.ArrayQueueOutOfOrderSequence",
            version="org.neo4j:neo4j-concurrent:2026.10.2",
            confidence="high for the behaviour, medium for its impact",
            checks=checkers("FAIL (plain run)", "checker error", "checker error"), hardware_reproduced=None,
            evidence_short="sequential; shown by a plain JUnit run, found by reading the code",
            upstream="Not found; the file on the default branch is identical and its unit test covers neither path.",
            summary="""
`offer` and the three-argument `set` reset the cached reverse snapshot; the two-argument `set` and the
constructor that takes missing numbers do not. After `new(10, 8, meta, [7, 9])` the snapshot says that
everything up to 10 is closed while 7 and 9 are missing. Not a concurrency bug; listed because it sits in a
concurrent structure and takes one line to confirm. The first transaction that closes repairs the cache.
""",
            lead_note="Confirmed from the source (`ArrayQueueOutOfOrderSequence.java` lines 36–58, 95–105, 125–140).",
            matrix=[("Plain JUnit run, one thread", OBSERVED, "Two stale cases and two controls.")],
            tests=["OutOfOrderSequenceTests.kt"],
            logs=["FindingStaleReverseSnapshotTest.classic.log"],
        ),
        dict(
            key="grpc-okhttp-ping-strikes", slug="grpc", section="F3", cls="BUG-SC",
            title="gRPC OkHttp server: a PING strike reset is lost and the next PING is answered with “too_many_pings”",
            one_line="`pingStrikes++` on the frame reader races with `resetCounters()` on a thread that writes a frame.",
            structure="io.grpc.internal.KeepAliveEnforcer as used by io.grpc.okhttp.OkHttpServerTransport",
            version="io.grpc:grpc-core:1.85.1 (grpc-okhttp 1.85.1 read, not run)",
            confidence="high that it happens; low severity (the client is already sending early PINGs)",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; unchanged on `master`.",
            summary="""
The enforcer's counters are plain fields. The transport calls `pingAcceptable()` from the frame reader outside
its lock and `resetCounters()` from whichever thread writes HEADERS or DATA. A reset that lands inside the
increment is overwritten, and the connection is torn down one PING early.
""",
            lead_note="Confirmed from the source (`KeepAliveEnforcer.java` lines 36–38 and 58–81) and the call sites "
                      "(`OkHttpServerTransport.java` lines 197–210 and 958).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["KeepAliveEnforcerOkHttpTest.kt"],
            logs=["io.grpc.internal.KeepAliveEnforcerOkHttpTest.classic.log"],
        ),
        dict(
            key="hystrix-request-variable-npe", slug="hystrix", section="F3", cls="BUG-SC",
            title="Hystrix `HystrixRequestVariableDefault.get()` throws `NullPointerException` when the request context is shut down concurrently",
            one_line="`get()` checks that a context exists and then fetches it again; a `shutdown()` in between nulls "
                     "the plain `state` field.",
            structure="com.netflix.hystrix.strategy.concurrency.HystrixRequestVariableDefault",
            version="com.netflix.hystrix:hystrix-core:1.5.18",
            confidence="high that it happens; low severity (wrong exception type)",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found for the raced case; the project is in maintenance mode.",
            summary="""
The documentation promises an `IllegalStateException` with a message that tells the user to initialize the
context; a worker thread that overlaps a shutdown gets a bare `NullPointerException` instead.
""",
            lead_note="Confirmed from the source (`HystrixRequestVariableDefault.java` lines 74–82, "
                      "`HystrixRequestContext.java` lines 83–92 and 141–144).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["RequestVariableTests.kt"], logs=["RequestVariableShutdownRaceTest.classic.log"],
        ),
        dict(
            key="vertx-node-selector", slug="vertx", section="F4", cls="BUG-SC",
            title="Vert.x clustered event bus: `DefaultNodeSelector` never answers a select when an empty update arrives before an empty answer",
            one_line="A single thread is enough: the update removes the address unconditionally, and the answer then "
                     "signals the waiting selects only if it can remove the same entry.",
            structure="io.vertx.core.eventbus.impl.clustered.DefaultNodeSelector",
            version="io.vertx:vertx-core:5.2.3",
            confidence="high for the behaviour; medium that a cluster manager delivers this order",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="sequential; fails on the plain JVM and under all three checkers",
            upstream="Not found; the file is identical on `master`, and its test covers neither combination.",
            summary="""
`selectForSend` promises that “the provided promise succeeds with a node id … the value is null when the list
of nodes is empty”. With an empty registration update delivered between the select and an empty
`getRegistrations` answer, the promise is never completed. Not a concurrency bug; it came out of a litmus
program written to test the concurrent protocol, which showed nothing.
""",
            lead_note="Confirmed from the source (`DefaultNodeSelector.java` lines 138–156 and 246–255).",
            matrix=[("Plain JVM and all three checkers, one thread", FAIL, "The promise stays pending.")],
            tests=["DefaultNodeSelectorLitmusTest.kt"], logs=["DefaultNodeSelectorLitmusTest.classic.log"],
        ),
        dict(
            key="dubbo-quantile-sample", slug="dubbo", section="F2", cls="BUG-SC",
            title="Dubbo metrics `TimeWindowQuantile`: a concurrent `quantile()` drops a sample or merges a phantom 0.0",
            one_line="`add` fills its buffer slot under the digest's monitor; `quantile` merges and resets the buffer "
                     "without it.",
            structure="org.apache.dubbo.metrics.aggregate.TimeWindowQuantile (DubboMergingDigest)",
            version="org.apache.dubbo:dubbo-metrics-api:3.3.7",
            confidence="high that it happens; low severity (a metric)",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; neighbouring races in the same class were fixed as bugs (pull requests #12712, #12913).",
            summary="""
Request threads call `add`, a metrics scrape calls `quantile`. A merge that runs between the writer's
`tempUsed.getAndIncrement()` and its slot stores resets the buffer under it: the sample lands in a slot that
is no longer counted, or a half-written slot is merged as 0.0. Nothing documents exact quantiles; the class is
clearly meant to be used this way.
""",
            lead_note="Confirmed from the source (`DubboMergingDigest.java` lines 290–299 and 330–346).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingQuantileScrapeLosesSampleTest.kt", "DubboSupport.kt"],
            logs=["FindingQuantileScrapeLosesSampleTest.classic.log"],
        ),
        dict(
            key="dubbo-counter-rollover", slug="dubbo", section="F3", cls="BUG-SC",
            title="Dubbo metrics `TimeWindowCounter` loses an increment when the window rolls over",
            one_line="The reset of an old pane publishes its new start time before it clears the adder — the race of "
                     "Sentinel's `LeapArray`, from which the sliding window was ported.",
            structure="org.apache.dubbo.metrics.aggregate.TimeWindowCounter (SlidingWindow)",
            version="org.apache.dubbo:dubbo-metrics-api:3.3.7",
            confidence="high that it happens; low severity (a metric)",
            checks=checkers("FAIL", "not run", "not run"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Possibly known: issue [#11595](https://github.com/apache/dubbo/issues/11595) (“aggregate data is missing "
                     "one”) is open, its cause is not established there.",
            summary="Two increments at the start of a new window, and `get` returns 1.",
            lead_note="Confirmed from the source (`TimeWindowCounter.java` lines 84–88); the experimental checker was not run on it.",
            matrix=[("Lincheck `classic`", FAIL, "The trace shows the increment between the start-time write and the reset.")],
            tests=["FindingCounterWindowRolloverTest.kt", "DubboSupport.kt"],
            logs=["FindingCounterWindowRolloverTest.classic.log"],
        ),
        dict(
            key="redisson-putifabsent-no-eviction", slug="redisson", section="F3", cls="BUG-SC",
            title="Redisson local cache: `putIfAbsent` never evicts, so a size-limited cache grows without bound",
            one_line="A single thread is enough: the method inserts first and asks “is the cache full for this key?” "
                     "afterwards — which is never true for a key that is already in.",
            structure="org.redisson.cache.AbstractCacheMap (LRUCacheMap, LFUCacheMap)",
            version="org.redisson:redisson:4.8.0",
            confidence="high", checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="sequential; fails in one thread under all three checkers",
            upstream="Not found; no upstream test covers `putIfAbsent` on a full cache.",
            summary="""
`LRUCacheMap(1, 0, 0)`: `putIfAbsent(1, 1)`, `putIfAbsent(2, 2)`, `size()` is 2. `isFull(key)` returns
`!map.containsKey(key)` once the map is at its limit, and `putIfAbsent` calls it after the insertion.
Reachable through `RLocalCachedMap.putIfAbsent` and `fastPutIfAbsent` with a local cache. Nothing documents
that `putIfAbsent` evicts; the code calls `isFull` and `onMapFull()` there, which shows the intent.
""",
            lead_note="Confirmed from the source (`AbstractCacheMap.java` lines 252–263 and 486–500).",
            matrix=[("All three checkers, one thread", FAIL, "First execution.")],
            tests=["LruCacheMapTests.kt"], logs=["by-class/FindingLruPutIfAbsentNoEvictionTest.classic.log"],
        ),
        dict(
            key="intellij-threestate-bitset", slug="intellij", section="F1", cls="BUG-SC",
            title="IntelliJ `ConcurrentThreeStateBitSet.get` returns `false` for an index that only ever held `true`",
            one_line="`get` reads the “is set” bit and the value bit in two unlocked steps; a `clear()` in between "
                     "swaps in an empty array.",
            structure="com.intellij.util.containers.ConcurrentThreeStateBitSetImpl",
            version="intellij-community `master` at c181c0d211 (sources compiled for the test)",
            confidence="high that it happens; low severity",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving of volatile accesses, shown by the classic checker",
            upstream="Not found on GitHub (the project's issue tracker was not searched).",
            summary="""
“Concurrent bit set with support for null values.” After `set(0, true)`, a `clear()` in parallel with `get(0)`
can make `get` return `false`; every sequential order gives `true` or `null`. The one user found upstream
treats any non-null answer as “known”, so a `false` there means “known and not contained”.
""",
            lead_note="Confirmed from the source (`ConcurrentThreeStateBitSetImpl.kt`, `get` and `clear`).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingThreeStateBitSetGetClearTest.kt", "FindingThreeStateBitSetTornGetTest.kt"],
            logs=["FindingThreeStateBitSetGetClearTest.classic.log"],
        ),
        dict(
            key="intellij-cow-list-remove", slug="intellij", section="F3", cls="BUG-SC",
            title="IntelliJ `LockFreeCopyOnWriteArrayList.remove(Object)` removes the last occurrence, not the first",
            one_line="A single thread is enough: the Javadoc says “the element with the lowest index”, the loop "
                     "searches from the end.",
            structure="com.intellij.util.containers.LockFreeCopyOnWriteArrayList",
            version="intellij-community `master` at c181c0d211 (sources compiled for the test)",
            confidence="high for the behaviour; whether the reverse search is intended is not known",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="sequential; fails against `java.util.ArrayList` as the specification under all three checkers",
            upstream="Not found; the loop is unchanged since the class was added in 2013 (the agent's reading of the history).",
            summary="`[1, 2, 1]`, `remove(1)` leaves `[1, 2]`; `ArrayList` and `CopyOnWriteArrayList` leave `[2, 1]`.",
            lead_note="Confirmed from the source (`LockFreeCopyOnWriteArrayList.java` lines 392–432).",
            matrix=[("All three checkers, `ArrayList` as the specification", FAIL, "No race is involved.")],
            tests=["FindingLockFreeCowListRemoveTest.kt"],
            logs=["com.intellij.util.containers.FindingLockFreeCowListRemoveTest.classic.log"],
        ),
        dict(
            key="hdr-normalize-index", slug="hdrhistogram", section="F6", cls="BUG-SC",
            title="HdrHistogram: after a shift, a value just above the range is silently counted as 0",
            one_line="A single thread is enough: `normalizeIndex` rejects `index > arrayLength` where it should reject "
                     "`>=`, and the index wraps to the slot of value 0.",
            structure="org.HdrHistogram.AbstractHistogram.normalizeIndex",
            version="org.hdrhistogram:HdrHistogram:2.2.2",
            confidence="high", checks=checkers("n/a (plain run)", "n/a", "n/a"), hardware_reproduced=True,
            evidence_short="sequential; shown by plain runs without a checker",
            upstream="Not found.",
            summary="""
`Histogram(1, 15, 0)`: `record(1)`, `shiftValuesLeft(1)`, `recordValue(16)` throws nothing and counts a 0;
without the shift the same `recordValue(16)` throws `ArrayIndexOutOfBoundsException` as documented. Not a
concurrency bug and outside the question of this study; listed because it was run.
""",
            lead_note="Confirmed from the source (`AbstractHistogram.java` lines 2447–2451).",
            matrix=[("Plain JVM, one thread", OBSERVED, "Five probe lines, printed at the top of every log of this repository; "
                     "`FindingRecordAboveRangeAfterShiftTest` asserts the same in one thread (`classic` fails, `control` passes).")],
            tests=["FindingRecordAboveRangeAfterShiftTest.kt", "HdrSupport.kt"],
            logs=["FindingRecordAboveRangeAfterShiftTest.classic.log"],
        ),
        dict(
            key="tomcat-mbean-listener", slug="tomcat", section="F1", cls="BUG-SC",
            title="Tomcat `BaseModelMBean`: of two listeners registered at the same time on a fresh MBean, one is never notified",
            one_line="The notification broadcaster is created lazily in a plain field without synchronization; two "
                     "first registrations create two, and one is discarded with its listener.",
            structure="org.apache.tomcat.util.modeler.BaseModelMBean",
            version="org.apache.tomcat:tomcat-coyote:11.0.29",
            confidence="high for the interleaving; medium that upstream counts it as a bug",
            checks=checkers("FAIL", "FAIL", "checker error"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found on GitHub; the file is identical on `main`.",
            summary="""
Tomcat's Javadoc of the class says nothing about threads. The JMX interface it implements does: a broadcaster
“considers each listener that has been added”, and implementations “should be careful about synchronization”.
Only the two first registrations on one MBean can race; later ones are serialized by the listener list.
""",
            lead_note="Confirmed from the source (`BaseModelMBean.java` lines 628–636).",
            matrix=[("Lincheck `classic` / `sc`", FAIL, "Both fail with the same result.")],
            tests=["BaseModelMBeanListenersTest.kt"], logs=["BaseModelMBeanListenersTest.classic.log"],
        ),
        dict(
            key="tomcat-limitlatch", slug="tomcat", section="F3", cls="BUG-SC",
            title="Tomcat `LimitLatch`: two threads can stay parked in `countUpOrAwait()` although a share was returned",
            one_line="`tryAcquireShared` increments the counter before it knows whether it may; a release and a second "
                     "acquirer inside that window leave both waiting with a free share.",
            structure="org.apache.tomcat.util.threads.LimitLatch",
            version="org.apache.tomcat:tomcat-coyote:11.0.29",
            confidence="high for the class; latent in Tomcat, which has one acquirer per latch",
            checks=checkers("TIMEOUT", "TIMEOUT", "not run"), hardware_reproduced=True,
            evidence_short="shown with real threads, the window held open through the latch's own debug-log call",
            upstream="Not found on GitHub; the method is the same on the maintained branches.",
            summary="""
“Acquires a shared latch if one is available or waits for one if no shared latch is currently available.”
With limit 1 and the share taken: a first acquirer has incremented the counter and not yet taken the
increment back; the holder releases and finds nobody queued; a second acquirer fails against the inflated
counter and queues first; the first one then queues behind it. The synchronizer lets only the first queued
thread retry, and nothing will signal it. The model checkers timed out on this scenario; the outcome was
produced on a real JVM by pausing the first acquirer inside the library's own debug-log call, which is the
one place where foreign code runs inside the window. Tomcat's acceptors use one acquiring thread per latch.
""",
            lead_note="Confirmed from the source (`LimitLatch.java` lines 42–58); the real-thread run is the agent's.",
            matrix=[("Real threads, JDK 17, one run", OBSERVED, "count 0, limit 1, two threads parked until `releaseAll()`."),
                    ("Lincheck `classic` / `sc`", NOT_OBSERVED, "Both timed out after 240 s.")],
            tests=["LimitLatchRealThreadsTest.kt", "LimitLatchTwoAcquirersTest.kt"],
            logs=["LimitLatchRealThreadsTest.lostWakeupReproduces.log"],
        ),
        dict(
            key="metrics-child-registry-mirror", slug="metrics", section="F4", cls="BUG-SC",
            title="Dropwizard Metrics: the mirror of a child registry can lose a metric that is still registered in the child",
            one_line="`register` and `remove` change the map and notify listeners in two steps, with no common lock; the "
                     "mirroring listener sees the two notifications in the wrong order.",
            structure="com.codahale.metrics.MetricRegistry (a registry registered inside another one)",
            version="io.dropwizard.metrics:metrics-core:4.2.40",
            confidence="high that it happens; low severity, and the feature is undocumented",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found.",
            summary="After `remove` in parallel with `counter`, the counter is in the child registry and not in the parent.",
            lead_note="Confirmed from the source (`MetricRegistry.java`: `register` and `remove` each change the map and then "
                      "notify the listeners, lines 164–166 and 360–362) and the classic trace.",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["MetricRegistryTests.kt"], logs=["MetricRegistryChildMirrorTest.classic.log"],
        ),
        dict(
            key="netty-refcnt", slug="netty", section="F3", cls="BUG-SC",
            title="`refCnt()` of a deallocated object reports 1 while another thread's `retain()` is failing",
            one_line="`retain` adds first and undoes the addition after seeing the “dead” value; `refCnt()` no longer "
                     "checks for it.",
            structure="io.netty.util.internal.RefCnt",
            version="io.netty:netty-common:4.2.21.Final",
            confidence="high that it happens; low severity (needs a `retain` of a released object)",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found; the agent traces it to the simplification of reference counting in 4.2.",
            summary="`ReferenceCounted.refCnt()`: “If 0, it means this object has been deallocated.”",
            lead_note="Confirmed from the source (`RefCnt.retain0`: `getAndAdd(increment)`, and on a dead value "
                      "`getAndAdd(-increment)` before throwing).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingRefCntDeadRetainTest.kt"], logs=["FindingRefCntDeadRetainTest.classic.log"],
        ),
        dict(
            key="rxjava-size-negative", slug="rxjava", section="F3", cls="BUG-SC",
            title="`SpscLinkedArrayQueue.size()` returns −1",
            one_line="`offer` makes the element visible before it advances the producer index; a `poll` in between "
                     "puts the consumer index ahead.",
            structure="io.reactivex.rxjava3.operators.SpscLinkedArrayQueue",
            version="io.reactivex.rxjava3:rxjava:3.1.12",
            confidence="high that it happens; minor",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the classic checker",
            upstream="Not found. Reactor's `SpscArrayQueue` has the same arithmetic (see its repository page).",
            summary="“Returns the number of elements in the queue”; the comment in the method says protection keeps the size in a valid range.",
            lead_note="Confirmed from the source (`SpscLinkedArrayQueue.java` lines 99–103, 140–148, 204–221).",
            matrix=[(sb, FAIL, "All three checkers fail the scenario.")],
            tests=["FindingSpscLinkedArrayQueueNegativeSizeTest.kt"],
            logs=["FindingSpscLinkedArrayQueueNegativeSizeTest.classic.log"],
        ),
        # Added in the review of the re-run on Lincheck 64b0c39d (2026-11-26); the study had it as BY-DESIGN.
        dict(
            key="hystrix-rolling-number-cumulative-sum", slug="hystrix", section="F4", cls="BUG-SC",
            title="Hystrix `HystrixRollingNumber`: an `increment()` that races with a bucket roll is lost from `getCumulativeSum()` for good",
            one_line="The roll copies the old bucket into the cumulative sum once; an increment that lands in the old "
                     "bucket after the copy is never counted there.",
            structure="com.netflix.hystrix.util.HystrixRollingNumber",
            version="com.netflix.hystrix:hystrix-core:1.5.18",
            confidence="high that the count is lost for good; medium that the maintainers would call it a bug",
            checks=checkers("FAIL", "FAIL", "FAIL"), hardware_reproduced=None,
            evidence_short="plain interleaving, shown by the experimental checker under sequential consistency and by a "
                           "single-threaded replay on the plain JVM",
            upstream="Not found; `master` is identical; the class is unused by Hystrix itself since 1.5.0.",
            summary="""
`getCumulativeSum` promises the “cumulative sum of all increments and adds” (`HystrixRollingNumber.java:152`).
When the clock passes a bucket boundary, the thread that rolls adds a new bucket and copies the old bucket's counter
into the cumulative sum once (`cumulativeSum.addBucket(lastBucket)`, `:323`, `:462`). An `increment` that fetched the
old bucket before the roll and adds to it after the copy is counted in the rolling window, but never in the
cumulative sum: with two completed increments, `getRollingSum` is 2 and `getCumulativeSum` is 1, and once the old
bucket leaves the window the increment is gone from both.

The class comments accept that “the timing won't be exact to the millisecond as to what data ends up in a bucket”
(`:285`) and that a read is a “point in time best attempt” (`:155-156`). The study classified the report as
`BY-DESIGN` on that ground, at a time when only the classic checker with a raised loop bound showed it. The review
of 2026-11-26 changed the verdict: the comments accept an increment landing in a neighbouring bucket and a read that
misses a moving target, not an increment that is never counted, and the experimental checker now shows it with
default options. The severity is medium: a statistic, not stored data.
""",
            lead_note="Confirmed from the source (`HystrixRollingNumber.java` lines 99, 152–158, 264–330 and 455–466), "
                      "by the experimental checker under sequential consistency and the relaxed model "
                      "(`RollingNumberCumulativeSumRollTest`), by the classic checker with "
                      "`loopIterationsBeforeThreadSwitch = 40` (`RollingNumberCumulativeSumRollNoYieldTest`), and by "
                      "`RollingNumberCumulativeSumReplayTest`, which performs the interleaving by hand in one thread on "
                      "the plain JVM, all on Lincheck 64b0c39d.",
            matrix=[(sb, FAIL, "`sc` and `jmm` fail with default options; `classic` fails with a raised loop bound "
                               "(with the default `loopIterationsBeforeThreadSwitch` it passes, as the agent's notes record)."),
                    ("Single-threaded replay on the plain JVM", FAIL, "`getRollingSum` = 2, `getCumulativeSum` = 1.")],
            tests=["HystrixRollingNumberTests.kt"],
            logs=["com.netflix.hystrix.util.RollingNumberCumulativeSumRollNoYieldTest.classic.log",
                  "com.netflix.hystrix.util.RollingNumberCumulativeSumReplayTest.replay.log"],
        ),
    ]


# Store-buffering outcomes of bounded queues that publish indices with release stores: real and reproduced,
# but only a bug where the documentation promises more. (repo slug, structure, jcstress share, what the docs say, verdict)
QUEUE_FAMILY = [
    ("jctools", "org.jctools.queues.MpscArrayQueue", "4.67%",
     "“false iff full”", "finding"),
    ("netty", "io.netty.util.concurrent.MpscIntQueue", "10.41%",
     "“false if the value could not be added because the queue is full”", "finding"),
    ("agrona", "org.agrona.concurrent.OneToOneConcurrentArrayQueue", "11.87%",
     "no relaxation in the class Javadoc; upstream calls offer/poll of its queues “not sequentially consistent” (#216)", "by design"),
    ("agrona", "org.agrona.concurrent.ManyToOneConcurrentArrayQueue", "11.08%",
     "“This queue breaks the contract for peek and poll …”", "by design"),
    ("agrona", "org.agrona.concurrent.ManyToManyConcurrentArrayQueue", "0.05%",
     "same note", "by design"),
    ("rxjava", "io.reactivex.rxjava3.operators.SpscArrayQueue", "10.59%",
     "`offer` fails “likely due to reaching the queue capacity”", "by design"),
    ("reactor", "reactor.util.concurrent.SpscArrayQueue (`Queues.get(n)`)", "8.11% (capacity 2), 1.26% (capacity 8)",
     "no Javadoc beyond `java.util.Queue`", "by design"),
    ("disruptor", "com.lmax.disruptor.RingBuffer.tryPublishEvent", "1.43%",
     "`Sequence.set` is documented as an ordered write; no queue contract", "by design"),
    ("neo4j", "org.neo4j.internal.id.indexed.SeqMpmcLongQueue", "not measured",
     "`offer`: “The value may or may not be accepted … typically if there was space available in the queue”", "by design"),
    ("questdb", "io.questdb.mp.MPSequence / MCSequence", "not measured",
     "`Sequence.next()`: “Returns -1 if full / empty or -2 if race is lost” — not “only if”; callers retry", "by design"),
    ("quasar", "co.paralleluniverse.strands.queues.SingleConsumerArrayObjectQueue", "11.00%",
     "the queue classes have no Javadoc; the user manual says `trySend` “sends a message if the channel's buffer has room”",
     "not counted"),
    ("caffeine", "com.github.benmanes.caffeine.cache.MpscGrowableArrayQueue", "1.51%",
     "package-private copy of the JCTools queue; its only caller treats `false` as “run maintenance now”", "no effect"),
]

# Weak outcomes that are real (plain interleavings, all three checkers fail) and that the documentation allows
# or does not rule out: (repo slug, structure, outcome, what the documentation says)
BY_DESIGN = [
    ("agrona", "ManyToOneConcurrentArrayQueue, ManyToManyConcurrentArrayQueue",
     "`poll()` returns `null` although a later `offer` has completed, while an earlier one is still in progress",
     "Documented: “This queue breaks the contract for peek and poll in that it can return null when the queue has no "
     "item available but size could be greater than zero if an offer is in progress.”"),
    ("rxjava", "SpscArrayQueue.isEmpty, SpscLinkedArrayQueue.isEmpty",
     "`isEmpty()` returns `false` for a queue that a completed `poll` has emptied",
     "`SimpleQueue.isEmpty()` warns that “it is possible this method returns false but then poll() returns null” "
     "(it names fused functions as the reason). A judgement call."),
    ("akka", "AbstractBoundedNodeQueue.isEmpty",
     "`true` although the queue holds an element during the whole call",
     "No Javadoc; the unbounded sibling documents “true if queue was empty at some point in the past”, and Akka's "
     "own use (`hasMessages`) repeats the check."),
    ("neo4j", "SeqMpmcLongQueue.takeOrDefault",
     "reports “empty” although a value is queued and no offer is in flight — under the relaxed model only "
     "(JAM21 and the Arm model allow it; `sc` passes)",
     "The interface lets a value be refused, and the algorithm already answers “empty” under sequential consistency "
     "while an earlier offer is in flight. The only caller loses a cache hit."),
    ("vertx", "AccessMode.CONCURRENT (context locals)",
     "two threads each `put` one local and `get` the other, and both read `null` — under the relaxed model only "
     "(store buffering; `sc` passes)",
     "Documented as “thread safety and atomicity” per local, nothing about ordering; `setRelease` was chosen on "
     "purpose in review."),
    ("ktor", "Events.unsubscribe",
     "returns while the registration is still linked, if another thread is unsubscribing the same handler; the caller's "
     "next `raise` still calls it",
     "`Events` states no threading contract; the lock-free list underneath documents that a `false` from `remove` “does "
     "not guarantee that remove was actually complete”."),
    ("metrics", "SlidingTimeWindowMovingAverages (Meter)",
     "a mark that follows a tick is counted in the previous second's bucket — under the relaxed model only "
     "(store buffering; `sc` passes)",
     "One misattributed event; rates are not promised to be linearizable, and the upstream report of this "
     "data race was closed as “not planned” by the stale-issue bot (#3347)."),
    ("netty", "MpscIntQueue.drain",
     "returns nothing although an `offer` of a later slot has completed",
     "Documented as “Remove up to the given limit of elements”; it stops at the first unfilled slot, like the "
     "relaxed drain of the JCTools original."),
]

# Executions the relaxed model allows that are not counted as bugs: (repo slug, structure, outcome, why not)
SPEC_ONLY = [
    ("cassandra", "Accumulator.get / snapshot", "`get(0)` returns `null` for an index below `size()`",
     "Relayed visibility: the slot was published by another adder that saw it through a plain read. JAM21 and the Arm model forbid it."),
    ("spring", "SubscriberInputStream", "`read()` stays parked after `onComplete`",
     "JAM21 allows it (the read half of a release CAS is a plain read); the Arm model forbids it for HotSpot's code with and without LSE; x86 forbids it."),
    ("spring", "SubscriberInputStream", "`read()` throws an exception without a cause",
     "Needs two reads of one plain field by the same thread to disagree."),
    ("guava", "LocalCache.isEmpty / MapMakerInternalMap.isEmpty", "`true` for a map that is never empty",
     "Allowed by JAM21 and the Arm model, but a plain load of the reader would have to stay unsatisfied across five complete map operations of another thread."),
    ("resilience4j", "EventProcessor.hasConsumers", "an event is dropped after an earlier one was delivered",
     "Two reads of the plain flag `consumerRegistered` would have to go backwards; the flag is already removed on upstream master."),
    ("netty", "RefCnt.release", "two `release(2)` calls both throw",
     "Each thread releases references the other is retaining concurrently, with nothing ordering them; the plain read is a deliberate fast path."),
    ("skywalking", "datacarrier Buffer", "an element is delivered twice, or as `null`",
     "Needs reads after `join` to return an overwritten plain write, or two reads of one slot to disagree."),
    ("disruptor", "Sequence.get", "two `get()` calls of one thread go backwards",
     "JAM21 forbids it; it appears in some executions the checker printed for the gating finding."),
    ("neo4j", "MemoryPoolImpl", "a heap and a native reservation each miss the other, so a strict limit could be exceeded",
     "JAM21 allows store buffering between a volatile update and an acquire read. No HotSpot back end produces it: "
     "`lock xadd` on x86, and on AArch64 the atomic update followed by `LDAR` is ordered (Arm model: Never). The code "
     "is correct only because `getAcquire` is compiled as strongly as a volatile read."),
    ("clojure", "ASeq.hashCode", "returns 0 for a list whose hash is already cached",
     "Two plain reads of `_hash`; the second would have to return an older value than the first. JAM21 allows it, the Arm "
     "model does not. Upstream removed this second read from four sibling classes (CLJ-2091) but not from `ASeq`."),
    ("hystrix", "LongMaxUpdater.update", "an update is lost: `max()` returns less than a completed `update`",
     "A reader reaches a freshly published cell through a plain array slot and reads the default of its volatile field. "
     "JAM21 allows it; the Arm model answers Never for HotSpot's instructions. The JDK's own `Striped64` has the same shape."),
    ("hystrix", "LongAdder.add", "an add is lost",
     "The checker lets a CAS read the default value of a volatile field of a racily published object; JAM21 forbids it."),
    ("hystrix", "HystrixRequestContext", "a context that was shut down is seen as alive again by the same thread",
     "Needs later plain reads of one field to return an older value than an earlier read."),
    ("sentinel", "ClusterNode.getOrCreateOriginNode", "`NullPointerException` through a double-checked lock without `volatile`",
     "JAM21 allows it. For HotSpot's code a barrier at the end of the `HashMap.Node` constructor lies between the node's "
     "initialization and its publication, and the Arm model answers Never. Upstream made the sibling fields volatile (#166)."),
    ("jdk", "ConcurrentHashMap", "a `remove` of a bin head and a value replacement in another bin do not see each other",
     "The checker leaves a release store and an acquire load unordered; JAM21 orders them through the volatile accesses in "
     "between and answers Never, and so does the Arm model."),
    ("jdk", "ConcurrentSkipListMap", "a key inserted successfully is absent afterwards: a traversal read the default `val` "
     "of a node being inserted and unlinked it",
     "JAM21 allows it, but the second load takes its address from the first, which no CPU reorders (Arm model: Never). "
     "The class comment states this reliance on dependent reads."),
    ("jdk", "LongAdder", "an add is lost when it meets a cell another thread has just attached",
     "Publication through a plain array slot of an object whose volatile field was initialized before; JAM21 and the Arm "
     "model forbid it."),
    ("eclipse-collections", "ConcurrentHashMapUnsafe.size", "`size()` goes backwards while only insertions are in flight",
     "Two plain reads of one counter slot would have to disagree in the wrong order (JAM21: Sometimes; Arm model: Never), "
     "and nothing promises monotonic sizes. The twin class reads the same counters through `AtomicIntegerArray`."),
    ("hikaricp", "ProxyLeakTaskFactory.schedule", "a leak-detection task is scheduled with delay 0 when the threshold is changed",
     "Two plain reads of `leakDetectionThreshold` would have to disagree in the wrong order (JAM21: Sometimes; Arm model: "
     "Never). At most one spurious warning."),
    ("kafka", "TopicPartition.hashCode", "returns 0 for a partition whose hash is already cached",
     "Two plain reads of `hash` (`if (hash != 0) return hash;`); the second would have to return an older value than "
     "the first. JAM21 allows it, the Arm model does not."),
    ("dubbo", "TimeWindowQuantile.quantile", "`NullPointerException` at a pane rollover",
     "Unsafe publication of a digest with one non-final field. JAM21 allows it; HotSpot ends a constructor that wrote a "
     "final field with a barrier, and with it the Arm model answers Never."),
    ("intellij", "AtomicClearableLazyValue.isCached", "returns `true`, then `false`, with no `drop()` in between",
     "Two plain reads of one field would have to disagree in the wrong order (JAM21: Sometimes; Arm model: Never)."),
    ("akka", "Props.actorClass", "returns `null` to a second thread, for a `Props` documented as “immutable, so it is "
     "thread-safe and fully shareable”",
     "The lazily cached class is read twice from a plain field (`if (f eq null) f = …; f`). JAM21 allows the second read "
     "to return the older value, but no CPU does (Arm model: Never), so it takes a compiler that reorders the two "
     "loads. This is the textbook broken form of the single-check idiom; reading the field once into a local removes it."),
]

# Candidates the agents raised and nobody verified: (repo slug, what, what is missing)
UNVERIFIED = [
    ("rocketmq", "`ReferenceResource.shutdown()`: two concurrent first calls both release the initial reference, and "
     "`cleanup()` runs while a successful `hold()` is outstanding (all three checkers fail the scenario)",
     "A contract and a caller: nothing documents concurrent `shutdown()`, and that two callers reach the same mapped "
     "file at once in a broker was only read."),
    ("intellij", "`EventDispatcher.getMulticaster()` publishes a `java.lang.reflect.Proxy` through a plain field (“benign race”); "
     "a second thread could see the proxy before its handler",
     "Any execution: the checker cannot see inside the JDK proxy. Litmus only (JAM21 and the Arm model: Sometimes)."),
    ("scala", "`Enumeration.values`: two first callers each build a `ValueSet`, and a reader could see one before its "
     "non-final field",
     "The checker passes — the agent attributes it to a gap of the checker — and HotSpot's barrier at the end of a "
     "constructor that writes a final field masks it."),
    ("dubbo", "`ReferenceCountedResource.retain()` can succeed on a destroyed resource (all three checkers fail the scenario)",
     "A caller: the class has no subclass in 3.3.7, and the copy of the algorithm elsewhere is called under a map lock."),
    ("pulsar", "`ConcurrentOpenLongPairRangeSet.size()` can cache a stale size (check-then-act on two volatile fields)",
     "Code reading only; the class documents no more than “A Concurrent set”."),
    ("akka", "`BoundedNodeMessageQueue` still carries the `MultipleConsumerSemantics` marker although the queue is "
     "single-consumer, so a `BalancingDispatcher` may accept it",
     "Code reading only; using the queue with two consumers in a test would violate its documented contract."),
    ("caffeine", "`StripedBuffer` may publish a new ring buffer (plain array store) before its write counter",
     "Code reading only; the litmus test cannot run because the checker fails on `VarHandle.set(long field, int)`."),
    ("rxjava", "`ReplaySubject` / `VolatileSizeArrayList`: a reader may see `null` while the backing `ArrayList` grows",
     "The checker cannot see inside `Arrays.copyOf`; no hardware run."),
    ("spring", "`ConcurrentLruCache`: a drain request (`lazySet(REQUIRED)`) can be lost against the drainer",
     "Only litmus evidence (JAM21 and Arm: Sometimes); the test was never run, no jcstress."),
    ("spring", "`ConcurrentReferenceHashMap`: rebuilt references are stored into plain array slots read without the lock",
     "`java.lang.ref.Reference` is invisible to the checker; the test was never run."),
    ("skywalking", "`AtomicRangeInteger.get()` can return the upper bound; `ConsumeDriver.begin()` can start threads twice",
     "Code reading only."),
    ("netty", "`ConcurrentSkipListIntObjMultimap.replace` looks only at the first node of a key",
     "Code reading only."),
    ("reactor", "`NextProcessor.dispose()`, `ListCompositeDisposable.size()`, `Operators.MonoSubscriber.cancel()`",
     "Code reading only."),
]
