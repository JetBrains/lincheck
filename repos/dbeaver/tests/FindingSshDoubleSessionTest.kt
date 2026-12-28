// DBeaver @aec07813 — AbstractSessionController.createDirectSession: "get the shared session, else create one" is
// not atomic. X and Y open tunnels with the same settings at the same time: both find no shared session, both
// open their own SSH connection, and the second one cannot bind the same local port, so its connection fails.
package org.jkiss.dbeaver.model.net.ssh

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingSshDoubleSessionTest : TwoDataSources() {
    @Operation(nonParallelGroup = "X") fun openX() = doOpenX()
    @Operation(nonParallelGroup = "Y") fun openY() = doOpenY()
    /** How many SSH connections are up (one shared connection is expected). */
    @Operation fun connections() = controller.connected().size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingSshDoubleSessionTest::openX) }
                    thread { actor(FindingSshDoubleSessionTest::openY) }
                }
                post { actor(FindingSshDoubleSessionTest::connections) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
