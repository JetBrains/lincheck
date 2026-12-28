// Guava 33.8.0-jre — LocalCache.isEmpty() and MapMakerInternalMap.isEmpty() report an empty map
// although the map holds at least one entry at every moment.
//
// Both implementations read every segment's `count` (volatile) and `modCount` (plain) in two passes and
// compare the modCount sums, with the comment: "Sum per-segment modCounts to avoid mis-reporting when elements
// are concurrently added and removed in one segment while checking another, in which case the table was never
// actually empty at any point."
// MapMaker.makeMap lists the operations that are not atomic (putAll, equals, clear) and those that "may fail
// to observe concurrent writes" (size, containsValue); isEmpty is in neither list.
//
// Two segments (concurrencyLevel 2): key 1 hashes to segment 0 and key 0 to segment 1 (`rehash`, top bit).
// The writer alternates {0} -> {0,1} -> {1} -> {0,1} -> {0} -> {0,1} -> {1}; the reader calls isEmpty() once.
import com.google.common.cache.CacheBuilder
import com.google.common.collect.MapMaker
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.ConcurrentMap

class FindingLocalCacheIsEmptyTest {
    private val map: ConcurrentMap<Int, Int> =
        CacheBuilder.newBuilder().concurrencyLevel(2).build<Int, Int>().asMap()

    @Operation fun put(k: Int): Int? = map.put(k, k)
    @Operation fun remove(k: Int): Int? = map.remove(k)
    @Operation fun isEmpty(): Boolean = map.isEmpty()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                initial { actor(FindingLocalCacheIsEmptyTest::put, 0) }
                parallel {
                    thread {
                        actor(FindingLocalCacheIsEmptyTest::put, 1)
                        actor(FindingLocalCacheIsEmptyTest::remove, 0)
                        actor(FindingLocalCacheIsEmptyTest::put, 0)
                        actor(FindingLocalCacheIsEmptyTest::remove, 1)
                        actor(FindingLocalCacheIsEmptyTest::put, 1)
                        actor(FindingLocalCacheIsEmptyTest::remove, 0)
                    }
                    thread { actor(FindingLocalCacheIsEmptyTest::isEmpty) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}

// Weak values force MapMaker to build a MapMakerInternalMap; the values are small boxed integers, which
// Integer.valueOf caches, so no reference is ever cleared.
class FindingMapMakerIsEmptyTest {
    private val map: ConcurrentMap<Int, Int> = MapMaker().concurrencyLevel(2).weakValues().makeMap<Int, Int>()

    init {
        check(map.javaClass.simpleName == "MapMakerInternalMap") { map.javaClass.name }
    }

    @Operation fun put(k: Int): Int? = map.put(k, k)
    @Operation fun remove(k: Int): Int? = map.remove(k)
    @Operation fun isEmpty(): Boolean = map.isEmpty()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 20_000
            addCustomScenario {
                initial { actor(FindingMapMakerIsEmptyTest::put, 0) }
                parallel {
                    thread {
                        actor(FindingMapMakerIsEmptyTest::put, 1)
                        actor(FindingMapMakerIsEmptyTest::remove, 0)
                        actor(FindingMapMakerIsEmptyTest::put, 0)
                        actor(FindingMapMakerIsEmptyTest::remove, 1)
                        actor(FindingMapMakerIsEmptyTest::put, 1)
                        actor(FindingMapMakerIsEmptyTest::remove, 0)
                    }
                    thread { actor(FindingMapMakerIsEmptyTest::isEmpty) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
