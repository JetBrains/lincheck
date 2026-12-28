// Telegram-Android @4a0740dc — me.vkryl.core.reference.ReferenceList: a listener removed and added again while
// another thread iterates is gone after the iteration. remove() defers the removal into itemsToRemove (line 176);
// add() looks only into `items` (indexOf, line 150), finds the listener still there and returns false (line 152),
// so the code that would cancel the pending removal (line 156) is never reached. When the iteration ends, unlock()
// removes the listener (line 109). The Javadoc promises "All methods are thread-safe, except iterator()".
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingReferenceListReAddTest {
    private val f = ReferenceListFixture()

    @Operation fun add(i: Int): Boolean = f.add(i)
    @Operation fun remove(i: Int): Boolean = f.remove(i)
    @Operation(nonParallelGroup = "iterator") fun iterate(): String = f.iterate()

    // Listener 0 is registered; one thread notifies the listeners while another re-registers listener 0.
    // In any order: remove(0) = true, add(0) = true, and listener 0 is registered at the end ("0").
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingReferenceListReAddTest::add, 0) }
                parallel {
                    thread { actor(FindingReferenceListReAddTest::iterate) }
                    thread {
                        actor(FindingReferenceListReAddTest::remove, 0)
                        actor(FindingReferenceListReAddTest::add, 0)
                    }
                }
                post { actor(FindingReferenceListReAddTest::iterate) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
