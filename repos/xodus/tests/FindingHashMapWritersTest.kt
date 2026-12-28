// xodus-utils 2.0.1 — PersistentHashMap: two writers that use the library's retry loop `writeFinally` both get
// endWrite() == true, and the key of one of them is lost. PersistentHashSet.endWrite (lines 50-56) compares the
// volatile root with the writer's starting root and then writes the root: check-then-act, not a compare-and-set.
// Keys 2 and 3, not 1: Lincheck turns hashCode() == 1 of an object created in the test into 0 (see
// FindingHashMapLostUpdateTest and RESULT.md, "Tool gaps").
import jetbrains.exodus.core.dataStructures.persistent.PersistentHashMap
import jetbrains.exodus.core.dataStructures.persistent.writeFinally
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingHashMapWritersTest {
    private val map = PersistentHashMap<Int, Int>()

    @Operation
    fun put(k: Int, v: Int) = map.writeFinally { this.put(k, v) }

    @Operation
    fun get(k: Int): Int? = map.current.get(k)

    // An empty map; two writers put different keys at the same time; afterwards both keys are read.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingHashMapWritersTest::put, 2, 2) }
                    thread { actor(FindingHashMapWritersTest::put, 3, 3) }
                }
                post {
                    actor(FindingHashMapWritersTest::get, 2)
                    actor(FindingHashMapWritersTest::get, 3)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { XodusWarmUp.ensure() } }
}
