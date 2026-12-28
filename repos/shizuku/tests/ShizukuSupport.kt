// Shizuku @b844bc49 (an app, not published) and its `api` submodule (RikkaApps/Shizuku-API@a27f6e41, published as
// dev.rikka.shizuku:api/aidl/shared 13.1.5): helpers shared by the tests.
//
// The Android classes the tested code touches are minimal stubs under java-src/android (listed in RESULT.md):
// FileObserver only records startWatching()/stopWatching(), Handler.post() queues the runnable until the test runs
// it (the handler's looper thread), Binder is a local binder.
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.RemoteException
import moe.shizuku.server.IShizukuApplication
import rikka.shizuku.Shizuku
import rikka.shizuku.server.ApkChangedListener
import rikka.shizuku.server.ApkChangedObserver
import rikka.shizuku.server.ConfigManager
import rikka.shizuku.server.ConfigPackageEntry

/** A listener of [rikka.shizuku.server.ApkChangedObservers], like the one of each user service record. */
class TestApkListener(private val id: Int) : ApkChangedListener {
    override fun onApkChanged() {}
    override fun toString() = id.toString()
}

/**
 * Access to the static state of ApkChangedObservers.kt: the private top-level map `observers`
 * (directory -> observer) and the private listener set of an ApkChangedObserver. Read by reflection once,
 * outside the scenarios; the scenarios only call methods on the objects.
 */
object ApkRegistry {
    @Suppress("UNCHECKED_CAST")
    val observers: MutableMap<String, ApkChangedObserver> =
        Class.forName("rikka.shizuku.server.ApkChangedObserversKt").getDeclaredField("observers")
            .apply { isAccessible = true }.get(null) as MutableMap<String, ApkChangedObserver>

    private val listenersField =
        ApkChangedObserver::class.java.getDeclaredField("listeners").apply { isAccessible = true }

    /** The APK of package [dir]; ApkChangedObservers watches its parent directory, `/data/app/p<dir>`. */
    fun apk(dir: Int) = "/data/app/p$dir/base.apk"

    /** The registry is static: every test instance starts from an empty one. */
    fun reset() = observers.clear()

    /**
     * The registry as text: `p<dir>:[listeners]` for every observed directory, in directory order;
     * a `!` after the brackets marks an observer that is no longer watching. Uses only java.util loops.
     */
    fun state(): String = synchronized(observers) {
        val sorted = java.util.TreeMap<String, String>()
        for (e in observers.entries) {
            val listeners = listenersField.get(e.value) as Set<*>
            val sb = StringBuilder()
            sb.append(e.key.substring(e.key.lastIndexOf('/') + 1)).append(":[")
            var first = true
            for (l in listeners) {
                if (!first) sb.append(',')
                sb.append(l)
                first = false
            }
            sb.append(']')
            if (!e.value.isWatchingStub) sb.append('!')
            sorted[e.key] = sb.toString()
        }
        val out = StringBuilder()
        for (s in sorted.values) {
            if (out.isNotEmpty()) out.append(' ')
            out.append(s)
        }
        out.toString()
    }
}

/**
 * Access to the static state of rikka.shizuku.Shizuku (the client library every Shizuku app embeds):
 * its IShizukuApplication (the binder the server calls `bindApplication` on), its death recipient, and its list
 * of binder-received listeners. Read by reflection once, outside the scenarios.
 */
object ShizukuStatics {
    private fun field(name: String): Any? =
        Shizuku::class.java.getDeclaredField(name).apply { isAccessible = true }.get(null)

    val application = field("SHIZUKU_APPLICATION") as IShizukuApplication
    private val deathRecipient = field("DEATH_RECIPIENT") as IBinder.DeathRecipient
    private val receivedListeners = field("RECEIVED_LISTENERS") as MutableList<*>

    /**
     * Back to the state of a freshly started app: the death recipient clears `binderReady` (Shizuku.java:77;
     * `binder` is still null, so onBinderReceived(null, null) returns at once), and the listener list is emptied.
     */
    fun reset() {
        deathRecipient.binderDied()
        synchronized(receivedListeners) { receivedListeners.clear() }
    }

    /** The server's `bindApplication` call on a binder thread of the app, with an empty reply bundle. */
    fun bindApplication() = application.bindApplication(Bundle())
}

/** A binder whose process can die: [die] calls each death recipient once, as the binder driver does. */
class DyingBinder : Binder() {
    private val recipients = ArrayList<IBinder.DeathRecipient>()
    private var dead = false

    override fun linkToDeath(recipient: IBinder.DeathRecipient, flags: Int) {
        synchronized(this) {
            if (dead) throw RemoteException("DeadObjectException")
            recipients.add(recipient)
        }
    }

    fun die() {
        val fired: ArrayList<IBinder.DeathRecipient>
        synchronized(this) {
            dead = true
            fired = ArrayList(recipients)
            recipients.clear()
        }
        for (r in fired) r.binderDied()
    }
}

/** The IShizukuApplication of one client process; its binder is the one ClientManager links to. */
class FakeClientApp : IShizukuApplication {
    val binder = DyingBinder()
    override fun asBinder(): IBinder = binder
    override fun bindApplication(data: Bundle?) {}
    override fun dispatchRequestPermissionResult(requestCode: Int, data: Bundle?) {}
    override fun showPermissionConfirmation(requestUid: Int, requestPid: Int, requestPackageName: String?, requestCode: Int) {}
}

/** A ConfigManager with no stored permissions (ClientManager.addClient only calls find()). */
class EmptyConfigManager : ConfigManager() {
    override fun find(uid: Int): ConfigPackageEntry? = null
    override fun update(uid: Int, packages: List<String>?, mask: Int, values: Int) {}
    override fun remove(uid: Int) {}
}
