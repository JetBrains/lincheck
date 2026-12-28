// Keycloak 26.8.2 (keycloak-authz-policy-common) — ScriptCache, the cache of compiled JavaScript policies of
// JSPolicyProviderFactory: an access-ordered LinkedHashMap behind Collections.synchronizedMap, plus a spin lock for
// writers (compareAndSet(false, true) + parkNanos to take it, lazySet(false), a release store, to drop it).
// No expiry (maxAge = -1, the default of "cache-entry-max-age"), two entries at most so that eviction happens.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.keycloak.authorization.policy.provider.js.ScriptCache
import org.keycloak.models.ScriptModel
import org.keycloak.scripting.EvaluatableScriptAdapter
import org.keycloak.scripting.ScriptBindingsConfigurer
import javax.script.ScriptContext

/** A "compiled script" that evaluates to the version it was built with. */
class FakeScript(private val version: Int) : EvaluatableScriptAdapter {
    override fun getScriptModel(): ScriptModel? = null
    override fun eval(bindingsConfigurer: ScriptBindingsConfigurer?): Any = version
    override fun eval(context: ScriptContext?): Any = version
}

@Param(name = "id", gen = IntGen::class, conf = "2:4")
@Param(name = "v", gen = IntGen::class, conf = "1:2")
class ScriptCacheTest {
    private val cache = ScriptCache(2, -1)

    /** Returns the version of the cached script, compiling version [v] if the policy is not cached. */
    @Operation fun get(@Param(name = "id") id: Int, @Param(name = "v") v: Int): Int? {
        val script = cache.computeIfAbsent("policy-$id") { FakeScript(v) } ?: return null
        return script.eval(null as ScriptContext?) as Int
    }

    @Operation fun remove(@Param(name = "id") id: Int) = cache.remove("policy-$id")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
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
