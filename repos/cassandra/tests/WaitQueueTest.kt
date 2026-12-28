// Apache Cassandra 5.0.9 — org.apache.cassandra.utils.concurrent.WaitQueue (WaitQueue.Standard):
// register / signal / signalAll / cancel / checkAndClear — "no lost signal".
// Built from a ConcurrentLinkedQueue and volatile state with CAS (GUIDE 3a.4).
import org.apache.cassandra.utils.concurrent.WaitQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.ThreadIdGen
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/**
 * "The Signal is 'owned' by the thread that registered itself ...; only the owning thread should use a Signal":
 * every scenario thread (and the init and the post part) keeps its signal in its own slot.
 * Blocking await() is left out; the owner either gives the signal up (cancel) or consumes it (checkAndClear).
 * getWaiting()/hasWaiters() are left out: they iterate over the queue and are only monitoring aids.
 */
@Param(name = "thread", gen = ThreadIdGen::class)
class WaitQueueTest {
    private val queue = WaitQueue.newWaitQueue()
    private val signals = arrayOfNulls<WaitQueue.Signal>(8)   // slot = thread id, used by that thread only

    @Operation fun register(@Param(name = "thread") thread: Int): Boolean {
        if (signals[thread] != null) return false
        signals[thread] = queue.register()
        return true
    }

    /** "Indicates the signal can be retired, and if signalled propagates the signal to another waiting thread". */
    @Operation fun cancel(@Param(name = "thread") thread: Int): Boolean {
        val signal = signals[thread] ?: return false
        signals[thread] = null
        signal.cancel()
        return true
    }

    /** "atomically: cancels the Signal if !isSet(), or returns true if isSet()". */
    @Operation fun checkAndClear(@Param(name = "thread") thread: Int): Boolean? {
        val signal = signals[thread] ?: return null
        signals[thread] = null
        return signal.checkAndClear()
    }

    @Operation fun isSignalled(@Param(name = "thread") thread: Int): Boolean? = signals[thread]?.isSignalled

    /** "Signal one waiting thread". */
    @Operation fun signal(): Boolean = queue.signal()

    /** "Signal all waiting threads". */
    @Operation fun signalAll() = queue.signalAll()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
            threads = 2
            operationsPerThread = 3
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
