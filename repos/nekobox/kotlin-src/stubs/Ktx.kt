// Hunt stubs for the io.nekohasekai.sagernet.ktx helpers that PackageCache and TrafficLooper use.
package io.nekohasekai.sagernet.ktx

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** Upstream: `val app get() = SagerNet.application` (Utils.kt:197). Here: a context whose PackageManager is the fake. */
val app: Context = Context(PackageManager())

/**
 * Hunt fake of the BroadcastReceiver that `listenForPackageChanges` registers (Utils.kt:115-127): it keeps the callback,
 * and a test delivers a package-change broadcast by invoking it, as the main thread would in `onReceive`.
 */
var packageChangeCallback: (() -> Unit)? = null

fun Context.listenForPackageChanges(onetime: Boolean = true, callback: () -> Unit): Any {
    packageChangeCallback = callback
    return callback
}

/** Logger stub: upstream writes to the native core's log (Logs.kt). */
object Logs {
    fun d(message: String) {}
    fun d(message: String, exception: Throwable) {}
    fun i(message: String) {}
    fun w(message: String) {}
    fun w(exception: Throwable) {}
}

/** Compile-only: reached only with profileTrafficStatistics = true, which the tests do not use (Asyncs.kt:13-14). */
fun runOnDefaultDispatcher(block: suspend CoroutineScope.() -> Unit): Job =
    error("runOnDefaultDispatcher is not reached by the hunt tests")
