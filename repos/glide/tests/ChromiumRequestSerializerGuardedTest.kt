// glide cronet-integration 5.0.10 — ChromiumRequestSerializer with the opt-in guardActiveJobEviction option
// (ChromiumUrlLoader.Options, default off). Scenario 1 is FindingChromiumStaleCancelTest's (the guard's early return
// in removeListener, line 271-273, should keep the pooled Job clean); scenario 2 is
// FindingChromiumNotifyWhileCancelTest's (the guard does not change the unlocked notification loop).
// Lincheck stops at the first failing scenario, so the log says which one failed. The completion task's exceptions
// are dropped as GlideExecutor drops them, so scenario 2 fails only if a listener is left untold.
package com.bumptech.glide.integration.cronet

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ChromiumRequestSerializerGuardedTest : SerializerOps(guardActiveJobEviction = true) {
    @Operation fun startA(l: Int) = doStart(l, 0)
    @Operation fun startB(l: Int) = doStart(l, 1)
    @Operation fun cancelA(l: Int) = doCancel(l, 0)
    @Operation fun finish(): String = doFinishOldest(logTaskErrors = true)
    @Operation fun stateB(): String = doRequestState(1)
    @Operation fun outcome(): String = doOutcome()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(ChromiumRequestSerializerGuardedTest::startA, 0) }
                parallel {
                    thread { actor(ChromiumRequestSerializerGuardedTest::cancelA, 0) }
                    thread { actor(ChromiumRequestSerializerGuardedTest::finish) }
                }
                post { actor(ChromiumRequestSerializerGuardedTest::startB, 2); actor(ChromiumRequestSerializerGuardedTest::stateB) }
            }
            addCustomScenario {
                initial { actor(ChromiumRequestSerializerGuardedTest::startA, 0); actor(ChromiumRequestSerializerGuardedTest::startA, 1) }
                parallel {
                    thread { actor(ChromiumRequestSerializerGuardedTest::cancelA, 0) }
                    thread { actor(ChromiumRequestSerializerGuardedTest::finish) }
                }
                post { actor(ChromiumRequestSerializerGuardedTest::outcome) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
