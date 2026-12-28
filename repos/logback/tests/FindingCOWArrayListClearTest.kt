// logback-core 1.6.8 — COWArrayList.clear() marks the cached array stale *before* it clears the list
// (COWArrayList.java:198-201), the order the class's own implementation note says leaves readers with a stale
// array until the next write. A reader that refreshes in between keeps the cleared element: after clear() has
// returned, asTypedArray() still contains it while size() is 0.
// The initial asTypedArray() leaves the cache fresh, so the reader can only refresh after clear() has marked it
// stale: the failure needs the refresh to run between the mark and the clearing (the mark-before-modify order),
// not the refresh-straddles-a-write race of FindingAppenderAddedDuringLoggingTest. With the order of add()
// (modify, then mark) this scenario has no wrong outcome.
import ch.qos.logback.core.util.COWArrayList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCOWArrayListClearTest {
    private val list = COWArrayList<Int>(emptyArray())

    @Operation fun add(x: Int): Boolean = list.add(x)
    @Operation fun clear() = list.clear()
    @Operation fun asTypedArray(): List<Int> = list.asTypedArray().toList()
    @Operation fun size(): Int = list.size

    // A list holding 2 with a fresh cached array; one thread clears it while the other reads the array;
    // then the array and the size are read.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial {
                    actor(FindingCOWArrayListClearTest::add, 2)
                    actor(FindingCOWArrayListClearTest::asTypedArray)
                }
                parallel {
                    thread { actor(FindingCOWArrayListClearTest::clear) }
                    thread { actor(FindingCOWArrayListClearTest::asTypedArray) }
                }
                post {
                    actor(FindingCOWArrayListClearTest::asTypedArray)
                    actor(FindingCOWArrayListClearTest::size)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
