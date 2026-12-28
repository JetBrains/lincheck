// Vavr 1.1.0 — io.vavr.collection.HashMultimap (AbstractMultimap): the immutable multimap caches its size in a
// plain, non-final `transient Integer size` (AbstractMultimap.java:62) that size() fills on first use
// (lines 232-238); the Javadoc calls the race benign. Keys start at 2 (a hash code of 1 becomes 0 under Lincheck).
import io.vavr.collection.HashMultimap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "key", gen = IntGen::class, conf = "2:4")
class MultimapSizeTest {
    private val multimap: HashMultimap<Int, Int> = HashMultimap.withSeq<Int>().of(2, 20, 2, 21, 3, 30)

    @Operation fun size(): Int = multimap.size()
    @Operation fun containsKey(@Param(name = "key") k: Int): Boolean = multimap.containsKey(k)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1_000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 0
            operationsAfter = 1
            // Both threads find the cache empty, or one reads the other's racy write.
            addCustomScenario {
                parallel {
                    thread { actor(MultimapSizeTest::size) }
                    thread { actor(MultimapSizeTest::size); actor(MultimapSizeTest::size) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
