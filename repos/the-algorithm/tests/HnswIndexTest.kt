// twitter/the-algorithm @ c54bec0d — com.twitter.ann.hnsw.HnswIndex, "Typed multithreaded HNSW implementation
// supporting creation/querying of approximate nearest neighbour" (per-item ReentrantReadWriteLocks in a
// ConcurrentHashMap, a global ReentrantLock for entry-point changes, AtomicReference metadata).
// The search is approximate in general, but on a graph this small it is exact: with efConstruction and ef above the
// number of items and maxM above it too, no neighbour list is pruned, the level-0 graph stays connected, and
// searchLayerForCandidates visits every reachable item, so searchKnn returns all items ordered by distance.
// The distance |a - b| + (a + b) / 100 has no ties, so the order is unique.
import com.twitter.ann.hnsw.DistanceFunction
import com.twitter.ann.hnsw.HnswIndex
import com.twitter.ann.hnsw.IllegalDuplicateInsertException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.Random

class TinyDistance : DistanceFunction<Int, Int> {
    override fun distance(t: Int, q: Int): Float = Math.abs(t - q).toFloat() + (t + q) / 100f
}

class FixedRandomProvider(private val random: Random) : HnswIndex.RandomProvider {
    override fun get(): Random = random
}

/** HnswIndex's constructor is protected (its users are Hnsw.scala and TypedHnswIndex.scala). */
class TestHnswIndex : HnswIndex<Int, Int>(TinyDistance(), TinyDistance(), 16, 16, 16, FixedRandomProvider(Random(42)))

@Param(name = "item", gen = IntGen::class, conf = "2:6")
class HnswIndexTest {
    private val index = TestHnswIndex()

    @Operation
    fun insert(@Param(name = "item") x: Int): Boolean =
        try {
            index.insert(x)
            true
        } catch (e: IllegalDuplicateInsertException) {
            false
        }

    @Operation
    fun search(@Param(name = "item") q: Int): List<Int> {
        val out = ArrayList<Int>()
        for (d in index.searchKnn(q, 16, 16)) out.add(d.item)
        return out
    }

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 100; loopIterationsBeforeThreadSwitch = 100 }
        }
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(HnswIndexTest::insert, 2); actor(HnswIndexTest::search, 4) }
                    thread { actor(HnswIndexTest::insert, 5); actor(HnswIndexTest::insert, 3) }
                }
                post { actor(HnswIndexTest::search, 4) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
