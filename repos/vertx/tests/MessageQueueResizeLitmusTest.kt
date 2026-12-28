// vert.x 5.2.3 — io.vertx.core.streams.impl.MessagePassingQueue.MpSc when its inner queue grows.
// The inner queue is Netty's shaded JCTools MpscChunkedArrayQueue with chunks of 16 (MessagePassingQueue.java:440,
// PlatformDependent.newMpscQueue(16, 1 << 30)). An offer that finds the chunk full publishes the element through
// ordered stores only (JCTools BaseMpscLinkedArrayQueue.resize: soRefElement into the new chunk, soProducerIndex,
// soRefElement(JUMP)), i.e. release writes without a StoreLoad barrier. MessagePassingQueue.add() follows the
// inner add with wipIncrementAndGet() (line 198, a volatile read-modify-write) and the consumer polls only as
// many elements as `wip` counts (drainLoop, lines 265-286): this program checks that no element is lost,
// duplicated or reordered when the consumer drains while a producer crosses the chunk boundary.
//
// Threading contract (class Javadoc): producers call add(); "The consumer can only drain elements when it has
// ownership of the queue" — the program calls drain() only while it owns the queue (a refused element keeps
// the ownership; DRAIN_REQUIRED_MASK returned by add() hands it over, here through Thread.join).
import io.vertx.core.streams.impl.MessagePassingQueue
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.Predicate
import kotlin.concurrent.thread

/** The consumer predicate: refuses every element until [accepting] is set; both fields belong to the consumer thread. */
class GateConsumer : Predicate<Int> {
    @JvmField var accepting = false
    @JvmField val seen = ArrayList<Int>(32)

    override fun test(element: Int): Boolean {
        if (!accepting) return false
        seen.add(element)
        return true
    }
}

const val BURST_ALL_IN_ORDER = "[0,1,2,3,4,5,6,7,8,9,10,11,12,13,14,15,16]"

fun burstVsDrain(): String {
    val consumer = GateConsumer()
    val queue = MessagePassingQueue.MpSc<Int>(consumer)
    queue.add(0)                            // wip 0 -> 1: element 0 goes to `overflow`, ownership acquired
    queue.drain()                           // refused: the consumer keeps the ownership
    for (i in 1..14) queue.add(i)           // 14 elements in the first chunk; one more fills it
    consumer.accepting = true
    var producerOwns = false
    val producer = thread {
        val f1 = queue.add(15)              // fills the chunk
        val f2 = queue.add(16)              // chunk full: new chunk, unless the consumer has already made room
        producerOwns = ((f1 or f2) and MessagePassingQueue.DRAIN_REQUIRED_MASK) != 0
    }
    queue.drain()                           // the consumer drains while the producer adds
    producer.join()
    if (producerOwns) queue.drain()         // the producer acquired the ownership and handed it over
    var s = "["
    for (i in 0 until consumer.seen.size) {
        if (i > 0) s += ","
        s += consumer.seen[i]
    }
    return "$s]"
}

class MessageQueueResizeLitmusTest {
    private fun verify(model: Model) {
        val problems = Problems()
        litmus("burstVsDrain", model, problems, 3_000, { burstVsDrain() }, { it == BURST_ALL_IN_ORDER })
        problems.failIfAny()
    }

    @Test fun sc() = verify(Model.SC)
    @Test fun jmm() = verify(Model.JMM)

    /** The mature model checker: the block throws on an outcome outside the specification. */
    @Test fun classic() {
        val problems = Problems()
        classicLitmus("burstVsDrain", problems, 5_000) {
            val outcome = burstVsDrain()
            check(outcome == BURST_ALL_IN_ORDER) { "outcome not allowed: $outcome" }
        }
        problems.failIfAny()
    }

    companion object {
        init {
            // Static initialisers (Netty PlatformDependent, vert.x classes) and the code path once on the plain
            // JVM, before a checker is attached.
            NettyEnv.touch()
            println("WARMUP burstVsDrain=${burstVsDrain()}")
        }
    }
}
