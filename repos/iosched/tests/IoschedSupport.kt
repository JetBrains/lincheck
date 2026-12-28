// google/iosched @738e1e00 — helpers shared by the tests (not a test).
import com.google.samples.apps.iosched.model.Codelab
import com.google.samples.apps.iosched.model.ConferenceData
import com.google.samples.apps.iosched.model.Room
import com.google.samples.apps.iosched.model.Session
import com.google.samples.apps.iosched.model.Speaker
import com.google.samples.apps.iosched.model.Tag
import com.google.samples.apps.iosched.shared.data.ConferenceDataSource
import com.google.samples.apps.iosched.shared.data.db.AppDatabase
import com.google.samples.apps.iosched.shared.data.db.CodelabFtsDao
import com.google.samples.apps.iosched.shared.data.db.CodelabFtsEntity
import com.google.samples.apps.iosched.shared.data.db.SessionFtsDao
import com.google.samples.apps.iosched.shared.data.db.SessionFtsEntity
import com.google.samples.apps.iosched.shared.data.db.SpeakerFtsDao
import com.google.samples.apps.iosched.shared.data.db.SpeakerFtsEntity
import com.google.samples.apps.iosched.shared.data.prefs.PreferenceStorage
import com.google.samples.apps.iosched.shared.domain.prefs.StopSnackbarActionUseCase
import com.google.samples.apps.iosched.ui.messages.SnackbarMessage
import com.google.samples.apps.iosched.ui.messages.SnackbarMessageManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlin.coroutines.CoroutineContext

// ---------------------------------------------------------------------------------------------------------------
// SnackbarMessageManager

/**
 * Runs every dispatched coroutine at once, in the calling thread: the "direct executor" that stands for the
 * `Dispatchers.Default` worker that runs the body of `addMessage` in the app (AppModule.kt:72-77 binds the
 * `@ApplicationScope` scope to `CoroutineScope(SupervisorJob() + Dispatchers.Default)`).
 */
class DirectDispatcher : CoroutineDispatcher() {
    override fun dispatch(context: CoroutineContext, block: Runnable) = block.run()
}

/**
 * The exception that ended the last coroutine launched by the current thread, recorded by the scope's handler.
 * In the app the scope has no handler, so the exception reaches the thread's uncaught-exception handler,
 * which ends the process on Android.
 */
val coroutineFailure = ThreadLocal<String?>()

/** The application scope of the tests: no parent Job, a direct dispatcher, and a handler that records failures. */
class DirectScope : CoroutineScope {
    override val coroutineContext: CoroutineContext =
        DirectDispatcher() + CoroutineExceptionHandler { _, e -> coroutineFailure.set(e.javaClass.simpleName) }
}

/** Preferences with the "don't show again" switch off; the manager reads nothing else. */
class FakePreferenceStorage : PreferenceStorage {
    override suspend fun isSnackbarStopped(): Boolean = false

    override suspend fun completeOnboarding(complete: Boolean) = unused()
    override val onboardingCompleted: Flow<Boolean> get() = unused()
    override suspend fun showScheduleUiHints(show: Boolean) = unused()
    override suspend fun areScheduleUiHintsShown(): Boolean = unused()
    override suspend fun showNotificationsPreference(show: Boolean) = unused()
    override val notificationsPreferenceShown: Flow<Boolean> get() = unused()
    override suspend fun preferToReceiveNotifications(prefer: Boolean) = unused()
    override val preferToReceiveNotifications: Flow<Boolean> get() = unused()
    override suspend fun optInMyLocation(optIn: Boolean) = unused()
    override val myLocationOptedIn: Flow<Boolean> get() = unused()
    override suspend fun stopSnackbar(stop: Boolean) = unused()
    override suspend fun sendUsageStatistics(send: Boolean) = unused()
    override val sendUsageStatistics: Flow<Boolean> get() = unused()
    override suspend fun preferConferenceTimeZone(preferConferenceTimeZone: Boolean) = unused()
    override val preferConferenceTimeZone: Flow<Boolean> get() = unused()
    override suspend fun selectFilters(filters: String) = unused()
    override val selectedFilters: Flow<String> get() = unused()
    override suspend fun selectTheme(theme: String) = unused()
    override val selectedTheme: Flow<String> get() = unused()
    override suspend fun showCodelabsInfo(show: Boolean) = unused()
    override val codelabsInfoShown: Flow<Boolean> get() = unused()

    private fun unused(): Nothing = throw UnsupportedOperationException("not used by SnackbarMessageManager")
}

/** A manager wired as in the app (SnackbarMessageManager.kt:44-48), with the test scope. */
fun newSnackbarMessageManager(): SnackbarMessageManager {
    val prefs = FakePreferenceStorage()
    return SnackbarMessageManager(prefs, DirectScope(), StopSnackbarActionUseCase(prefs, DirectDispatcher()))
}

/**
 * A view model's `addMessage` call for the change with request id [id] (as SessionDetailViewModel.kt:138-145 and
 * ScheduleViewModel.kt:139-146 do). Returns "ok", or the simple name of the exception that ended the coroutine.
 */
fun SnackbarMessageManager.addFor(id: Int): String {
    coroutineFailure.set(null)
    addMessage(SnackbarMessage(messageId = 7, longDuration = true, requestChangeId = id.toString()))
    val failure = coroutineFailure.get()
    coroutineFailure.set(null)
    return failure ?: "ok"
}

/**
 * The fragment's side (SnackbarMessageFragmentExtensions.kt:33-52): it shows the current message and, when the
 * Snackbar is dismissed, calls `removeMessageAndLoadNext` with that message. Returns the request id of the
 * dismissed message, or null when no Snackbar is shown.
 */
fun SnackbarMessageManager.dismissShown(): String? {
    val shown = currentSnackbar.value ?: return null
    removeMessageAndLoadNext(shown)
    return shown.requestChangeId
}

/** The request id of the message the Snackbar shows now, or null when it shows none. */
fun SnackbarMessageManager.shownId(): String? = currentSnackbar.value?.requestChangeId

// ---------------------------------------------------------------------------------------------------------------
// ConferenceDataRepository

/** Conference data of version [v] with one codelab whose title names the version (no sessions, no speakers). */
fun conferenceData(v: Int) = ConferenceData(
    sessions = ArrayList<Session>(),
    speakers = ArrayList<Speaker>(),
    rooms = ArrayList<Room>(),
    codelabs = arrayListOf(Codelab("codelab", "v$v", "d", 10, null, "url", 0, ArrayList<Tag>())),
    tags = ArrayList<Tag>(),
    version = v
)

/** The network data source: the server returns version 3; there is no cached download (so the bootstrap is used). */
class FakeRemoteDataSource : ConferenceDataSource {
    override fun getRemoteConferenceData(): ConferenceData = conferenceData(3)
    override fun getOfflineConferenceData(): ConferenceData? = null
}

/** The bootstrap file shipped with the app: version 1. */
class FakeBootstrapDataSource : ConferenceDataSource {
    override fun getRemoteConferenceData(): ConferenceData? = null
    override fun getOfflineConferenceData(): ConferenceData = conferenceData(1)
}

/**
 * The full-text-search tables, in memory. Room serialises its own writes, so the fake keeps the indexed codelab
 * title in a volatile field: `insertAll(REPLACE)` of the one codelab overwrites it.
 */
class FakeSearchDatabase : AppDatabase() {
    @Volatile var codelabTitle: String? = null

    override fun sessionFtsDao(): SessionFtsDao = object : SessionFtsDao {
        override fun insertAll(sessions: List<SessionFtsEntity>) {}
        override fun searchAllSessions(query: String): List<String> = throw UnsupportedOperationException()
    }

    override fun speakerFtsDao(): SpeakerFtsDao = object : SpeakerFtsDao {
        override fun insertAll(speakers: List<SpeakerFtsEntity>) {}
        override fun searchAllSpeakers(query: String): List<String> = throw UnsupportedOperationException()
    }

    override fun codelabFtsDao(): CodelabFtsDao = object : CodelabFtsDao {
        override fun insertAll(codelabs: List<CodelabFtsEntity>) {
            codelabTitle = codelabs[0].title
        }
        override fun searchAllCodelabs(query: String): List<String> = throw UnsupportedOperationException()
    }
}
