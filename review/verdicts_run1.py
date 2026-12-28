"""Correctness verdicts of the first run (40 repositories), and the catalogue of Lincheck defects.

Every finding and every rejected candidate of the first report gets one of the verdicts of GUIDE-ADDENDUM.md §D:
REAL-BUG, LINCHECK-FALSE-POSITIVE (model | tool), SPEC-ONLY, BY-DESIGN, WRONG-TEST, UNVERIFIED.
`LINCHECK_ISSUES` lists what is wrong in Lincheck (the current status and the fixing commits are in
data/lincheck-issues.json).
"""

# --- Lincheck defects ------------------------------------------------------------------------------------------------
# kind: tool (an API or situation the checker does not handle), model (the relaxed model accepts an execution that
# cannot happen), report, performance, false-negative (the checker misses real behaviour).
LINCHECK_ISSUES = [
    dict(id="L01", kind="tool",
         title="`sun.misc.Unsafe.putOrderedInt/Long/Object` are not modelled",
         effect="Every Unsafe-based queue in the JCTools style returned wrong results even single-threaded: the "
                "release write happened in real memory only and later reads were served a stale value.",
         seen_in="jctools, agrona, akka, quasar, netty (shaded JCTools)"),
    dict(id="L02", kind="tool",
         title="`getAndUpdate`, `updateAndGet`, `getAndAccumulate`, `accumulateAndGet` of JDK atomics are not modelled",
         effect="The update is invisible to the checker; a later `get()` returns the old value.",
         seen_in="resilience4j, kafka, rxjava, metrics and most libraries built on atomics"),
    dict(id="L03", kind="tool",
         title="`jdk.internal.misc.Unsafe.getAndBitwise*` loops are not modelled (JDK 17 `Condition.await`)",
         effect="A thread waiting on a `ReentrantLock` condition never observes `signal()`: false hang report.",
         seen_in="every structure that uses `Condition` on JDK 17"),
    dict(id="L04", kind="tool",
         title="`java.util.Arrays.fill` writes are invisible",
         effect="An array cleared with `Arrays.fill` keeps its old contents for every later read.",
         seen_in="disruptor, eclipse-collections, hdrhistogram"),
    dict(id="L05", kind="tool",
         title="`VarHandle.storeStoreFence/loadLoadFence` and the `Unsafe` fences are not modelled",
         effect="False failures under the relaxed model: every `StampedLock` optimistic read on JDK 17 validates a "
                "torn read; Caffeine's expiring caches show a new write time with an old value; store buffering "
                "stays possible across `Unsafe.fullFence()`.",
         seen_in="pulsar, caffeine, and every StampedLock user"),
    dict(id="L06", kind="tool",
         title="The managed strategy calls `equals` of the receiver of every analysed method call",
         effect="User code runs inside the checker: Clojure's `LazySeq.equals` realises the sequence (the checker "
                "itself forced every lazy sequence); an `equals` that takes a lock gave a false hang report.",
         seen_in="clojure, eclipse-collections"),
    dict(id="L07", kind="tool",
         title="An out-of-bounds array access in tested code crashes the experimental checker",
         effect="Internal error instead of the program's `ArrayIndexOutOfBoundsException`.",
         seen_in="pulsar"),
    dict(id="L08", kind="tool",
         title="`Object.clone()` of a non-array object is unknown to the object tracker",
         effect="`NullPointerException` inside the checker at the first write to the clone.",
         seen_in="pulsar"),
    dict(id="L09", kind="tool",
         title="Fields of Java `record` classes cannot be accessed in tested code",
         effect="`IllegalStateException: Cannot get object offset of field`, also single-threaded.",
         seen_in="pulsar, neo4j"),
    dict(id="L10", kind="model",
         title="A read does not make its source write visible to later events; fences do not order plain accesses",
         effect="The relaxed model accepts relayed visibility through a plain read, a write-after-read whose value "
                "is later lost, two writers each reading back the other's value, and two plain reads separated by "
                "an acquire fence going backwards. JAM21 forbids all four and no hardware produces them. "
                "(The checker's plain accesses follow the letter of JLS §17.4: happens-before consistency only.)",
         seen_in="cassandra, skywalking, disruptor, hystrix, jdk (LongAdder)"),
    dict(id="L11", kind="model",
         title="Volatile accesses do not order the weaker accesses around them",
         effect="A volatile write or CAS followed by another volatile access of the same thread is a full fence on "
                "every platform HotSpot targets and in JAM21 (and a volatile write happens-before every later "
                "read of the same variable by JLS §17.4.4); the checker orders volatile accesses only among "
                "themselves. `java.util.concurrent.ConcurrentHashMap` and `LongAdder` fail under the relaxed "
                "model for this reason, and so does every library built on them. (JAM21 goes further and treats "
                "two volatile *reads* in a row as a fence; x86 and Arm do not, and there the checker is right.)",
         seen_in="jdk (ConcurrentHashMap), hystrix"),
    dict(id="L12", kind="tool", title="`VarHandle.getAndBitwise*` is not modelled", effect="The update is invisible.",
         seen_in="probe only"),
    dict(id="L13", kind="tool", title="Reflective field writes and `MethodHandle` writes are not modelled",
         effect="The update is invisible.", seen_in="probe only"),
    dict(id="L14", kind="tool", title="Blocking `take`/`put` of JDK blocking queues do not terminate",
         effect="No result within the time budget.", seen_in="probe only"),
    dict(id="L15", kind="tool",
         title="Objects allocated in code the checker does not instrument change identity on replay",
         effect="Internal error “Expected to replay event …” (`Duration.ofSeconds`, `ByteBuffer.wrap`, `Arrays.asList`, "
                "`array.clone()`).", seen_in="resilience4j, spring, guava"),
    dict(id="L16", kind="tool",
         title="Objects the checker has not registered: `Enum.values()[i]`, objects captured by a lambda created before "
               "the execution, JDK class initialisers running in tested code",
         effect="`NullPointerException` in `get*AccessMemoryLocation`, then replay errors.",
         seen_in="resilience4j, guava, spring, caffeine"),
    dict(id="L17", kind="tool", title="`Unsafe.unpark(Object)` makes the instrumentation emit unverifiable bytecode",
         effect="`VerifyError`; the calling class stays uninstrumented.", seen_in="agrona"),
    dict(id="L18", kind="tool",
         title="Value type mismatches (a `long` written into a `byte[]`, `VarHandle.set(longField, int)`)",
         effect="`ClassCastException` inside the checker.", seen_in="agrona, caffeine"),
    dict(id="L19", kind="tool", title="`suspend` operations and `startCoroutine` under the experimental strategy",
         effect="Replay errors and `NullPointerException`; the classic strategy passes.", seen_in="coroutines"),
    dict(id="L20", kind="tool", title="Static state survives from one explored execution to the next",
         effect="The second execution sees leftovers: “Check failed” and replay errors.",
         seen_in="tomcat, druid, skywalking, hikaricp"),
    dict(id="L21", kind="false-negative",
         title="Field stores before the super-constructor call, `Arrays.copyOf`, and `Reference.referent` are invisible",
         effect="Unsafe publication through them cannot be seen.", seen_in="scala, rxjava, spring"),
    dict(id="L22", kind="tool", title="An `AtomicInteger` subclass that declares its own `get(int)`",
         effect="Checker crash “wrong number of arguments”.", seen_in="rxjava"),
    dict(id="L23", kind="false-negative",
         title="Results are verified against the causal order of operations, not the real-time order",
         effect="A real-time linearizability violation can pass under the experimental strategy.",
         seen_in="cassandra, rxjava"),
    dict(id="L24", kind="false-negative",
         title="Classic strategy: no switch point inside the function-update methods of atomics; loop bound",
         effect="A race between `get()` and `updateAndGet()` is invisible to the classic strategy; a loop of ten or "
                "more iterations in the initial part ends the exploration after one invocation.",
         seen_in="resilience4j, kafka, clojure, hystrix, sentinel"),
    dict(id="L25", kind="tool",
         title="JDK 21: capturing lambdas inside JDK classes; a named `Thread` subclass joined in tested code; "
               "exceptions built by the JDK inside tested code",
         effect="`InaccessibleObjectException`, `NullPointerException`, or an internal error.", seen_in="neo4j, ktor"),
    dict(id="L26", kind="performance", title="Lock-based code and CAS retry loops are slow under the experimental strategy",
         effect="Timeouts where the classic strategy finishes in seconds.", seen_in="nine repositories"),
    dict(id="L27", kind="report",
         title="Reports: plain accesses labelled `Volatile` under SC, no line numbers, no exploration statistics on a pass",
         effect="Triage takes longer.", seen_in="reactor, spring, rxjava, quasar"),
    dict(id="L28", kind="tool", title="`Lincheck.runConcurrentTest` cannot select the memory model",
         effect="The lambda entry point always explores under sequential consistency.", seen_in="harness"),
    # Found in the second run.
    dict(id="L29", kind="tool",
         title="A non-virtual `hashCode()` call (`super.hashCode()`, scalac's trait forwarders) is rewritten into a virtual one",
         effect="`ConstantHashCodeTransformer` replaces every `hashCode()` call instruction, also INVOKESPECIAL, by a helper "
                "that calls `obj.hashCode()` virtually: the overriding method calls itself forever, and all three "
                "checkers report “The execution has hung”.",
         seen_in="finagle (run 2)"),
    dict(id="L30", kind="tool",
         title="`treatAsAtomic()` guarantees under the experimental strategy",
         effect="A method declared atomic for the scheduler makes the `sc` and `jmm` runs report false failures "
                "(a fresh `MVStore` answering `commit(): 3`); the classic strategy handles the same guarantee.",
         seen_in="h2 (run 2)"),
    dict(id="L31", kind="tool",
         title="`java.util.concurrent.atomic.AtomicStampedReference` and exceptions built by logging frameworks",
         effect="`AtomicStampedReference` is neither modelled nor instrumented (missed interleavings); a jboss-logging "
                "message-bundle exception (`Arrays.copyOfRange` + `Throwable.setStackTrace`) crashes the `sc` run with "
                "a `NullPointerException` in `getArrayAccessMemoryLocation`.",
         seen_in="jetty, jboss-threads (run 2)"),
    dict(id="L32", kind="model",
         title="The write of a release-mode compare-and-set can stay invisible across later volatile reads of its thread",
         effect="`LongAdder.increment()` updates `base` with `weakCompareAndSetRelease`; the relaxed model treats that "
                "write like a `lazySet` store, so two threads that each increment one counter and then read the "
                "other's with a volatile read can both miss the other's increment. HotSpot never emits a CAS whose "
                "store can be buffered (x86: `lock cmpxchg`; AArch64: `STLXR`/`CASL` followed by `LDAR`), and JAM21, "
                "the Arm model and x86-TSO all answer Never.",
         seen_in="conversant-disruptor (run 2)"),
    dict(id="L33", kind="tool",
         title="An array produced by `clone()` and stored in tracked memory breaks replay",
         effect="Internal error “Expected to replay event …” under the experimental strategy; Bucket4j's "
                "`LockFreeBucket` copies its state with `long[].clone()` on every operation and cannot be checked.",
         seen_in="bucket4j (run 2); first seen in resilience4j (run 1, L15)"),
    dict(id="L34", kind="tool",
         title="`Object.wait(0)` is modelled as a timed wait that elapses at once",
         effect="`wait(long)` and `wait(long, int)` are always treated as waits with a timeout "
                "(`MonitorTransformers.kt`: both call `Injections.waitWithTimeout`; `ManagedStrategy.wait`: "
                "“timeouts occur instantly”), although a timeout of 0 means “wait until notified”. A lost wake-up "
                "behind `wait(0)` therefore cannot be shown (missed bug, not a false report): "
                "Hadoop's `AbstractService.waitForServiceToStop(0)` was left untested for this reason.",
         seen_in="hadoop (run 2)"),
]

# --- Candidates of the first run that were rejected -----------------------------------------------------------------
# Index into SPEC_ONLY of site/content/findings_more.py -> (verdict, false-positive kind, Lincheck issues, basis).
SPEC_ONLY_VERDICTS = {
    0: ("LINCHECK-FALSE-POSITIVE", "model", ["L10"], "JAM21: Never; Arm model: Never; x86: a store is visible to all cores at once (relayed visibility through a plain read)"),
    1: ("SPEC-ONLY", None, [], "JAM21: Sometimes; Arm model: Never; x86: impossible"),
    2: ("SPEC-ONLY", None, [], "two plain reads of one field disagree: JAM21 Sometimes, no hardware"),
    3: ("SPEC-ONLY", None, [], "JAM21 and Arm model: Sometimes, but a load would have to stay unsatisfied across five map operations"),
    4: ("SPEC-ONLY", None, [], "two plain reads of one field go backwards: JAM21 Sometimes, no hardware"),
    5: ("WRONG-TEST", None, [], "the scenario needs the client to release references another thread is still retaining"),
    6: ("LINCHECK-FALSE-POSITIVE", "model", ["L10"], "a read after both writes returns the overwritten one: JAM21 Never, and no hardware lets a location go back to an overwritten value; the other variant needs two plain reads to disagree (SPEC-ONLY)"),
    7: ("LINCHECK-FALSE-POSITIVE", "model", ["L10"], "JAM21: Never (two plain reads separated by an acquire fence); x86 and Arm keep a thread's loads of one location coherent"),
    8: ("SPEC-ONLY", None, [], "JAM21: Sometimes; no HotSpot back end produces it (Arm model: Never)"),
    9: ("SPEC-ONLY", None, [], "two plain reads of one field go backwards: JAM21 Sometimes, Arm model Never"),
    10: ("SPEC-ONLY", None, [], "JAM21: Sometimes; Arm model: Never for HotSpot's instructions"),
    11: ("LINCHECK-FALSE-POSITIVE", "model", ["L10", "L11"], "JAM21: Never; Arm model: Never (a CAS reads the default of a volatile field written before publication)"),
    12: ("SPEC-ONLY", None, [], "plain reads of one field go backwards: JAM21 Sometimes, no hardware"),
    13: ("SPEC-ONLY", None, [], "JAM21: Sometimes; HotSpot ends the constructor with a barrier (Arm model: Never)"),
    14: ("LINCHECK-FALSE-POSITIVE", "model", ["L11"], "JAM21: Never; Arm model: Never (volatile accesses between the release store and the acquire load)"),
    15: ("SPEC-ONLY", None, [], "JAM21: Sometimes; no CPU reorders the dependent load (Arm model: Never)"),
    16: ("LINCHECK-FALSE-POSITIVE", "model", ["L10", "L11"], "JAM21: Never; Arm model: Never"),
    17: ("SPEC-ONLY", None, [], "two plain reads of one counter disagree: JAM21 Sometimes, Arm model Never; no contract either"),
    18: ("SPEC-ONLY", None, [], "two plain reads disagree: JAM21 Sometimes, Arm model Never"),
    19: ("SPEC-ONLY", None, [], "two plain reads of one field go backwards: JAM21 Sometimes, Arm model Never"),
    20: ("SPEC-ONLY", None, [], "JAM21: Sometimes; HotSpot ends the constructor with a barrier (Arm model: Never)"),
    21: ("SPEC-ONLY", None, [], "two plain reads disagree: JAM21 Sometimes, Arm model Never"),
    22: ("SPEC-ONLY", None, [], "two plain reads disagree: JAM21 Sometimes, Arm model Never"),
}

# False failure reports of the first run that were caused by an unmodelled API (they never reached the candidate
# tables: the agents or the lead recognised them as tool gaps): (slug, structure, what was reported, issues, basis).
TOOL_FALSE_POSITIVES = [
    ("caffeine", "BoundedLocalCache with expiration", "a read returns a new write time with an old value",
     ["L05"], "`sc` passes; the two fences Caffeine pairs are ignored (ToolGapStoreStoreFenceTest)"),
    ("pulsar", "ConcurrentLongLongPairHashMap (StampedLock)", "an optimistic read validates a torn pair",
     ["L05"], "`sc` passes; JAM21 Never with the fences, Sometimes without; Arm model Never"),
    ("clojure", "LazySeq", "a lazy sequence is realised more than once / at the wrong time (all three checkers)",
     ["L06"], "the checker's own `equals` call realises the sequence"),
    ("eclipse-collections", "MultiReaderHashBag", "the classic checker reports a hang",
     ["L06"], "`equals`, called by the checker, takes the bag's read lock"),
    ("jctools", "Unsafe-based queues (MpscArrayQueue and others)", "wrong results in single-threaded scenarios",
     ["L01"], "fails under `sc` too; disappears with the fix"),
    ("resilience4j", "structures updating through `updateAndGet`", "`get()` returns the value before the update",
     ["L02"], "fails under `sc` too; disappears with the fix"),
    ("jdk", "`ReentrantLock` + `Condition` on JDK 17", "“Concurrent test has hung”", ["L03"],
     "fails under `sc` too; disappears with the fix"),
    ("disruptor", "arrays reset with `Arrays.fill`", "stale array contents", ["L04"],
     "fails under `sc` too; disappears with the fix"),
    ("pulsar", "ConcurrentBitSet (`clone`), ConcurrentLongHashMap (records), scan during clear (bounds)",
     "internal checker errors instead of results", ["L07", "L08", "L09"], "`classic` passes or reports the program's own exception"),
]
