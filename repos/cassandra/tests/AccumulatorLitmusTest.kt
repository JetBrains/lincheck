// Apache Cassandra 5.0.9 — Accumulator: litmus programs for the two findings, with the complete outcome set.
// sc(): every SC execution must show the documented outcome; jmm(): the same assertion under the relaxed JMM
// (it fails when the weak behaviour exists and prints the outcome histogram and one offending execution graph).
import org.apache.cassandra.utils.concurrent.Accumulator
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

/** Three concurrent adds; size() after all of them returned. The only documented outcome is 3. */
class AccumulatorLostAddLitmusTest {
    private fun run(model: Model): Exploration<Int> = explore(model, invocations = 300_000) {
        val acc = Accumulator<Int>(4)
        val t1 = thread { acc.add(1) }
        val t2 = thread { acc.add(2) }
        acc.add(3)
        t1.join(); t2.join()
        acc.size()
    }

    private fun verify(e: Exploration<Int>) {
        println(e); println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception" }
        check(e.distinctValues == setOf(3)) { "size() after three completed adds: ${e.values.groupingBy { it }.eachCount()}" }
        check(e.exhausted) { "not exhausted" }
    }

    @Test fun sc() = verify(run(Model.SC))
    @Test fun jmm() = verify(run(Model.JMM))
}

/** Two concurrent adds and a reader of get(0); the outcome is "get(0) returned null". The only documented outcome is false. */
class AccumulatorNullElementLitmusTest {
    private fun run(model: Model): Exploration<Boolean> = explore(model, invocations = 300_000) {
        val acc = Accumulator<Int>(4)
        var sawNull = false
        val t1 = thread { acc.add(1) }
        val t2 = thread { acc.add(2) }
        val reader = thread {
            sawNull = try { acc.get(0) == null } catch (e: IndexOutOfBoundsException) { false }
        }
        t1.join(); t2.join(); reader.join()
        sawNull
    }

    private fun verify(e: Exploration<Boolean>) {
        println(e); println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception" }
        check(e.distinctValues == setOf(false)) { "get(0) == null: ${e.values.groupingBy { it }.eachCount()}" }
        check(e.exhausted) { "not exhausted" }
    }

    @Test fun sc() = verify(run(Model.SC))
    @Test fun jmm() = verify(run(Model.JMM))
}
