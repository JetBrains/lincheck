// DBeaver @aec07813 — org.jkiss.dbeaver.model.net.ssh.AbstractSessionController: the SSH session sharing
// ("share tunnels") of the net.ssh plugin. Two data sources with the same tunnel settings connect and disconnect
// concurrently; every open tunnel must work and no SSH connection may stay up without a user.
package org.jkiss.dbeaver.model.net.ssh

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class SessionControllerTest : TwoDataSources() {
    @Operation(nonParallelGroup = "X") fun openX() = doOpenX()
    @Operation(nonParallelGroup = "X") fun closeX() = doCloseX()
    @Operation(nonParallelGroup = "Y") fun openY() = doOpenY()
    @Operation(nonParallelGroup = "Y") fun closeY() = doCloseY()

    /** After all threads have finished: open tunnels work, and only the connections in use are up. */
    @Validate fun tunnelsWork() {
        val inUse = ArrayList<FakeSsh>()
        for ((name, s) in arrayOf("X" to sessionX, "Y" to sessionY)) {
            if (s == null) continue
            val t = tunnel(name, s)
            check(t == "$name: tunnel works") { t }
            inUse.add(underlying(s))
        }
        for (ssh in controller.connected()) check(inUse.contains(ssh)) { "$ssh is connected but no data source uses it" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
