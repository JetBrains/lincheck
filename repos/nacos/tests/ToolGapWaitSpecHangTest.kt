// Verifier's reduction of the agent's tool gap "a failing execution that blocks in an untimed Object.wait() makes all
// three checkers time out without a report" (ToolGapWaitFailureHangTest, FindingDefaultRequestFutureTest).
// Suspicion: the hang is not in the failing execution (its get() does not wait: it sees the flag and returns null) but
// in the verifier. Every checker verifies the results against the test class run sequentially; for the result
// get(): null no order with set() first matches, so the linearizability verifier also tries get() first, and on a
// fresh box that get() waits for a set() that never comes, in the verifier's own thread.
//   classicDump:            the agent's test unchanged (default specification), with a watchdog that prints every
//                           thread's stack after 40 s and halts the JVM. Expected: the main thread inside
//                           EarlyFlagWaitBox.get -> Object.wait, called from the LTS/linearizability verifier.
//   classicNonBlockingSpec: the same scenario with a sequential specification whose get() does not block (it returns
//                           "blocked" when nothing was set). Expected: a quick FAIL with get(): null.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

/** EarlyFlagWaitBox (ToolGapWaitFailureHangTest.kt) run sequentially, except that get() reports instead of waiting. */
class NonBlockingWaitBoxSpec {
    private var value: String? = null

    @Operation fun set() { value = "x" }
    @Operation fun get(): String = value ?: "blocked"
}

class ToolGapWaitSpecHangTest {
    private val box = EarlyFlagWaitBox()

    @Operation fun set() = box.set("x")
    @Operation fun get(): String = box.get() ?: "null"

    private fun options(spec: Class<*>?) = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
            sequentialSpecification = spec
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapWaitSpecHangTest::set) }
                    thread { actor(ToolGapWaitSpecHangTest::get) }
                }
                post { actor(ToolGapWaitSpecHangTest::get) }
            }
        }
    }

    @Test fun classicDump() {
        val watchdog = Thread {
            Thread.sleep(40_000)
            println("==== WATCHDOG: thread dump after 40 s ====")
            for ((t, frames) in Thread.getAllStackTraces()) {
                if (frames.isEmpty()) continue
                println("Thread ${t.name} (${t.state}):")
                for (f in frames.take(40)) println("\tat $f")
            }
            System.out.flush()
            Runtime.getRuntime().halt(3)
        }
        watchdog.isDaemon = true
        watchdog.start()
        Lincheck.runConcurrentTest(options(null), this::class.java)
    }

    @Test fun classicNonBlockingSpec() =
        Lincheck.runConcurrentTest(options(NonBlockingWaitBoxSpec::class.java), this::class.java)
}
