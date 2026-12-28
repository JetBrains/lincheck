// resilience4j-circularbuffer 2.4.0 — ConcurrentEvictingQueue: a ring buffer of plain fields guarded by a
// StampedLock (write lock for updates, optimistic read + validate for peek, read lock for toArray),
// plus a volatile size that is read without the lock.
import io.github.resilience4j.circularbuffer.ConcurrentEvictingQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "x", gen = IntGen::class, conf = "1:5")
class ConcurrentEvictingQueueTest {
    private val q = ConcurrentEvictingQueue<Int>(2)

    @Operation fun offer(@Param(name = "x") x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()
    @Operation fun peek(): Int? = q.peek()
    @Operation fun size(): Int = q.size
    @Operation fun clear() = q.clear()
    @Operation fun toList(): List<Any?> = q.toArray().toList()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 15
            invocationsPerScenario = 1500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 2
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
