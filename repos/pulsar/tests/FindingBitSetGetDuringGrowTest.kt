// Apache Pulsar 5.0.1 — ConcurrentBitSet (a java.util.BitSet behind a StampedLock).
// Suspicion (relaxed memory only): get(i) runs BitSet.get in optimistic mode, i.e. without a lock:
//     return (wordIndex < wordsInUse) && ((words[wordIndex] & (1L << bitIndex)) != 0);
// A concurrent set(j) that grows the bit set stores `words` (the larger array) and then `wordsInUse`,
// both with plain writes. A reader that sees the new `wordsInUse` but the old `words` indexes the old,
// shorter array: ArrayIndexOutOfBoundsException, thrown before validate(stamp) is ever reached.
import org.apache.pulsar.common.util.collections.ConcurrentBitSet
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBitSetGetDuringGrowTest {
    private val bits = ConcurrentBitSet()        // BitSet(): one word of capacity, no bit set

    @Operation fun set(i: Int) = bits.set(i)
    @Operation fun get(i: Int): Boolean = bits.get(i)

    // set(64) needs a second word: it replaces `words` by a two-element array and sets `wordsInUse` to 2.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingBitSetGetDuringGrowTest::set, 64) }
                    thread { actor(FindingBitSetGetDuringGrowTest::get, 64) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
