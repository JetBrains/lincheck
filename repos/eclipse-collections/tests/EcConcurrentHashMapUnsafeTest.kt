// Eclipse Collections 13.0.0 — org.eclipse.collections.impl.map.mutable.ConcurrentHashMapUnsafe:
// the same lock-free map as ConcurrentHashMap over a plain Object[] accessed with sun.misc.Unsafe
// (getObjectVolatile / compareAndSwapObject / putObjectVolatile), checked for linearizability of its
// single-key operations. Same shape as EcConcurrentHashMapTest: one bucket initially, keys 1..3,
// so the scenarios run concurrently with resizes.
import org.eclipse.collections.impl.map.mutable.ConcurrentHashMapUnsafe
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")
class EcConcurrentHashMapUnsafeTest {
    private val map = ConcurrentHashMapUnsafe<Int, Int>(1)

    @Operation fun put(@Param(name = "key") k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun replace(@Param(name = "key") k: Int, v: Int): Int? = map.replace(k, v)
    @Operation fun getIfAbsentPut(@Param(name = "key") k: Int, v: Int): Int? = map.getIfAbsentPut(k, v)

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
        // The colliding put(2) resizes the one-bucket table that holds key 1 while the other thread
        // removes key 1 and inserts key 4, which shares a bucket with key 2 once there are two buckets.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(EcConcurrentHashMapUnsafeTest::put, 1, 1) }
                    parallel {
                        thread {
                            actor(EcConcurrentHashMapUnsafeTest::put, 2, 2)
                            actor(EcConcurrentHashMapUnsafeTest::get, 1)
                        }
                        thread {
                            actor(EcConcurrentHashMapUnsafeTest::remove, 1)
                            actor(EcConcurrentHashMapUnsafeTest::put, 4, 4)
                        }
                    }
                    post {
                        actor(EcConcurrentHashMapUnsafeTest::get, 1)
                        actor(EcConcurrentHashMapUnsafeTest::get, 2)
                        actor(EcConcurrentHashMapUnsafeTest::get, 4)
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
