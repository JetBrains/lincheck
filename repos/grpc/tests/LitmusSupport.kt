// Shared pieces of the grpc litmus tests: task state that has no synchronization of its own.
// Such state is safe only if whatever runs the tasks runs them one at a time *and* with a happens-before
// edge from each task to the next; under the relaxed memory model a missing edge shows up as a lost entry.

/** An append-only log in plain fields. */
class PlainLog {
    private val entries = IntArray(8)
    private var size = 0

    fun append(x: Int) {
        entries[size] = x
        size = size + 1
    }

    /** The entries in order as a decimal number, e.g. 132 for [1, 3, 2]; 0 when empty. */
    fun encode(): Int {
        var result = 0
        var i = 0
        while (i < size) {
            result = result * 10 + entries[i]
            i = i + 1
        }
        return result
    }
}

/** A task that records its id in the log. */
class Append(private val log: PlainLog, private val id: Int) : Runnable {
    override fun run() {
        log.append(id)
    }
}
