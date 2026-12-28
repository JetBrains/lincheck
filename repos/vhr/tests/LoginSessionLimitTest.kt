// lenve/vhr @ 28a9f8a — vhr-web's login (LoginFilter) with the one-session-per-user limit of SecurityConfig,
// random scenarios: logins of user "admin" from browser sessions s2/s3 and the list of sessions that stay active.
package org.javaboy.vhr.config

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "session", gen = IntGen::class, conf = "2:3")
class LoginSessionLimitTest {
    private val app = VhrLogin()

    @Operation fun login(@Param(name = "session") k: Int): String = app.login(if (k == 2) "s2" else "s3")
    @Operation fun activeSessions(): String = app.activeSessions()

    private fun options() = LincheckSettings {
        modelChecking { addGuarantee(forClasses { ignoredInLoginTests(it) }.allMethods().ignore()) }
        scenarioGeneration {
            randomScenarios = 3
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
