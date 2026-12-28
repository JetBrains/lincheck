// TOOL-GAP WITNESS, not a finding (see RESULT.md, "Tool gaps"). All three checkers fail here because of Lincheck,
// not because of the race this test was written for: the object tracker overwrites the identity hash code of every
// object created in the analyzed code with 1 (ObjectTracker.kt, DETERMINISTIC_IDENTITY_HASHCODE), and every
// hashCode() call in analyzed code goes through Injections.hashCodeDeterministic, which returns 0 when
// obj.hashCode() == System.identityHashCode(obj). PersistentHashMap.Entry(1).hashCode() is 1, so the entry of key 1
// is inserted with hash 0 (`insert(Entry#…, 0, 0, …)` in the logs) and looked up with Integer(1).hashCode() = 1:
// get(1) returns null even after a sequential put(1, 1). The real check of the race is FindingHashMapWritersTest.
import jetbrains.exodus.core.dataStructures.persistent.PersistentHashMap
import jetbrains.exodus.core.dataStructures.persistent.writeFinally
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingHashMapLostUpdateTest {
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
                    thread { actor(FindingHashMapLostUpdateTest::put, 1, 1) }
                    thread { actor(FindingHashMapLostUpdateTest::put, 2, 2) }
                }
                post {
                    actor(FindingHashMapLostUpdateTest::get, 1)
                    actor(FindingHashMapLostUpdateTest::get, 2)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { XodusWarmUp.ensure() } }
}
