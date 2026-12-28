// Apache Cassandra 5.0.9 — ManyToOneConcurrentLinkedQueue: remove(Object) of the last element, racing with
// offer(), loses the offered element and detaches tail from head, so every later offer is lost as well.
package org.apache.cassandra.net

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingManyToOneRemoveLosesOffersTest {
    private val q = ManyToOneConcurrentLinkedQueue<Int>()

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int? = q.poll()
    @Operation(nonParallelGroup = "consumer") fun remove(x: Int): Boolean = q.remove(x)

    // One element; the consumer removes it while a producer offers 2; afterwards 3 is offered.
    // Sequentially the queue then holds [2, 3] and the two polls return 2 and 3.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingManyToOneRemoveLosesOffersTest::offer, 1) }
                parallel {
                    thread { actor(FindingManyToOneRemoveLosesOffersTest::remove, 1) }
                    thread { actor(FindingManyToOneRemoveLosesOffersTest::offer, 2) }
                }
                post {
                    actor(FindingManyToOneRemoveLosesOffersTest::offer, 3)
                    actor(FindingManyToOneRemoveLosesOffersTest::poll)
                    actor(FindingManyToOneRemoveLosesOffersTest::poll)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
