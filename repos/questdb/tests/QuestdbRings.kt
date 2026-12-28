// QuestDB io.questdb.mp: a RingQueue driven by a publisher and a subscriber sequence,
// used the way QuestDB's own jobs (and its ConcurrentTest) use them:
//   cursor = seq.next(); if (cursor > -1) { read or write queue.get(cursor); seq.done(cursor) }
// next() returns -1 for "full / empty" and -2 for "lost a CAS race" (Sequence.next() Javadoc).
import io.questdb.mp.MCSequence
import io.questdb.mp.MPSequence
import io.questdb.mp.RingQueue
import io.questdb.mp.SCSequence
import io.questdb.mp.SPSequence
import io.questdb.mp.Sequence
import io.questdb.std.ObjectFactory

/** A queue slot: RingQueue elements are preallocated mutable holders. -1 = nothing published to it yet. */
class IntSlot {
    @JvmField var v: Int = -1
}

// A named class, not a lambda: the event-structure checker cannot track lambdas created before the scenario.
class IntSlotFactory : ObjectFactory<IntSlot> {
    override fun newInstance(): IntSlot = IntSlot()
}

/** Multi-producer / multi-consumer wiring: MPSequence -> MCSequence -> MPSequence. */
class MpMcRing(cycle: Int) {
    private val queue = RingQueue<IntSlot>(IntSlotFactory(), cycle)
    private val pubSeq: Sequence = MPSequence(cycle)
    private val subSeq: Sequence = MCSequence(cycle)

    init {
        pubSeq.then(subSeq).then(pubSeq)
    }

    /** `false` = the publisher sequence reported "full" (-1). */
    fun offer(x: Int): Boolean {
        while (true) {
            val cursor = pubSeq.next()
            if (cursor > -1) {
                queue.get(cursor).v = x
                pubSeq.done(cursor)
                return true
            }
            if (cursor == -1L) return false
            // -2: lost the CAS race to another publisher, retry
        }
    }

    /** `null` = the subscriber sequence reported "empty" (-1). */
    fun poll(): Int? {
        while (true) {
            val cursor = subSeq.next()
            if (cursor > -1) {
                val x = queue.get(cursor).v
                subSeq.done(cursor)
                return x
            }
            if (cursor == -1L) return null
            // -2: lost the CAS race to another subscriber, retry
        }
    }
}

/** Single-producer / single-consumer wiring: both `done` calls are volatile writes. */
class SpScRing(cycle: Int) {
    private val queue = RingQueue<IntSlot>(IntSlotFactory(), cycle)
    private val pubSeq: Sequence = SPSequence(cycle)
    private val subSeq: Sequence = SCSequence()

    init {
        pubSeq.then(subSeq).then(pubSeq)
    }

    fun offer(x: Int): Boolean {
        val cursor = pubSeq.next()
        if (cursor < 0) return false
        queue.get(cursor).v = x
        pubSeq.done(cursor)
        return true
    }

    fun poll(): Int? {
        val cursor = subSeq.next()
        if (cursor < 0) return null
        val x = queue.get(cursor).v
        subSeq.done(cursor)
        return x
    }
}
