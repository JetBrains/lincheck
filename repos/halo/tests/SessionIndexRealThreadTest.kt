// Halo 2.28.0-beta.3 — verifier's check of F6 without Lincheck: InMemoryReactiveIndexedSessionRepository (the default
// session store) driven by two real threads through its public API. In every round user u_i has session a_i; one
// thread saves a second session b_i of u_i (a login) while the other deletes a_i (a logout or an expiry). Both orders
// leave findByPrincipalName(u_i) = {b_i}. A round in which it misses b_i shows the race between updateIndex's
// computeIfAbsent(...).add(...) (lines 103-105) and removeIndex's computeIfPresent (lines 81-84). The test asserts
// the correct behaviour: it FAILS when the race shows. It also has a lighter classic Lincheck method that calls the
// two index methods directly.
package run.halo.app.security.session

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import org.springframework.session.MapSession
import org.springframework.session.ReactiveFindByIndexNameSessionRepository
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class SessionIndexRealThreadTest {

    private fun sessionOf(id: String, user: String): MapSession {
        val s = MapSession(id)
        s.setAttribute(ReactiveFindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, user)
        return s
    }

    private fun idsOf(repo: InMemoryReactiveIndexedSessionRepository, user: String): Set<String> =
        repo.findByPrincipalName(user).block()!!.keys

    private fun spin(n: Int) {
        var x = 0
        for (j in 0 until n) x += j
        if (x == -1) println(x)
    }

    @Test
    fun realThreads() {
        val repo = InMemoryReactiveIndexedSessionRepository(ConcurrentHashMap())
        // Both sequential orders give {b}.
        repo.save(sessionOf("a-x", "u-x")).block()
        repo.save(sessionOf("b-x", "u-x")).block()
        repo.deleteById("a-x").block()
        check(idsOf(repo, "u-x") == setOf("b-x"))
        repo.save(sessionOf("a-y", "u-y")).block()
        repo.deleteById("a-y").block()
        repo.save(sessionOf("b-y", "u-y")).block()
        check(idsOf(repo, "u-y") == setOf("b-y"))

        val rounds = 400_000
        val deadline = System.nanoTime() + 70_000_000_000L
        val arrive = AtomicInteger()   // two arrivals per barrier
        val stop = java.util.concurrent.atomic.AtomicBoolean(false)
        val lost = AtomicInteger()
        val examples = java.util.Collections.synchronizedList(java.util.ArrayList<String>())
        var done = 0

        fun barrier(phase: Int) {   // phase k is passed when arrive reaches 2k
            arrive.incrementAndGet()
            while (arrive.get() < 2 * phase) Thread.onSpinWait()
        }

        val loginThread = Thread {
            var phase = 0
            for (i in 0 until rounds) {
                val u = "u$i"
                repo.save(sessionOf("a$i", u)).block()
                if (System.nanoTime() > deadline) stop.set(true)
                barrier(++phase)                       // a_i is indexed; both threads start the round
                if (stop.get()) break
                spin(if (i % 2 == 0) (i / 2 * 37) % 1500 else 0)
                repo.save(sessionOf("b$i", u)).block()  // login of a second session of u_i
                barrier(++phase)                       // both operations of the round have returned
                val ids = idsOf(repo, u)
                if (ids != setOf("b$i")) {
                    lost.incrementAndGet()
                    if (examples.size < 5) examples.add("round $i: findByPrincipalName($u) = $ids, expected [b$i]")
                }
                repo.deleteById("b$i").block()
                done = i + 1
            }
        }
        val logoutThread = Thread {
            var phase = 0
            for (i in 0 until rounds) {
                barrier(++phase)
                if (stop.get()) break
                spin(if (i % 2 == 1) (i / 2 * 37) % 1500 else 0)
                repo.deleteById("a$i").block()          // logout (or expiry) of the first session of u_i
                barrier(++phase)
            }
        }
        loginThread.start()
        logoutThread.start()
        loginThread.join()
        logoutThread.join()
        println("rounds=$done lost=${lost.get()}")
        examples.forEach { println(it) }
        check(lost.get() == 0) { "findByPrincipalName missed the new session in ${lost.get()} of $done rounds: ${examples.firstOrNull()}" }
    }

    // A lighter Lincheck scenario: the two index methods called directly (save and deleteById add only the session map
    // and the invalidation cache around them, lines 44-57).
    private val repo = InMemoryReactiveIndexedSessionRepository(ConcurrentHashMap())

    @Operation fun index(s: Int) {
        repo.updateIndex(sessionOf("s$s", "u")).block()
    }

    @Operation fun unindex(s: Int) {
        repo.removeIndex("s$s").block()
    }

    /** The ids the index lists for u (line 62 without the per-id findById: these sessions are not in the map). */
    @Operation fun sessionsOfUser(): String {
        val key = InMemoryReactiveIndexedSessionRepository.IndexKey(
            ReactiveFindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, "u")
        return java.util.TreeSet(repo.getIndexSessionIdMap().getOrDefault(key, java.util.Set.of())).toString()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1_000
            addCustomScenario {
                initial { actor(SessionIndexRealThreadTest::index, 1) }
                parallel {
                    thread { actor(SessionIndexRealThreadTest::index, 2) }
                    thread { actor(SessionIndexRealThreadTest::unindex, 1) }
                }
                post { actor(SessionIndexRealThreadTest::sessionsOfUser) }
            }
        }
    }

    @Test fun classicLight() = Lincheck.runConcurrentTest(options(), this::class.java)
}
