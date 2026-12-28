// Verifier's reproducer for the testing agent's tool gap "a top-level Kotlin set initialised inside an explored
// execution gives a wrong contains() result in a later explore() pass under jmm" (out/logs/first-run/
// FindingCowWeakSetSizeTest.jmm.log, third pass: cowAllowed.contains("false/0") returned false).
// No library code: the top-level set below holds every outcome the block can return, so a failed lookup is the
// checker's error. The file class (ToolGapStaticSetTestKt), and with it the set, is initialised by the first call of
// toolGapRace(), i.e. inside the first explored execution, as cowAllowed was.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

val toolGapOutcomes = setOf("0/0", "0/1", "1/0", "1/1")

/** Store buffering on a fresh array; the outcome string is built at run time, as in FindingCowWeakSetSizeTest. */
fun toolGapRace(): String {
    val box = IntArray(2)
    var r0 = -1
    var r1 = -1
    val t1 = thread { box[0] = 1; r0 = box[1] }
    val t2 = thread { box[1] = 1; r1 = box[0] }
    t1.join()
    t2.join()
    return "$r0/$r1"
}

fun toolGapRequireKnown(o: String): String {
    if (o !in toolGapOutcomes) throw IllegalStateException("lookup failed: $o is not found in a set that contains it")
    return o
}

class ToolGapStaticSetTest {
    private fun passes(model: Model) {
        val first = explore(model, invocations = 200) { toolGapRace() }
        println("== pass 1 under $model (initialises the top-level set)")
        println(first)
        var failed = false
        for (pass in 2..3) {
            val e = explore(model, invocations = 200, stopOnException = true) { toolGapRequireKnown(toolGapRace()) }
            println("== pass $pass under $model (looks every outcome up in the top-level set)")
            println(e)
            if (e.failure != null || e.exceptions.isNotEmpty()) failed = true
        }
        check(!failed) { "a lookup in the top-level set failed inside a later exploration under $model" }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(200) { toolGapRequireKnown(toolGapRace()) }
    @Test fun sc() = passes(Model.SC)
    @Test fun jmm() = passes(Model.JMM)
}
