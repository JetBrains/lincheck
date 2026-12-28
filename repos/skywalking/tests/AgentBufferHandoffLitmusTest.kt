// apm-datacarrier 8.8.1 — buffer.Buffer, exhaustive outcome set of the smallest hand-off:
// one producer saves one element (a Payload with v = 1), the single consumer drains once and reads the
// `v` field of what it got; then, after both threads are joined, the buffer is drained once more.
//
// Exactly-once delivery of a fully initialised element allows two outcomes only:
//   saved=true consumer=[] rest=[1]      (the consumer came too early)
//   saved=true consumer=[1] rest=[]      (the consumer got it)
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class AgentBufferHandoffLitmusTest {
    private val expected = setOf("saved=true consumer=[] rest=[1]", "saved=true consumer=[1] rest=[]")

    /** @param stopOnDefaultField stop at the first execution in which the consumer reads `v == 0`, keeping its graph. */
    private fun run(model: Model, stopOnDefaultField: Boolean = false): Exploration<String> =
        explore(model, stopOnException = stopOnDefaultField) {
            val buffer = newAgentBuffer<Payload?>(1)
            var saved = false
            var seen: List<Int?> = emptyList()
            val producer = thread {
                val p = Payload()
                p.v = 1
                saved = buffer.save(p)
            }
            val consumer = thread {
                val drained = ArrayList<Payload?>()
                buffer.obtain(drained)
                seen = drained.map { it?.v }
            }
            producer.join(); consumer.join()
            val rest = ArrayList<Payload?>()
            buffer.obtain(rest)
            if (stopOnDefaultField) check(0 !in seen) { "the consumer read v == 0 from the element it obtained" }
            "saved=$saved consumer=$seen rest=${rest.map { it?.v }}"
        }

    private fun checkOutcomes(e: Exploration<String>) {
        println(e); println(e.stats)
        assertNull(e.failure)
        assertTrue("not exhausted", e.exhausted)
        assertTrue("exceptions: ${e.exceptions}", e.exceptions.isEmpty())
        assertEquals(expected, e.distinctValues)
    }

    @Test fun sc() = checkOutcomes(run(Model.SC))
    @Test fun jmm() = checkOutcomes(run(Model.JMM))

    /** The execution graph of one execution in which the consumer reads the default value of the element's field. */
    @Test fun jmmDefaultField() {
        val e = run(Model.JMM, stopOnDefaultField = true)
        println(e); println(e.stats)
        assertNull(e.failure)
        assertTrue("exceptions: ${e.exceptions}", e.exceptions.isEmpty())
    }
}
