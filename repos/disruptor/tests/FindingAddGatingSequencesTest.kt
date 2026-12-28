// LMAX Disruptor 4.0.0 — a consumer joins a ring buffer that is being published to:
// RingBuffer.addGatingSequences(gate) racing with a producer (the pattern of the upstream
// DynamicallyAddHandler example; SequenceGroup.addWhileRunning shares the code, SequenceGroups.addSequences).
//
// Safety property: once addGatingSequences has returned with the gate at g, the producer does not reuse
// the slot of event g + 1 before the gate moves, so the joined consumer finds event g + 1 intact.
// The producer publishes value s + 1 under sequence s, so the consumer's first event must carry g + 2.
//
// The check is an assertion, not linearizability: between adding the gate and giving it its final value,
// addSequences shows the producer a provisional (lower) gate, so tryPublishEvent can report "full" early;
// that is conservative and intended, and it makes the capacity results non-linearizable even under SC.
import com.lmax.disruptor.BusySpinWaitStrategy
import com.lmax.disruptor.RingBuffer
import com.lmax.disruptor.Sequence
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/**
 * A gating sequence that remembers the first value addSequences gave it:
 * addSequences sets the new sequence to the cursor once before its CAS and once after it.
 */
class RecordingSequence : Sequence() {
    @JvmField var sets = 0
    @JvmField var firstSet = Long.MIN_VALUE

    override fun set(value: Long) {
        if (sets++ == 0) firstSet = value
        super.set(value)
    }
}

/**
 * What the main thread finds after the producer and the joining thread have finished.
 *
 * @param cursorBeforeCas the cursor value addSequences read before its CAS.
 * @param gate the cursor value addSequences read after its CAS: the final value of the gate.
 * @param published the number of events the producer published (sequences 0 until published).
 * @param firstEvent the value in the slot of event gate + 1, or 0 if that event is not published.
 */
data class JoinOutcome(val cursorBeforeCas: Long, val gate: Long, val published: Int, val firstEvent: Int) {
    /** The first event of the joined consumer is published, but its slot holds another event's value. */
    val wrapped: Boolean get() = firstEvent != 0 && firstEvent.toLong() != gate + 2

    /** The joining thread's two reads of the cursor did not go backwards. */
    val monotonic: Boolean get() = cursorBeforeCas <= gate
}

/** The producer publishes two events into a ring of one slot while another thread adds a gating sequence. */
private fun joinWhilePublishing(multiProducer: Boolean, capacityCheck: Boolean): JoinOutcome {
    val ring =
        if (multiProducer) RingBuffer.createMultiProducer(Events.FACTORY, 1, BusySpinWaitStrategy())
        else RingBuffer.createSingleProducer(Events.FACTORY, 1, BusySpinWaitStrategy())
    val gate = RecordingSequence()
    var published = 0
    val producer = thread {
        // Two events in a ring of one slot: the second reuses the slot of the first.
        if (ring.tryPublishEvent(Events.SET, 1)) published++
        if (capacityCheck) ring.hasAvailableCapacity(1)
        if (ring.tryPublishEvent(Events.SET, 2)) published++
    }
    val joiner = thread { ring.addGatingSequences(gate) }
    producer.join()
    joiner.join()
    val first = gate.get() + 1
    val firstEvent = if (first < published) ring.get(first).value else 0
    return JoinOutcome(gate.firstSet, gate.get(), published, firstEvent)
}

abstract class AddGatingSequencesLitmus(
    private val multiProducer: Boolean,
    private val capacityCheck: Boolean,
) {
    private fun run(model: Model, stopAt: Int): Exploration<JoinOutcome> {
        val multiProducer = multiProducer
        val capacityCheck = capacityCheck
        return explore(model, stopOnException = stopAt != STOP_NEVER) {
            val outcome = joinWhilePublishing(multiProducer, capacityCheck)
            val stop = when (stopAt) {
                STOP_AT_MONOTONIC_VIOLATION -> outcome.wrapped && outcome.monotonic
                STOP_AT_ANY_VIOLATION -> outcome.wrapped
                else -> false
            }
            if (stop) error("producer wrapped past the new gating sequence: $outcome")
            outcome
        }
    }

    private fun check(model: Model) {
        val all = run(model, STOP_NEVER)
        println(all)
        println(all.stats)
        check(all.exhausted) { "not exhausted" }
        check(all.failure == null && all.exceptions.isEmpty()) { "failure or exceptions" }
        val wrapped = all.values.filter { it.wrapped }
        if (wrapped.isEmpty()) return
        val monotonic = wrapped.filter { it.monotonic }
        println("VIOLATIONS: ${wrapped.size} executions, ${monotonic.size} of them with monotonic cursor reads in the joining thread")
        // Explore again, stopping at the first violating execution to print its execution graph;
        // prefer one in which the joining thread's cursor reads do not go backwards.
        println(run(model, if (monotonic.isNotEmpty()) STOP_AT_MONOTONIC_VIOLATION else STOP_AT_ANY_VIOLATION))
        throw AssertionError("the joined consumer's first event was overwritten: ${wrapped.toSet()}")
    }

    /** The classic model checker: interleavings of the real threads on real memory, failing at the first wrap. */
    @Test fun classic() {
        val multiProducer = multiProducer
        val capacityCheck = capacityCheck
        Lincheck.runConcurrentTest(20_000) {
            val outcome = joinWhilePublishing(multiProducer, capacityCheck)
            check(!outcome.wrapped) { "producer wrapped past the new gating sequence: $outcome" }
        }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)

    private companion object {
        const val STOP_NEVER = 0
        const val STOP_AT_MONOTONIC_VIOLATION = 1
        const val STOP_AT_ANY_VIOLATION = 2
    }
}

/** SingleProducerSequencer; the producer only calls tryPublishEvent (tryNext stores the cursor with a full fence). */
class FindingAddGatingSequencesTest : AddGatingSequencesLitmus(multiProducer = false, capacityCheck = false)

/** MultiProducerSequencer; the producer only calls tryPublishEvent (tryNext claims with a CAS). */
class FindingAddGatingSequencesMultiProducerTest : AddGatingSequencesLitmus(multiProducer = true, capacityCheck = false)

/** SingleProducerSequencer; the producer also asks hasAvailableCapacity(1) before its second publish. */
class FindingAddGatingSequencesCapacityCheckTest : AddGatingSequencesLitmus(multiProducer = false, capacityCheck = true)
