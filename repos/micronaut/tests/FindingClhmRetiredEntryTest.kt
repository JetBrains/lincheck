// Micronaut core 4.10.37 — ConcurrentLinkedHashMap: while remove(key, value) is between retiring the node
// and unlinking it from the hash table, replace(key, v) reports "no mapping" and a later get(key) still
// returns the old value. No sequential order explains the three results.
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingClhmRetiredEntryTest {
    private val map = ConcurrentLinkedHashMap.Builder<Int, Int>().maximumWeightedCapacity(100).build()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun removeIfEquals(k: Int, v: Int): Boolean = map.remove(k, v)
    @Operation fun replace(k: Int, v: Int): Int? = map.replace(k, v)
    @Operation fun get(k: Int): Int? = map[k]

    // Key 2 maps to 2; one thread removes the mapping 2 -> 2, the other replaces the value and reads it back.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingClhmRetiredEntryTest::put, 2, 2) }
                parallel {
                    thread { actor(FindingClhmRetiredEntryTest::removeIfEquals, 2, 2) }
                    thread {
                        actor(FindingClhmRetiredEntryTest::replace, 2, 3)
                        actor(FindingClhmRetiredEntryTest::get, 2)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { MicronautWarmUp.ensure() } }
}
