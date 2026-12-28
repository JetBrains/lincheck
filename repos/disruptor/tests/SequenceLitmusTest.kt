// LMAX Disruptor 4.0.0 — com.lmax.disruptor.Sequence as the memory model sees it.
// Since 4.0.0 the value is a plain long field: get() is a plain read followed by VarHandle.acquireFence(),
// set() is VarHandle.releaseFence() followed by a plain write, setVolatile() adds VarHandle.fullFence(),
// while compareAndSet / getAndAdd are volatile-mode VarHandle operations on the same field.
// The Javadoc calls get() "a volatile read" and setVolatile() "a volatile write".
// Each litmus program below lists the complete set of outcomes under SC and under the relaxed JMM.
import com.lmax.disruptor.Sequence
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class PlainCell {
    @JvmField var data: Int = 0
}

class SequenceLitmusTest {
    private fun <T> outcomes(name: String, model: Model, block: () -> T): Set<T> {
        val e = explore(model, block = block)
        println("== $name under $model")
        println(e)
        println(e.stats)
        check(e.exhausted) { "$name: not exhausted" }
        check(e.failure == null && e.exceptions.isEmpty()) { "$name: failure or exceptions" }
        return e.distinctValues
    }

    /** Message passing: a plain field written before set() must be visible after get() returned the new value. */
    private fun messagePassing(model: Model) = outcomes("messagePassing", model) {
        val cell = PlainCell()
        val s = Sequence()
        var seen = -1
        val writer = thread { cell.data = 1; s.set(0) }
        val reader = thread { if (s.get() == 0L) seen = cell.data }
        writer.join(); reader.join()
        seen
    }

    /** Two get() calls of one thread while another thread advances the sequence: can it go backwards? */
    private fun monotonicReads(model: Model) = outcomes("monotonicReads", model) {
        val s = Sequence()
        var first = -9L
        var second = -9L
        val writer = thread { s.set(0); s.set(1) }
        val reader = thread { first = s.get(); second = s.get() }
        writer.join(); reader.join()
        first to second
    }

    /** Store buffering with ordered writes: set(); get() of the other sequence. Allowed by the Javadoc of set(). */
    private fun sbSet(model: Model) = outcomes("sbSet", model) {
        val x = Sequence()
        val y = Sequence()
        var r1 = -9L
        var r2 = -9L
        val t1 = thread { x.set(0); r1 = y.get() }
        val t2 = thread { y.set(0); r2 = x.get() }
        t1.join(); t2.join()
        r1 to r2
    }

    /** Store buffering with "volatile" writes: setVolatile(); get() of the other sequence. */
    private fun sbSetVolatile(model: Model) = outcomes("sbSetVolatile", model) {
        val x = Sequence()
        val y = Sequence()
        var r1 = -9L
        var r2 = -9L
        val t1 = thread { x.setVolatile(0); r1 = y.get() }
        val t2 = thread { y.setVolatile(0); r2 = x.get() }
        t1.join(); t2.join()
        r1 to r2
    }

    /** Store buffering with compareAndSet(); get() of the other sequence. */
    private fun sbCompareAndSet(model: Model) = outcomes("sbCompareAndSet", model) {
        val x = Sequence()
        val y = Sequence()
        var r1 = -9L
        var r2 = -9L
        val t1 = thread { x.compareAndSet(-1, 0); r1 = y.get() }
        val t2 = thread { y.compareAndSet(-1, 0); r2 = x.get() }
        t1.join(); t2.join()
        r1 to r2
    }

    /**
     * The shape of SingleProducerSequencer.tryNext against SequenceGroups.addSequences:
     * one thread does setVolatile() and then a volatile read of a flag,
     * the other sets the flag with a volatile CAS and then calls get().
     */
    private fun dekkerFenceAgainstCas(model: Model) = outcomes("dekkerFenceAgainstCas", model) {
        val cursor = Sequence()
        val flag = AtomicInteger(0)
        var sawFlag = -9
        var sawCursor = -9L
        val producer = thread { cursor.setVolatile(0); sawFlag = flag.get() }
        val adder = thread { flag.compareAndSet(0, 1); sawCursor = cursor.get() }
        producer.join(); adder.join()
        sawFlag to sawCursor
    }

    /** Two writers, each reading back after its own setVolatile(): can each see only the other's value? */
    private fun writeReadCoherence(model: Model) = outcomes("writeReadCoherence", model) {
        val s = Sequence()
        var r1 = -9L
        var r2 = -9L
        val t1 = thread { s.setVolatile(1); r1 = s.get() }
        val t2 = thread { s.setVolatile(2); r2 = s.get() }
        t1.join(); t2.join()
        r1 to r2
    }

    /** incrementAndGet is atomic, also against a concurrent incrementAndGet. */
    private fun increments(model: Model) = outcomes("increments", model) {
        val s = Sequence()
        val t1 = thread { s.incrementAndGet() }
        val t2 = thread { s.incrementAndGet() }
        t1.join(); t2.join()
        s.get()
    }

    @Test fun sc() {
        check(messagePassing(Model.SC) == setOf(-1, 1))
        check(monotonicReads(Model.SC).all { (first, second) -> first <= second })
        check((-1L to -1L) !in sbSet(Model.SC))
        check((-1L to -1L) !in sbSetVolatile(Model.SC))
        check((-1L to -1L) !in sbCompareAndSet(Model.SC))
        check((0 to -1L) !in dekkerFenceAgainstCas(Model.SC))
        check((2L to 1L) !in writeReadCoherence(Model.SC))
        check(increments(Model.SC) == setOf(1L))
    }

    @Test fun jmm() {
        // The outcome sets are printed; the assertions at the end state what the relaxed model allows
        // and JAM21 (herd/*.java.litmus) agrees with.
        val mp = messagePassing(Model.JMM)
        val monotonic = monotonicReads(Model.JMM)
        val sbSet = sbSet(Model.JMM)
        val sbSetVolatile = sbSetVolatile(Model.JMM)
        val sbCas = sbCompareAndSet(Model.JMM)
        val dekker = dekkerFenceAgainstCas(Model.JMM)
        val coherence = writeReadCoherence(Model.JMM)
        val increments = increments(Model.JMM)
        println("SUMMARY messagePassing sees default data: ${0 in mp}")
        println("SUMMARY monotonicReads goes backwards: ${monotonic.filter { (first, second) -> first > second }}")
        println("SUMMARY sbSet both miss: ${(-1L to -1L) in sbSet}")
        println("SUMMARY sbSetVolatile both miss: ${(-1L to -1L) in sbSetVolatile}")
        println("SUMMARY sbCompareAndSet both miss: ${(-1L to -1L) in sbCas}")
        println("SUMMARY dekkerFenceAgainstCas both miss: ${(0 to -1L) in dekker}")
        println("SUMMARY writeReadCoherence each sees only the other: ${(2L to 1L) in coherence}")
        println("SUMMARY increments: $increments")
        // The fences do pass messages, and setVolatile() on both sides does prevent store buffering.
        check(mp == setOf(-1, 1))
        check((-1L to -1L) !in sbSetVolatile)
        check(increments == setOf(1L))
        // set() is an ordered write: store buffering is its documented behaviour.
        check((-1L to -1L) in sbSet)
        // get() is not a volatile read: it is not ordered after a compareAndSet or a volatile CAS of the same thread.
        check((-1L to -1L) in sbCas)
        check((0 to -1L) in dekker)
        // monotonicReads and writeReadCoherence are only printed: the checker allows the backward outcomes,
        // JAM21 forbids them (herd/SequenceGetGoesBackwards, herd/SequenceWriteReadCoherence).
    }
}
