// Test-only copies of Shizuku's ApkChangedObservers.kt (server/src/main/java/rikka/shizuku/server/
// ApkChangedObservers.kt @b844bc49) that separate its races. Each copy keeps the upstream code and changes only
// what its name says; the registry is an instance instead of a file-level static, so that every test instance gets
// a fresh one. The upstream class is the one tested by the Finding* tests; these copies only tell the causes apart.
import android.os.FileObserver
import rikka.shizuku.server.ApkChangedListener
import java.io.File
import java.util.Collections

/**
 * Upstream with two races removed: stop() walks a copy of the entries taken under the map's lock (upstream walks
 * the live map, line 34), and the listener set is a synchronized set (upstream: a plain LinkedHashSet, line 50).
 * What is left is upstream's non-atomic compound steps: start() = get, put (getOrPut, line 22), then addListener
 * (line 27); stop() = removeListener, hasListeners (lines 35-38), then remove (line 43).
 */
class SetFixedApkObservers {
    val observers: MutableMap<String, SetFixedApkObserver> = Collections.synchronizedMap(HashMap())

    fun start(apkPath: String, listener: ApkChangedListener) {
        val path = File(apkPath).parent!!
        val observer = observers.getOrPut(path) {
            SetFixedApkObserver(path).apply {
                startWatching()
            }
        }
        observer.addListener(listener)
    }

    fun stop(listener: ApkChangedListener) {
        val pathToRemove = mutableListOf<String>()

        val entries = synchronized(observers) { ArrayList(observers.entries) }
        for ((path, observer) in entries) {
            observer.removeListener(listener)

            if (!observer.hasListeners()) {
                pathToRemove.add(path)
            }
        }

        for (path in pathToRemove) {
            observers.remove(path)?.stopWatching()
        }
    }

    fun state(): String = synchronized(observers) {
        val sorted = java.util.TreeMap<String, String>()
        for (e in observers.entries) sorted[e.key] = describe(e.key, e.value.listenersText(), e.value.isWatchingStub)
        joinStates(sorted)
    }
}

class SetFixedApkObserver(path: String) : FileObserver(path, DELETE) {
    private val listeners: MutableSet<ApkChangedListener> = Collections.synchronizedSet(LinkedHashSet())

    fun addListener(listener: ApkChangedListener): Boolean = listeners.add(listener)
    fun removeListener(listener: ApkChangedListener): Boolean = listeners.remove(listener)
    fun hasListeners(): Boolean = listeners.isNotEmpty()
    fun listenersText(): String = synchronized(listeners) { joinListeners(listeners) }
    override fun onEvent(event: Int, path: String?) {}
}

/**
 * Upstream with start() and stop() made atomic: each body runs under the map's lock, which then also guards the
 * listener sets (upstream code otherwise unchanged). The proposed fix; the Finding scenarios must pass on it.
 */
class FixedApkObservers {
    val observers: MutableMap<String, FixedApkObserver> = Collections.synchronizedMap(HashMap())

    fun start(apkPath: String, listener: ApkChangedListener) = synchronized(observers) {
        val path = File(apkPath).parent!!
        val observer = observers.getOrPut(path) {
            FixedApkObserver(path).apply {
                startWatching()
            }
        }
        observer.addListener(listener)
        Unit
    }

    fun stop(listener: ApkChangedListener) = synchronized(observers) {
        val pathToRemove = mutableListOf<String>()

        for ((path, observer) in observers) {
            observer.removeListener(listener)

            if (!observer.hasListeners()) {
                pathToRemove.add(path)
            }
        }

        for (path in pathToRemove) {
            observers.remove(path)?.stopWatching()
        }
    }

    fun state(): String = synchronized(observers) {
        val sorted = java.util.TreeMap<String, String>()
        for (e in observers.entries) sorted[e.key] = describe(e.key, e.value.listenersText(), e.value.isWatchingStub)
        joinStates(sorted)
    }
}

class FixedApkObserver(path: String) : FileObserver(path, DELETE) {
    private val listeners = mutableSetOf<ApkChangedListener>()

    fun addListener(listener: ApkChangedListener): Boolean = listeners.add(listener)
    fun removeListener(listener: ApkChangedListener): Boolean = listeners.remove(listener)
    fun hasListeners(): Boolean = listeners.isNotEmpty()
    fun listenersText(): String = joinListeners(listeners)
    override fun onEvent(event: Int, path: String?) {}
}

private fun joinListeners(listeners: Set<ApkChangedListener>): String {
    val sb = StringBuilder()
    for (l in listeners) {
        if (sb.isNotEmpty()) sb.append(',')
        sb.append(l)
    }
    return sb.toString()
}

private fun describe(path: String, listeners: String, watching: Boolean): String =
    path.substring(path.lastIndexOf('/') + 1) + ":[" + listeners + "]" + (if (watching) "" else "!")

private fun joinStates(sorted: java.util.TreeMap<String, String>): String {
    val out = StringBuilder()
    for (s in sorted.values) {
        if (out.isNotEmpty()) out.append(' ')
        out.append(s)
    }
    return out.toString()
}
