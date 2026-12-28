// DBeaver @aec07813 — AbstractSessionController.ShareableSession: removePortForward is not synchronized.
// X closes its tunnel while Y opens one with the same settings: Y's acquireSession returns normally, reusing the
// shared port forward, but X has just removed that forward from the SSH connection, so Y's tunnel does not work.
package org.jkiss.dbeaver.model.net.ssh

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSshForwardTeardownTest : TwoDataSources() {
    @Operation(nonParallelGroup = "X") fun openX() = doOpenX()
    @Operation(nonParallelGroup = "X") fun closeX() = doCloseX()
    @Operation(nonParallelGroup = "Y") fun openY() = doOpenY()
    /** Whether Y's tunnel works: its SSH connection is up and still forwards local port 5433. */
    @Operation fun tunnelY() = tunnel("Y", sessionY)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingSshForwardTeardownTest::openX) }
                parallel {
                    thread { actor(FindingSshForwardTeardownTest::closeX) }
                    thread { actor(FindingSshForwardTeardownTest::openY) }
                }
                post { actor(FindingSshForwardTeardownTest::tunnelY) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
