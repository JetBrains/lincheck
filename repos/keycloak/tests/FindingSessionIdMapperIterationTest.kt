// Keycloak 26.8.2 (keycloak-adapter-spi) — InMemorySessionIdMapper.getUserSessions copies the principal's session set
// with HashSet.addAll, which iterates the Collections.synchronizedSet without holding its lock. A login of a second
// session of the same principal (map) adds to the set during the iteration, and the copy fails with a
// ConcurrentModificationException: the back-channel logout of the principal (logoutByPrincipal) fails.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.keycloak.adapters.spi.InMemorySessionIdMapper

class FindingSessionIdMapperIterationTest {
    private val mapper = InMemorySessionIdMapper()

    @Operation fun map(s: Int) = mapper.map("idx$s", "alice", "s$s")
    @Operation fun getUserSessions(): String = renderSessions(mapper.getUserSessions("alice"))

    // alice has session s1; the logout-by-principal lookup runs while alice logs in with s2.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingSessionIdMapperIterationTest::map, 1) }
                parallel {
                    thread { actor(FindingSessionIdMapperIterationTest::getUserSessions) }
                    thread { actor(FindingSessionIdMapperIterationTest::map, 2) }
                }
                post { actor(FindingSessionIdMapperIterationTest::getUserSessions) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
