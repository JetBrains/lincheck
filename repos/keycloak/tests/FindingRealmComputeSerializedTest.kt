// Keycloak 26.8.2 (keycloak-model-infinispan) — RealmCacheManager.computeSerialized: one ReentrantLock per realm id
// in a ConcurrentHashMap, created on demand and removed by the holder in its finally block. The Javadoc promises that
// the computation of a cached realm "happens only once with the current Keycloak instance". A thread that took the
// lock just before its previous holder removed it from the map runs its computation under a lock that is no longer
// in the map, so the next caller creates a second lock and computes at the same time.
// The cache arguments are not used by computeSerialized and are null.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.keycloak.models.KeycloakSession
import org.keycloak.models.cache.infinispan.RealmCacheManager
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.BiFunction

class FindingRealmComputeSerializedTest {
    private val manager = RealmCacheManager(null, null)
    private val running = AtomicInteger()

    /** The computation: returns how many computations for the realm run while it runs, itself included. */
    private val prepareRealm = BiFunction<String, KeycloakSession?, Int> { _, _ ->
        val n = running.incrementAndGet()
        running.decrementAndGet()
        n
    }

    @Operation fun compute(): Int = manager.computeSerialized(null, "realm-1", prepareRealm)

    // Two requests in one worker thread and one in another, all for the same realm id.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread {
                        actor(FindingRealmComputeSerializedTest::compute)
                        actor(FindingRealmComputeSerializedTest::compute)
                    }
                    thread { actor(FindingRealmComputeSerializedTest::compute) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
