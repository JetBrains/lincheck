// JDK 17 — ConcurrentSkipListMap: two threads each replace the value of one key and then read the other key;
// both reads return the value from before the other thread's completed replacement (store buffering).
// All nodes are created in the initial part, so no thread ever reads a node it did not see being published.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentSkipListMap

class FindingSkipListStaleGetTest {
    private val map = ConcurrentSkipListMap<Int, Int>()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingSkipListStaleGetTest::put, 1, 1)
                    actor(FindingSkipListStaleGetTest::put, 2, 2)
                }
                parallel {
                    thread {
                        actor(FindingSkipListStaleGetTest::put, 1, 10)
                        actor(FindingSkipListStaleGetTest::get, 2)
                    }
                    thread {
                        actor(FindingSkipListStaleGetTest::put, 2, 20)
                        actor(FindingSkipListStaleGetTest::get, 1)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
