// JDK 17 — the scenario of FindingSkipListLowerKeyTest as a litmus program: explores the executions of
// lowerKey(3) | remove(2) | remove(1) | get(1); get(2) on a map holding keys 1 and 2 and stops at the first
// execution in which lowerKey(3) returned 1 although the reader saw key 1 absent and then key 2 present.
// The outcome histogram and the "exhausted" flag tell how much of the execution space was covered.
// Run under SC: the cap of 30 000 executions was reached (exhausted=false) without such an execution.
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentSkipListMap
import kotlin.concurrent.thread

class SkipListLowerKeyLitmusTest {
    private fun run(model: Model): Exploration<String> {
        val e = explore(model, invocations = 30_000, stopOnException = true) {
            val map = ConcurrentSkipListMap<Int, Int>()
            map.put(1, 1)
            map.put(2, 2)
            var lower: Int? = -1
            var removed1: Int? = -1
            var removed2: Int? = -1
            var seen1: Int? = -1
            var seen2: Int? = -1
            val finder = thread { lower = map.lowerKey(3) }
            val remover2 = thread { removed2 = map.remove(2) }
            val remover1 = thread { removed1 = map.remove(1) }
            val reader = thread { seen1 = map.get(1); seen2 = map.get(2) }
            finder.join(); remover2.join(); remover1.join(); reader.join()
            if (lower == 1 && seen1 == null && seen2 == 2)
                throw IllegalStateException("lowerKey(3)=1 although get(1)=null was followed by get(2)=2")
            "lowerKey(3)=$lower get(1)=$seen1 get(2)=$seen2 remove(1)=$removed1 remove(2)=$removed2"
        }
        println(e)
        return e
    }

    @Test fun sc() {
        val e = run(Model.SC)
        check(e.failure == null && e.exceptions.isEmpty()) { "lowerKey(3)=1 with key 1 removed before key 2 is reachable under SC" }
    }

    @Test fun jmm() {
        val e = run(Model.JMM)
        check(e.failure == null && e.exceptions.isEmpty()) { "lowerKey(3)=1 with key 1 removed before key 2 is reachable under JMM" }
    }
}
