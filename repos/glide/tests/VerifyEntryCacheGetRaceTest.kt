// Verifier's check of F2 (glide sqljournaldiskcache 5.0.10): does `sc` pass the two concurrent get()s that `jmm` fails?
// The agent's FindingEntryCacheGetRaceTest never got an `sc` result (TIMEOUT at 10,000 and 1,000 invocations).
//
// reduced():  ReducedEntryCache is EntryCache.java with its ArrayMap/LruCache replaced by one slot each (the test uses
//             one key); Entry's fields and methods are copied line for line (EntryCache.java:44-126), and
//             reducedGet is JournaledLruDiskCache.get, lines 232-256, for a key whose file exists. explore() under SC
//             and JMM; the block throws on an outcome other than "k2,k2", and the exploration stops at the first throw.
// original(): the agent's classic() (1,000 invocations), then the same two calls on the real EntryCache
//             (JournaledCacheOps.doGet, EntryCacheSupport.kt) under explore(SC) with growing invocation budgets.
// PASS = no bad outcome under SC (and classic); the JMM part is printed.
package com.bumptech.glide.integration.sqljournaldiskcache

import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.io.File
import java.util.concurrent.locks.ReentrantReadWriteLock

/** EntryCache.java (5.0.10) for one key: the two maps become one slot each; everything else as in the original. */
class ReducedEntryCache {
    private var active: Entry? = null      // activeEntries (ArrayMap), EntryCache.java:14
    private var inactive: Entry? = null    // inactiveEntries (LruCache), EntryCache.java:15

    @Synchronized fun get(): Entry {       // EntryCache.java:22-32
        var entry = active
        if (entry == null) {
            entry = inactive
            if (entry == null) {
                entry = Entry(this)
                active = entry
            }
        }
        return entry
    }

    @Synchronized internal fun removeFromActive(entry: Entry) { active = null; inactive = entry }   // 34-37
    @Synchronized internal fun addToActive(entry: Entry) { inactive = null; active = entry }        // 39-42

    enum class State { UNKNOWN, PRESENT, NOT_PRESENT }

    class Entry(private val cache: ReducedEntryCache) {                          // 44-56
        private var readWriteLock: ReentrantReadWriteLock? = ReentrantReadWriteLock()
        private var lockCount = 0
        private var state = State.UNKNOWN
        private var file: File? = null

        fun getFile(): File? = file                                               // 58-60
        fun isStateKnown(): Boolean = state != State.UNKNOWN                      // 62-64
        fun isPresent(): Boolean = state == State.PRESENT                         // 66-68
        fun setPresent(file: File) { this.file = file; state = State.PRESENT }    // 70-73
        fun setNotPresent() { state = State.NOT_PRESENT }                         // 79-81

        fun acquireReadLock() { maybeSetActive(); readWriteLock!!.readLock().lock() }                  // 83-86
        fun releaseReadLock() { val lock = readWriteLock; maybeSetInactive(); lock!!.readLock().unlock() } // 88-92

        @Synchronized private fun maybeSetActive() {                              // 105-111
            lockCount++
            if (lockCount == 1) {
                cache.addToActive(this)
                readWriteLock = ReentrantReadWriteLock()
            }
        }

        @Synchronized private fun maybeSetInactive() {                            // 113-119
            lockCount--
            if (lockCount == 0) {
                cache.removeFromActive(this)
                readWriteLock = null
            }
        }
    }
}

/** JournaledLruDiskCache.get, lines 232-256, on the reduced cache; fileSystem.exists(cacheFile) is true (line 239). */
fun reducedGet(cache: ReducedEntryCache): String? {
    val result: File?
    val entry = cache.get()                         // 232
    entry.acquireReadLock()                         // 233
    try {
        if (entry.isStateKnown()) {                 // 235
            result = if (entry.isPresent()) entry.getFile() else null   // 236
        } else {
            val cacheFile = File("k2")              // 238
            entry.setPresent(cacheFile)             // 240
            result = cacheFile
        }
    } finally {
        entry.releaseReadLock()                     // 255
    }
    return result?.name
}

fun reducedRace(): String {
    val cache = ReducedEntryCache()
    val res = arrayOfNulls<String>(2)
    val t1 = Thread { res[0] = reducedGet(cache) }
    val t2 = Thread { res[1] = reducedGet(cache) }
    t1.start(); t2.start(); t1.join(); t2.join()
    val outcome = "${res[0]},${res[1]}"
    check(outcome == "k2,k2") { "bad outcome $outcome" }
    return outcome
}

/** The agent's replay of JournaledLruDiskCache.get on the real EntryCache ("k2" exists on disk). */
class GetRaceOps : JournaledCacheOps() {
    fun get2(): String? = doGet("k2")
}

fun originalRace(): String {
    val ops = GetRaceOps()
    val res = arrayOfNulls<String>(2)
    val t1 = Thread { res[0] = ops.get2() }
    val t2 = Thread { res[1] = ops.get2() }
    t1.start(); t2.start(); t1.join(); t2.join()
    val outcome = "${res[0]},${res[1]}"
    check(outcome == "k2,k2") { "bad outcome $outcome" }
    return outcome
}

class VerifyEntryCacheGetRaceTest {
    private fun report(label: String, e: Exploration<String>, millis: Long) {
        println("== $label (${millis} ms): exhausted=${e.exhausted} completed=${e.values.size + e.exceptions.size}")
        println("   values=${e.values.groupingBy { it }.eachCount()} exceptions=${e.exceptions.groupingBy { it.toString() }.eachCount()}")
        println("   stats: ${e.stats}")
        if (e.failure != null) println("   failure:\n${e.failure}")
    }

    private fun timed(block: () -> Exploration<String>): Pair<Exploration<String>, Long> {
        val start = System.currentTimeMillis()
        val e = block()
        return e to (System.currentTimeMillis() - start)
    }

    @Test fun reduced() {
        // One plain run first: classes are loaded and initialised, and the lambda call sites linked, outside Lincheck.
        println("plain run: ${reducedRace()}")
        val (sc, scMs) = timed { explore(Model.SC, invocations = 5_000, stopOnException = true) { reducedRace() } }
        report("reduced copy, SC", sc, scMs)
        val (jmm, jmmMs) = timed { explore(Model.JMM, invocations = 5_000, stopOnException = true) { reducedRace() } }
        report("reduced copy, JMM", jmm, jmmMs)
        check(sc.failure == null && sc.exceptions.isEmpty()) { "SC shows a bad outcome" }
    }

    @Test fun original() {
        println("plain run: ${originalRace()}")
        val start = System.currentTimeMillis()
        var classic = "PASS"
        try {
            FindingEntryCacheGetRaceTest().classic()
        } catch (t: Throwable) {
            classic = "FAIL"
            println(t)
        }
        println("== agent's FindingEntryCacheGetRaceTest.classic (1,000 invocations): $classic (${System.currentTimeMillis() - start} ms)")
        var scBad = false
        for (n in intArrayOf(100, 400, 1_200)) {
            val (sc, ms) = timed { explore(Model.SC, invocations = n, stopOnException = true) { originalRace() } }
            report("real EntryCache, SC, budget $n", sc, ms)
            if (sc.failure != null || sc.exceptions.isNotEmpty()) { scBad = true; break }
        }
        check(classic == "PASS" && !scBad) { "classic or SC shows a bad outcome" }
    }
}
