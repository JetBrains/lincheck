// glide cronet-integration 5.0.10 — ChromiumRequestSerializer, default options: a cancel that looked up a Job just
// before the Job finished marks the *pooled* Job cancelled, and the next request that reuses the Job is cancelled
// as soon as it starts. L0 loads url A; L0 cancels while A's request ends; then L2 loads url B.
// In every sequential order B's request stays live (clearListeners resets isCancelled, lines 442-449). Only B's
// request is compared: whether L0 is told and whether A's finished request is cancelled as well depends on how the
// cancel and the completion overlap, and either way is harmless. The completion task's exceptions are dropped as
// GlideExecutor drops them: the notification loop's own race with the cancel is FindingChromiumNotifyWhileCancelTest.
package com.bumptech.glide.integration.cronet

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingChromiumStaleCancelTest : SerializerOps(guardActiveJobEviction = false) {
    @Operation fun startA(l: Int) = doStart(l, 0)
    @Operation fun startB(l: Int) = doStart(l, 1)
    @Operation fun cancelA(l: Int) = doCancel(l, 0)
    @Operation fun finish(): String = doFinishOldest(logTaskErrors = true)
    @Operation fun stateB(): String = doRequestState(1)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingChromiumStaleCancelTest::startA, 0) }
                parallel {
                    thread { actor(FindingChromiumStaleCancelTest::cancelA, 0) }
                    thread { actor(FindingChromiumStaleCancelTest::finish) }
                }
                post { actor(FindingChromiumStaleCancelTest::startB, 2); actor(FindingChromiumStaleCancelTest::stateB) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
