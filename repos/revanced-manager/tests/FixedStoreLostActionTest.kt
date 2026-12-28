// ReVanced Manager @2a88257b — control for FindingStoreLostActionTest: the same program on the test-only copy
// FixedStore (FixedStore.kt), whose runner waits with select { onReceive; onTimeout(200) }. Expected: state "ab" in
// every execution. The classic checker gets 200 interleavings: 800 did not fit in 120 s
// (out/logs/FixedStoreLostActionTest.classic.run1.log); on the original Store the classic run failed within 45 s.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.explore
import org.junit.Test

fun fixedLostAction(): String = checkedLostAction(::FixedStoreUnderTest)

class FixedStoreLostActionTest {
    private fun warmUp() {
        printCoroutinesJar()
        println("HUNT_INFO real threads: ${lostAction(::FixedStoreUnderTest)}")
        println("HUNT_INFO fixed order dispatch, timer, worker on one thread: ${lostActionInOrder(::FixedStoreUnderTest)}")
    }

    private fun experimental(model: Model) {
        warmUp()
        val e = explore(model, invocations = 5000, stopOnException = true, block = ::fixedLostAction)
        println(e)
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "a dispatched action was lost, see the report above" }
    }

    @Test fun classic() {
        warmUp()
        Lincheck.runConcurrentTest(200) { fixedLostAction() }
    }

    @Test fun sc() = experimental(Model.SC)
    @Test fun jmm() = experimental(Model.JMM)
}
