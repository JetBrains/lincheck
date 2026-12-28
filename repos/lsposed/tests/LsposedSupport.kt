// Test fakes for LSPosed @df74d83e (no Android runtime): the daemon side of remote preferences, and a subscriber that
// records what the daemon sends it.
import android.os.Bundle
import android.os.ParcelFileDescriptor
import org.lsposed.lspd.service.ILSPInjectedModuleService
import org.lsposed.lspd.service.IRemotePreferenceCallback

/**
 * A fake daemon for the hooked-process side of remote preferences, in which opening a group and committing a change
 * are each one atomic step (the real daemon does neither atomically: FindingDaemonPrefsLostUpdateTest).
 * Bundles carry copies of the maps, as a binder call would parcel them. A commit delivers its diff by calling each
 * subscriber's onUpdate in the committing thread, which then plays the hooked process's binder thread that runs the
 * oneway transaction (IRemotePreferenceCallback.aidl: `oneway void onUpdate(in Bundle map)`).
 */
class AtomicFakeDaemon : ILSPInjectedModuleService.Stub() {
    private val store = java.util.HashMap<String, Any>()
    private val subscribers = java.util.ArrayList<IRemotePreferenceCallback>()

    @Synchronized
    override fun requestRemotePreferences(group: String?, callback: IRemotePreferenceCallback?): Bundle {
        val reply = Bundle()
        reply.putSerializable("map", java.util.HashMap(store))
        if (callback != null) subscribers.add(callback)
        return reply
    }

    @Synchronized
    fun commit(key: String, value: Int) {
        store.put(key, value)
        for (subscriber in subscribers) {
            val puts = java.util.HashMap<String, Any>()
            puts.put(key, value)
            val diff = Bundle()
            diff.putSerializable("put", puts)
            subscriber.onUpdate(diff)
        }
    }

    override fun getFrameworkPrivilege(): Int = 0

    override fun openRemoteFile(path: String?): ParcelFileDescriptor = throw UnsupportedOperationException()

    override fun getRemoteFileList(): Array<String> = throw UnsupportedOperationException()
}
