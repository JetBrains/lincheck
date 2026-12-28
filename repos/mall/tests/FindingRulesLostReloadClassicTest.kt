// macrozheng/mall @ dcaa93b — verifier's variant of FindingRulesLostReloadTest (F2), for the classic checker.
// Same scenario and fakes; the only change is `awaitLoopsAnalysisEnabled = false`. With the analysis on, every
// pass through the read-only loop of StringTokenizer.skipDelimiters (AntPathMatcher, inside the update's own
// authorization check) is taken for a busy wait and forces a switch back to the reloading request, which then
// stores its map before the update clears: the classic checker can never run the update from its check to its
// clear inside the request's window (tests/ToolGapAwaitLoopTest.kt). Turning the heuristic off removes forced
// switches only; every interleaving the checker reports is still a real one.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRulesLostReloadClassicTest {
    private val app = AdminBackend()

    @Operation fun request(): String = app.rulesFor("/brand/list")
    @Operation fun updateResource(): String = app.updateResource("r3")
    /** A request whose own result is not checked: it only (re)loads the rules. */
    @Operation fun touch() = app.touch()

    // The map is null (a resource was changed earlier). A request reloads it while an administrator renames
    // resource 1 to "r3"; a request after both have finished must get "1:r3".
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection {
                loopBound = 300
                loopIterationsBeforeThreadSwitch = 300
                awaitLoopsAnalysisEnabled = false
            }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingRulesLostReloadClassicTest::updateResource) }
                    thread { actor(FindingRulesLostReloadClassicTest::touch) }
                }
                post { actor(FindingRulesLostReloadClassicTest::request) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
