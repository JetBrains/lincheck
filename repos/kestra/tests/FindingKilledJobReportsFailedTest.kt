// Kestra develop@a7e1237 — AbstractWorkerCallable: a job killed while it starts reports FAILED instead of KILLED.
// kill(KILLED) writes killRequested (AbstractWorkerCallable.java:123) before killedState (line 127); call() reads
// killRequested (line 78) and then killedState (line 79), and maps a missing state to FAILED.
package io.kestra.worker.processors.internals

import io.kestra.core.models.flows.State
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingKilledJobReportsFailedTest {
    private val job = InstantJob()

    @Operation fun kill() = job.kill(State.Type.KILLED)
    @Operation(nonParallelGroup = "job") fun call(): String = job.call().name

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingKilledJobReportsFailedTest::kill) }
                    thread { actor(FindingKilledJobReportsFailedTest::call) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            InstantJob().also { it.kill(State.Type.KILLED) }.call()
        }
    }
}
