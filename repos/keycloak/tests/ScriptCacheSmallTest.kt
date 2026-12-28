// Keycloak 26.8.2 (keycloak-authz-policy-common) — ScriptCache with one small custom scenario, because the random
// scenarios of ScriptCacheTest time out under the experimental checker (spin lock: compareAndSet + parkNanos loop,
// released with lazySet). Two threads miss the same policy at the same time, then a third lookup reads it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.keycloak.authorization.policy.provider.js.ScriptCache
import javax.script.ScriptContext

class ScriptCacheSmallTest {
    private val cache = ScriptCache(2, -1)

    /** Returns the version of the cached script, compiling version [v] if the policy is not cached. */
    @Operation fun get(v: Int): Int? {
        val script = cache.computeIfAbsent("policy-2") { FakeScript(v) } ?: return null
        return script.eval(null as ScriptContext?) as Int
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(ScriptCacheSmallTest::get, 1) }
                    thread { actor(ScriptCacheSmallTest::get, 2) }
                }
                post { actor(ScriptCacheSmallTest::get, 3) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
