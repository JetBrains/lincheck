// Verifier's minimal reproducer of tool gap G2 (no EasyExcel code). Two threads each allocate a small object and then
// read a static field whose value was created before the run: a field of our own class (scenario "own") and the JDK's
// Locale.defaultLocale through Locale.getDefault() (scenario "locale", the read that fails in EasyExcel's
// GlobalConfiguration constructor). On a real JVM both reads return the pre-run object, so every operation returns
// true. The method `all` runs each scenario under classic and sc and prints one TOOLGAP line per run; it fails when
// any run fails. `all` passed every run (only 2 executions under sc); `variants` adds constructors that read a Boolean
// constant first, as the agent's library-free reproducer does.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Locale

class PreRunMarker

class PreRunBox {
    @JvmField var v: Int = 0
}

object PreRunHolder {
    @JvmField @Volatile var current: Any? = PreRunMarker()
}

/** The agent's PlainConfiguration (ToolGapStaticInitialValueTest.kt) reduced to one constant and the Locale read. */
class ReducedLocaleConfiguration {
    val flag: Any? = java.lang.Boolean.TRUE
    val locale: Any? = Locale.getDefault()
}

/** The same shape, reading our own static field instead of Locale.defaultLocale. */
class OwnStaticConfiguration {
    val flag: Any? = java.lang.Boolean.TRUE
    val current: Any? = PreRunHolder.current
}

class ToolGapStaticPreRunObjectTest {
    companion object {
        init {
            check(PreRunHolder.current is PreRunMarker)
            check((Locale.getDefault() as Any?) is Locale)
            // Load the constructors' classes before any run, as the agent's reproducer does.
            PlainConfiguration()
            ReducedLocaleConfiguration()
            OwnStaticConfiguration()
        }
    }

    @Operation
    fun own(): Boolean {
        val box = PreRunBox()
        box.v = 1
        return PreRunHolder.current is PreRunMarker
    }

    @Operation
    fun locale(): Boolean {
        val box = PreRunBox()
        box.v = 1
        val value: Any? = Locale.getDefault()
        return value is Locale
    }

    /** The agent's library-free shape: a constructor with four Boolean constants, the Locale read and an enum. */
    @Operation fun agentShape(): Boolean = (PlainConfiguration().locale as Any?) is Locale

    @Operation fun reducedLocale(): Boolean = ReducedLocaleConfiguration().locale is Locale

    @Operation fun reducedOwnStatic(): Boolean = OwnStaticConfiguration().current is PreRunMarker

    private fun options(op: kotlin.reflect.KFunction<*>) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(op) }
                    thread { actor(op) }
                }
            }
        }
    }

    @Test
    fun all() {
        val runs: List<Pair<String, () -> Unit>> = listOf(
            "own/classic" to { Lincheck.runConcurrentTest(options(ToolGapStaticPreRunObjectTest::own), this::class.java) },
            "own/sc" to { options(ToolGapStaticPreRunObjectTest::own).model(Model.SC).checkOrFail(this::class.java) },
            "locale/classic" to { Lincheck.runConcurrentTest(options(ToolGapStaticPreRunObjectTest::locale), this::class.java) },
            "locale/sc" to { options(ToolGapStaticPreRunObjectTest::locale).model(Model.SC).checkOrFail(this::class.java) },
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

    /**
     * Second attempt (the box variants of [all] passed): constructors that read a Boolean constant before the static
     * field, as GlobalConfiguration and the agent's PlainConfiguration do.
     */
    @Test
    fun variants() {
        val runs: List<Pair<String, () -> Unit>> = listOf(
            "reducedLocale/classic" to {
                Lincheck.runConcurrentTest(options(ToolGapStaticPreRunObjectTest::reducedLocale), this::class.java)
            },
            "reducedLocale/sc" to {
                options(ToolGapStaticPreRunObjectTest::reducedLocale).model(Model.SC).checkOrFail(this::class.java)
            },
            "reducedOwnStatic/sc" to {
                options(ToolGapStaticPreRunObjectTest::reducedOwnStatic).model(Model.SC).checkOrFail(this::class.java)
            },
            "agentShape/sc" to {
                options(ToolGapStaticPreRunObjectTest::agentShape).model(Model.SC).checkOrFail(this::class.java)
            },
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
}
