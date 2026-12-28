// Eclipse Collections 13.0.0 — org.eclipse.collections.impl.map.mutable.ConcurrentHashMapUnsafe.size():
// the per-thread size counters (int[] partitionedSize) are incremented with Unsafe.compareAndSwapInt
// (ConcurrentHashMapUnsafe.java:725-726) but summed with plain array reads (line 755).
//
// Initial capacity 2731 gives 4096 buckets, the threshold from which the counters exist (allocated in the
// constructor). Two threads insert one key each — which counter a thread uses depends on its thread id, and
// of two consecutive ids at most one maps to the volatile `size` field instead — while a third thread calls
// size() twice. Only insertions are in flight, so the second size() can never be smaller than the first one
// in any interleaving.
import org.eclipse.collections.impl.map.mutable.ConcurrentHashMapUnsafe
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class EcConcurrentHashMapUnsafeSizeTest {
    private val map = ConcurrentHashMapUnsafe<Int, Int>(2731)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun size(): Int = map.size

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(EcConcurrentHashMapUnsafeSizeTest::put, 1, 1) }
                    thread { actor(EcConcurrentHashMapUnsafeSizeTest::put, 2, 2) }
                    thread {
                        actor(EcConcurrentHashMapUnsafeSizeTest::size)
                        actor(EcConcurrentHashMapUnsafeSizeTest::size)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
