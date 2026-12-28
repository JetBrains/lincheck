// Verifier's minimal reproducer of tool gap G1 (no EasyExcel code). A Class object and an enum constant exist before
// the run and their identity hash codes are computed there; one thread, inside the run, asks for them again and looks
// up a HashMap filled before the run with a key that hashes from a Class (as EasyExcel's ConverterKey does).
// Expected (sequential specification, real JVM): true, true, "found". The method `all` runs classic, sc and jmm and
// prints one TOOLGAP line per checker; it fails when any checker fails.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

enum class PreRunColor { RED, GREEN }

/** A key whose hash code is built from a Class, like EasyExcel's Lombok-generated ConverterKey.hashCode. */
data class PreRunTypeKey(val type: Class<*>)

class ToolGapPreRunIdentityHashTest {
    companion object {
        @JvmField val TYPE: Class<*> = java.lang.Integer::class.java
        @JvmField val TYPE_HASH: Int = TYPE.hashCode()
        @JvmField val COLOR_HASH: Int = PreRunColor.GREEN.hashCode()
        @JvmField val TABLE: HashMap<PreRunTypeKey, String> = HashMap<PreRunTypeKey, String>().also {
            it[PreRunTypeKey(TYPE)] = "found"
        }

        init {
            println("TOOLGAP before the run: Integer.class.hashCode()=$TYPE_HASH GREEN.hashCode()=$COLOR_HASH")
        }
    }

    @Operation fun classHashStable(): Boolean = java.lang.Integer::class.java.hashCode() == TYPE_HASH
    @Operation fun enumHashStable(): Boolean = PreRunColor.GREEN.hashCode() == COLOR_HASH
    @Operation fun lookup(): String = TABLE[PreRunTypeKey(java.lang.Integer::class.java)] ?: "missing"

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10
            addCustomScenario {
                parallel {
                    thread {
                        actor(ToolGapPreRunIdentityHashTest::classHashStable)
                        actor(ToolGapPreRunIdentityHashTest::enumHashStable)
                        actor(ToolGapPreRunIdentityHashTest::lookup)
                    }
                }
            }
        }
    }

    @Test
    fun all() {
        val runs: List<Pair<String, () -> Unit>> = listOf(
            "classic" to { Lincheck.runConcurrentTest(options(), this::class.java) },
            "sc" to { options().model(Model.SC).checkOrFail(this::class.java) },
            "jmm" to { options().model(Model.JMM).checkOrFail(this::class.java) },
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
            println("TOOLGAP checker=$name outcome=$outcome")
        }
        if (failed.isNotEmpty()) throw AssertionError("tool gap G1 reproduced under $failed")
    }
}
