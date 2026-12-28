// Verifier's reduction of tool gap G2 (no openapi-generator or jmustache code).
//
// In the agent's reproducer (ToolGapMustacheHashMapTemplatesTest.sc.log) the read of the "p.mustache" node's final
// `key` field in a HashMap filled before the run returns `Object#72` (event T0:733, rf T0:21, the discovery of that
// node), which the trace prints as null, while the run-time key the adapter built is `String#71("p.mustache")`
// (T0:723). Lincheck's object tracker identifies immutable values, Strings included, by value
// (ObjectTracker.kt:530-538, 613-617), so when the pre-run interned "p.mustache" is first met as an initial value it
// gets the number of the equal String allocated in that exploration (getOrRegisterInitialValueNumber,
// EventStructureObjectTracker.kt), and the node's allocation label caches that number for all later explorations
// (EventLabel.kt:273-276, EventStructure.kt:1416-1422). In an exploration where the run-time key gets another number,
// the cached number names another object or none, and the lookup misses.
//
// Here thread 2 builds the key "p.mustache" at run time and looks it up in a HashMap filled in the constructor; it
// allocates three extra objects first when it sees thread 1's flag, which shifts the numbers of its later
// allocations between explorations. On a real JVM every lookup returns "P".
//   runTimeKey — the key built at run time (the shape of MustacheEngineAdapter.java:114);
//   literalKey — the interned literal "p.mustache" as the key (control: the pre-run String is met by itself).
// `all` runs runTimeKey under sc and classic and literalKey under sc, printing one TOOLGAP line per run.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapPreRunStringKeyTest {
    private val templates = java.util.HashMap<String, String>().apply { put("p.mustache", "P") }
    @Volatile private var flag = false
    private var sink: Any? = null

    @Operation fun setFlag() {
        flag = true
    }

    private fun shift() {
        if (flag) {
            sink = Any()
            sink = Any()
            sink = Any()
        }
    }

    @Operation fun runTimeKey(): String? {
        shift()
        return templates[StringBuilder().append("p").append(".mustache").toString()]
    }

    @Operation fun literalKey(): String? {
        shift()
        return templates["p.mustache"]
    }

    private fun options(op: kotlin.reflect.KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapPreRunStringKeyTest::setFlag) }
                    thread { actor(op) }
                }
                post { actor(op) }
            }
        }
    }

    @Test fun all() {
        val runs: List<Pair<String, () -> Unit>> = listOf(
            "runTimeKey/sc" to { options(ToolGapPreRunStringKeyTest::runTimeKey).model(Model.SC).checkOrFail(this::class.java) },
            "runTimeKey/classic" to { Lincheck.runConcurrentTest(options(ToolGapPreRunStringKeyTest::runTimeKey), this::class.java) },
            "literalKey/sc" to { options(ToolGapPreRunStringKeyTest::literalKey).model(Model.SC).checkOrFail(this::class.java) },
        )
        val failed = mutableListOf<String>()
        for ((name, run) in runs) {
            val outcome = try {
                run()
                "PASS"
            } catch (t: Throwable) {
                println(t.message)
                failed += name
                "FAIL"
            }
            println("TOOLGAP run=$name outcome=$outcome")
        }
        if (failed.isNotEmpty()) throw AssertionError("tool gap G2 reproduced under $failed")
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(ToolGapPreRunStringKeyTest::runTimeKey), this::class.java)
    @Test fun sc() = options(ToolGapPreRunStringKeyTest::runTimeKey).model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options(ToolGapPreRunStringKeyTest::runTimeKey).model(Model.JMM).checkOrFail(this::class.java)
}
