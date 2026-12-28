// JDK 17 — ConcurrentSkipListMap: variant of FindingSkipListStaleGetTest in which only one thread replaces a value.
// Thread 1 replaces the value of key 1 and reads key 2; thread 2 removes key 2 and reads key 1.
// The remove ends with volatile reads (LongAdder), the replacement does not.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentSkipListMap

class FindingSkipListStaleGetOneSidedTest {
    private val map = ConcurrentSkipListMap<Int, Int>()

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
                    actor(FindingSkipListStaleGetOneSidedTest::put, 1, 1)
                    actor(FindingSkipListStaleGetOneSidedTest::put, 2, 2)
                }
                parallel {
                    thread {
                        actor(FindingSkipListStaleGetOneSidedTest::put, 1, 10)
                        actor(FindingSkipListStaleGetOneSidedTest::get, 2)
                    }
                    thread {
                        actor(FindingSkipListStaleGetOneSidedTest::remove, 2)
                        actor(FindingSkipListStaleGetOneSidedTest::get, 1)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
