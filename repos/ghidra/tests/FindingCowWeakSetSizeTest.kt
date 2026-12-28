// Ghidra master @89a3e1f6 — CopyOnWriteWeakSet: a reader finds the element that a concurrent add() just published,
// and then size() still reports the set empty.
// add() (synchronized) builds a new WeakHashMap, puts the element (WeakHashMap.put stores the new entry into the
// table slot and then increments the map's plain `size` field) and publishes the map with a plain store into
// WeakSet.weakHashStorage (CopyOnWriteWeakSet.java:58-61). contains() and size() read weakHashStorage without the
// monitor (lines 89-97). Nothing orders the writer's stores of the slot, of `size` and of weakHashStorage for an
// unsynchronised reader, so the reader can see the published map and its slot, but the map's `size` still 0.
// Litmus form (explore() collects every outcome); the classic method runs the same program under the classic checker.
import ghidra.util.datastruct.WeakDataStructureFactory
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** add(2) on an empty set against contains(2) followed by size(). Outcome: "contains/size", or the exception. */
fun cowAddVersusContainsSize(): String {
    val set = WeakDataStructureFactory.createCopyOnWriteWeakSet<Int>()
    var found = false
    var size = -1
    var thrown: String? = null
    val w = thread { set.add(2) }
    val r = thread {
        try {
            found = set.contains(2)
            size = set.size
        } catch (e: Throwable) {
            thrown = e.javaClass.simpleName
        }
    }
    w.join()
    r.join()
    return thrown ?: "$found/$size"
}

/** The outcomes of some sequential order: add before, after, or between the reader's two calls. */
val cowAllowed = setOf("false/0", "true/1", "false/1")

/** Throws on the suspected outcome only, so that its first execution graph gets printed. */
fun requireNoSizeMismatch(outcome: String): String {
    if (outcome == "true/0") throw IllegalStateException("contains(2) = true, then size() = 0")
    return outcome
}

/**
 * Throws on any outcome outside [cowAllowed]. Compares with string equality only: a lookup in the top-level set,
 * which is initialised inside the first explored execution, failed for "false/0" in a later exploration under jmm
 * (static state kept across executions, Lincheck defect L20).
 */
fun requireCowAllowed(outcome: String): String {
    if (outcome != "false/0" && outcome != "true/1" && outcome != "false/1") {
        throw IllegalStateException("outcome outside the specification: $outcome")
    }
    return outcome
}

class FindingCowWeakSetSizeTest {
    private fun exploreAll(model: Model) {
        val all = explore(model, invocations = 3000) { cowAddVersusContainsSize() }
        println("== outcomes under $model")
        println(all)
        println(all.stats)
        val bad = all.distinctValues - cowAllowed
        if ("true/0" in bad) {
            val first = explore(model, invocations = 3000, stopOnException = true) {
                requireNoSizeMismatch(cowAddVersusContainsSize())
            }
            println("== first execution with contains=true, size=0 under $model")
            println(first)
        }
        if ((bad - "true/0").isNotEmpty()) {
            val first = explore(model, invocations = 3000, stopOnException = true) {
                val o = cowAddVersusContainsSize()
                if (o != "true/0") requireCowAllowed(o) else o
            }
            println("== first execution with another outcome outside the specification under $model")
            println(first)
        }
        check(all.failure == null && all.exceptions.isEmpty() && bad.isEmpty()) {
            "outcomes outside the specification under $model: $bad"
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(5000) { requireCowAllowed(cowAddVersusContainsSize()) }
    @Test fun sc() = exploreAll(Model.SC)
    @Test fun jmm() = exploreAll(Model.JMM)

    companion object {
        init { WeakDataStructureFactory.createCopyOnWriteWeakSet<Int>().add(2) }
    }
}
