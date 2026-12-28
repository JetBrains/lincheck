// Apache Ignite 2.18.0 — org.jsr166.ConcurrentLinkedDeque8, Ignite's copy of JSR-166 ConcurrentLinkedDeque
// (CVS revision 1.33, older than the JDK 10 linearizability fixes), used the way Ignite uses it:
// as a FIFO with node handles (FifoEvictionPolicy, LruEvictionPolicy, QueryHistoryTracker, ConcurrentLinkedHashMap):
// offerLastx() at the tail, unlinkx(node) anywhere, poll()/peek() at the head.
// Node.item is set with a plain Unsafe.putObject in the constructor and published by the CAS of a link;
// links are set with putOrderedObject (release) before the CAS ("CAS piggyback") and when a node is gc-unlinked.
// Checked for linearizability under sequential consistency and under the relaxed Java memory model.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.jsr166.ConcurrentLinkedDeque8
import org.junit.Test
import java.util.concurrent.atomic.AtomicReferenceArray

@Param(name = "value", gen = IntGen::class, conf = "2:4")
class LinkedDeque8Test {
    private val deque = ConcurrentLinkedDeque8<Int>()

    // Node handles by value. The owner thread (one thread, as for an evictable entry under its lock in Ignite)
    // adds and unlinks; a volatile array keeps the handles themselves from being published unsafely by the test.
    private val nodes = AtomicReferenceArray<ConcurrentLinkedDeque8.Node<Int>>(5)

    @Operation(nonParallelGroup = "owner")
    fun offerLast(@Param(name = "value") x: Int) {
        nodes.set(x, deque.offerLastx(x))
    }

    @Operation(nonParallelGroup = "owner")
    fun unlink(@Param(name = "value") x: Int): Boolean {
        val node = nodes.get(x) ?: return false
        return deque.unlinkx(node)
    }

    @Operation fun poll(): Int? = deque.poll()
    @Operation fun peek(): Int? = deque.peek()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Initialises the class (Unsafe offsets, PREV_TERMINATOR / NEXT_TERMINATOR) outside the model checker.
        init {
            val warm = ConcurrentLinkedDeque8<Int>()
            val n = warm.offerLastx(2)
            warm.offerLast(3)
            check(warm.unlinkx(n) && warm.poll() == 3 && warm.peek() == null)
        }
    }
}
