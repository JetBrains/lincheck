// Lincheck defect, no library involved (verifier's reproducer of the jetty tool gap G1): a subclass of
// java.util.concurrent.atomic.AtomicLong that declares its own compareAndSet(long, int, int) overload, as Jetty's
// AtomicBiInteger does. The experimental checker matches atomic calls by method name only and reads the first two
// arguments as (expected, new value), so compareAndSet(0, 0, 1) is modelled as AtomicLong.compareAndSet(0, 0):
// it succeeds and writes 0 instead of 1.
// Expected (and classic): cas(): true, get(): 1, then cas(): false, get(): 1.
// Observed under sc and jmm: get() returns 0 and the second cas() succeeds again.
import java.util.concurrent.atomic.AtomicLong
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ToolGapAtomicSubclassCasTest {
    /** Packs two ints into one long, like Jetty's `AtomicBiInteger`. */
    class PackedLong : AtomicLong(0L) {
        fun compareAndSet(expect: Long, hi: Int, lo: Int): Boolean =
            compareAndSet(expect, (hi.toLong() shl 32) or (lo.toLong() and 0xFFFF_FFFFL))

        // Required by the Kotlin/JDK `Number` interop for a direct atomic subclass.
        override fun toByte(): Byte = get().toByte()
        override fun toShort(): Short = get().toShort()
    }

    private val a = PackedLong()

    /** 0 -> (hi 0, lo 1), i.e. the value 1: succeeds once, then fails. */
    @Operation fun cas(): Boolean = a.compareAndSet(0L, 0, 1)

    @Operation fun get(): Long = a.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                initial { actor(ToolGapAtomicSubclassCasTest::cas); actor(ToolGapAtomicSubclassCasTest::get) }
                parallel {
                    thread { actor(ToolGapAtomicSubclassCasTest::cas) }
                    thread { actor(ToolGapAtomicSubclassCasTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
