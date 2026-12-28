// Keycloak 26.8.2 (keycloak-model-infinispan) — AbstractLastSessionRefreshStore, the base of
// PersisterLastSessionRefreshStore: request threads record the refreshed sessions in a ConcurrentHashMap published
// through a volatile field, and the "db-last-session-refresh" timer task swaps in a new map (synchronized) and writes
// the old one to the database outside the lock. Tested through a subclass whose sendMessage records the session ids
// of every batch instead of writing them to the database.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.keycloak.models.KeycloakSession
import org.keycloak.models.sessions.infinispan.changes.sessions.AbstractLastSessionRefreshStore
import org.keycloak.models.sessions.infinispan.changes.sessions.AbstractLastSessionRefreshStoreFactory
import org.keycloak.models.sessions.infinispan.changes.sessions.SessionData

/**
 * The store with a recording sendMessage. maxCount = 1: a refresh or a timer run that finds a pending refresh flushes
 * (the same swap as the production trigger "100 pending refreshes"). The time trigger is switched off
 * (maxIntervalBetweenMessagesSeconds = 1,000,000): Lincheck replaces System.currentTimeMillis() inside the scenario,
 * so Time.currentTime() there does not agree with the lastRun taken in the constructor (first version, out/logs/v1/).
 */
class RecordingRefreshStore : AbstractLastSessionRefreshStore(1_000_000, 1) {
    private val sent = ArrayList<String>()

    override fun sendMessage(kcSession: KeycloakSession?, refreshesToSend: Map<String, SessionData>) {
        // PersisterLastSessionRefreshStore reads the batch once, when it groups it by realm before the database update.
        val batch = ArrayList<String>()
        for (id in refreshesToSend.keys) batch.add(id)
        synchronized(sent) { sent.addAll(batch) }
    }

    /** The session ids written so far, sorted. */
    fun sentIds(): ArrayList<String> {
        val copy = synchronized(sent) { ArrayList(sent) }
        java.util.Collections.sort(copy)
        return copy
    }
}

/** A request thread refreshes session sN of realm "r1" (UserSessionAdapter.setLastSessionRefresh, offline session). */
fun doRefresh(store: RecordingRefreshStore, s: Int) = store.putLastSessionRefresh(null, "s$s", "r1", 100)

/** One run of the periodic "db-last-session-refresh" timer task. */
fun runTimer(store: RecordingRefreshStore) =
    AbstractLastSessionRefreshStoreFactory.PropagateLastSessionRefreshTask(store).run(null)

@Param(name = "s", gen = IntGen::class, conf = "2:3")
class LastSessionRefreshStoreTest {
    private val store = RecordingRefreshStore()
    private val refreshed = ArrayList<String>()

    @Operation fun refresh(@Param(name = "s") s: Int) {
        doRefresh(store, s)
        synchronized(refreshed) { refreshed.add("s$s") }
    }

    @Operation fun tick() = runTimer(store)

    /** After a final timer run every refreshed session must have been written (two refreshes may share a write). */
    @Validate fun everyRefreshWritten() {
        runTimer(store)
        val expected = synchronized(refreshed) { java.util.TreeSet(refreshed) }
        val written = java.util.TreeSet(store.sentIds())
        check(expected == written) { "refreshed $expected but written $written" }
    }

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
