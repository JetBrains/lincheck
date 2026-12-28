// Hazelcast 5.7.0 — com.hazelcast.internal.util.ConcurrentReferenceHashMap (Doug Lea / Jason T. Greene's segmented
// map, the Java 5 ConcurrentHashMap design): writers hold the segment lock, store a new HashEntry into the bin with a
// plain array store and then write the volatile `count`; get() reads `count`, the volatile `table`, the bin with a
// plain load and the volatile `valueRef`, and falls back to readValueUnderLock() when it sees a null value.
// Strong keys and values (no GC dependence), one segment of capacity 1 (threshold 0), so the second insertion
// already rehashes and every key shares the segment lock.
import com.hazelcast.internal.util.ConcurrentReferenceHashMap
import com.hazelcast.internal.util.ConcurrentReferenceHashMap.ReferenceType
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "1:3")
@Param(name = "value", gen = IntGen::class, conf = "1:5")
class ConcurrentReferenceHashMapTest {
    private val map = ConcurrentReferenceHashMap<Int, Int>(1, 0.75f, 1, ReferenceType.STRONG, ReferenceType.STRONG, null)

    @Operation fun put(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.put(k, v)
    @Operation fun putIfAbsent(@Param(name = "key") k: Int, @Param(name = "value") v: Int): Int? = map.putIfAbsent(k, v)
    @Operation fun get(@Param(name = "key") k: Int): Int? = map.get(k)
    @Operation fun remove(@Param(name = "key") k: Int): Int? = map.remove(k)

    // Random scenarios plus one custom scenario: a put that rehashes the one-slot table and publishes a new entry,
    // then a remove, while another thread reads both keys without the lock.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                initial { actor(ConcurrentReferenceHashMapTest::put, 1, 1) }
                parallel {
                    thread { actor(ConcurrentReferenceHashMapTest::put, 2, 2); actor(ConcurrentReferenceHashMapTest::remove, 1) }
                    thread { actor(ConcurrentReferenceHashMapTest::get, 2); actor(ConcurrentReferenceHashMapTest::get, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
