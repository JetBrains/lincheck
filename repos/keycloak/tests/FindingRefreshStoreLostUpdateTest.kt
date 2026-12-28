// Keycloak 26.8.2 (keycloak-model-infinispan) — AbstractLastSessionRefreshStore: two request threads record a session
// refresh each, and the second one flushes. putLastSessionRefresh reads the volatile map reference; the other thread
// puts into the same map, swaps in a new map and writes the old one; only then does the first thread put its refresh
// into the old map, which nobody reads again: the refresh is never written to the database.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRefreshStoreLostUpdateTest {
    private val store = RecordingRefreshStore()

    @Operation fun refresh(s: Int) = doRefresh(store, s)
    @Operation fun tick() = runTimer(store)

    /** The session ids written to the database so far. */
    @Operation fun written(): String = store.sentIds().toString()

    // Two refreshes at the same time; afterwards the timer runs once more and the written ids are read.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingRefreshStoreLostUpdateTest::refresh, 2) }
                    thread { actor(FindingRefreshStoreLostUpdateTest::refresh, 3) }
                }
                post {
                    actor(FindingRefreshStoreLostUpdateTest::tick)
                    actor(FindingRefreshStoreLostUpdateTest::written)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
