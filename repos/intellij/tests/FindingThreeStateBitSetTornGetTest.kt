// JetBrains/intellij-community c181c0d2 — ConcurrentThreeStateBitSetImpl (platform/util/concurrency):
// the same torn read as in FindingThreeStateBitSetGetClearTest, without clear().
// set(i, null) clears only the status bit; set(i, false) then writes the value bit and, in a second step, the
// status bit. A get() that read the status bit before the first set and the value bit in the middle of the
// second one returns `false`; the next get() returns `null`, although `false` was stored after `null`.
import com.intellij.util.containers.ConcurrentThreeStateBitSet
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "state", gen = IntGen::class, conf = "0:2")
class FindingThreeStateBitSetTornGetTest {
    private val bits = ConcurrentThreeStateBitSet.create()

    /** 0 = null, 1 = false, 2 = true. */
    private fun state(s: Int): Boolean? = when (s) {
        0 -> null
        1 -> false
        else -> true
    }

    @Operation fun set(@Param(name = "state") s: Int) = bits.set(0, state(s))
    @Operation fun get(): Boolean? = bits[0]
    @Operation fun compareAndSet(@Param(name = "state") expected: Int, @Param(name = "state") new: Int): Boolean =
        bits.compareAndSet(0, state(expected), state(new))

    // Index 0 is `true`; one thread stores `null` and then `false`, the other reads twice.
    // The custom scenario runs first; the random scenarios (set / get / compareAndSet on one index, no clear())
    // are reached only if it passes.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                initial { actor(FindingThreeStateBitSetTornGetTest::set, 2) }
                parallel {
                    thread {
                        actor(FindingThreeStateBitSetTornGetTest::set, 0)
                        actor(FindingThreeStateBitSetTornGetTest::set, 1)
                    }
                    thread {
                        actor(FindingThreeStateBitSetTornGetTest::get)
                        actor(FindingThreeStateBitSetTornGetTest::get)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
