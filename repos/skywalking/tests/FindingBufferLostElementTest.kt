// apm-datacarrier 8.8.1 (same source in OAP library-datacarrier-queue 8.9.0 – 9.6.0) — buffer.Buffer:
// three save() calls all report success on a ring of two slots, and one of the three elements is never obtained.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBufferLostElementTest {
    private val buffer = newAgentBuffer<Int?>(2)

    @Operation fun save(x: Int): Boolean = buffer.save(x)
    /** Sorted: obtain() returns the elements in slot order, which is not the order of the save() calls and not promised. */
    @Operation(nonParallelGroup = "consumer") fun obtain(): List<Int?> =
        ArrayList<Int?>().also { buffer.obtain(it) }.sortedWith(nullsFirst())

    // Two producers; the consumer drains only after both have finished, so the non-atomic scan of obtain() plays no role.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBufferLostElementTest::save, 1) }
                    thread { actor(FindingBufferLostElementTest::save, 2); actor(FindingBufferLostElementTest::save, 3) }
                }
                post { actor(FindingBufferLostElementTest::obtain) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
