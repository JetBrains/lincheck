// macrozheng/mall @ dcaa93b — DynamicSecurityMetadataSource: a request that runs while a resource is updated
// reads the static rules map between clearDataSource()'s clear() and its null store, and gets no rules
// or a NullPointerException.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRulesClearRaceTest {
    private val app = AdminBackend()

    @Operation fun request(): String = app.rulesFor("/brand/list")
    @Operation fun updateResource(): String = app.updateResource("r3")

    // The rules are loaded by a first request; then one request runs while an administrator updates resource 1.
    // Sequentially every request returns "1:r1" or "1:r3" and every update returns "ok".
    private fun options() = LincheckSettings {
        modelChecking {
            // The ConcurrentHashMap walks of the rules map (16 bins) are loops of more than 10 iterations. With the
            // default settings the classic checker switches threads there and records no switch points after the
            // forced switch (defect L24 b); with them it missed the races of these tests (out/logs/run2-*).
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingRulesClearRaceTest::request) }
                parallel {
                    thread { actor(FindingRulesClearRaceTest::request) }
                    thread { actor(FindingRulesClearRaceTest::updateResource) }
                }
                post { actor(FindingRulesClearRaceTest::request) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
