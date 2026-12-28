// Netty 4.2.21.Final — ConcurrentSkipListIntObjMultimap: containsKey(k) returns false although the map holds a
// mapping for k during the whole call.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSkipListContainsKeyTest : SkipListMultimapTestBase() {
    companion object { init { NettyWarmUp.touch() } }

    @Operation fun put(k: Int, v: Int) = doPut(k, v)
    @Operation fun remove(k: Int, v: Int): Boolean = doRemove(k, v)
    @Operation fun containsKey(k: Int): Boolean = doContainsKey(k)

    // The map holds (1, 1). One thread adds a second value for key 1 and then removes the first one,
    // so key 1 is mapped at every moment; the other thread asks whether key 1 is present.
    // The second scenario is the same with an unrelated entry (2, 2) inserted first: whether a node gets an
    // index entry depends on the (deterministic) random sequence, and the lookup takes the path of interest
    // only through the base list.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSkipListContainsKeyTest::put, 1, 1) }
                parallel {
                    thread { actor(FindingSkipListContainsKeyTest::containsKey, 1) }
                    thread {
                        actor(FindingSkipListContainsKeyTest::put, 1, 2)
                        actor(FindingSkipListContainsKeyTest::remove, 1, 1)
                    }
                }
            }
            addCustomScenario {
                initial {
                    actor(FindingSkipListContainsKeyTest::put, 2, 2)
                    actor(FindingSkipListContainsKeyTest::put, 1, 1)
                }
                parallel {
                    thread { actor(FindingSkipListContainsKeyTest::containsKey, 1) }
                    thread {
                        actor(FindingSkipListContainsKeyTest::put, 1, 2)
                        actor(FindingSkipListContainsKeyTest::remove, 1, 1)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
