// HdrHistogram 2.2.2 — ConcurrentPackedLongArray: an increment that walks through a tree node while another
// increment replaces that node by a larger one (AbstractPackedArrayContext.expandEntry / consolidateEntry).
import org.HdrHistogram.packedarray.ConcurrentPackedLongArray
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPackedArrayExpandLivelockTest {
    private val array = ConcurrentPackedLongArray(64)

    @Operation fun increment(index: Int) = array.increment(index)
    @Operation fun get(index: Int): Long = array.get(index)

    // Index 0 is populated. One thread increments it again; the other one increments index 8, which needs a
    // new leaf under the tree node that the first thread walks through. The array is read when it is at rest.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingPackedArrayExpandLivelockTest::increment, 0) }
                parallel {
                    thread { actor(FindingPackedArrayExpandLivelockTest::increment, 0) }
                    thread { actor(FindingPackedArrayExpandLivelockTest::increment, 8) }
                }
                post {
                    actor(FindingPackedArrayExpandLivelockTest::get, 0)
                    actor(FindingPackedArrayExpandLivelockTest::get, 8)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HdrWarmUp.ensure() } }
}
