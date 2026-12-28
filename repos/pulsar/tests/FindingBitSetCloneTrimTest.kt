// Apache Pulsar 5.0.1 — ConcurrentBitSet (a java.util.BitSet behind a StampedLock).
// Suspicion (plain interleaving): clone() calls BitSet.clone() in optimistic mode (no lock) and, if the
// stamp is stale, again under the READ lock. But BitSet.clone() is not read-only: unless the size is
// "sticky" it first calls trimToSize(), which stores a shorter copy into the `words` field.
// A set(i) that holds the write lock meanwhile can have the array replaced under it: either its own
// `words[wordIndex] |= ...` indexes the trimmed array (ArrayIndexOutOfBoundsException), or the bit goes into
// the array that clone() then drops (the completed set is lost).
import org.apache.pulsar.common.util.collections.ConcurrentBitSet
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBitSetCloneTrimTest {
    private val bits = ConcurrentBitSet()        // BitSet(): words.length = 1, wordsInUse = 0, size not sticky

    @Operation fun set(i: Int) = bits.set(i)
    @Operation fun get(i: Int): Boolean = bits.get(i)
    @Operation fun cloneBits() { bits.clone() }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBitSetCloneTrimTest::cloneBits) }
                    thread { actor(FindingBitSetCloneTrimTest::set, 1) }
                }
                post { actor(FindingBitSetCloneTrimTest::get, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
