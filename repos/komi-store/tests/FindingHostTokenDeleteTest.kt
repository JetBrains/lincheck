// komi-store @19eb7447 — HostTokenRepositoryImpl: a deleted token comes back.
// KSafe holds a token for h2.org; nothing is loaded yet (the state right after the repository is created).
// A `get` runs the first load under `loadOnce` (ensureLoaded, lines 144-150); `delete` runs the same load under
// `rmwLock` (`ensureLoadedLocked`, line 85), because the two paths hold different locks. If the load of a `get`
// reads KSafe (line 154) before the delete persists, and publishes its list (line 162) after it, the cache holds
// h2.org again.
// Scenario 1: T1 reads h3.org (no token) and then h2.org; T2 deletes h2.org. Observed: T1's get(h2) returns "t2"
//   although T2's delete finished before it started (Lincheck's classic checker verifies real-time order).
// Scenario 2, the same without relying on real-time order: T2 deletes h2.org and reads it back in its own thread.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test

class FindingHostTokenDeleteTest {
    private val repo = HostTokens.repository(HostTokens.storeWithOneToken())

    @Operation suspend fun get(k: Int): String? = repo.get(HostTokens.host(k))?.token

    @Operation suspend fun delete(k: Int) = repo.delete(HostTokens.host(k))

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingHostTokenDeleteTest::get, 3)
                        actor(FindingHostTokenDeleteTest::get, 2)
                    }
                    thread { actor(FindingHostTokenDeleteTest::delete, 2) }
                }
            }
            addCustomScenario {
                parallel {
                    thread { actor(FindingHostTokenDeleteTest::get, 3) }
                    thread {
                        actor(FindingHostTokenDeleteTest::delete, 2)
                        actor(FindingHostTokenDeleteTest::get, 2)
                    }
                }
            }
        }
    }

    @Test fun classic() { warmUpHostTokens(); Lincheck.runConcurrentTest(options(), this::class.java) }

    @Test fun sc() { warmUpHostTokens(); options().model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() { warmUpHostTokens(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
