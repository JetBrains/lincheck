// Compile stub of com.github.shadowsocks.utils.DirectBoot: TrafficMonitor's direct-boot path (TrafficMonitor.kt:103-108),
// which the tests never reach.
package com.github.shadowsocks.utils

import com.github.shadowsocks.database.Profile
import com.github.shadowsocks.database.ProfileManager

object DirectBoot {
    fun getDeviceProfile(): ProfileManager.ExpandedProfile? = null
    fun update(profile: Profile?) { }
    fun listenForUnlock() { }
}
