// Neo4j 2026.10.2 (neo4j-id-generator) — org.neo4j.internal.id.indexed.SeqMpmcLongQueue:
// Vyukov's bounded MPMC queue over one AtomicLongArray. The positions are read with getOpaque and claimed with
// weakCompareAndSetPlain, the data cells are plain, and the per-slot sequence numbers are written with setRelease
// and read with getAcquire ("This makes the queue correct on relaxed memory architectures", class Javadoc).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.neo4j.internal.id.indexed.SeqMpmcLongQueue
import kotlin.concurrent.thread

/**
 * One producer thread and one consumer thread (a legal use of an MPMC queue; with one thread per role the queue
 * is linearizable under sequential consistency, see [SeqMpmcSpuriousEmptyTest] for why two producers are not).
 *
 * Capacity 2, one element queued. The consumer takes twice while the producer offers twice.
 * Suspicion: the consumer's setRelease of slot 0's sequence and the producer's setRelease of slot 1's sequence
 * are each followed by a getAcquire of the other slot's sequence (store buffering), so the second take can
 * report "empty" and the second offer "full" in the same execution.
 */
class FindingSeqMpmcOfferTakeSbTest {
    private val q = SeqMpmcLongQueue(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x.toLong())
    @Operation(nonParallelGroup = "consumer") fun take(): Long = q.takeOrDefault(-1L)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSeqMpmcOfferTakeSbTest::offer, 0) }
                parallel {
                    thread { actor(FindingSeqMpmcOfferTakeSbTest::take); actor(FindingSeqMpmcOfferTakeSbTest::take) }
                    thread { actor(FindingSeqMpmcOfferTakeSbTest::offer, 1); actor(FindingSeqMpmcOfferTakeSbTest::offer, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Found by [SeqMpmcSafetyLitmusTest] ("offer then take": v1=-1 v2=1 d1=2), minimized here.
 *
 * One value is queued. Thread 2 offers a second value and then takes; thread 1 takes once.
 * No offer overlaps another offer, so under sequential consistency the queue is linearizable here:
 * the two takes return the two values in one order or the other.
 * Suspicion: thread 1 reads the take position that thread 2's take has advanced (getOpaque of a location written
 * by weakCompareAndSetPlain, no happens-before), and then misses the sequence number that thread 2's EARLIER
 * offer published with setRelease, so it reports "empty" for a queue whose head is completely published.
 */
class FindingSeqMpmcStaleEmptyTest {
    private val q = SeqMpmcLongQueue(2)

    @Operation(nonParallelGroup = "producer") fun offer(x: Int): Boolean = q.offer(x.toLong())
    @Operation fun take(): Long = q.takeOrDefault(-1L)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSeqMpmcStaleEmptyTest::offer, 1) }
                parallel {
                    thread { actor(FindingSeqMpmcStaleEmptyTest::take) }
                    thread { actor(FindingSeqMpmcStaleEmptyTest::offer, 2); actor(FindingSeqMpmcStaleEmptyTest::take) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Two producers and a take, no role restriction. Expected to fail under plain interleavings: a producer that has
 * claimed position 0 but not yet published it hides the completed offer at position 1 from takeOrDefault
 * (the algorithm has no producer-index check on the empty path). Kept as a record of that by-design behaviour.
 */
class SeqMpmcSpuriousEmptyTest {
    private val q = SeqMpmcLongQueue(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x.toLong())
    @Operation fun take(): Long = q.takeOrDefault(-1L)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(SeqMpmcSpuriousEmptyTest::offer, 1) }
                    thread { actor(SeqMpmcSpuriousEmptyTest::offer, 2); actor(SeqMpmcSpuriousEmptyTest::take) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/**
 * Safety of the multi-producer / multi-consumer paths, as assertions instead of linearizability
 * (the "empty" and "full" answers are not linearizable by design): every accepted value is taken exactly once,
 * nothing else is ever taken, and a drain by the main thread after the workers have been joined finds the rest.
 */
class SeqMpmcSafetyLitmusTest {
    /** Two queued values, two concurrent consumers: each must get one of them, none may see "empty". */
    private fun twoConsumers(model: Model, stop: Boolean): Exploration<String> =
        explore(model, invocations = 10_000, stopOnException = stop) {
            val q = SeqMpmcLongQueue(2)
            q.offer(1L)
            q.offer(2L)
            var a = -2L
            var b = -2L
            val t1 = thread { a = q.takeOrDefault(-1L) }
            val t2 = thread { b = q.takeOrDefault(-1L) }
            t1.join(); t2.join()
            val rest = q.takeOrDefault(-1L)
            val ok = rest == -1L && ((a == 1L && b == 2L) || (a == 2L && b == 1L))
            if (stop && !ok) error("two consumers: a=$a b=$b rest=$rest")
            "a=$a b=$b rest=$rest ok=$ok"
        }

    /** Empty queue of capacity 2, two concurrent producers: both must be accepted and both values must be there. */
    private fun twoProducers(model: Model, stop: Boolean): Exploration<String> =
        explore(model, invocations = 10_000, stopOnException = stop) {
            val q = SeqMpmcLongQueue(2)
            var a = false
            var b = false
            val t1 = thread { a = q.offer(1L) }
            val t2 = thread { b = q.offer(2L) }
            t1.join(); t2.join()
            val x = q.takeOrDefault(-1L)
            val y = q.takeOrDefault(-1L)
            val z = q.takeOrDefault(-1L)
            val ok = a && b && z == -1L && ((x == 1L && y == 2L) || (x == 2L && y == 1L))
            if (stop && !ok) error("two producers: a=$a b=$b x=$x y=$y z=$z")
            "a=$a b=$b x=$x y=$y z=$z ok=$ok"
        }

    /**
     * Each thread offers one value and then takes once; the main thread drains afterwards.
     * A take may answer "empty" (see [SeqMpmcSpuriousEmptyTest]); the values 1 and 2 must each come out exactly once.
     */
    private fun offerThenTake(model: Model, stop: Boolean): Exploration<String> =
        explore(model, invocations = 10_000, stopOnException = stop) {
            val q = SeqMpmcLongQueue(2)
            var o1 = false
            var o2 = false
            var v1 = -2L
            var v2 = -2L
            val t1 = thread { o1 = q.offer(1L); v1 = q.takeOrDefault(-1L) }
            val t2 = thread { o2 = q.offer(2L); v2 = q.takeOrDefault(-1L) }
            t1.join(); t2.join()
            val d1 = q.takeOrDefault(-1L)
            val d2 = q.takeOrDefault(-1L)
            val ones = (if (v1 == 1L) 1 else 0) + (if (v2 == 1L) 1 else 0) + (if (d1 == 1L) 1 else 0) + (if (d2 == 1L) 1 else 0)
            val twos = (if (v1 == 2L) 1 else 0) + (if (v2 == 2L) 1 else 0) + (if (d1 == 2L) 1 else 0) + (if (d2 == 2L) 1 else 0)
            val empties = (if (v1 == -1L) 1 else 0) + (if (v2 == -1L) 1 else 0) + (if (d1 == -1L) 1 else 0) + (if (d2 == -1L) 1 else 0)
            val ok = o1 && o2 && ones == 1 && twos == 1 && empties == 2
            if (stop && !ok) error("offer then take: o1=$o1 o2=$o2 v1=$v1 v2=$v2 d1=$d1 d2=$d2")
            "o1=$o1 o2=$o2 v1=$v1 v2=$v2 d1=$d1 d2=$d2 ok=$ok"
        }

    /** Returns a description of the problem found by one litmus program, or null. */
    private fun problem(name: String, model: Model, all: Exploration<String>, rerun: () -> Exploration<String>): String? {
        printExploration("$name, $model", all)
        if (!all.exhausted) println("NOTE: $name, $model: not exhausted within the invocation budget")
        if (all.failure != null) return "$name: checker failure"
        if (all.exceptions.isNotEmpty()) return "$name: exceptions ${all.exceptions}"
        val bad = all.values.filter { it.endsWith("ok=false") }
        if (bad.isEmpty()) return null
        println("VIOLATION in $name under $model: ${bad.size} of ${all.values.size} executions: ${bad.toSet()}")
        printExploration("$name, $model, first violating execution", rerun())
        return "$name: ${bad.toSet()}"
    }

    private fun verify(model: Model) {
        val problems = listOfNotNull(
            problem("two consumers", model, twoConsumers(model, false)) { twoConsumers(model, true) },
            problem("two producers", model, twoProducers(model, false)) { twoProducers(model, true) },
            problem("offer then take", model, offerThenTake(model, false)) { offerThenTake(model, true) },
        )
        if (problems.isNotEmpty()) throw AssertionError("SeqMpmcLongQueue under $model: $problems")
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)
}
