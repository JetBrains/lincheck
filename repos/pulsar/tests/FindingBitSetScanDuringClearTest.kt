// Apache Pulsar 5.0.1 — ConcurrentBitSet (a java.util.BitSet behind a StampedLock).
// Suspicion (plain interleaving): the read methods run the BitSet code in optimistic mode, without a lock,
// and only then call validate(stamp). BitSet.nextSetBit and BitSet.length re-read `wordsInUse` while they
// work; a concurrent clear(i) that empties the highest word lowers `wordsInUse` under the reader:
//   nextSetBit: `if (++u == wordsInUse) return -1; word = words[u];` never sees equality, runs off the array;
//   length:     `words[wordsInUse - 1]` after the `wordsInUse == 0` check reads words[-1].
// Either way ArrayIndexOutOfBoundsException escapes before validate(stamp) is reached.
import org.apache.pulsar.common.util.collections.ConcurrentBitSet
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingBitSetScanDuringClearTest {
    private val bits = ConcurrentBitSet()

    @Operation fun set(i: Int) = bits.set(i)
    @Operation fun clear(i: Int) = bits.clear(i)
    @Operation fun nextSetBit(from: Int): Int = bits.nextSetBit(from)
    @Operation fun safeLength(): Int = bits.safeLength()

    // Bit 64 is the only bit: two words in use, the first one empty.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingBitSetScanDuringClearTest::set, 64) }
                parallel {
                    thread { actor(FindingBitSetScanDuringClearTest::clear, 64) }
                    thread { actor(FindingBitSetScanDuringClearTest::nextSetBit, 0) }
                }
            }
            addCustomScenario {
                initial { actor(FindingBitSetScanDuringClearTest::set, 64) }
                parallel {
                    thread { actor(FindingBitSetScanDuringClearTest::clear, 64) }
                    thread { actor(FindingBitSetScanDuringClearTest::safeLength) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
