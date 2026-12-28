// Test support (not a test) for glide sqljournaldiskcache 5.0.10: EntryCache is package-private, hence this package.
//
// JournaledLruDiskCache itself cannot be built on the JVM (its Journal needs SQLite and an Android Looper), so the
// operations below replay, step for step, how JournaledLruDiskCache drives EntryCache, with the line numbers of
// JournaledLruDiskCache.java (sources/com/bumptech/glide/integration/sqljournaldiskcache/). The SQL journal and the
// log statements are left out: they do not touch EntryCache. The cache directory is a set of file names.
package com.bumptech.glide.integration.sqljournaldiskcache

import java.io.File
import java.util.Collections

abstract class JournaledCacheOps {
    private val entries = EntryCache()

    // The committed files of the cache directory. A synchronized set: FileSystem.exists/rename/delete are system
    // calls, each atomic. "k2" exists from an earlier session, so its fresh Entry starts in state UNKNOWN.
    private val disk: MutableSet<String> = Collections.synchronizedSet(HashSet<String>()).apply { add("k2") }
    private val cacheDirectory = File("glide-cache")

    /** JournaledLruDiskCache.get(key), lines 232-258. Returns the name of the file, or null. */
    protected fun doGet(key: String): String? {
        val result: File?
        val entry = entries.get(key)                              // 232
        entry.acquireReadLock()                                   // 233
        try {
            if (entry.isStateKnown) {                             // 235
                result = if (entry.isPresent) entry.file else null // 236
            } else {
                val cacheFile = File(cacheDirectory, key)         // 238
                if (disk.contains(key)) {                         // 239
                    entry.setPresent(cacheFile)                   // 240
                    result = cacheFile
                } else {
                    entry.setNotPresent()                         // 243
                    result = null
                }
            }
        } finally {
            entry.releaseReadLock()                               // 255
        }
        return result?.name
    }

    /**
     * GlideJournaledLruDiskCacheWrapper.put (lines 75-84) with a writer that succeeds: beginPut (297-309),
     * commitPut (343-368), abortPutIfNotCommitted (388-401). Returns true if this call wrote the file.
     */
    protected fun doPut(key: String): Boolean {
        entries.get(key).acquireWriteLock()                       // beginPut 297-298
        val tempFile: File? = if (disk.contains(key)) null else File(cacheDirectory, "$key.tmp") // 301-305
        try {
            if (tempFile != null) {
                disk.add(key)                                     // commitPut: rename(temp, permanent), 356
                entries.get(key).setPresent(File(cacheDirectory, key)) // 362-363
            }
        } finally {
            // abortPutIfNotCommitted: after a commit the temporary file is gone, so only the finally block runs.
            entries.get(key).releaseWriteLock()                   // 399-400
        }
        return tempFile != null
    }

    /** JournaledLruDiskCache.delete(List), lines 203-217, for one key. Returns true if a file was deleted. */
    protected fun doDelete(key: String): Boolean {
        val entry = entries.get(key)                              // 204
        entry.acquireWriteLock()                                  // 205
        try {
            val deleted = disk.remove(key)                        // 207-208
            entry.setNotPresent()                                 // 213
            return deleted
        } finally {
            entry.releaseWriteLock()                              // 215
        }
    }

    /** JournaledLruDiskCache.clear(), lines 182-185: deletes every file, then entries.clear(). */
    protected fun doClear() {
        disk.clear()                                              // 182
        entries.clear()                                           // 185
    }
}
