// Ghidra master @89a3e1f6 (upstream sources) — ghidra.util.datastruct.ThreadSafeListenerStorage, the storage behind
// the public ListenerSet ("This class is thread safe, allowing adding and removing listeners while events are being
// fired", ListenerSet.java:27-28). It is package-private, hence the package of this test; the strong (HashSet)
// flavour is used, as ListenerSet(iface, false) does.
// Protocol (ThreadSafeListenerStorage.java:54-93): forEach() takes the monitor only to increment the AtomicInteger
// iteratorCount and fetch the current set, iterates the HashSet OUTSIDE the monitor, then decrements the counter.
// add()/remove() (synchronized) copy the set when the counter is non-zero and mutate it in place otherwise.
// So the plain HashSet internals are read by an iterating thread without the lock, ordered against a later in-place
// mutation only through the counter (category 3 of GUIDE §3a: flag-then-check).
package ghidra.util.datastruct

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "e", gen = IntGen::class, conf = "2:3")
class ThreadSafeListenerStorageTest {
    private val storage = ThreadSafeListenerStorage<Int>(false)

    @Operation fun add(@Param(name = "e") e: Int): Boolean = storage.add(e)
    @Operation fun remove(@Param(name = "e") e: Int): Boolean = storage.remove(e)
    @Operation fun size(): Int = storage.size()

    /** Notifies every listener once; returns 100 × (notifications) + bit mask of the notified listeners. */
    @Operation fun fire(): Int {
        var n = 0
        var mask = 0
        storage.forEach { x ->
            n++
            mask = mask or (1 shl x)
        }
        return n * 100 + mask
    }

    /** Like [fire], but the first notified listener registers [e] (a listener added while an event is fired). */
    @Operation fun fireAndAdd(@Param(name = "e") e: Int): Int {
        var n = 0
        var mask = 0
        storage.forEach { x ->
            if (n == 0) storage.add(e)
            n++
            mask = mask or (1 shl x)
        }
        return n * 100 + mask
    }

    // Random scenarios, plus one aimed at the protocol: a listener is replaced while an event is being fired.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // 8 x 1000 timed out under sc and jmm after 3 scenarios (the custom one included): every add/remove
            // during an iteration copies a HashSet, which makes the executions long.
            randomScenarios = 4
            invocationsPerScenario = 300
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                initial { actor(ThreadSafeListenerStorageTest::add, 2) }
                parallel {
                    thread {
                        actor(ThreadSafeListenerStorageTest::fire)
                        actor(ThreadSafeListenerStorageTest::fire)
                    }
                    thread {
                        actor(ThreadSafeListenerStorageTest::add, 3)
                        actor(ThreadSafeListenerStorageTest::remove, 2)
                    }
                }
                post { actor(ThreadSafeListenerStorageTest::fire) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
