// Diagnostic only (not a result): GsonGetAdapterCycleTest timed out in its first scenario under all three checkers.
// This measures the warm-up and one tiny scenario per checker, and prints thread dumps while it runs.
import com.google.gson.Gson
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ProbeTest {
    private val gson: Gson = GsonSupport.cycleGson()

    @Operation fun node(): String = gson.toJson(FNode(2, FNode(3, null)), FNode::class.java)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(ProbeTest::node) }
                    thread { actor(ProbeTest::node) }
                }
            }
        }
    }

    @Test fun probe() {
        val start = System.nanoTime()
        val dumper = Thread {
            try {
                for (i in 1..6) {
                    Thread.sleep(30_000)
                    println("==== thread dump at ${(System.nanoTime() - start) / 1_000_000} ms")
                    for ((t, st) in Thread.getAllStackTraces()) {
                        if (st.none { it.className.startsWith("com.google.gson") || it.className.contains("Probe") }) continue
                        println("-- ${t.name} ${t.state}")
                        st.take(45).forEach { println("    at $it") }
                    }
                }
            } catch (_: InterruptedException) {}
        }
        dumper.isDaemon = true
        dumper.start()
        var t = System.nanoTime()
        GsonSupport.ensure()
        println("PROBE warmup ms=${(System.nanoTime() - t) / 1_000_000}")
        for ((name, s) in listOf("classic" to options(), "sc" to options().model(Model.SC), "jmm" to options().model(Model.JMM))) {
            t = System.nanoTime()
            val r = runCatching { s.failureOrNull(this::class.java) }
            println("PROBE $name ms=${(System.nanoTime() - t) / 1_000_000} failure=${r.getOrNull()?.take(3000)} exception=${r.exceptionOrNull()}")
        }
    }
}
