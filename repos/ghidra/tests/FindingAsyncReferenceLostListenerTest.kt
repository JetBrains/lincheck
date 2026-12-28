// Ghidra master @89a3e1f6 — AsyncReference: two concurrent addChangeListener() calls, and the next change notifies
// only one of the two listeners. addChangeListener() copies the listener list before it takes the monitor
// (AsyncReference.java:277-281), so both calls can copy the same empty list and the later assignment wins.
import ghidra.async.AsyncReference
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAsyncReferenceLostListenerTest {
    private val ref = AsyncReference<Int, ArrayList<Int>>(0)
    private val listeners = arrayOf(recordingListener(0), recordingListener(1))

    @Operation fun addListener(id: Int) = ref.addChangeListener(listeners[id])

    /** Sets the value; returns the ids of the listeners notified of this change. */
    @Operation fun set(v: Int): List<Int> {
        val seen = ArrayList<Int>()
        ref.set(v, seen)
        return seen
    }

    // Two threads each register one listener; afterwards one change must notify both.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAsyncReferenceLostListenerTest::addListener, 0) }
                    thread { actor(FindingAsyncReferenceLostListenerTest::addListener, 1) }
                }
                post { actor(FindingAsyncReferenceLostListenerTest::set, 2) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
