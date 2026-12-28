// Eclipse Collections 13.0.0 — MultiReaderHashBag.trimToSize() takes no lock (MultiReaderHashBag.java:130-133):
// the writer-side consequence. One thread trims the bag while another adds a second element under the write
// lock; afterwards, with both operations finished, the bag is asked for its contents.
// Sequentially the bag ends as {1, 2}: occurrencesOf(1) = 1, occurrencesOf(2) = 1, sizeDistinct() = 2.
import org.eclipse.collections.impl.bag.mutable.MultiReaderHashBag
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMultiReaderHashBagTrimVsAddTest {
    private val bag = MultiReaderHashBag.newBag<Int>()

    @Operation fun add(x: Int): Boolean = bag.add(x)
    @Operation fun occurrencesOf(x: Int): Int = bag.occurrencesOf(x)
    @Operation fun sizeDistinct(): Int = bag.sizeDistinct()
    @Operation fun trimToSize() = bag.trimToSize()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingMultiReaderHashBagTrimVsAddTest::add, 1) }
                parallel {
                    thread { actor(FindingMultiReaderHashBagTrimVsAddTest::trimToSize) }
                    thread { actor(FindingMultiReaderHashBagTrimVsAddTest::add, 2) }
                }
                post {
                    actor(FindingMultiReaderHashBagTrimVsAddTest::occurrencesOf, 1)
                    actor(FindingMultiReaderHashBagTrimVsAddTest::occurrencesOf, 2)
                    actor(FindingMultiReaderHashBagTrimVsAddTest::sizeDistinct)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
