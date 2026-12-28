// Ghidra master @89a3e1f6 — AsyncReference: addChangeListener() throws a NullPointerException when it runs next to a
// removeChangeListener(). Found by AsyncReferenceTest (jmm). removeChangeListener() builds a new ArrayList and
// publishes it in the field `listeners` while it holds the monitor (AsyncReference.java:289-295);
// addChangeListener() reads `listeners` WITHOUT the monitor and copies it (line 277). Without a happens-before edge
// the reader may see the new list with its `elementData` still null; `new ArrayList<>(c)` then calls
// Arrays.copyOf(null, 0) and throws.
import ghidra.async.AsyncReference
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAsyncReferenceNpeTest {
    private val ref = AsyncReference<Int, ArrayList<Int>>(0)
    private val listeners = arrayOf(recordingListener(0), recordingListener(1))

    @Operation fun addListener(id: Int) = ref.addChangeListener(listeners[id])
    @Operation fun removeListener(id: Int) = ref.removeChangeListener(listeners[id])

    // One thread registers listener 0 while another removes listener 1 (which was never added).
    // Every sequential order ends with listener 0 registered and both calls returning normally.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAsyncReferenceNpeTest::addListener, 0) }
                    thread { actor(FindingAsyncReferenceNpeTest::removeListener, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
