// openapi-generator 7.28.0 — MustacheEngineAdapterTest's custom scenario alone, with few invocations: in
// MustacheEngineAdapterTest (300 invocations per scenario) sc and jmm timed out inside this scenario.
// Two threads compile, cache and execute the same template with its partial at the same time; then a third render.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.openapitools.codegen.templating.MustacheEngineAdapter

class MustacheEngineAdapterSameTemplateTest {
    private val adapter = MustacheEngineAdapter()
    private val executor = InMemoryTemplates()
    private val bundle = java.util.HashMap<String, Any>().apply {
        put("x", "1")
        put("MUSTACHE_PARENT_CONTEXT", Any())
    }

    @Operation fun renderB(): String = adapter.compileTemplate(executor, bundle, "b.mustache")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 40
            addCustomScenario {
                parallel {
                    thread { actor(MustacheEngineAdapterSameTemplateTest::renderB) }
                    thread { actor(MustacheEngineAdapterSameTemplateTest::renderB) }
                }
                post { actor(MustacheEngineAdapterSameTemplateTest::renderB) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
