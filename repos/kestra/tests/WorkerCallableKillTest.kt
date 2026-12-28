// Kestra develop@a7e1237 — io.kestra.worker.processors.internals.AbstractWorkerCallable:
// a kill (kill(state), from the thread handling a kill command) racing with the start of the job (call(), on the
// job's thread). The worker's processor calls exactly these two methods (AbstractWorkerJobProcessor.java:85-87,
// 96 via WorkerSecurityService, 136, 147). call() runs once per callable, so it is in a non-parallel group and
// appears once per scenario.
package io.kestra.worker.processors.internals

import io.kestra.core.models.flows.State
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class WorkerCallableKillTest {
    private val job = InstantJob()

    /** A real kill: the job must report KILLED (AbstractWorkerJobProcessor.kill, line 125-127). */
    @Operation fun kill() = job.kill(State.Type.KILLED)

    /** A timeout kill: interrupt only, no state (AbstractWorkerJobProcessor.killCurrentCallable, line 143-148). */
    @Operation fun timeoutKill() = job.kill(null)

    /** The job's thread runs the job and reports its state. */
    @Operation(nonParallelGroup = "job") fun call(): String = job.call().name

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            // A real kill and a timeout kill at once: the timeout must not erase KILLED (comment at line 124-125).
            addCustomScenario {
                parallel {
                    thread { actor(WorkerCallableKillTest::kill) }
                    thread { actor(WorkerCallableKillTest::timeoutKill) }
                }
                post { actor(WorkerCallableKillTest::call) }
            }
            // A timeout kill while the job starts: FAILED or SUCCESS are both sequential outcomes.
            addCustomScenario {
                parallel {
                    thread { actor(WorkerCallableKillTest::timeoutKill) }
                    thread { actor(WorkerCallableKillTest::call) }
                }
            }
            // A real kill while the job starts: KILLED (kill first) or SUCCESS (job first).
            addCustomScenario {
                parallel {
                    thread { actor(WorkerCallableKillTest::kill) }
                    thread { actor(WorkerCallableKillTest::call) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { // load the classes outside the checker
            InstantJob().also { it.kill(State.Type.KILLED) }.call()
        }
    }
}
