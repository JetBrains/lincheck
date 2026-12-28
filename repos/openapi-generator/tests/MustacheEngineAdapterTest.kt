// openapi-generator 7.28.0 — MustacheEngineAdapter.compileTemplate called concurrently for one executor.
// The adapter documents its per-executor template cache as safe "even under concurrent access" and the
// get → compile → put of a template as a harmless race (MustacheEngineAdapter.java:55-67, 80-95).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.openapitools.codegen.api.TemplatingExecutor
import org.openapitools.codegen.templating.MustacheEngineAdapter
import java.nio.file.Path

/**
 * A TemplateManager stand-in: fixed template contents (TemplateManager.getFullTemplateContents).
 * A `when` instead of a HashMap built in the constructor: under sc/jmm, the lookup of "p.mustache" (a key the adapter
 * builds at run time, MustacheEngineAdapter.java:114) in such a map read the node's final `key` field as null and
 * failed every render (tests/ToolGapMustacheHashMapTemplatesTest.kt).
 */
class InMemoryTemplates : TemplatingExecutor {
    override fun getFullTemplateContents(name: String): String = when (name) {
        "a.mustache" -> "A{{x}}"
        "b.mustache" -> "B{{>p}}{{x}}"   // includes the partial p, loaded through the adapter's findTemplate
        "p.mustache" -> "P"
        else -> throw IllegalArgumentException("no template $name")
    }

    override fun getFullTemplatePath(name: String): Path = throw UnsupportedOperationException(name)
}

class MustacheEngineAdapterTest {
    private val adapter = MustacheEngineAdapter()
    private val executor = InMemoryTemplates()
    private val bundle = java.util.HashMap<String, Any>().apply {
        put("x", "1")
        put("MUSTACHE_PARENT_CONTEXT", Any())  // CodegenConstants.MUSTACHE_PARENT_CONTEXT, set by DefaultCodegen
    }

    @Operation fun renderA(): String = adapter.compileTemplate(executor, bundle, "a.mustache")
    @Operation fun renderB(): String = adapter.compileTemplate(executor, bundle, "b.mustache")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 3
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            // Two threads compile, cache and execute the same template (with its partial) at the same time.
            addCustomScenario {
                parallel {
                    thread { actor(MustacheEngineAdapterTest::renderB) }
                    thread { actor(MustacheEngineAdapterTest::renderB) }
                }
                post { actor(MustacheEngineAdapterTest::renderB) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
