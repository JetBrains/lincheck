// LSPosed @df74d83e — org.lsposed.lspd.service.LSPModuleService.updateRemotePreferences (daemon, lines 199-225) stores
// a commit of the module app (ConfigManager.updateModulePrefs, line 220) and then sends its diff to the subscribed
// hooked processes (LSPInjectedModuleService.onUpdateRemotePreferences, line 221), with no lock around the two steps.
// Two commits from two threads of the module app can store in one order and send in the other: the hooked process
// applies the diffs in arrival order and keeps the older value, while the daemon has stored the newer one.
// The subscriber records every diff and applies them in arrival order (oneway calls to one binder arrive in order).
package org.lsposed.lspd.service

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDaemonPrefsReorderTest {
    private val d = DaemonFixture()

    @Operation fun open() = d.open()
    @Operation fun commit(v: Int) = d.commit(v)
    @Operation fun view(): Int = d.view()
    @Operation fun stored(): Int = d.stored()

    // "a" = 0 is stored and the hooked process has the group open; two threads of the module app commit "a" = 1 and
    // "a" = 2. In either order the hooked process must end with the value the daemon stored.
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
                initial {
                    actor(FindingDaemonPrefsReorderTest::commit, 0)
                    actor(FindingDaemonPrefsReorderTest::open)
                }
                parallel {
                    thread { actor(FindingDaemonPrefsReorderTest::commit, 1) }
                    thread { actor(FindingDaemonPrefsReorderTest::commit, 2) }
                }
                post {
                    actor(FindingDaemonPrefsReorderTest::stored)
                    actor(FindingDaemonPrefsReorderTest::view)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
