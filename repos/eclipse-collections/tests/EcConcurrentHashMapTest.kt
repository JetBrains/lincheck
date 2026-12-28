// Eclipse Collections 13.0.0 — org.eclipse.collections.impl.map.mutable.ConcurrentHashMap:
// the lock-free map with incremental resize, checked for linearizability of its single-key operations.
//
// Initial capacity 1 gives a table with one bucket, so the second key already collides and resizes the table
// (1 -> 2 -> 4 buckets): with keys 1..3 almost every scenario runs put/get/remove concurrently with a resize.
// size()/isEmpty(), clear(), containsValue(), the views and iterators are left out: they are aggregate
// operations with no atomicity promise.
import org.eclipse.collections.impl.map.mutable.ConcurrentHashMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")
class EcConcurrentHashMapTest {
    private val map = ConcurrentHashMap<Int, Int>(1)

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
                    initial { actor(EcConcurrentHashMapTest::put, 1, 1) }
                    parallel {
                        thread {
                            actor(EcConcurrentHashMapTest::put, 2, 2)
                            actor(EcConcurrentHashMapTest::get, 1)
                        }
                        thread {
                            actor(EcConcurrentHashMapTest::remove, 1)
                            actor(EcConcurrentHashMapTest::put, 4, 4)
                        }
                    }
                    post {
                        actor(EcConcurrentHashMapTest::get, 1)
                        actor(EcConcurrentHashMapTest::get, 2)
                        actor(EcConcurrentHashMapTest::get, 4)
                    }
                }
            }
        }
        // Two buckets holding keys 1 and 2; both threads insert a key that collides with key 1 (3 and 5),
        // so each of them may own a resize, the second one possibly of the table the first one is still filling.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial {
                        actor(EcConcurrentHashMapTest::put, 1, 1)
                        actor(EcConcurrentHashMapTest::put, 2, 2)
                    }
                    parallel {
                        thread {
                            actor(EcConcurrentHashMapTest::put, 3, 3)
                            actor(EcConcurrentHashMapTest::remove, 2)
                        }
                        thread {
                            actor(EcConcurrentHashMapTest::putIfAbsent, 5, 5)
                            actor(EcConcurrentHashMapTest::get, 3)
                        }
                    }
                    post {
                        actor(EcConcurrentHashMapTest::get, 1)
                        actor(EcConcurrentHashMapTest::get, 2)
                        actor(EcConcurrentHashMapTest::get, 3)
                        actor(EcConcurrentHashMapTest::get, 5)
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
