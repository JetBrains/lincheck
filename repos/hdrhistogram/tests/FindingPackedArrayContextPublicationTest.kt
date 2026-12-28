// HdrHistogram 2.2.2 — ConcurrentPackedLongArray: an increment that runs while another increment replaces the
// storage (ConcurrentPackedLongArray.resizeStorageArray publishes the new array context through the plain field
// AbstractPackedLongArray.arrayContext).
import org.HdrHistogram.packedarray.ConcurrentPackedLongArray
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPackedArrayContextPublicationTest {
    private val array = ConcurrentPackedLongArray(256)

    @Operation fun add(index: Int, value: Long) = array.add(index, value)
    @Operation fun increment(index: Int) = array.increment(index)
    @Operation fun get(index: Int): Long = array.get(index)

    // The two initial values fill 14 of the 16 longs of storage. increment(136) needs a new leaf, finds no room and
    // replaces the array context; increment(0) only adds to an existing leaf and never walks through a tree node
    // that the other thread replaces. The array is read when it is at rest.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2_000
            addCustomScenario {
                initial {
                    actor(FindingPackedArrayContextPublicationTest::add, 0, 257L)
                    actor(FindingPackedArrayContextPublicationTest::add, 128, 1L)
                }
                parallel {
                    thread { actor(FindingPackedArrayContextPublicationTest::increment, 0) }
                    thread { actor(FindingPackedArrayContextPublicationTest::increment, 136) }
                }
                post {
                    actor(FindingPackedArrayContextPublicationTest::get, 0)
                    actor(FindingPackedArrayContextPublicationTest::get, 136)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HdrWarmUp.ensure() } }
}
