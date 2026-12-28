// Verifier's check of F4's reach in GridLogThrottle, single-threaded, without Lincheck.
// GridLogThrottle.errors is `new ConcurrentLinkedHashMap<>(throttleCap, 0.75f, DFLT_CONCUR_LVL, throttleCap)`
// (GridLogThrottle.java:53-54, default capacity 128); log() reads the stamp and calls putIfAbsent for a new key or
// replace(t, oldStamp, newStamp) once the stamp is older than the timeout (lines 218-253). GridLogThrottle itself is
// static and reads the wall clock, so its logic is copied here with a manual clock.
// Control: the same workload with put(t, newStamp) instead of replace(t, oldStamp, newStamp); single-threaded the two
// give the same results, but put also updates the entry held by the eviction queue (ConcurrentLinkedHashMap.java:717-725).
import org.jsr166.ConcurrentLinkedHashMap
import org.junit.Test
import java.util.Random

class VerifyLogThrottleReplaceTest {
    private class Throttle(cap: Int, val useReplace: Boolean) {
        val errors = ConcurrentLinkedHashMap<Int, Long>(cap, 0.75f, ConcurrentLinkedHashMap.DFLT_CONCUR_LVL, cap)
        var now = 1_000_000_000L
        var logged = 0L

        fun log(key: Int) {
            while (true) {
                val loggedTs = errors[key]
                val curTs = now
                if (loggedTs == null || loggedTs < curTs - TIMEOUT_MS) {
                    val ok = when {
                        loggedTs == null -> errors.putIfAbsent(key, curTs) == null
                        useReplace -> errors.replace(key, loggedTs, curTs)
                        else -> { errors.put(key, curTs); true }
                    }
                    if (ok) { logged++; return }
                } else return
            }
        }
    }

    private class Outcome(val variant: String, val cap: Int, val maxSize: Int, val finalSize: Int,
                          val pinned: Int, val probeLogged: Long) {
        override fun toString() = "$variant cap=$cap: maxSize=$maxSize finalSize=$finalSize " +
            "pinned(mapped but not in the eviction queue)=$pinned " +
            "probe(a new message logged 10 times within the timeout is printed)=$probeLogged"
    }

    private fun simulate(cap: Int, useReplace: Boolean): Outcome {
        val t = Throttle(cap, useReplace)
        val rnd = Random(SEED)
        val pool = 3 * cap
        var maxSize = 0
        repeat(STEPS) {
            t.now += STEP_MS
            t.log(2 + rnd.nextInt(pool))
            maxSize = maxOf(maxSize, t.errors.size)
        }
        val queued = HashSet<Int>()
        for (e in t.errors.queue()) queued.add(e.key)
        var pinned = 0
        for (k in 2 until 2 + pool) if (t.errors.containsKey(k) && k !in queued) pinned++
        val finalSize = t.errors.size
        val before = t.logged
        repeat(10) { t.now += 1_000; t.log(PROBE_KEY) }
        return Outcome(if (useReplace) "replace(t, old, new)" else "control put(t, new)", cap, maxSize, finalSize,
            pinned, t.logged - before)
    }

    @Test fun simulate() {
        val results = listOf(128, 16).flatMap { cap -> listOf(simulate(cap, true), simulate(cap, false)) }
        results.forEach { println("SIM $it") }
        val bad = results.filter { it.maxSize > it.cap || it.probeLogged > 1 || it.pinned > 0 }
        check(bad.isEmpty()) { "bound or throttling broken: " + bad.joinToString("; ") }
    }

    private fun pinnedCount(t: Throttle, pool: Int): Int {
        val queued = HashSet<Int>()
        for (e in t.errors.queue()) queued.add(e.key)
        var pinned = 0
        for (k in 2 until 2 + pool) if (t.errors.containsKey(k) && k !in queued) pinned++
        return pinned
    }

    // The default capacity 128, one message a minute on average, 10^6 messages; checkpoints every 10^5.
    // When every slot is pinned, a new message is evicted by its own insert and the throttle stops working for it.
    @Test fun clog() {
        val cap = 128
        val pool = 3 * cap
        val probes = ArrayList<Long>()
        for (useReplace in listOf(true, false)) {
            val t = Throttle(cap, useReplace)
            val rnd = Random(SEED)
            var maxSize = 0
            for (s in 1..1_000_000) {
                t.now += rnd.nextInt(120_001).toLong()
                t.log(2 + rnd.nextInt(pool))
                maxSize = maxOf(maxSize, t.errors.size)
                if (s % 100_000 == 0)
                    println("CLOG ${if (useReplace) "replace" else "control-put"} step=$s size=${t.errors.size} " +
                        "maxSize=$maxSize pinned=${pinnedCount(t, pool)}")
            }
            val before = t.logged
            repeat(10) { t.now += 1_000; t.log(PROBE_KEY) }
            println("CLOG ${if (useReplace) "replace" else "control-put"} probe: a new message logged 10 times " +
                "within the timeout is printed ${t.logged - before} times; size afterwards=${t.errors.size}")
            probes.add(t.logged - before)
        }
        check(probes[0] <= 1) { "throttle stopped working for a new message: printed ${probes[0]} of 10 times" }
    }

    companion object {
        const val TIMEOUT_MS = 5 * 60 * 1000L   // GridLogThrottle.DFLT_THROTTLE_TIMEOUT
        const val STEP_MS = 5_000L
        const val STEPS = 200_000
        const val SEED = 42L
        const val PROBE_KEY = 1_000_003
    }
}
