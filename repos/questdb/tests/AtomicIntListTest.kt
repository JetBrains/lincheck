// QuestDB io.questdb.std.AtomicIntList: "Thread-safe grow-only integer list. Assumes multiple reader threads
// and a single writer thread." Elements are written with putOrderedInt (release), `pos` and `data` are volatile,
// readers use volatile reads. All mutators are bound to one non-parallel group (the single writer).
import io.questdb.std.AtomicIntList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "idx", gen = IntGen::class, conf = "0:4")
@Param(name = "old", gen = IntGen::class, conf = "0:1")
@Param(name = "value", gen = IntGen::class, conf = "1:9")
class AtomicIntListTest {
    // Capacity 2 and two elements: the next add() has to grow the backing array.
    private val list = AtomicIntList(2).also { it.add(100); it.add(101) }

    @Operation(nonParallelGroup = "writer")
    fun add(@Param(name = "value") v: Int) = list.add(v)

    // Indices 0 and 1 always exist, so set() never throws.
    @Operation(nonParallelGroup = "writer")
    fun set(@Param(name = "old") i: Int, @Param(name = "value") v: Int) = list.set(i, v)

    @Operation(nonParallelGroup = "writer")
    fun extendAndSet(@Param(name = "idx") i: Int, @Param(name = "value") v: Int) = list.extendAndSet(i, v)

    // The list only grows, so an index below a size() seen earlier stays valid: get() never throws.
    @Operation
    fun get(@Param(name = "idx") i: Int): Int? = if (i < list.size()) list.get(i) else null

    @Operation
    fun size(): Int = list.size()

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
        // A reader that sees the element appended by add() must also see the earlier set() of the same writer.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(AtomicIntListTest::set, 0, 5); actor(AtomicIntListTest::add, 7) }
                        thread { actor(AtomicIntListTest::get, 2); actor(AtomicIntListTest::get, 0) }
                    }
                }
            }
        }
        // Growing through extendAndSet() while a reader walks the list.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    parallel {
                        thread { actor(AtomicIntListTest::extendAndSet, 4, 9); actor(AtomicIntListTest::set, 1, 3) }
                        thread { actor(AtomicIntListTest::size); actor(AtomicIntListTest::get, 4); actor(AtomicIntListTest::get, 1) }
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
