// Apache Groovy 5.1.4 — ConcurrentReaderHashMap.get() returns null for a key that is in the map while another
// thread's put() rehashes the table: rehash() fills the new array with plain stores and publishes it with the plain
// store `table = newTable` (ConcurrentReaderHashMap.java:566-615), and get() reads `table` and the slot without a lock.
import org.codehaus.groovy.runtime.metaclass.ConcurrentReaderHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingReaderMapRehashTest {
    // Capacity 4, threshold 3: the third insertion rehashes into a table of 8.
    private val map = ConcurrentReaderHashMap(4)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v) as Int?
    @Operation fun get(k: Int): Int? = map.get(k) as Int?

    // Keys 2 and 3 are in the map; put(4, 4) is the third insertion and rehashes while get(2) runs.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingReaderMapRehashTest::put, 2, 2); actor(FindingReaderMapRehashTest::put, 3, 3) }
                parallel {
                    thread { actor(FindingReaderMapRehashTest::put, 4, 4) }
                    thread { actor(FindingReaderMapRehashTest::get, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = ConcurrentReaderHashMap(4)
            for (k in 2..4) warm.put(k, k)
            check(warm.get(2) == 2)
        }
    }
}
