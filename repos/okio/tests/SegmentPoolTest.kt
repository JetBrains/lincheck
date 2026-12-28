// okio-jvm 3.18.2 — okio.SegmentPool: "a thread-safe static singleton" (commonMain/okio/SegmentPool.kt:20),
// a lock-free stack per hash bucket with a LOCK sentinel (jvmMain/okio/SegmentPool.kt:23-43).
// take() and recycle() swap the bucket's head with LOCK (getAndSet, lines 81 and 109) and publish the new head
// with a volatile set (lines 89, 94, 113, 121); the Segment fields next/pos/limit are plain.
// By design a take() that meets LOCK allocates a fresh segment and a recycle() that meets LOCK drops its
// segment (lines 35-38), so the litmus checks only what the pool promises:
//  - a pooled segment is handed out at most once, and a segment that was in the pool is never lost;
//  - a handed-out segment is unlinked (next == null) and has limit 0 (lines 95-96);
//  - the head's limit is the byte count of the list (lines 40-42), and the pool is never left locked.
//
// The test drives the real singleton. The bucket is chosen by thread id (line 126) among
// highestOneBit(2 * availableProcessors - 1) buckets (line 58), so this class must run with
// HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1: one bucket, shared by all threads.
// The litmus drains the pool at the end, so every execution starts from an empty pool.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

import okio.Segment
import okio.SegmentPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** The pool under test, created inside the checked block. */
internal interface Pool {
    fun take(): Segment
    fun recycle(segment: Segment)
    fun byteCount(): Int
}

internal class RealPool : Pool {
    override fun take(): Segment = SegmentPool.take()
    override fun recycle(segment: Segment) = SegmentPool.recycle(segment)
    override fun byteCount(): Int = SegmentPool.byteCount
}

/** A pool segment with an identity: the size of its data array (fresh segments have Segment.SIZE). */
private fun tagged(id: Int) = Segment(ByteArray(id), 0, 0, false, true)

/** Checks a segment handed out by take(); returns its id. */
private fun handedOut(s: Segment): Int {
    check(s.next == null && s.limit == 0) { "take() returned a linked or dirty segment: id=${s.data.size} limit=${s.limit}" }
    return s.data.size
}

/**
 * Pool {2 -> 1}; T1 takes, T2 recycles segment 3 and takes; the main thread then drains the pool.
 * Segments 1 and 2 must be handed out exactly once each, segment 3 at most once.
 */
private fun litmus(pool: Pool): String {
    pool.recycle(tagged(1))
    pool.recycle(tagged(2))
    val s3 = tagged(3)
    var a = 0
    var b = 0
    val t1 = thread { a = handedOut(pool.take()) }
    val t2 = thread { pool.recycle(s3); b = handedOut(pool.take()) }
    t1.join()
    t2.join()
    val bytes = pool.byteCount()
    val drained = ArrayList<Int>()
    while (true) {
        val id = handedOut(pool.take())
        if (id == Segment.SIZE) break
        drained.add(id)
        check(drained.size <= 3) { "pool cycle" }
    }
    check(bytes == drained.size * Segment.SIZE) { "byteCount $bytes for ${drained.size} pooled segments" }
    // The pool must not be left locked: a recycled segment must come back.
    pool.recycle(tagged(4))
    check(handedOut(pool.take()) == 4) { "pool left locked" }
    val ids = listOf(a, b) + drained
    for (id in 1..3) {
        val n = ids.count { it == id }
        check(n <= 1) { "segment $id handed out $n times: $ids" }
        check(id == 3 || n == 1) { "segment $id lost: $ids" }
    }
    return "a=$a b=$b drained=$drained"
}

private fun realPool(): String = litmus(RealPool())

private fun exploreAndCheck(model: Model, block: () -> String) {
    val e = explore(model, invocations = 5_000, block = block)
    println(e)
    println(e.stats)
    check(e.failure == null && e.exceptions.isEmpty()) { "invariant violated or checker failure, see above" }
}

class SegmentPoolTest {
    private fun requireOneBucket() {
        val cpus = Runtime.getRuntime().availableProcessors()
        // Initialise the singleton before the checked code, as it is in a running application.
        println("HUNT_NOTE availableProcessors=$cpus pool byteCount=${SegmentPool.byteCount}")
        check(cpus == 1) { "run with HUNT_JVM_ARGS=-XX:ActiveProcessorCount=1 (one bucket)" }
    }

    @Test fun classic() {
        requireOneBucket()
        Lincheck.runConcurrentTest(5_000) { realPool() }
    }
    @Test fun sc() { requireOneBucket(); exploreAndCheck(Model.SC) { realPool() } }
    @Test fun jmm() { requireOneBucket(); exploreAndCheck(Model.JMM) { realPool() } }
}
