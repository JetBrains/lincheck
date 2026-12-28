// JetBrains/intellij-community c181c0d2 — com.intellij.util.containers.ConcurrentBitSet
// (ConcurrentBitSetImpl, platform/util/concurrency): "Thread-safe version of the java.util.BitSet".
// Writers are synchronized and store words with VarHandle.setVolatile; readers read the volatile `array`
// field and one word with VarHandle.getVolatile, without the monitor.
//
// Only the single-bit operations and clear() are tested: the class Javadoc says that cardinality(),
// nextSetBit() and nextClearBit() "reflect transient states" under concurrent updates.
// Indices stay inside the initial 1024-bit array, so the reallocating branch of changeWord() is not exercised.
import com.intellij.util.containers.ConcurrentBitSet
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

// Bits 0 and 1 share a word, bit 40 lives in the next one.
@Param(name = "bit", gen = IntGen::class, conf = "0:1")
class ConcurrentBitSetTest {
    private val bits = ConcurrentBitSet.create()

    @Operation fun set(@Param(name = "bit") i: Int): Boolean = bits.set(i)
    @Operation fun clear(@Param(name = "bit") i: Int): Boolean = bits.clear(i)
    @Operation fun get(@Param(name = "bit") i: Int): Boolean = bits.get(i)
    @Operation fun set40(): Boolean = bits.set(40)
    @Operation fun get40(): Boolean = bits.get(40)
    @Operation fun clearAll() = bits.clear()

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
        // A reader that looks at two bits of one word while the word and the array change under it.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(ConcurrentBitSetTest::set, 0) }
                    parallel {
                        thread {
                            actor(ConcurrentBitSetTest::set, 1)
                            actor(ConcurrentBitSetTest::clearAll)
                        }
                        thread {
                            actor(ConcurrentBitSetTest::get, 0)
                            actor(ConcurrentBitSetTest::get, 1)
                        }
                    }
                    post {
                        actor(ConcurrentBitSetTest::get, 0)
                        actor(ConcurrentBitSetTest::get, 1)
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
