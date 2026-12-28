// Keycloak 26.8.2 (keycloak-adapter-spi) — InMemorySessionIdMapper: a logout of one HTTP session and a login of a
// second HTTP session of the same principal, at the same time. removeSession(s1) empties the principal's session set
// and then removes the set from principalToSession; map(s2) fetched the same set before the removal and adds s2 to it
// after: s2 is mapped to the principal, but getUserSessions(principal) no longer lists it, and removeSession(s2)
// later throws a NullPointerException.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.keycloak.adapters.spi.InMemorySessionIdMapper

class FindingSessionIdMapperLostPrincipalTest {
    private val mapper = InMemorySessionIdMapper()

    @Operation fun map(s: Int) = mapper.map("idx$s", "alice", "s$s")
    @Operation fun removeSession(s: Int) = mapper.removeSession("s$s")
    @Operation fun getUserSessions(): String = renderSessions(mapper.getUserSessions("alice"))

    // alice has one session s1; s1 logs out while alice logs in again with s2; then the logout-by-principal
    // lookup (getUserSessions) and the logout of s2 run.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSessionIdMapperLostPrincipalTest::map, 1) }
                parallel {
                    thread { actor(FindingSessionIdMapperLostPrincipalTest::removeSession, 1) }
                    thread { actor(FindingSessionIdMapperLostPrincipalTest::map, 2) }
                }
                post {
                    actor(FindingSessionIdMapperLostPrincipalTest::getUserSessions)
                    actor(FindingSessionIdMapperLostPrincipalTest::removeSession, 2)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
