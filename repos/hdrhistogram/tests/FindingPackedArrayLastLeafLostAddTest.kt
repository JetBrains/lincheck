// HdrHistogram 2.2.2 — ConcurrentPackedLongArray: the scenario of FindingPackedArrayContextPublicationTest with an
// add that lands in the leaf which ConcurrentPackedLongArray.resizeStorageArray initialises last: after the last
// lazySet(leaf, 0) of the new array context only volatile reads precede the plain store of
// AbstractPackedLongArray.arrayContext.
import org.HdrHistogram.packedarray.ConcurrentPackedLongArray
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingPackedArrayLastLeafLostAddTest {
    private val array = ConcurrentPackedLongArray(256)

    @Operation fun add(index: Int, value: Long) = array.add(index, value)
    @Operation fun increment(index: Int) = array.increment(index)
    @Operation fun get(index: Int): Long = array.get(index)

    // The value 257 at index 0 has two bytes, each in a leaf of its own "set tree"; the leaf of the second byte is
    // the last one that the new array context gets. add(0, 256) adds 0 to the first byte and 1 to the second byte;
    // increment(136) needs a new leaf, finds no room and replaces the array context. In either order get(0) is 513.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3_000
            addCustomScenario {
                initial {
                    actor(FindingPackedArrayLastLeafLostAddTest::add, 0, 257L)
                    actor(FindingPackedArrayLastLeafLostAddTest::add, 128, 1L)
                }
                parallel {
                    thread { actor(FindingPackedArrayLastLeafLostAddTest::add, 0, 256L) }
                    thread { actor(FindingPackedArrayLastLeafLostAddTest::increment, 136) }
                }
                post { actor(FindingPackedArrayLastLeafLostAddTest::get, 0) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { HdrWarmUp.ensure() } }
}
