// scala-library 2.13.18 — scala.collection.immutable.LazyList, forced by several threads at once.
//
// Contract (LazyList Scaladoc, LazyList.scala:29-32 and 116-117): "Elements are memoized; that is, the value of
// each element is computed at most once. Elements are computed in order and are never skipped." and "`LazyList`
// is considered an immutable data structure, even though its elements are computed on demand. Once the values
// are memoized they do not change." The Scaladoc does not mention threads; the implementation serialises the
// evaluation of a cell with `synchronized` ("used to synchronize lazy state evaluation", LazyList.scala:282).
//
// The state of a cell is a volatile `_head` (line 286) and a plain `_tail` (line 295): `initState`
// (lines 303-324, synchronized) stores `_tail` and then `_head`; readers test `_head` (volatile) and then read
// `_tail` (plain) outside the monitor (lines 326-333, 352-355).
//
// The list is `LazyList.continually(next number)`: if every cell is evaluated exactly once and in order,
// the element at index i is i + 1 for every thread; a second evaluation of a cell shifts all later elements.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import scala.collection.immutable.LazyList
import java.util.concurrent.atomic.AtomicInteger

/** The element expression of the list: every evaluation takes the next number, starting with 1. */
class CountingElement(private val evaluations: AtomicInteger) : scala.runtime.AbstractFunction0<Int>() {
    override fun apply(): Int = evaluations.incrementAndGet()
}

@Param(name = "index", gen = IntGen::class, conf = "0:2")
class LazyListTest {
    private val nextNumber = CountingElement(AtomicInteger())
    private val list: LazyList<Int> = LazyList.continually(nextNumber)

    /** Walks the cells with `tail` and reads `head`. */
    @Operation fun element(@Param(name = "index") i: Int): Int {
        register(nextNumber)
        var cell = list
        repeat(i) { cell = cell.tail() }
        return cell.head()
    }

    /**
     * `drop(i)` creates a new lazy cell (LazyList.scala:721-724, 1131-1145) whose evaluation walks the shared
     * cells and then copies the state of the cell at index i (`_tail = l.rawTail; _head = l.rawHead`,
     * lines 321-322), possibly while another thread is evaluating that cell.
     */
    @Operation fun elementByDrop(@Param(name = "index") i: Int): Int {
        register(nextNumber)
        return list.drop(i).head()
    }

    /**
     * The list reaches the element function only through a lambda capture, which the event-structure checker
     * does not follow (the first version of this test died with a NullPointerException inside the checker,
     * MemoryLocation.kt:61). Reading the function through a field of the test instance first makes it known.
     */
    private fun register(elementFunction: CountingElement) {}

    private fun base() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            minimizeFailedScenario = false
        }
    }

    private fun parts() = listOf(
        // Two threads force the same two cells; the next element shows whether any cell was evaluated twice.
        HuntPart("same-cells", 120_000) {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(LazyListTest::element, 1) }
                            thread { actor(LazyListTest::element, 1) }
                        }
                        post { actor(LazyListTest::element, 2) }
                    }
                }
            }
        },
        // One thread copies the state of the cell at index 2 through `drop`, the other forces the cells directly
        // and then copies the state of the cell at index 1.
        HuntPart("walk-vs-drop", 120_000) {
            base().apply {
                scenarioGeneration {
                    addCustomScenario {
                        parallel {
                            thread { actor(LazyListTest::elementByDrop, 2) }
                            thread { actor(LazyListTest::element, 1); actor(LazyListTest::elementByDrop, 1) }
                        }
                        post { actor(LazyListTest::element, 2) }
                    }
                }
            }
        },
        HuntPart("random-6x1000", 90_000) { base().apply {
            scenarioGeneration {
                randomScenarios = 6
            }
        } },
    )

    @Test fun classic() = runHuntParts(parts()) { Lincheck.runConcurrentTest(it, this::class.java) }
    @Test fun sc() = runHuntParts(parts()) { it.model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() = runHuntParts(parts()) { it.model(Model.JMM).checkOrFail(this::class.java) }

    companion object { init { ScalaWarmUp.ensure() } }
}
