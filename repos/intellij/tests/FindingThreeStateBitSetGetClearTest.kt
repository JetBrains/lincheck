// JetBrains/intellij-community c181c0d2 — ConcurrentThreeStateBitSetImpl (platform/util/concurrency):
// get() reads the "status" bit and the "value" bit of an index with two separate, unlocked reads of the
// underlying ConcurrentBitSet. A clear() between the two reads replaces the backing array, so the reader
// combines the old status bit (1) with the new value bit (0) and returns `false` for an index that has only
// ever been `true` (before the clear) or `null` (after it).
import com.intellij.util.containers.ConcurrentThreeStateBitSet
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingThreeStateBitSetGetClearTest {
    private val bits = ConcurrentThreeStateBitSet.create()

    @Operation fun setTrue() = bits.set(0, true)
    @Operation fun get(): Boolean? = bits[0]
    @Operation fun clear() = bits.clear()

    // Index 0 is `true`; one thread clears the whole set while another reads index 0.
    // Sequentially the read returns `true` (before the clear) or `null` (after it), never `false`.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingThreeStateBitSetGetClearTest::setTrue) }
                parallel {
                    thread { actor(FindingThreeStateBitSetGetClearTest::clear) }
                    thread { actor(FindingThreeStateBitSetGetClearTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
