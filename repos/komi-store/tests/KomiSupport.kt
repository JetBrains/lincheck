// komi-store @19eb7447 — helpers shared by the tests (not a test).
import co.touchlab.kermit.Logger
import co.touchlab.kermit.Severity
import eu.anifantakis.lib.ksafe.KSafe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.Json
import zed.rainxch.core.data.data_source.TokenStore
import zed.rainxch.core.data.download.AssetSourceRefetcher
import zed.rainxch.core.data.dto.GithubDeviceTokenSuccessDto
import zed.rainxch.core.data.local.db.dao.CacheDao
import zed.rainxch.core.data.local.db.entities.CacheEntryEntity
import zed.rainxch.core.data.repository.HostTokenRepositoryImpl
import zed.rainxch.core.data.services.DefaultDownloadOrchestrator
import zed.rainxch.core.domain.model.account.HostToken
import zed.rainxch.core.domain.model.account.github.GithubAsset
import zed.rainxch.core.domain.model.account.github.GithubRelease
import zed.rainxch.core.domain.model.installation.DownloadProgress
import zed.rainxch.core.domain.model.installation.InstalledApp
import zed.rainxch.core.domain.model.installation.ParkedInstallDisposal
import zed.rainxch.core.domain.model.smart_detect.MatchingPreview
import zed.rainxch.core.domain.model.system.SystemArchitecture
import zed.rainxch.core.domain.network.AssetIdentity
import zed.rainxch.core.domain.network.DigestVerifier
import zed.rainxch.core.domain.network.Downloader
import zed.rainxch.core.domain.repository.InstalledAppsRepository
import zed.rainxch.core.domain.system.DownloadSpec
import zed.rainxch.core.domain.system.InstallOutcome
import zed.rainxch.core.domain.system.InstallPolicy
import zed.rainxch.core.domain.system.Installer
import zed.rainxch.core.domain.system.InstallerInfoExtractor
import zed.rainxch.core.domain.system.MultiSourceDownloader
import zed.rainxch.core.domain.system.PendingInstallNotifier
import zed.rainxch.core.domain.system.SystemInstallSerializer
import zed.rainxch.core.domain.utils.ResolvedRelease
import java.io.IOException

/** The orchestrator logs through kermit's global Logger; nothing it logs matters to the tests. */
fun silenceKermit() = Logger.setMinSeverity(Severity.Assert)

// ---------------------------------------------------------------------------------------------------------------
// HostTokenRepositoryImpl

/** The KSafe key HostTokenRepositoryImpl stores its token list under (HostTokenRepositoryImpl.kt:181). */
const val HOST_TOKENS_KEY = "host_tokens_v1"

/**
 * One token as HostTokenRepositoryImpl persists it (a JSON list of HostToken): host h2.org. One short token keeps
 * the JSON decoding, which every load runs inside the checked code, small.
 */
const val ONE_TOKEN_JSON = """[{"host":"h2.org","token":"t2","createdAtEpochMillis":1}]"""

object HostTokens {
    private val UNSAFE: sun.misc.Unsafe =
        sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
            as sun.misc.Unsafe

    private fun offset(name: String) =
        UNSAFE.objectFieldOffset(HostTokenRepositoryImpl::class.java.getDeclaredField(name))

    private val KSAFE = offset("ksafe")
    private val RMW_LOCK = offset("rmwLock")
    private val CACHE = offset("cache")
    private val LOAD_ONCE = offset("loadOnce")
    private val JSON = offset("json")

    /** A KSafe that holds [ONE_TOKEN_JSON], as on disk after an earlier run of the app. */
    fun storeWithOneToken(): KSafe = KSafe().also { it.values[HOST_TOKENS_KEY] = ONE_TOKEN_JSON }

    /**
     * A HostTokenRepositoryImpl whose constructor did not run, with the field values the constructor gives them
     * (HostTokenRepositoryImpl.kt:38-45).
     *
     * The constructor's init block (lines 47-50) launches `ensureLoaded()` on `Dispatchers.Default`, a thread pool
     * that no checker controls. The tests start that load themselves: every `get` begins with `ensureLoaded()`
     * (line 55), so a test thread calling `get` plays the part of the init block's coroutine.
     * `httpClient` (used only by `validate`, not tested) and `initScope` stay null; `loaded` stays false.
     */
    fun repository(ksafe: KSafe): HostTokenRepositoryImpl {
        val repo = UNSAFE.allocateInstance(HostTokenRepositoryImpl::class.java) as HostTokenRepositoryImpl
        UNSAFE.putObject(repo, KSAFE, ksafe)
        UNSAFE.putObject(repo, RMW_LOCK, Mutex())
        UNSAFE.putObject(repo, CACHE, MutableStateFlow<List<HostToken>>(emptyList()))
        UNSAFE.putObject(repo, LOAD_ONCE, Mutex())
        UNSAFE.putObject(repo, JSON, Json { ignoreUnknownKeys = true })
        return repo
    }

    fun host(k: Int) = "h$k.org"
}

// ---------------------------------------------------------------------------------------------------------------
// CacheManager

/**
 * The Room table `cache_entries` in memory: every DAO method is one synchronized block, as every Room statement is
 * atomic. Queries follow the SQL of CacheDao.kt.
 */
class FakeCacheDao : CacheDao {
    private val rows = HashMap<String, CacheEntryEntity>()

    /** A row written by an earlier run; it expires far in the future, so the wall clock never decides a branch. */
    fun seed(key: String, jsonData: String) {
        synchronized(rows) { rows[key] = CacheEntryEntity(key, jsonData, cachedAt = 1L, expiresAt = Long.MAX_VALUE / 2) }
    }

    override suspend fun getValid(key: String, now: Long): CacheEntryEntity? =
        synchronized(rows) { rows[key]?.takeIf { it.expiresAt > now } }

    override suspend fun getAny(key: String): CacheEntryEntity? = synchronized(rows) { rows[key] }

    override suspend fun getValidByPrefix(prefix: String, now: Long): List<CacheEntryEntity> =
        synchronized(rows) { rows.values.filter { it.key.startsWith(prefix) && it.expiresAt > now } }

    override suspend fun put(entry: CacheEntryEntity) {
        synchronized(rows) { rows[entry.key] = entry }
    }

    override suspend fun delete(key: String) {
        synchronized(rows) { rows.remove(key) }
    }

    override suspend fun deleteIfMatches(key: String, cachedAt: Long) {
        synchronized(rows) { if (rows[key]?.cachedAt == cachedAt) rows.remove(key) }
    }

    override suspend fun deleteByPrefix(prefix: String) {
        synchronized(rows) { rows.keys.removeAll { it.startsWith(prefix) } }
    }

    override suspend fun deleteExpired(now: Long) {
        synchronized(rows) { rows.values.removeAll { it.expiresAt <= now } }
    }

    override suspend fun deleteAll() {
        synchronized(rows) { rows.clear() }
    }
}

// ---------------------------------------------------------------------------------------------------------------
// DefaultDownloadOrchestrator

const val PKG = "p.app"

/** AssetFileName.scoped("o", "r", "a.apk"): the name the orchestrator downloads [spec] under. */
const val SCOPED_NAME = "o_r_a.apk"

/**
 * One download. Asset id 0 keeps `authenticatedGithubAssetUrl` (DefaultDownloadOrchestrator.kt:381-399) from
 * looking for a token, so a failed transfer fails the download (line 233); no digest, so no verification.
 */
fun spec() =
    DownloadSpec(
        packageName = PKG,
        repoOwner = "o",
        repoName = "r",
        asset = GithubAsset(id = 0L, name = "a.apk", contentType = "", size = 1L, downloadUrl = "https://example.org/a.apk"),
        displayAppName = "A",
        installPolicy = InstallPolicy.AlwaysInstall,
        releaseTag = "v1",
    )

/**
 * The network transfers of the fake downloaders. A transfer starts when the orchestrator collects its flow and then
 * runs until the coroutine collecting it is cancelled or until [cut] ends it: it never finishes by itself, so a
 * download that started is "in flight" until something stops it.
 *
 * [cut] is what the real downloader's `cancelDownload` does (DesktopDownloader.kt:550-560): it cancels the transfer
 * registered under the name, if there is one, and the transfer then fails with an IOException (OkHttp's
 * "Canceled"); with no transfer registered yet it does nothing and returns false. The real downloader retries a
 * failed attempt (lines 202-215) and fails for good once the retries are used up; the fake fails at once.
 */
class Transfers {
    private val lock = Any()
    private val inFlight = HashMap<String, CompletableDeferred<Unit>>()
    private var cancelCalls = 0

    fun flow(name: String): Flow<DownloadProgress> =
        flow {
            val transfer = CompletableDeferred<Unit>()
            synchronized(lock) { inFlight[name] = transfer }
            try {
                transfer.await()
            } finally {
                synchronized(lock) { if (inFlight[name] === transfer) inFlight.remove(name) }
            }
        }

    fun cut(name: String): Boolean {
        val transfer = synchronized(lock) { cancelCalls++; inFlight.remove(name) }
        transfer?.completeExceptionally(IOException("Canceled"))
        return transfer != null
    }

    fun inFlight(name: String): Boolean = synchronized(lock) { inFlight.containsKey(name) }

    /** How often the orchestrator has called `cancelDownload`/`discardPartial`. */
    fun cancelCalls(): Int = synchronized(lock) { cancelCalls }
}

class FakeDownloader(private val transfers: Transfers) : Downloader {
    override fun download(url: String, suggestedFileName: String?, bypassMirror: Boolean, identity: AssetIdentity?) =
        transfers.flow(suggestedFileName!!)

    override suspend fun saveToFile(url: String, suggestedFileName: String?): String = error("not used")

    // The transfers never finish, so the orchestrator never gets this far (line 305).
    override suspend fun getDownloadedFilePath(fileName: String): String? = null

    override suspend fun cancelDownload(fileName: String): Boolean = transfers.cut(fileName)

    override suspend fun discardPartial(fileName: String): Boolean = transfers.cut(fileName)

    override suspend fun reclaimOrphanedPartials(claimedNames: Set<String>): Int = 0
}

class FakeMultiSourceDownloader(private val transfers: Transfers) : MultiSourceDownloader {
    override fun download(githubUrl: String, suggestedFileName: String?, identity: AssetIdentity?) =
        transfers.flow(suggestedFileName!!)
}

object NoRefetch : AssetSourceRefetcher {
    override suspend fun refetch(spec: DownloadSpec): DownloadSpec? = null
}

object NoDigest : DigestVerifier {
    override suspend fun verify(filePath: String, expectedDigest: String): String? = null

    override suspend fun computeSha256(filePath: String): String? = null
}

object NoNotifier : PendingInstallNotifier {
    override fun notifyPending(packageName: String, repoOwner: String, repoName: String, appName: String, versionTag: String) = Unit

    override fun clearPending(packageName: String) = Unit
}

object NoSerializer : SystemInstallSerializer {
    override suspend fun awaitFreeAndMarkPending(packageName: String, timeoutMs: Long) = Unit

    override fun markCompleted(packageName: String) = Unit

    override fun onAppResumed() = Unit
}

object NoTokenStore : TokenStore {
    override fun tokenFlow(): Flow<GithubDeviceTokenSuccessDto?> = emptyFlow()

    override suspend fun currentToken(): GithubDeviceTokenSuccessDto? = null

    override fun blockingCurrentToken(): GithubDeviceTokenSuccessDto? = null

    override suspend fun save(token: GithubDeviceTokenSuccessDto) = Unit

    override suspend fun clear() = Unit

    override suspend fun isTokenExpired(): Boolean = false
}

/** The transfers never finish, so the orchestrator never installs. */
object UnusedInstaller : Installer {
    override suspend fun isSupported(extOrMime: String): Boolean = error("not used")

    override suspend fun ensurePermissionsOrThrow(extOrMime: String) = error("not used")

    override suspend fun install(filePath: String, extOrMime: String): InstallOutcome = error("not used")

    override fun uninstall(packageName: String) = error("not used")

    override fun isAssetInstallable(assetName: String): Boolean = error("not used")

    override fun choosePrimaryAsset(assets: List<GithubAsset>): GithubAsset? = error("not used")

    override fun detectSystemArchitecture(): SystemArchitecture = error("not used")

    override fun isObtainiumInstalled(): Boolean = error("not used")

    override fun openInObtainium(repoOwner: String, repoName: String, onOpenInstaller: () -> Unit) = error("not used")

    override fun isAppManagerInstalled(): Boolean = error("not used")

    override fun openInAppManager(filePath: String, onOpenInstaller: () -> Unit) = error("not used")

    override fun getApkInfoExtractor(): InstallerInfoExtractor = error("not used")

    override fun openApp(packageName: String): Boolean = error("not used")

    override fun openWithExternalInstaller(filePath: String) = error("not used")
}

/** Only the install and park paths use the repository; the transfers never finish, so it is never called. */
object UnusedInstalledApps : InstalledAppsRepository {
    override fun getAllInstalledApps(): Flow<List<InstalledApp>> = error("not used")

    override fun getAppsWithUpdates(): Flow<List<InstalledApp>> = error("not used")

    override fun getUpdateCount(): Flow<Int> = error("not used")

    override suspend fun getAppByPackage(packageName: String): InstalledApp? = error("not used")

    override suspend fun getAppByRepoId(repoId: Long): InstalledApp? = error("not used")

    override fun getAppByRepoIdAsFlow(repoId: Long): Flow<InstalledApp?> = error("not used")

    override suspend fun getAppsByRepoId(repoId: Long): List<InstalledApp> = error("not used")

    override fun getAppsByRepoIdAsFlow(repoId: Long): Flow<List<InstalledApp>> = error("not used")

    override suspend fun isAppInstalled(repoId: Long): Boolean = error("not used")

    override suspend fun saveInstalledApp(app: InstalledApp) = error("not used")

    override suspend fun deleteInstalledApp(packageName: String) = error("not used")

    override suspend fun checkForUpdates(packageName: String): Boolean = error("not used")

    override suspend fun checkForUpdatesWithReleases(packageName: String, releases: List<GithubRelease>): Boolean =
        error("not used")

    override suspend fun resolveTrackedRelease(packageName: String): ResolvedRelease? = error("not used")

    override suspend fun checkAllForUpdates() = error("not used")

    override suspend fun updateAppVersion(
        packageName: String,
        newTag: String,
        newReleaseId: Long?,
        newAssetId: Long?,
        newAssetDigest: String?,
        newReleasePublishedAt: String?,
        newAssetName: String?,
        newAssetUrl: String?,
        newVersionName: String,
        newVersionCode: Long,
        signingFingerprint: String?,
        isPendingInstall: Boolean,
    ) = error("not used")

    override suspend fun clearInstallBinding(packageName: String) = error("not used")

    override suspend fun updateApp(app: InstalledApp) = error("not used")

    override suspend fun updateInstalledVersion(
        packageName: String,
        installedVersion: String,
        installedVersionName: String?,
        installedVersionCode: Long,
        isUpdateAvailable: Boolean,
    ) = error("not used")

    override suspend fun updateSigningFingerprint(packageName: String, signingFingerprint: String) = error("not used")

    override suspend fun updatePendingStatus(packageName: String, isPending: Boolean) = error("not used")

    override suspend fun setIncludePreReleases(packageName: String, enabled: Boolean) = error("not used")

    override suspend fun setUpdateCheckEnabled(packageName: String, enabled: Boolean) = error("not used")

    override suspend fun setAssetFilter(packageName: String, regex: String?, fallbackToOlderReleases: Boolean) =
        error("not used")

    override suspend fun setPreferredVariant(
        packageName: String,
        variant: String?,
        tokens: String?,
        glob: String?,
        pickedIndex: Int?,
        siblingCount: Int?,
    ) = error("not used")

    override suspend fun clearPreferredVariant(packageName: String) = error("not used")

    override suspend fun setSkippedReleaseTag(packageName: String, tag: String?) = error("not used")

    override fun getAppsWithSkippedReleaseTag(): Flow<List<InstalledApp>> = error("not used")

    override suspend fun setPendingInstallFilePath(packageName: String, path: String?, version: String?, assetName: String?) =
        error("not used")

    override suspend fun markAwaitingInstall(
        packageName: String,
        path: String,
        version: String?,
        assetName: String?,
        releaseId: Long?,
        assetId: Long?,
        releasePublishedAt: String?,
        assetDigest: String?,
    ) = error("not used")

    override suspend fun discardParkedInstall(packageName: String, expectedPath: String?): ParkedInstallDisposal =
        error("not used")

    override suspend fun previewMatchingAssets(
        owner: String,
        repo: String,
        regex: String?,
        includePreReleases: Boolean,
        fallbackToOlderReleases: Boolean,
    ): MatchingPreview = error("not used")

    override suspend fun <R> executeInTransaction(block: suspend () -> R): R = error("not used")
}

/**
 * A DefaultDownloadOrchestrator over fakes. `appScope` runs its coroutines on `Dispatchers.Unconfined`: a launched
 * coroutine runs on the thread that launches it until it suspends, and later on the thread that resumes it, so no
 * thread outside the checker's control runs any of the orchestrator's code. In the app the scope is
 * `CoroutineScope(Dispatchers.IO + SupervisorJob())` (SharedModule.kt:99), a thread pool.
 */
fun orchestrator(transfers: Transfers) =
    DefaultDownloadOrchestrator(
        downloader = FakeDownloader(transfers),
        multiSourceDownloader = FakeMultiSourceDownloader(transfers),
        assetSourceRefetcher = NoRefetch,
        digestVerifier = NoDigest,
        installer = UnusedInstaller,
        installedAppsRepository = UnusedInstalledApps,
        pendingInstallNotifier = NoNotifier,
        appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
        systemInstallSerializer = NoSerializer,
        tokenStore = NoTokenStore,
    )

/** What the download looks like: its stage in `downloads` (or "absent") and whether its transfer is running. */
fun describe(orchestrator: DefaultDownloadOrchestrator, transfers: Transfers): String {
    val stage = orchestrator.downloads.value[PKG]?.stage?.name ?: "absent"
    return "$stage/" + if (transfers.inFlight(SCOPED_NAME)) "transferring" else "idle"
}
