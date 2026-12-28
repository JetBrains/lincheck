// Tool gap 4 of the metabase run (agent), re-checked by the verifier under `sc`, no Metabase code.
//
// In GlobalSystemTest.sc and DedupPriorityQueueTest.sc the second test thread failed to start:
// `NullPointerException` at ExecutionImpl.add (eventstructure/Execution.kt:198, `threadMap[event.threadId]!!`) from
// EventStructure.addThreadStartEvent <- EventStructureStrategy.onThreadStart, then "The execution has hung". In both,
// the first thread had been busy for a long time inside Lincheck (retransforming classes, penpot's G4) before the
// second one started. Hypothesis: the invocation times out while the second thread waits to start; the strategy then
// resets the execution graph, and the waiting thread, released, adds its start event to a graph without its thread.
//   short-nap: both threads sleep 10 ms (Thread.sleep is not intercepted). Expected PASS.
//   long-nap:  both threads sleep 6 s with an invocation timeout of 2 s, so the invocation times out while one thread
//              sleeps and the other has not started. A hang report is the expected result; the question is whether the
//              NullPointerException of addThreadStartEvent appears in the log before it.
// The method then sleeps 12 s so that the abandoned threads run on, and prints TOOLGAP lines; it never fails.
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapShortNapCase {
    @Operation fun nap(): Int {
        Thread.sleep(10)
        return 1
    }
    @Operation fun one(): Int = 1
}

class ToolGapLongNapCase {
    @Operation fun nap(): Int {
        Thread.sleep(6_000)
        return 1
    }
    @Operation fun one(): Int = 1
}

class ToolGapThreadStartNpeTest {
    private fun shortNap() = LincheckSettings {
        invocationTimeoutMs = 2_000
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapShortNapCase::nap) }
                    thread { actor(ToolGapShortNapCase::nap) }
                }
                post { actor(ToolGapShortNapCase::one) }
            }
        }
    }

    private fun longNap() = LincheckSettings {
        invocationTimeoutMs = 2_000
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapLongNapCase::nap) }
                    thread { actor(ToolGapLongNapCase::nap) }
                }
                post { actor(ToolGapLongNapCase::one) }
            }
        }
    }

    private fun outcome(name: String, settings: LincheckSettings, cls: Class<*>) {
        val start = System.nanoTime()
        val failure = try {
            settings.model(Model.SC).failureOrNull(cls)
        } catch (t: Throwable) {
            t.printStackTrace(System.out)
            "threw $t"
        }
        if (failure != null) println(failure)
        val kind = when {
            failure == null -> "PASS"
            "hung" in failure -> "FAIL-HANG"
            else -> "FAIL-OTHER"
        }
        println("TOOLGAP check=$name outcome=$kind millis=${(System.nanoTime() - start) / 1_000_000}")
    }

    @Test fun sc() {
        outcome("short-nap", shortNap(), ToolGapShortNapCase::class.java)
        outcome("long-nap", longNap(), ToolGapLongNapCase::class.java)
        Thread.sleep(12_000)
        println("TOOLGAP done")
    }
}
