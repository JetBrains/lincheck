// Stub of com.github.shadowsocks.database.{Profile, ProfileManager} (a Room database upstream).
// Profile keeps only the fields TrafficMonitor.persistStats touches. ProfileManager is a fake store of one profile:
// getProfile returns a fresh copy and updateProfile stores the values, as a database row would.
// huntReset is a test hook.
package com.github.shadowsocks.database

class Profile(var id: Long = 0, var tx: Long = 0, var rx: Long = 0, var dirty: Boolean = false)

object ProfileManager {
    class ExpandedProfile(val main: Profile, val udpFallback: Profile?) {
        fun toList(): List<Profile> = if (udpFallback == null) listOf(main) else listOf(main, udpFallback)
    }

    private var storedId = 0L
    private var storedTx = 0L
    private var storedRx = 0L

    fun huntReset(profile: Profile) {
        storedId = profile.id
        storedTx = profile.tx
        storedRx = profile.rx
    }

    fun getProfile(id: Long): Profile? = if (id == storedId) Profile(id, storedTx, storedRx) else null

    fun updateProfile(profile: Profile) {
        check(profile.id == storedId)
        storedTx = profile.tx
        storedRx = profile.rx
    }
}
