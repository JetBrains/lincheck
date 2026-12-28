// The daemon side of one module's remote preferences in LSPosed @df74d83e, built from the upstream classes
// LSPModuleService (the module app's IXposedService) and LSPInjectedModuleService (the hooked processes'
// ILSPInjectedModuleService) over the ConfigManager fake (java-src/org/lsposed/lspd/service/ConfigManager.java).
package org.lsposed.lspd.service

import android.os.Bundle
import org.lsposed.lspd.models.Module

/** A hooked process's callback that records the snapshot it was given and every diff it was sent. */
class RecordingSubscriber : IRemotePreferenceCallback.Stub() {
    private var snapshot: java.util.HashMap<String, Any>? = null
    private val diffs = java.util.ArrayList<Bundle>()

    @Synchronized override fun onUpdate(map: Bundle) {
        diffs.add(map)
    }

    @Synchronized fun opened(reply: Bundle) {
        @Suppress("UNCHECKED_CAST")
        snapshot = java.util.HashMap(reply.getSerializable("map") as Map<String, Any>)
    }

    /**
     * The value of [key] in the snapshot with every diff applied in arrival order (what a client that loses nothing
     * would show); -1 if absent, -2 if the group was not opened.
     */
    @Suppress("UNCHECKED_CAST")
    @Synchronized fun view(key: String): Int {
        val opened = snapshot ?: return -2
        val m = java.util.HashMap<String, Any>(opened)
        for (diff in diffs) {
            if (diff.containsKey("delete")) for (k in diff.getSerializable("delete") as Set<String>) m.remove(k)
            if (diff.containsKey("put")) m.putAll(diff.getSerializable("put") as Map<String, Any>)
        }
        return (m.get(key) as Int?) ?: -1
    }
}

/** Module "module" (app id 0, user 0) with its two daemon services and one hooked process subscribed to group "g". */
class DaemonFixture {
    init {
        ConfigManager.resetForTest()
    }

    private val injected = LSPInjectedModuleService("module")
    private val moduleService: LSPModuleService
    private val subscriber = RecordingSubscriber()

    init {
        val module = Module()
        module.packageName = "module"
        module.appId = 0
        module.service = injected
        moduleService = LSPModuleService(module)
    }

    /** The hooked process opens group "g": `requestRemotePreferences("g", callback)` (LSPosedRemotePreferences.java:51). */
    fun open() = subscriber.opened(injected.requestRemotePreferences("g", subscriber))

    /** The module app commits "a" = [v]: libxposed's Editor.commit() sends a diff to LSPModuleService.updateRemotePreferences. */
    fun commit(v: Int) {
        val puts = java.util.HashMap<String, Any>()
        puts.put("a", v)
        val diff = Bundle()
        diff.putSerializable("put", puts)
        moduleService.updateRemotePreferences("g", diff)
    }

    /** What the hooked process can know of "a". */
    fun view(): Int = subscriber.view("a")

    /** What the daemon has stored for "a" (what every process that opens the group from now on gets); -1 if absent. */
    fun stored(): Int = (ConfigManager.getInstance().getModulePrefs("module", 0, "g").get("a") as Int?) ?: -1
}
