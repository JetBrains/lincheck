// Apache Cassandra 5.0.9 — Accumulator: get(i) returns null for an index below size()
// while two adds are in flight (the reader sees presentCount advanced by a thread that did not write the slot).
import org.apache.cassandra.utils.concurrent.Accumulator
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAccumulatorNullElementTest {
    private val acc = Accumulator<Int>(4)

    @Operation fun add(v: Int) = acc.add(v)

    /**
     * "get(i) returned null": false in every sequential execution, because only non-null items are added and
     * an index at or above size() throws. Whether the index is already below size() is deliberately not part
     * of the result: add() documents that an item may become visible late while other adds are in flight.
     */
    @Operation fun getReturnsNull(i: Int): Boolean =
        try { acc.get(i) == null } catch (e: IndexOutOfBoundsException) { false }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAccumulatorNullElementTest::add, 1) }
                    thread { actor(FindingAccumulatorNullElementTest::add, 2) }
                    thread { actor(FindingAccumulatorNullElementTest::getReturnsNull, 0) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
