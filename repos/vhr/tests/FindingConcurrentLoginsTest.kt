// lenve/vhr @ 28a9f8a — two logins of the same user that run at the same time both stay active, although
// SecurityConfig limits every user to one session (setMaximumSessions(1), SecurityConfig.java:100-102):
// the session strategy checks the registry (ConcurrentSessionControlAuthenticationStrategy.java:105-110) before
// either login registers its session (LoginFilter.java:97).
package org.javaboy.vhr.config

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.forClasses
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingConcurrentLoginsTest {
    private val app = VhrLogin()

    @Operation fun loginS2(): String = app.login("s2")
    @Operation fun loginS3(): String = app.login("s3")
    @Operation fun activeSessions(): String = app.activeSessions()

    // Two browsers log in as "admin" at the same time. Sequentially the second login expires the first:
    // activeSessions() returns "s2" or "s3".
    private fun options() = LincheckSettings {
        modelChecking { addGuarantee(forClasses { ignoredInLoginTests(it) }.allMethods().ignore()) }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingConcurrentLoginsTest::loginS2) }
                    thread { actor(FindingConcurrentLoginsTest::loginS3) }
                }
                post { actor(FindingConcurrentLoginsTest::activeSessions) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
