// Compile-only stub, see AppStubs.kt.
package com.v2ray.ang.core

import com.v2ray.ang.contracts.ServiceControl
import java.lang.ref.SoftReference

object CoreServiceManager {
    var serviceControl: SoftReference<ServiceControl>? = null
    fun isRunning(): Boolean = false
    fun startCoreLoop(vpnInterface: Any?): Boolean = false
    fun stopCoreLoop(): Boolean = false
}
