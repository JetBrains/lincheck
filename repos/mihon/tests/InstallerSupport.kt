// Fakes for mihon's eu.kanade.tachiyomi.extension.installer.Installer (upstream source, unmodified, in kotlin-src/).
// Installer is abstract; TestInstaller keeps the base class's own processEntry (reports Installing) and cancelEntry
// (true: "this entry can be removed from queue"), and is always ready, like PackageInstallerInstaller.
import android.app.Service
import android.net.Uri
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.installer.Installer
import eu.kanade.tachiyomi.extension.model.InstallStep
import mihon.app.di.AppGraph
import mihon.app.di.AppGraphOwner
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Records the last step reported for each download id; upstream keeps one MutableStateFlow per id in a map. */
open class RecordingExtensionManager : ExtensionManager() {
    val steps = ConcurrentHashMap<Long, String>()
    override fun setInstalling(downloadId: Long) {
        steps[downloadId] = "Installing"
    }
    override fun updateInstallStep(downloadId: Long, step: InstallStep) {
        steps[downloadId] = step.toString()
    }
}

/** The foreground service the installer runs in; counts stopSelf() calls. */
class FakeService(manager: ExtensionManager) : Service(), AppGraphOwner {
    val stops = AtomicInteger()
    override val graph: AppGraph = FakeGraph(manager)
    override fun stopSelf() {
        stops.incrementAndGet()
    }
}

class FakeGraph(override val extensionManager: ExtensionManager) : AppGraph

class FakeUri : Uri()

class TestInstaller(service: Service) : Installer(service) {
    override var ready = true
    fun activeId(): Long? = getActiveEntry()?.downloadId
}

/**
 * One installer, its service and its ExtensionManager. [cancel] calls the installer's private cancel listener,
 * which is what the static Installer.cancelInstallQueue(downloadId) calls for every live installer.
 */
class InstallerFixture(val manager: RecordingExtensionManager = RecordingExtensionManager()) {
    val service = FakeService(manager)
    val installer = TestInstaller(service)
    private val uri = FakeUri()

    @Suppress("UNCHECKED_CAST")
    private val cancelListener = CANCEL_LISTENER.get(installer) as (Long) -> Unit

    init {
        // With an empty queue onDestroy() only unregisters the listener from the static set, so installers of earlier
        // executions stay unreachable; the test calls this installer's listener directly.
        installer.onDestroy()
        // Initialises the Kotlin `lazy` extensionManager here, not inside an operation (kotlin.* is not instrumented).
        installer.processEntry(Installer.Entry(0, uri))
        manager.steps.clear()
    }

    /** ExtensionInstallService.onStartCommand (main thread). */
    fun add(id: Long) = installer.addToQueue(id, uri)

    /** The install result broadcast: the active entry was installed (main thread). */
    fun installed() = installer.continueQueue(InstallStep.Installed)

    /** ExtensionInstaller.cancelInstall -> Installer.cancelInstallQueue (any thread). */
    fun cancel(id: Long) = cancelListener(id)

    /**
     * The active entry, then the last step of each id 2..4 and the number of stopSelf() calls. Calls onDestroy()
     * first, which reports every entry still queued as Error, so the queue shows up in the steps.
     */
    fun state(): String {
        val active = installer.activeId()
        installer.onDestroy()
        val sb = StringBuilder()
        sb.append("active=").append(active)
        var id = 2L
        while (id <= 4L) {
            sb.append(' ').append(id).append('=').append(manager.steps[id] ?: "-")
            id++
        }
        sb.append(" stops=").append(service.stops.get())
        return sb.toString()
    }

    companion object {
        private val CANCEL_LISTENER = Installer::class.java.getDeclaredField("cancelListener")
            .apply { isAccessible = true }

        /** Loads and initialises the classes once, outside the model checker (call from a test's companion init). */
        fun warmUp() {
            val f = InstallerFixture()
            f.add(2); f.add(3); f.cancel(3); f.installed(); f.cancel(9)
            val s = f.state()
            check(s == "active=null 2=Installed 3=Idle 4=- stops=1") { s }
        }
    }
}
