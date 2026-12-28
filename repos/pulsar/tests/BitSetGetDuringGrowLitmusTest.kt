// Apache Pulsar 5.0.1 — ConcurrentBitSet: litmus form of FindingBitSetGetDuringGrowTest with the complete
// outcome set. One thread sets bit 64 of a fresh bit set (which grows it), another reads bit 64.
// The documented outcomes of get(64) are "true" and "false"; "AIOOBE" means get threw
// ArrayIndexOutOfBoundsException. sc(): every SC execution; jmm(): every execution of the relaxed JMM.
import org.apache.pulsar.common.util.collections.ConcurrentBitSet
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

class BitSetGetDuringGrowLitmusTest {
    private fun run(model: Model): Exploration<String> = explore(model, invocations = 20_000) {
        val bits = ConcurrentBitSet()
        var seen = "not run"
        val writer = thread { bits.set(64) }
        val reader = thread {
            seen = try { bits.get(64).toString() } catch (e: IndexOutOfBoundsException) { "AIOOBE" }
        }
        writer.join(); reader.join()
        seen
    }

    private fun verify(e: Exploration<String>) {
        println(e); println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "failure or exception" }
        check("AIOOBE" !in e.distinctValues) { "get(64) threw: ${e.values.groupingBy { it }.eachCount()}" }
        check(e.exhausted) { "not exhausted" }
    }

    @Test fun sc() = verify(run(Model.SC))
    @Test fun jmm() = verify(run(Model.JMM))
}
