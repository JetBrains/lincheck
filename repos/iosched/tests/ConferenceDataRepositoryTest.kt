// google/iosched @738e1e00 — ConferenceDataRepository (shared/.../shared/data/ConferenceDataRepository.kt), the
// @Singleton in-memory cache of the conference data. `loadConfDataLock` "Prevents multiple consumers requesting data
// at the same time" (lines 61-62): the network refresh (lines 64-89; RefreshConferenceDataUseCase, on a background
// dispatcher) replaces the cache and the full-text-search tables under the lock (lines 79-82), and the offline read
// (lines 91-97; the session, tag, codelab and speaker repositories) loads the bootstrap data once under the same lock.
// `currentConferenceDataVersion` (lines 48-49) reads the plain `conferenceDataCache` field (line 46) without the lock.
// Not tested: `latestException` / `latestUpdateSource` (plain fields written outside the lock, lines 85-88; no
// production code reads them) and getConferenceDays() (a constant).
// Collaborators: the network source returns version 3 and has no cached download, the bootstrap returns version 1,
// the Room database is an in-memory fake (tests/IoschedSupport.kt).
import com.google.samples.apps.iosched.shared.data.ConferenceDataRepository
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConferenceDataRepositoryTest {
    private val search = FakeSearchDatabase()
    private val repo = ConferenceDataRepository(FakeRemoteDataSource(), FakeBootstrapDataSource(), search)

    /** RefreshConferenceDataUseCase: download and install the network data (version 3). */
    @Operation fun refresh() = repo.refreshCacheWithRemoteConferenceData()

    /** A repository reads the data: the cache, or the bootstrap file (version 1) on first use. */
    @Operation fun offline(): Int = repo.getOfflineConferenceData().version

    /** The version of the cached data, read without the lock (0 when nothing is cached). */
    @Operation fun version(): Int = repo.currentConferenceDataVersion

    /** The search index: the title of the codelab the last populateSearchData call indexed ("v1" or "v3"). */
    @Operation fun searchIndex(): String? = search.codelabTitle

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
