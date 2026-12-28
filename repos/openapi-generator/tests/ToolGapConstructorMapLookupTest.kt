// Tool-gap probe (no openapi-generator code). In MustacheEngineAdapterTest's first version, a java.util.HashMap filled
// in the test class's constructor was asked for "p.mustache" with a key the adapter builds at run time
// (`name + "." + extension`, MustacheEngineAdapter.java:114); under sc and jmm the bucket's node read
// `first.key ➜ null` (HashMap.java:569, a final field) although its hash matched, so get() returned null in every
// execution, also in the post part, while classic found the entry. This probe asks the same map for an equal key built
// at run time, for the literal key, and for the run-time key under a ReentrantLock (the jmustache partial loader holds
// one, Mustache.java:1130). Expected everywhere: "P".
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.locks.ReentrantLock

class ToolGapConstructorMapLookupTest {
    private val templates = java.util.HashMap<String, String>().apply {
        put("a.mustache", "A")
        put("b.mustache", "B")
        put("p.mustache", "P")
    }
    private val parts = arrayOf("p", "mustache")
    private val lock = ReentrantLock()

    @Operation fun fresh(): String? = templates[parts[0] + "." + parts[1]]
    @Operation fun literal(): String? = templates["p.mustache"]
    @Operation fun freshLocked(): String? {
        lock.lock()
        try {
            return templates[parts[0] + "." + parts[1]]
        } finally {
            lock.unlock()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapConstructorMapLookupTest::fresh) }
                    thread { actor(ToolGapConstructorMapLookupTest::literal) }
                }
                post { actor(ToolGapConstructorMapLookupTest::fresh) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapConstructorMapLookupTest::freshLocked) }
                    thread { actor(ToolGapConstructorMapLookupTest::literal) }
                }
                post { actor(ToolGapConstructorMapLookupTest::freshLocked) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
