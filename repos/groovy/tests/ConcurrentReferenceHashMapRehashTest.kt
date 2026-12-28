// Apache Groovy 5.1.4 — ConcurrentReferenceHashMap, the rehash scenario of FindingReaderMapRehashTest
// (ConcurrentReferenceHashMapTest timed out under sc and jmm with random scenarios). Here rehash() publishes the new
// array with a volatile store (`transient volatile HashEntry<K, V>[] table`), so a reader that sees the new array
// also sees its slots: the contrast case to ConcurrentReaderHashMap, whose `table` is a plain field.
// One segment of capacity 2 (threshold 1): put(4, 4), the third insertion, rehashes while get(2) runs.
import org.apache.groovy.util.concurrent.ConcurrentReferenceHashMap
import org.apache.groovy.util.concurrent.ConcurrentReferenceHashMap.ReferenceType
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ConcurrentReferenceHashMapRehashTest {
    private val map = ConcurrentReferenceHashMap<Int, Int>(2, 0.75f, 1, ReferenceType.STRONG, ReferenceType.STRONG, null)

    @Operation fun put(k: Int, v: Int): Int? = map.put(k, v)
    @Operation fun get(k: Int): Int? = map.get(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(ConcurrentReferenceHashMapRehashTest::put, 2, 2); actor(ConcurrentReferenceHashMapRehashTest::put, 3, 3) }
                parallel {
                    thread { actor(ConcurrentReferenceHashMapRehashTest::put, 4, 4) }
                    thread { actor(ConcurrentReferenceHashMapRehashTest::get, 2) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = ConcurrentReferenceHashMap<Int, Int>(2, 0.75f, 1, ReferenceType.STRONG, ReferenceType.STRONG, null)
            for (k in 2..4) warm.put(k, k)
            check(warm.get(2) == 2)
        }
    }
}
