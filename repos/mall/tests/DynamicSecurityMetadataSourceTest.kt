// macrozheng/mall @ dcaa93b — DynamicSecurityMetadataSource, the cache of the dynamic URL authorization rules
// of the admin backend: requests read it, resource changes clear it, the next request reloads it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "name", gen = IntGen::class, conf = "2:3")
class DynamicSecurityMetadataSourceTest {
    private val app = AdminBackend()

    /** Any request to the brand endpoints: the rules its authorization check gets. */
    @Operation fun request(): String = app.rulesFor("/brand/list")

    /** An administrator renames resource 1 through `POST /resource/update/1`. */
    @Operation fun updateResource(@Param(name = "name") n: Int): String =
        app.updateResource(if (n == 2) "r2" else "r3")

    private fun options() = LincheckSettings {
        // Default loop settings (this is the version that ran). The finding tests raise the loop bounds: with the
        // defaults the classic checker missed their races (defect L24 b), and it timed out here.
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            minimizeFailedScenario = false
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
