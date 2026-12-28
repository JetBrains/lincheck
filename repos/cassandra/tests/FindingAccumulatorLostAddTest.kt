// Apache Cassandra 5.0.9 — Accumulator: three concurrent adds, all completed, but size() stays below 3:
// an added item never becomes visible.
import org.apache.cassandra.utils.concurrent.Accumulator
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAccumulatorLostAddTest {
    private val acc = Accumulator<Int>(4)

    @Operation fun add(v: Int) = acc.add(v)
    @Operation fun size(): Int = acc.size()

    // All three adds have returned when size() runs, so it must be 3.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 50_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAccumulatorLostAddTest::add, 1) }
                    thread { actor(FindingAccumulatorLostAddTest::add, 2) }
                    thread { actor(FindingAccumulatorLostAddTest::add, 3) }
                }
                post { actor(FindingAccumulatorLostAddTest::size) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
