// LSPosed @df74d83e — org.lsposed.lspd.service.LSPInjectedModuleService (daemon): requestRemotePreferences takes the
// group's snapshot (line 41) before it subscribes the hooked process's callback (lines 43-44). A commit of the module
// app (LSPModuleService.updateRemotePreferences, lines 220-221: store, then onUpdateRemotePreferences) that lands
// in between is neither in the snapshot nor sent to the callback (lines 79-90): the hooked process never learns it.
// The subscriber records the snapshot and every diff and applies them in order, so the client side cannot lose any.
package org.lsposed.lspd.service

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDaemonPrefsLostUpdateTest {
    private val d = DaemonFixture()

    @Operation fun open() = d.open()
    @Operation fun commit(v: Int) = d.commit(v)
    @Operation fun view(): Int = d.view()

    // "a" = 0 is stored; the hooked process opens the group while the module app commits "a" = 1.
    // In either order the subscriber must be able to know 1.
    // The operations copy and walk HashMaps (16 buckets): raise the classic checker's forced switch after 10 loop
    // iterations, which otherwise replays interleavings it cannot reproduce (GUIDE-RUN3.md §6).
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingDaemonPrefsLostUpdateTest::commit, 0) }
                parallel {
                    thread { actor(FindingDaemonPrefsLostUpdateTest::open) }
                    thread { actor(FindingDaemonPrefsLostUpdateTest::commit, 1) }
                }
                post { actor(FindingDaemonPrefsLostUpdateTest::view) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
