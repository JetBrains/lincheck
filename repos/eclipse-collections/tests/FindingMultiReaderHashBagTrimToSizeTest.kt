// Eclipse Collections 13.0.0 — MultiReaderHashBag.trimToSize() rehashes the delegate HashBag without taking
// the write lock (MultiReaderHashBag.java:130-133), so a reader that holds the read lock sees the table
// while it is being rebuilt.
//
// One element in the bag; one thread trims while the other asks how often the element occurs.
// Sequentially occurrencesOf(1) is 1 before and after the trim.
import org.eclipse.collections.impl.bag.mutable.MultiReaderHashBag
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMultiReaderHashBagTrimToSizeTest {
    private val bag = MultiReaderHashBag.newBag<Int>()

    @Operation fun add(x: Int): Boolean = bag.add(x)
    @Operation fun occurrencesOf(x: Int): Int = bag.occurrencesOf(x)
    @Operation fun trimToSize() = bag.trimToSize()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingMultiReaderHashBagTrimToSizeTest::add, 1) }
                parallel {
                    thread { actor(FindingMultiReaderHashBagTrimToSizeTest::trimToSize) }
                    thread { actor(FindingMultiReaderHashBagTrimToSizeTest::occurrencesOf, 1) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
