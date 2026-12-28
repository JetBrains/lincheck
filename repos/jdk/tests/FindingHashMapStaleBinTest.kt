// JDK 17 — ConcurrentHashMap: one thread removes key 1 (the head of its bin: a release-mode store of the table slot)
// and then reads key 2; the other thread replaces the value of key 2 (a volatile store of Node.val, no counter update)
// and then reads key 1 (an acquire-mode load of the table slot). Both reads return the state from before the other
// thread's completed update.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class FindingHashMapStaleBinTest {
    private val map = ConcurrentHashMap<Int, Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun remove(k: Int): Int? = map.remove(k)
    @Operation fun get(k: Int): Int? = map.get(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingHashMapStaleBinTest::put, 1, 1)
                    actor(FindingHashMapStaleBinTest::put, 2, 2)
                }
                parallel {
                    thread {
                        actor(FindingHashMapStaleBinTest::remove, 1)
                        actor(FindingHashMapStaleBinTest::get, 2)
                    }
                    thread {
                        actor(FindingHashMapStaleBinTest::put, 2, 5)
                        actor(FindingHashMapStaleBinTest::get, 1)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
