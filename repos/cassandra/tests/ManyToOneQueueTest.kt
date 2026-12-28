// Apache Cassandra 5.0.9 — org.apache.cassandra.net.ManyToOneConcurrentLinkedQueue (package-private):
// MPSC linked queue whose consumer publishes head and the self-links of removed nodes with lazySet.
package org.apache.cassandra.net

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * Producers: offer and relaxedPeekLastAndOffer (its return value is documented as "potentially stale" and is ignored).
 * The single consumer: poll, peek, isEmpty ("when invoked by the consumer thread, the answer will always be accurate"),
 * size and drain.
 */
@Param(name = "value", gen = IntGen::class, conf = "1:5")
class ManyToOneQueueTest {
    private val q = ManyToOneConcurrentLinkedQueue<Int>()

    @Operation fun offer(@Param(name = "value") x: Int): Boolean = q.offer(x)
    @Operation fun offerRelaxed(@Param(name = "value") x: Int) { q.relaxedPeekLastAndOffer(x) }
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()
    @Operation(nonParallelGroup = "consumer") fun isEmpty(): Boolean = q.isEmpty()
    @Operation(nonParallelGroup = "consumer") fun size(): Int = q.size
    @Operation(nonParallelGroup = "consumer") fun drain(): List<Int> {
        val out = ArrayList<Int>()
        q.drain { out.add(it) }
        return out
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

/** The same queue with the consumer-side remove(Object) added. */
@Param(name = "value", gen = IntGen::class, conf = "1:3")
class ManyToOneQueueRemoveTest {
    private val q = ManyToOneConcurrentLinkedQueue<Int>()

    @Operation fun offer(@Param(name = "value") x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun peek(): Int? = q.peek()
    @Operation(nonParallelGroup = "consumer") fun remove(@Param(name = "value") x: Int): Boolean = q.remove(x)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
