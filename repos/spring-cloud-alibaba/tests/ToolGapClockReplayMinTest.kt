// Verifier's smallest reproducer of the testing agent's tool gap 1 (no spring-cloud-alibaba code). Background:
// ToolGapClockReplayHistoryTest reproduced the replay error with a Kotlin copy of the history's add
// (ThreadLocal<DateFormat> + format(new Date()), variants copy and copyNoList) and the agent's three guarantees, while
// the variant without the format call passed. The divergent write stores the real clock minus 80 years
// (SimpleDateFormat.initializeDefaultCentury), so two executions within the same millisecond write the same value:
// the format call only makes executions slow enough to cross a millisecond. Scenario of every variant: add() || read().
//   direct/sdfIgnored      no ThreadLocal: last = SimpleDateFormat(p).format(Date()), guarantee SimpleDateFormat allMethods
//   threadLocal/sdfIgnored the copy's ThreadLocal shape with only the SimpleDateFormat guarantee
//   threadLocal/none       the copy's ThreadLocal shape without any guarantee (the constructor is analysed)
// The method `variants` runs each under sc, prints one TOOLGAP line per run, and fails when any run fails.
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import kotlin.reflect.KFunction

class ClockReplayDirect {
    @Volatile private var last: String? = null
    @Operation fun add() { last = SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(Date()) }
    @Operation fun read(): Int = if (last == null) 0 else 1
}

class ClockReplayThreadLocal {
    @Volatile private var last: String? = null
    private val format = ThreadLocal.withInitial<DateFormat> { SimpleDateFormat("yyyy-MM-dd HH:mm:ss") }
    @Operation fun add() { last = format.get().format(Date()) }
    @Operation fun read(): Int = if (last == null) 0 else 1
}

class ToolGapClockReplayMinTest {
    companion object {
        init {
            SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(Date())
        }
    }

    private fun options(add: KFunction<*>, read: KFunction<*>, sdfIgnored: Boolean) = LincheckSettings {
        modelChecking {
            if (sdfIgnored) addGuarantee(forClasses { it == "java.text.SimpleDateFormat" }.allMethods().ignore())
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 200
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(add) }
                    thread { actor(read) }
                }
            }
        }
    }

    @Test
    fun variants() {
        val runs: List<Pair<String, () -> Unit>> = listOf(
            "direct/sdfIgnored/sc" to {
                options(ClockReplayDirect::add, ClockReplayDirect::read, true).model(Model.SC)
                    .checkOrFail(ClockReplayDirect::class.java)
            },
            "threadLocal/sdfIgnored/sc" to {
                options(ClockReplayThreadLocal::add, ClockReplayThreadLocal::read, true).model(Model.SC)
                    .checkOrFail(ClockReplayThreadLocal::class.java)
            },
            "threadLocal/none/sc" to {
                options(ClockReplayThreadLocal::add, ClockReplayThreadLocal::read, false).model(Model.SC)
                    .checkOrFail(ClockReplayThreadLocal::class.java)
            },
        )
        val failed = mutableListOf<String>()
        for ((name, run) in runs) {
            println("TOOLGAP begin run=$name")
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
        if (failed.isNotEmpty()) throw AssertionError("tool gap reproduced under $failed")
    }
}
