// jackson-databind 2.23.0 — LRUMap.clear() (PrivateMaxEntriesMap.clear) leaves an entry whose put() has completed.
// Two puts of different keys run at the same time; afterwards one thread calls clear() and then get(2).
// If put(2) ran while put(3) held the eviction lock, its AddTask is still in the write buffer:
// clear() first removes the entries of the eviction deque from the hash table and only then applies the pending
// tasks, which links node 2 into the deque but never removes it from the table. get(2) then returns 1.
import com.fasterxml.jackson.databind.util.LRUMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingLRUMapClearTest {
    private val map = LRUMap<Int, Int>(4, 100)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)
    @Operation fun clear() = map.clear()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingLRUMapClearTest::put, 2, 1) }
                    thread { actor(FindingLRUMapClearTest::put, 3, 2) }
                }
                post {
                    actor(FindingLRUMapClearTest::clear)
                    actor(FindingLRUMapClearTest::get, 2)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
