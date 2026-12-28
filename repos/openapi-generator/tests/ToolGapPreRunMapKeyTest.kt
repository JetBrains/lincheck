// Verifier's reduction of tool gap G2 (no openapi-generator or jmustache code). The agent's reproducer
// (ToolGapMustacheHashMapTemplatesTest) failed under sc/jmm because a HashMap filled in the test class's constructor,
// i.e. before the run, answered the run-time key "p.mustache" with null: the bucket node's final `key` field read as
// null although its hash matched. The agent's probe (ToolGapConstructorMapLookupTest) passed, but it also looked the
// literal "p.mustache" up in the other thread and had no conflicting writes (one or two executions).
//
// Here every operation does what MustacheEngineAdapter.compileTemplate does around that lookup: a computeIfAbsent of a
// per-source ConcurrentHashMap, a get of the compiled entry, and on a miss the lookup of "b.mustache" (literal) and of
// "p.mustache" built at run time, then a put. On a real JVM every operation returns "BP".
//   render            — the lookups called directly;
//   renderLambda      — the run-time lookup through a capturing lambda (jmustache's loader, MustacheEngineAdapter.java:91);
//   renderLambdaLocked — the same under a ReentrantLock (jmustache's partial loader, Mustache.java:1130).
// `all` runs each variant under sc and classic and prints one TOOLGAP line per run; it fails if any run fails.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

class PreRunTemplates {
    private val templates = java.util.HashMap<String, String>().apply {
        put("a.mustache", "A")
        put("b.mustache", "B")
        put("p.mustache", "P")
    }

    fun get(name: String): String? = templates[name]
}

fun interface PreRunLoader {
    fun load(name: String): String?
}

class ToolGapPreRunMapKeyTest {
    private val source = PreRunTemplates()
    private val caches = ConcurrentHashMap<Any, ConcurrentHashMap<String, String>>()
    private val lock = ReentrantLock()

    private fun runTimeKey(): String = StringBuilder().append("p").append('.').append("mustache").toString()

    private fun compile(partial: () -> String?): String {
        val cache = caches.computeIfAbsent(source) { ConcurrentHashMap() }
        var t = cache.get("b.mustache")
        if (t == null) {
            t = source.get("b.mustache") + partial()
            cache.put("b.mustache", t)
        }
        return t
    }

    @Operation fun render(): String = compile { source.get(runTimeKey()) }

    @Operation fun renderLambda(): String {
        val src = source
        val loader = PreRunLoader { name -> src.get(name + ".mustache") }
        return compile { loader.load(StringBuilder().append("p").toString()) }
    }

    @Operation fun renderLambdaLocked(): String {
        val src = source
        val loader = PreRunLoader { name -> src.get(name + ".mustache") }
        return compile {
            lock.lock()
            try {
                loader.load(StringBuilder().append("p").toString())
            } finally {
                lock.unlock()
            }
        }
    }

    private fun options(op: kotlin.reflect.KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(op) }
                    thread { actor(op) }
                }
                post { actor(op) }
            }
        }
    }

    @Test fun all() {
        val ops = listOf(
            "render" to ToolGapPreRunMapKeyTest::render,
            "renderLambda" to ToolGapPreRunMapKeyTest::renderLambda,
            "renderLambdaLocked" to ToolGapPreRunMapKeyTest::renderLambdaLocked,
        )
        val failed = mutableListOf<String>()
        for ((name, op) in ops) {
            for (checker in listOf("sc", "classic")) {
                val outcome = try {
                    if (checker == "sc") options(op).model(Model.SC).checkOrFail(this::class.java)
                    else Lincheck.runConcurrentTest(options(op), this::class.java)
                    "PASS"
                } catch (t: Throwable) {
                    println(t.message)
                    failed += "$name/$checker"
                    "FAIL"
                }
                println("TOOLGAP run=$name/$checker outcome=$outcome")
            }
        }
        if (failed.isNotEmpty()) throw AssertionError("tool gap G2 reproduced under $failed")
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(ToolGapPreRunMapKeyTest::renderLambdaLocked), this::class.java)
    @Test fun sc() = options(ToolGapPreRunMapKeyTest::renderLambdaLocked).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(ToolGapPreRunMapKeyTest::renderLambdaLocked).model(Model.JMM).checkOrFail(this::class.java)
}
