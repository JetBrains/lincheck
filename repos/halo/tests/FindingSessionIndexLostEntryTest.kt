// Halo 2.28.0-beta.3 — InMemoryReactiveIndexedSessionRepository (the default session store): user u logs in with a
// second session while the first one is deleted; afterwards the principal-name index no longer lists the new session,
// so findByPrincipalName(u) misses it (SessionInvalidationListener uses it to log the user out on a password change).
// The logs in out/logs/ come from a first version that set the attribute named by
// FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME ("org.springframework.session.FindByIndexName...") while
// Halo's resolver reads ReactiveFindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME ("PRINCIPAL_NAME_INDEX_NAME");
// nothing was indexed and the warm-up check below failed (CRASH). The verifier ran this corrected version
// (out/verify-logs/): jmm TIMEOUT, sc "execution has hung" inside Lincheck's lock tracking (a tool artefact),
// classic TIMEOUT at 120 s. The race is shown by SessionIndexRealThreadTest (real threads, and a lighter classic run).
package run.halo.app.security.session

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.session.ReactiveFindByIndexNameSessionRepository
import org.springframework.session.MapSession
import java.util.TreeSet
import java.util.concurrent.ConcurrentHashMap

/** A session of user `u`, as Spring Security leaves it after a login (the principal-name index attribute set). */
fun userSession(id: String): MapSession {
    val s = MapSession(id)
    s.setAttribute(ReactiveFindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "u")
    return s
}

/**
 * The ids `findByPrincipalName("u")` starts from: the index lookup of line 62 of the repository
 * (`indexSessionIdMap.getOrDefault(indexKey, Set.of())`), without the per-id `findById` that follows it.
 */
fun sessionsOfU(repo: InMemoryReactiveIndexedSessionRepository): String {
    val key = InMemoryReactiveIndexedSessionRepository.IndexKey(ReactiveFindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "u")
    return TreeSet(repo.getIndexSessionIdMap().getOrDefault(key, java.util.Set.of())).toString()
}

class FindingSessionIndexLostEntryTest {
    private val repo = InMemoryReactiveIndexedSessionRepository(ConcurrentHashMap())

    /** Spring Session's save after a login (`save` then `updateIndex`, lines 44-49, 92-114). */
    @Operation fun login(s: Int) {
        repo.save(userSession("s$s")).block()
    }

    /** Logout or expiry (`deleteById`: `removeIndex`, then the session itself, lines 52-57, 79-90). */
    @Operation fun logout(s: Int) {
        repo.deleteById("s$s").block()
    }

    @Operation fun sessionsOfUser(): String = sessionsOfU(repo)

    // Sequentially (login(2) before or after logout(1)) the user ends with exactly one session: [s2].
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                initial { actor(FindingSessionIndexLostEntryTest::login, 1) }
                parallel {
                    thread { actor(FindingSessionIndexLostEntryTest::login, 2) }
                    thread { actor(FindingSessionIndexLostEntryTest::logout, 1) }
                }
                post { actor(FindingSessionIndexLostEntryTest::sessionsOfUser) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and links the classes once, outside the model checker, and checks the sequential behaviour.
        init {
            val repo = InMemoryReactiveIndexedSessionRepository(ConcurrentHashMap())
            repo.save(userSession("s7")).block()
            repo.save(userSession("s8")).block()
            check(sessionsOfU(repo) == "[s7, s8]")
            repo.deleteById("s7").block()
            check(sessionsOfU(repo) == "[s8]")
            repo.deleteById("s8").block()
            check(sessionsOfU(repo) == "[]")
        }
    }
}
