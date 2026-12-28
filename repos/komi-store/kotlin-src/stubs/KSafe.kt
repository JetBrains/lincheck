// STUB, not upstream code: stands in for eu.anifantakis:ksafe 3.3.0's KSafe (the version pinned by
// gradle/libs.versions.toml), an encrypted key-value store. The real class builds a KSafeCore that starts
// coroutines on Dispatchers.Default (write consumer, cache collector) and persists to an encrypted file,
// which no checker can control. HostTokenRepositoryImpl, the only tested class that uses it, calls only the
// inline `get(key, defaultValue)` and `put(key, value)` (KSafe.kt:159-180 of ksafe 3.3.0, which read and
// update KSafe's in-memory cache). This stub keeps the values in memory; each get and each put is one
// synchronized block, so the store is linearizable, like each committed KSafe write and cache read.
package eu.anifantakis.lib.ksafe

class KSafe {
    val lock = Any()
    val values = HashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST", "RedundantSuspendModifier")
    suspend inline fun <reified T> get(key: String, defaultValue: T): T =
        synchronized(lock) { if (values.containsKey(key)) values[key] as T else defaultValue }

    @Suppress("RedundantSuspendModifier")
    suspend inline fun <reified T> put(key: String, value: T) {
        synchronized(lock) { values[key] = value }
    }
}
