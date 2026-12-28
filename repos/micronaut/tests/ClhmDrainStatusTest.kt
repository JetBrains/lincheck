// Micronaut core 4.10.37 — ConcurrentLinkedHashMap: the drain-status protocol between a writer that cannot get
// the eviction lock (afterWrite: add task, drainStatus.lazySet(REQUIRED), tryLock fails) and the thread that holds
// it (drainStatus.lazySet(PROCESSING), drain the write buffer, compareAndSet(PROCESSING, IDLE)).
// Under interleavings, a task the drainer missed always leaves the status REQUIRED, so the next read drains it.
// Capacity 1, two puts in parallel; afterwards two reads (each drains if a drain is REQUIRED) and size().
import io.micronaut.core.util.clhm.ConcurrentLinkedHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ClhmDrainStatusTest {
    private val map = ConcurrentLinkedHashMap.Builder<Int, Int>().maximumWeightedCapacity(1).build()

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)

    /** Reads keys 2 and 3, then returns the number of entries. */
    @Operation fun readBothAndSize(): Int {
        map[2]
        map[3]
        return map.size
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ClhmDrainStatusTest::put, 2, 2) }
                    thread { actor(ClhmDrainStatusTest::put, 3, 3) }
                }
                post { actor(ClhmDrainStatusTest::readBothAndSize) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { MicronautWarmUp.ensure() } }
}
