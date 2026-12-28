// FAKE, not upstream. Replaces app/core/src/main/java/com/topjohnwu/magisk/core/data/magiskdb/SettingsDao.kt,
// which runs `magisk --sqlite '<query>'` through a root shell on Dispatchers.IO.
// Here the `settings` table of the Magisk database is an in-memory map; every statement is atomic,
// as one sqlite statement is. Same class name and the same suspend signatures as upstream.
package com.topjohnwu.magisk.core.data.magiskdb

class SettingsDao {
    private val table = HashMap<String, Int>()

    suspend fun delete(key: String) {
        synchronized(table) { table.remove(key) }
    }

    /** `REPLACE INTO settings (key,value) VALUES(...)` */
    suspend fun put(key: String, value: Int) {
        synchronized(table) { table[key] = value }
    }

    /** `SELECT value FROM settings WHERE key="..." LIMIT 1`, or [default] when there is no row. */
    suspend fun fetch(key: String, default: Int = -1): Int = stored(key, default)

    /** Test-only: the stored value, read without a coroutine. */
    fun stored(key: String, default: Int): Int = synchronized(table) { table[key] ?: default }
}
