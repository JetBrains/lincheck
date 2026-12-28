// Tool gap G1, reduced (verifier): java.util.Arrays is not instrumented, and of its methods only fill (its writes),
// copyOf/copyOfRange, sort/parallelSort/parallelPrefix and setAll are modelled (the L21 fix). The read-only
// Arrays.binarySearch reads physical memory, which the event structure does not see.
// missed(): a reader searches a one-slot array while a writer stores the key into it. Outcomes: 0 (found) or -2
//   (not found yet). The control reads the slot directly (a modelled read).
// branch(): the same race, with a volatile flag read before the search, a branch on its result, and one more read
//   in the writer that gives the exploration a later choice point. Outcomes: 1 (found) or -1 (not found yet).
// Every outcome is legal; the checkers must only find both outcomes and finish cleanly.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Arrays
import kotlin.concurrent.thread

private class Flags {
    @Volatile var f = 0
    @Volatile var x = 0
    @Volatile var y = 0
}

private fun missed(viaBinarySearch: Boolean): Int {
    val a = LongArray(1)
    val h = Flags()
    val reader = thread { h.x = if (viaBinarySearch) Arrays.binarySearch(a, 7L) else if (a[0] == 7L) 0 else -2 }
    val writer = thread { a[0] = 7L }
    reader.join(); writer.join()
    return h.x
}

private fun branch(viaBinarySearch: Boolean): Int {
    val a = LongArray(1)
    val h = Flags()
    val reader = thread {
        if (h.f == 2) return@thread
        val found = if (viaBinarySearch) Arrays.binarySearch(a, 7L) >= 0 else a[0] == 7L
        if (found) h.x = 1 else h.y = 1
    }
    val writer = thread {
        h.f = 1
        a[0] = 7L
        if (h.x == 2) h.f = 3
    }
    reader.join(); writer.join()
    return h.x - h.y
}

class ToolGapBinarySearchMinTest {
    private fun problems(model: Model): List<String> {
        val problems = mutableListOf<String>()
        for (via in listOf(false, true)) {
            val m = explore(model) { missed(via) }
            println("$model missed viaBinarySearch=$via: $m")
            if (!m.exhausted || m.failure != null || m.distinctValues != setOf(0, -2))
                problems += "missed(viaBinarySearch=$via): outcomes ${m.distinctValues}, failure=${m.failure != null}"
            val b = explore(model) { branch(via) }
            println("$model branch viaBinarySearch=$via: $b")
            if (!b.exhausted || b.failure != null || b.distinctValues != setOf(1, -1))
                problems += "branch(viaBinarySearch=$via): outcomes ${b.distinctValues}, failure=${b.failure?.lineSequence()?.firstOrNull { it.isNotBlank() }}"
        }
        return problems
    }

    @Test fun sc() { val p = problems(Model.SC); check(p.isEmpty()) { p.joinToString("; ") } }
    @Test fun jmm() { val p = problems(Model.JMM); check(p.isEmpty()) { p.joinToString("; ") } }

    /** Real memory: every outcome is legal, so the classic checker only has to run without an error. */
    @Test fun classic() = Lincheck.runConcurrentTest(2000) { missed(true) + branch(true) }
}
