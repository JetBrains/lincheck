// Verifier's reduction of tool gap G2 (run 3): kotlinx.coroutines.runBlocking inside an operation under the
// experimental checker, without any library code, monitor or lazy load. Three variants run in one JVM, in this order:
//   RbAlone  — runBlocking { 7 } as the only operation of a single-threaded scenario: one execution, no replay;
//   RbInit   — runBlocking in the initial part, then a racing write/read pair in the parallel part (two executions,
//              so the checker replays the initial part to explore the second one);
//   RbThread — runBlocking and then a read in one thread, racing with a write in the other.
// Each method prints one VARIANT line per variant and fails if any variant failed.
import kotlinx.coroutines.runBlocking
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class RbAlone {
    @Operation fun rb(): Int = runBlocking { 7 }

    companion object {
        fun options() = LincheckSettings {
            modelChecking()
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 1000
                addCustomScenario { parallel { thread { actor(RbAlone::rb) } } }
            }
        }
    }
}

class RbInit {
    private var x = 0
    @Operation fun rb(): Int = runBlocking { 7 }
    @Operation fun w() { x = 1 }
    @Operation fun r(): Int = x

    companion object {
        fun options() = LincheckSettings {
            modelChecking()
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 1000
                addCustomScenario {
                    initial { actor(RbInit::rb) }
                    parallel {
                        thread { actor(RbInit::w) }
                        thread { actor(RbInit::r) }
                    }
                }
            }
        }
    }
}

class RbThread {
    private var x = 0
    @Operation fun rb(): Int = runBlocking { 7 }
    @Operation fun w() { x = 1 }
    @Operation fun r(): Int = x

    companion object {
        fun options() = LincheckSettings {
            modelChecking()
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 1000
                addCustomScenario {
                    parallel {
                        thread { actor(RbThread::rb); actor(RbThread::r) }
                        thread { actor(RbThread::w) }
                    }
                }
            }
        }
    }
}

class ToolGapRunBlockingMinTest {
    private val variants: List<Triple<String, Class<*>, LincheckSettings>> = listOf(
        Triple("RbAlone", RbAlone::class.java, RbAlone.options()),
        Triple("RbInit", RbInit::class.java, RbInit.options()),
        Triple("RbThread", RbThread::class.java, RbThread.options()),
    )

    private fun runAll(label: String, run: (LincheckSettings, Class<*>) -> Unit) {
        val failed = mutableListOf<String>()
        for ((name, cls, settings) in variants) {
            val outcome = try {
                run(settings, cls)
                "PASS"
            } catch (t: Throwable) {
                failed += name
                "FAIL " + (t.message ?: t.toString()).lineSequence().filter { it.isNotBlank() }.take(3).joinToString(" / ")
            }
            println("VARIANT $name $label $outcome")
        }
        check(failed.isEmpty()) { "$label: failed variants $failed" }
    }

    private fun experimental(model: Model): (LincheckSettings, Class<*>) -> Unit = { s, c ->
        s.model(model).failureOrNull(c)?.let { throw AssertionError(it) }
    }

    @Test fun classic() = runAll("classic") { s, c -> Lincheck.runConcurrentTest(s, c) }
    @Test fun sc() = runAll("sc", experimental(Model.SC))
    @Test fun jmm() = runAll("jmm", experimental(Model.JMM))
}
