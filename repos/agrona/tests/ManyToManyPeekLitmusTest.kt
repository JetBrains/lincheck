// Agrona 2.7.1 — ManyToManyConcurrentArrayQueue.peek() racing with a poll() (and a following offer())
// of another thread: the complete set of values peek() can return, under SC and under the relaxed JMM.
// The queue holds 1 and 2; it is never empty, and 3 is never at the head while 2 is in the queue.
import org.agrona.concurrent.ManyToManyConcurrentArrayQueue
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

class ManyToManyPeekLitmusTest {
    private fun run(model: Model): Exploration<Int?> = explore(model) {
        val q = ManyToManyConcurrentArrayQueue<Int>(2)
        q.offer(1)
        q.offer(2)
        var peeked: Int? = -1
        val t1 = thread { q.poll(); q.offer(3) }
        val t2 = thread { peeked = q.peek() }
        t1.join(); t2.join()
        peeked
    }

    private fun check(model: Model) {
        val e = run(model)
        println(e)
        println(e.stats)
        check(e.exhausted) { "not exhausted" }
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exceptions" }
        check(e.distinctValues == setOf<Int?>(1, 2)) { "peek() returned ${e.distinctValues}, expected only 1 or 2" }
    }

    @Test fun sc() = check(Model.SC)
    @Test fun jmm() = check(Model.JMM)
}
