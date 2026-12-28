// Hunt stubs of io.nekohasekai.sagernet.database types TrafficLooper uses.
package io.nekohasekai.sagernet.database

/** The three ProxyEntity columns TrafficLooper reads and writes (ProxyEntity.kt:47-52). */
class ProxyEntity(var id: Long = 0L, var tx: Long = 0L, var rx: Long = 0L)

/**
 * The three settings TrafficLooper reads (DataStore.kt:111, 153, 163). profileTrafficStatistics defaults to true
 * upstream; it is false here because it only adds a database write on a Dispatchers.Default coroutine
 * (TrafficLooper.kt:65-72) that is not part of the tested race.
 */
object DataStore {
    var speedInterval: Int = 1000
    var showDirectSpeed: Boolean = true
    var profileTrafficStatistics: Boolean = false
}

/** Compile-only (TrafficLooper.stop()). */
object ProfileManager {
    suspend fun updateProfile(profile: ProxyEntity) {}
}
