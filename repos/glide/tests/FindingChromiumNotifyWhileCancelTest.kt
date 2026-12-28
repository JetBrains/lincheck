// glide cronet-integration 5.0.10 — ChromiumRequestSerializer: one listener cancels while the shared request finishes.
// Two loads of the same url share one Cronet request (listeners L0 and L1). L0 cancels on the main thread while the
// request ends. onRequestFinished notifies the listeners in a loop without the lock (ChromiumRequestSerializer.java
// 407-419), cancelRequest removes L0 from the same ArrayList after it looked up the Job (176-184, 264-283).
// In every sequential order L1 is told exactly once; default options (guardActiveJobEviction off).
package com.bumptech.glide.integration.cronet

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingChromiumNotifyWhileCancelTest : SerializerOps(guardActiveJobEviction = false) {
    @Operation fun start(l: Int) = doStart(l, 0)
    @Operation fun cancel(l: Int) = doCancel(l, 0)
    @Operation fun finish(): String = doFinishOldest()
    @Operation fun outcome(): String = doOutcome()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingChromiumNotifyWhileCancelTest::start, 0); actor(FindingChromiumNotifyWhileCancelTest::start, 1) }
                parallel {
                    thread { actor(FindingChromiumNotifyWhileCancelTest::cancel, 0) }
                    thread { actor(FindingChromiumNotifyWhileCancelTest::finish) }
                }
                post { actor(FindingChromiumNotifyWhileCancelTest::outcome) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
