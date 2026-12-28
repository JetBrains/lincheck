// GraalVM Truffle 25.6.5.1 — TruffleString created with FromLongNode(lazy = true): the digits are written into a
// fresh byte[] on first use and published through the plain field LazyLong.bytes (AbstractTruffleString.java,
// materializeLazy and LazyLong.setBytes). Two threads read a byte of the same immutable string; both must see '2'.
import com.oracle.truffle.api.strings.TruffleString
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingTruffleStringLazyLongTest {
    // "42", digits not computed yet: data is a LazyLong whose bytes field is null.
    private val s = TruffleString.fromLongUncached(42L, TruffleString.Encoding.UTF_8, true)

    @Operation fun readByte(@Param(gen = IntGen::class, conf = "0:1") i: Int): Int =
        s.readByteUncached(i, TruffleString.Encoding.UTF_8)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingTruffleStringLazyLongTest::readByte, 1) }
                    thread { actor(FindingTruffleStringLazyLongTest::readByte, 1) }
                }
                post { actor(FindingTruffleStringLazyLongTest::readByte, 0) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Load and initialise the TruffleString classes outside the analysed code.
        init { TruffleWarmUp.run() }
    }
}

/** Initialises the Truffle classes the tests use (static nodes, enums, the fallback runtime) before Lincheck runs. */
object TruffleWarmUp {
    @Volatile private var done = false

    @Synchronized fun run() {
        if (done) return
        System.setProperty("truffle.UseFallbackRuntime", "true")
        com.oracle.truffle.api.Truffle.getRuntime()
        val u = TruffleString.Encoding.UTF_8
        val lazyLong = TruffleString.fromLongUncached(42L, u, true)
        check(lazyLong.readByteUncached(1, u) == '2'.code) { "warm-up: lazy long" }
        val a = TruffleString.fromJavaStringUncached(CONCAT_LEFT, u)
        val b = TruffleString.fromJavaStringUncached(CONCAT_RIGHT, u)
        val c = a.concatUncached(b, u, true)
        check(c.readByteUncached(39, u) == CONCAT_RIGHT.last().code) { "warm-up: lazy concat" }
        val av = com.oracle.truffle.api.utilities.AssumedValue<Any?>("warm-up", null)
        av.set(Any())
        check(av.get() != null)
        done = true
    }

    const val CONCAT_LEFT = "abcdefghijklmnopqrst"   // 20 ASCII bytes
    const val CONCAT_RIGHT = "ABCDEFGHIJKLMNOPQRST"  // 20 more: 40 bytes reach TStringConstants.LAZY_CONCAT_MIN_LENGTH
}
