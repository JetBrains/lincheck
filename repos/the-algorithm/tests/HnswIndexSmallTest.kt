// twitter/the-algorithm @ c54bec0d — com.twitter.ann.hnsw.HnswIndex, reduced after HnswIndexTest timed out under all
// three checkers (lock-heavy code: every list read takes a ReentrantReadWriteLock, every insert holds the item's
// write lock throughout). Items 2 and 6 are inserted in the constructor, before the checker starts; the two custom
// scenarios run one operation per thread. See HnswIndexTest for why searchKnn is exact on a graph this small.
import com.twitter.ann.hnsw.IllegalDuplicateInsertException
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class HnswIndexSmallTest {
    private val index = TestHnswIndex()

    init {
        index.insert(2)
        index.insert(6)
    }

    @Operation
    fun insert(x: Int): Boolean =
        try {
            index.insert(x)
            true
        } catch (e: IllegalDuplicateInsertException) {
            false
        }

    @Operation
    fun search(q: Int): List<Int> {
        val out = ArrayList<Int>()
        for (d in index.searchKnn(q, 16, 16)) out.add(d.item)
        return out
    }

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 100; loopIterationsBeforeThreadSwitch = 100 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            // Two concurrent inserts that may each miss the other; the post-part search must still find both.
            addCustomScenario {
                parallel {
                    thread { actor(HnswIndexSmallTest::insert, 3) }
                    thread { actor(HnswIndexSmallTest::insert, 5) }
                }
                post { actor(HnswIndexSmallTest::search, 4) }
            }
            // A search concurrent with an insert sees the item either completely or not at all.
            addCustomScenario {
                parallel {
                    thread { actor(HnswIndexSmallTest::insert, 5) }
                    thread { actor(HnswIndexSmallTest::search, 4) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
