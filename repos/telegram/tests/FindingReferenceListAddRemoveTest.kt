// Telegram-Android @4a0740dc — me.vkryl.core.reference.ReferenceList: a listener added and removed again while
// another thread iterates stays registered. add() defers the addition into itemsToAdd (line 155); remove() looks only
// into `items` (indexOf, line 169), does not find the listener and returns false (line 171). When the iteration ends,
// unlock() adds the listener (line 113): a listener that unregistered keeps being called. The Javadoc promises
// "All methods are thread-safe, except iterator()".
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingReferenceListAddRemoveTest {
    private val f = ReferenceListFixture()

    @Operation fun add(i: Int): Boolean = f.add(i)
    @Operation fun remove(i: Int): Boolean = f.remove(i)
    @Operation(nonParallelGroup = "iterator") fun iterate(): String = f.iterate()

    // Listener 0 is registered; one thread notifies the listeners while another registers listener 1 and
    // unregisters it again. In any order: add(1) = true, remove(1) = true, and only listener 0 is left ("0").
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingReferenceListAddRemoveTest::add, 0) }
                parallel {
                    thread { actor(FindingReferenceListAddRemoveTest::iterate) }
                    thread {
                        actor(FindingReferenceListAddRemoveTest::add, 1)
                        actor(FindingReferenceListAddRemoveTest::remove, 1)
                    }
                }
                post { actor(FindingReferenceListAddRemoveTest::iterate) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
