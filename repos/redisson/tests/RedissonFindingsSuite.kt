// Runs the finding tests of this repository one after another in one JVM, so that they take one queue slot
// per checker instead of five. Every finding class keeps its own classic / sc / jmm methods and can be run
// alone with `bin/hunt-run-class repos/redisson <class>`; this class only calls them and prints one
// `HUNT_SUB_RESULT class=… method=… status=PASS|FAIL millis=…` line per class.
import org.junit.Test
import org.redisson.pubsub.FindingLockEntryLostWakeupTest
import java.lang.reflect.InvocationTargetException

class RedissonFindingsSuite {
    // Cheapest first: a timeout then still leaves the verdicts of the classes before it in the log.
    private val classes: List<Class<*>> = listOf(
        FindingLockEntryLostWakeupTest::class.java,
        FindingLruPutIfAbsentNoEvictionTest::class.java,
        FindingLruStaleQueueNodeTest::class.java,
        FindingLruOvershootTest::class.java,
        FindingLruOrphanedEntryTest::class.java,
    )

    @Test fun classic() = runAll("classic")
    @Test fun sc() = runAll("sc")
    @Test fun jmm() = runAll("jmm")

    private fun runAll(method: String) {
        var failed = 0
        for (c in classes) {
            println("HUNT_SUB_START class=" + c.name + " method=" + method)
            val start = System.currentTimeMillis()
            var status = "PASS"
            try {
                c.getMethod(method).invoke(c.getDeclaredConstructor().newInstance())
            } catch (e: InvocationTargetException) {
                status = "FAIL"
                failed++
                val cause = e.targetException
                println("---- SUB FAILURE " + c.name + "." + method + ": " + cause.javaClass.name)
                println(cause.message ?: "(no message)")
            }
            val millis = System.currentTimeMillis() - start
            println("HUNT_SUB_RESULT class=" + c.name + " method=" + method + " status=" + status + " millis=" + millis)
        }
        if (failed > 0) {
            throw AssertionError(failed.toString() + " of " + classes.size + " finding tests failed; see the HUNT_SUB_RESULT lines")
        }
    }
}
