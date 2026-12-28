// Apache Artemis 2.57.0 — ConcurrentAppendOnlyChunkedList, checked for linearizability under sequential
// consistency and under the relaxed Java memory model.
// add() claims an index with a CAS on the volatile `lastIndex` and only then stores the element with lazySet;
// the first add of a chunk sets the parity bit of `lastIndex`, links the new chunk through the plain fields
// `firstBuffer` / `lastBuffer` / `next` and publishes them with a lazySet of `lastIndex`.
// get() and toArray() read `lastIndex`, walk the chunks through those plain fields and spin until the slot is set.
// Chunk size 2: the third add creates the second chunk.
import org.apache.activemq.artemis.utils.collections.ConcurrentAppendOnlyChunkedList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.function.IntFunction

private class IntArrays : IntFunction<Array<Int>> {
    @Suppress("UNCHECKED_CAST")
    override fun apply(n: Int): Array<Int> = arrayOfNulls<Int>(n) as Array<Int>
}

@Param(name = "value", gen = IntGen::class, conf = "1:3")
@Param(name = "index", gen = IntGen::class, conf = "0:3")
class ChunkedListTest {
    private val list = ConcurrentAppendOnlyChunkedList<Int>(2)

    @Operation fun add(@Param(name = "value") v: Int) = list.add(v)
    @Operation fun get(@Param(name = "index") i: Int): Int? = list.get(i)
    @Operation fun size(): Int = list.size()
    @Operation fun toArray(): List<Int> = list.toArray(IntArrays()).toList()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 4
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // 1. A reader of the second chunk while it is being created and filled.
            addCustomScenario {
                initial { actor(ChunkedListTest::add, 1); actor(ChunkedListTest::add, 2) }
                parallel {
                    thread { actor(ChunkedListTest::add, 3); actor(ChunkedListTest::add, 1) }
                    thread { actor(ChunkedListTest::get, 2); actor(ChunkedListTest::toArray) }
                }
            }
            // 2. Two writers race for the first slot of the second chunk (one creates it, the other spins
            //    on the parity bit), and a reader follows.
            addCustomScenario {
                initial { actor(ChunkedListTest::add, 1) }
                parallel {
                    thread { actor(ChunkedListTest::add, 2); actor(ChunkedListTest::add, 3) }
                    thread { actor(ChunkedListTest::add, 1); actor(ChunkedListTest::get, 2) }
                }
                post { actor(ChunkedListTest::toArray) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises the classes (static field updaters) once, outside the model checker.
        init {
            val warm = ConcurrentAppendOnlyChunkedList<Int>(2)
            for (i in 1..3) warm.add(i)
            check(warm.get(2) == 3 && warm.toArray(IntArrays()).size == 3)
        }
    }
}
