// Tool gap (a false negative), not an RxJava test: java.util.Arrays is not instrumented by the checker,
// so the allocation and the element copy inside Arrays.copyOf are invisible to it. An array returned by
// Arrays.copyOf enters the execution graph with its copied contents as *initial* values, and a racy
// reader can never see the default nulls. The same publication written with an explicit allocation and
// System.arraycopy is modelled, and the reader does see null under the JMM.
// java.util.ArrayList.grow() is `elementData = Arrays.copyOf(elementData, newCapacity)`, so the relaxed
// behaviours of a growing ArrayList (ReplaySubject's unbounded buffer, VolatileSizeArrayList) are not explored.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapArraysCopyOfTest {
    private class Holder { var data: Array<Any?> = arrayOf(1) }

    private fun publish(model: Model, viaCopyOf: Boolean): Exploration<Any?> = explore(model) {
        val h = Holder()
        var seen: Any? = -1
        val writer = kotlin.concurrent.thread {
            val old = h.data
            h.data = if (viaCopyOf) java.util.Arrays.copyOf(old, 2)
                     else arrayOfNulls<Any?>(2).also { System.arraycopy(old, 0, it, 0, 1) }
        }
        val reader = kotlin.concurrent.thread { seen = h.data[0] }
        writer.join(); reader.join()
        seen
    }

    private fun arrayListGrow(model: Model): Exploration<Int?> = explore(model) {
        val list = ArrayList<Int>(1)
        list.add(1)
        var seen: Int? = -1
        val writer = kotlin.concurrent.thread { list.add(2) }   // grows: elementData = Arrays.copyOf(...)
        val reader = kotlin.concurrent.thread { seen = list[0] }
        writer.join(); reader.join()
        seen
    }

    private fun <T> Exploration<T>.complete(): Exploration<T> {
        println(this)
        check(exhausted && failure == null && exceptions.isEmpty()) { "exploration did not complete cleanly" }
        return this
    }

    /** Sequential consistency: the reader always sees the element, whichever way the array is copied. */
    @Test fun sc() {
        check(publish(Model.SC, viaCopyOf = false).complete().distinctValues == setOf<Any?>(1))
        check(publish(Model.SC, viaCopyOf = true).complete().distinctValues == setOf<Any?>(1))
        check(arrayListGrow(Model.SC).complete().distinctValues == setOf<Int?>(1))
    }

    /** Explicit allocation + System.arraycopy: modelled, the unsafe publication is found (PASS expected). */
    @Test fun jmmExplicitCopy() {
        val e = publish(Model.JMM, viaCopyOf = false).complete()
        check(e.distinctValues == setOf<Any?>(1, null)) { "expected {1, null}: ${e.distinctValues}" }
    }

    /** Arrays.copyOf: the JMM allows null as well, the checker reports only 1 (FAIL expected: the gap). */
    @Test fun jmmArraysCopyOf() {
        val e = publish(Model.JMM, viaCopyOf = true).complete()
        check(e.distinctValues == setOf<Any?>(1, null)) { "TOOL GAP: null is missing: ${e.distinctValues}" }
    }

    /** The consequence: a growing ArrayList never shows a racy reader the new, not yet filled array (FAIL expected). */
    @Test fun jmmArrayListGrow() {
        val e = arrayListGrow(Model.JMM).complete()
        check(e.distinctValues == setOf<Int?>(1, null)) { "TOOL GAP: null is missing: ${e.distinctValues}" }
    }
}
