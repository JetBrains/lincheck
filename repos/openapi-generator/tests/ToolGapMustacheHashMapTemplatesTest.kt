// Tool gap (reproducer, not reduced further): the first version of MustacheEngineAdapterTest, whose template source
// is a java.util.HashMap filled in the constructor. Under sc and jmm every renderB() threw TemplateNotFoundException
// "p", also in the post part, which runs alone: looking up "p.mustache" (a key the adapter builds at run time,
// MustacheEngineAdapter.java:114, inside the jmustache partial loader's lambda, MustacheEngineAdapter.java:91, under
// the loader's ReentrantLock, Mustache.java:1130) read the bucket node's final `key` field as null (HashMap.java:569)
// although its hash matched. The classic checker renders "BP1". ToolGapConstructorMapLookupTest, the same lookups
// without jmustache, passes: the gap needs more of this context (the warnings "Failed to get object field offset for
// field arg$1/arg$2" point at the captured fields of the loader lambda).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.openapitools.codegen.api.TemplatingExecutor
import org.openapitools.codegen.templating.MustacheEngineAdapter
import java.nio.file.Path

class HashMapTemplates : TemplatingExecutor {
    private val templates = java.util.HashMap<String, String>().apply {
        put("a.mustache", "A{{x}}")
        put("b.mustache", "B{{>p}}{{x}}")
        put("p.mustache", "P")
    }

    override fun getFullTemplateContents(name: String): String =
        templates[name] ?: throw IllegalArgumentException("no template $name")

    override fun getFullTemplatePath(name: String): Path = throw UnsupportedOperationException(name)
}

class ToolGapMustacheHashMapTemplatesTest {
    private val adapter = MustacheEngineAdapter()
    private val executor = HashMapTemplates()
    private val bundle = java.util.HashMap<String, Any>().apply {
        put("x", "1")
        put("MUSTACHE_PARENT_CONTEXT", Any())
    }

    @Operation fun renderB(): String = adapter.compileTemplate(executor, bundle, "b.mustache")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapMustacheHashMapTemplatesTest::renderB) }
                    thread { actor(ToolGapMustacheHashMapTemplatesTest::renderB) }
                }
                post { actor(ToolGapMustacheHashMapTemplatesTest::renderB) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
