// Keycloak 26.8.2 (keycloak-adapter-spi) — InMemorySessionIdMapper: the in-memory map between SAML session
// indexes (SSO ids), principals and HTTP session ids that the SAML adapters use for back-channel logout.
// Four ConcurrentHashMaps, one of them holding a synchronized HashSet of sessions per principal.
// Random scenarios over the whole SessionIdMapper interface; one principal, two HTTP sessions.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.keycloak.adapters.spi.InMemorySessionIdMapper

/** Renders a set of session ids in a stable order, or "null". */
fun renderSessions(sessions: Set<String>?): String {
    if (sessions == null) return "null"
    val sorted = java.util.TreeSet(sessions)
    val sb = StringBuilder("[")
    for (s in sorted) {
        if (sb.length > 1) sb.append(',')
        sb.append(s)
    }
    return sb.append(']').toString()
}

@Param(name = "s", gen = IntGen::class, conf = "1:2")
class SessionIdMapperTest {
    private val mapper = InMemorySessionIdMapper()

    // Every HTTP session sN belongs to principal "alice" and has the SAML session index "idxN",
    // as ElytronSamlSessionStore.saveAccount maps them after a login.
    @Operation fun map(@Param(name = "s") s: Int) = mapper.map("idx$s", "alice", "s$s")
    @Operation fun removeSession(@Param(name = "s") s: Int) = mapper.removeSession("s$s")
    @Operation fun getUserSessions(): String = renderSessions(mapper.getUserSessions("alice"))
    @Operation fun hasSession(@Param(name = "s") s: Int): Boolean = mapper.hasSession("s$s")
    @Operation fun getSessionFromSSO(@Param(name = "s") s: Int): String? = mapper.getSessionFromSSO("idx$s")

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
