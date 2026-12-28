// Agrona 2.7.1 — DynamicCompositeAgent: a successful tryRemove(a) issued right after a successful tryAdd(a)
// can be processed by the duty cycle *before* the add, so the agent stays in the composite for good.
import org.agrona.concurrent.DynamicCompositeAgent
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDynamicCompositeAgentLostRemoveTest {
    private val agent = OneWorkAgent("a")
    private val composite = DynamicCompositeAgent("composite").also { it.onStart() }

    @Operation fun tryAdd(): Boolean = composite.tryAdd(agent)
    @Operation fun tryRemove(): Boolean = composite.tryRemove(agent)
    /** One duty cycle; returns the number of member agents (each reports one unit of work). */
    @Operation(nonParallelGroup = "dutyCycle") fun doWork(): Int = composite.doWork()

    // One thread requests "add a" and then "remove a" while the agent thread runs a duty cycle;
    // two more duty cycles follow.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingDynamicCompositeAgentLostRemoveTest::tryAdd)
                        actor(FindingDynamicCompositeAgentLostRemoveTest::tryRemove)
                    }
                    thread { actor(FindingDynamicCompositeAgentLostRemoveTest::doWork) }
                }
                post {
                    actor(FindingDynamicCompositeAgentLostRemoveTest::doWork)
                    actor(FindingDynamicCompositeAgentLostRemoveTest::doWork)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
