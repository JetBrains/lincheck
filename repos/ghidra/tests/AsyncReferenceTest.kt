// Ghidra master @89a3e1f6 (upstream sources) — ghidra.async.AsyncReference, "An observable reference useful for
// asynchronous computations". Every method takes the monitor, except that addChangeListener() copies the listener
// list BEFORE it takes the monitor (AsyncReference.java:276-282):
//     List<...> copy = new ArrayList<>(listeners);  copy.add(listener);  synchronized (this) { listeners = copy; }
// removeChangeListener() (lines 289-295) and set() (lines 204-229) hold the monitor while they read the list.
// Suspicion (category (c) of GUIDE-RUN3 §2.3, check-then-act): two concurrent addChangeListener() calls copy the same
// list and the second assignment drops the first listener; a concurrent remove can be undone the same way.
// The cause argument of set() is forwarded to every notified listener (lines 223, 164-177); the test passes a fresh
// list as the cause, so each listener records its id there and set() returns who was notified.
import ghidra.async.AsyncReference
import ghidra.util.TriConsumer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** A change listener that records [id] in the cause list of every change it is notified of. */
fun recordingListener(id: Int) = TriConsumer<Int, Int, ArrayList<Int>> { _, _, seen -> seen.add(id) }

@Param(name = "id", gen = IntGen::class, conf = "0:1")
@Param(name = "v", gen = IntGen::class, conf = "2:3")
class AsyncReferenceTest {
    private val ref = AsyncReference<Int, ArrayList<Int>>(0)
    private val listeners = arrayOf(recordingListener(0), recordingListener(1))

    @Operation fun addListener(@Param(name = "id") id: Int) = ref.addChangeListener(listeners[id])
    @Operation fun removeListener(@Param(name = "id") id: Int) = ref.removeChangeListener(listeners[id])

    /** Sets the value; returns the ids of the listeners notified of this change (empty if the value is unchanged). */
    @Operation fun set(@Param(name = "v") v: Int): List<Int> {
        val seen = ArrayList<Int>()
        ref.set(v, seen)
        return seen
    }

    @Operation fun get(): Int = ref.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
