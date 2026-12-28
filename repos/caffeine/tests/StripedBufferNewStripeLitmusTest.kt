// Caffeine 3.3.1 — StripedBuffer: a new RingBuffer is attached to an existing table with a plain array store
// (StripedBuffer.expandOrRetry: `rs[j] = create(e)`), and other producers find it with a plain array load
// (`buffers[(n - 1) & h]`). The RingBuffer constructor sets its write counter with a plain store
// (`WRITE.set(this, 1)`). Question: can a producer that finds the buffer through the racy slot still read the
// counter as 0, claim index 0 again and overwrite the creator's element, so that both offers report SUCCESS
// and one element is delivered?
// NOT ANSWERED: the RingBuffer constructor cannot run under the checker (ToolGapVarHandleIntToLongTest),
// so this litmus test fails under sc and jmm alike with a ClassCastException inside the checker.
package com.github.benmanes.caffeine.cache

import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

class StripedBufferNewStripeLitmusTest {
    private fun run(model: Model) = explore(model) {
        val buffer = BoundedBuffer<Int>()
        val r1 = buffer.offer(1)                    // table = [RingBuffer(1)]
        // Under contention the table doubles (expandOrRetry: `table = Arrays.copyOf(buffers, n << 1)`),
        // which leaves the new slot empty. That state is set up directly here.
        val grown = arrayOfNulls<Buffer<Int>>(2)
        grown[0] = buffer.table!![0]
        buffer.table = grown
        var r2 = 9
        var r3 = 9
        // Two producers whose thread hash (h = 1) selects the empty slot; offer() delegates to
        // expandOrRetry(e, h, increment, wasUncontended) when it finds the slot empty.
        val t1 = thread { r2 = buffer.expandOrRetry(2, 1, 2, true) }
        val t2 = thread { r3 = buffer.expandOrRetry(3, 1, 2, true) }
        t1.join(); t2.join()
        val drained = ArrayList<Int>()
        buffer.drainTo { drained.add(it) }
        val offers = listOf(1 to r1, 2 to r2, 3 to r3)
        val added = offers.filter { it.second == Buffer.SUCCESS }.map { it.first }.sorted()
        if (drained.sorted() == added) "ok" else "offers(element to result)=$offers drained=$drained"
    }

    private fun check(model: Model) {
        val e = run(model)
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exceptions" }
        check(e.distinctValues == setOf("ok")) { "${e.distinctValues - "ok"}" }
        check(e.exhausted) { "not exhausted" }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)
}
