// high-scale-lib 1.1.4 — NonBlockingSetInt: a removed element comes back when a resize copy that froze its word is
// delayed, and a remove() finishes the copy and clears the bit in the new vector first (JCTools #445, open).
import org.cliffc.high_scale_lib.NonBlockingSetInt
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingNbsiResurrectTest {
    // The Set interface view avoids Kotlin's int/Integer overload ambiguity; the calls end in add/remove/contains(int).
    private val set: MutableSet<Int> = NonBlockingSetInt()

    @Operation fun add(x: Int): Boolean = set.add(x)
    @Operation fun remove(x: Int): Boolean = set.remove(x)
    @Operation fun contains(x: Int): Boolean = set.contains(x)

    // The set holds 1; one thread adds 100 (beyond the initial 63-element range: grows the vector), the other
    // removes 1. Nobody adds 1 again.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingNbsiResurrectTest::add, 1) }
                parallel {
                    thread { actor(FindingNbsiResurrectTest::add, 100) }
                    thread { actor(FindingNbsiResurrectTest::remove, 1) }
                }
                post { actor(FindingNbsiResurrectTest::contains, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm: MutableSet<Int> = NonBlockingSetInt()
            warm.add(1); warm.add(100)
            check(warm.remove(1) && !warm.contains(1) && warm.contains(100))
        }
    }
}
