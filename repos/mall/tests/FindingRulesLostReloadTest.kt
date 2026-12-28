// macrozheng/mall @ dcaa93b — DynamicSecurityMetadataSource: a request that reloads the cleared rules map
// stores rules read before a concurrent resource update after that update's clearDataSource(); the stale
// rules then stay in force after the update has returned.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRulesLostReloadTest {
    private val app = AdminBackend()

    @Operation fun request(): String = app.rulesFor("/brand/list")
    @Operation fun updateResource(): String = app.updateResource("r3")
    /** A request whose own result is not checked: it only (re)loads the rules. */
    @Operation fun touch() = app.touch()

    // The map is null (a resource was changed earlier). A request reloads it while an administrator renames
    // resource 1 to "r3"; a request after both have finished must get "1:r3".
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
                // The update is in the first thread. The other way round, sc reports "exploration exhausted" after
                // 67 executions without this one (out/logs/run3-loop-bound-300); classic misses it both ways.
                parallel {
                    thread { actor(FindingRulesLostReloadTest::updateResource) }
                    thread { actor(FindingRulesLostReloadTest::touch) }
                }
                post { actor(FindingRulesLostReloadTest::request) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
