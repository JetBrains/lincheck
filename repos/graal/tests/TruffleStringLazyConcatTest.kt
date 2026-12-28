// GraalVM Truffle 25.6.5.1 — TruffleString created by ConcatNode(lazy = true): the concatenation is flattened into
// a fresh byte[] on first use and published through the plain field AbstractTruffleString.data
// (materializeLazy -> LazyConcat.flatten -> setData). Two threads read the last byte of the same immutable string.
import com.oracle.truffle.api.strings.TruffleString
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class TruffleStringLazyConcatTest {
    // "abc...t" + "ABC...T", not flattened yet: data is a LazyConcat of the two (already materialized) halves.
    private val s = LEFT.concatUncached(RIGHT, TruffleString.Encoding.UTF_8, true)

    @Operation fun readByte(@Param(gen = IntGen::class, conf = "0:39") i: Int): Int =
        s.readByteUncached(i, TruffleString.Encoding.UTF_8)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            addCustomScenario {
                parallel {
                    thread { actor(TruffleStringLazyConcatTest::readByte, 39) }
                    thread { actor(TruffleStringLazyConcatTest::readByte, 39) }
                }
                post { actor(TruffleStringLazyConcatTest::readByte, 0) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init { TruffleWarmUp.run() }
        // Immutable, byte[]-backed halves, shared by all invocations (only read).
        private val LEFT = TruffleString.fromJavaStringUncached(TruffleWarmUp.CONCAT_LEFT, TruffleString.Encoding.UTF_8)
        private val RIGHT = TruffleString.fromJavaStringUncached(TruffleWarmUp.CONCAT_RIGHT, TruffleString.Encoding.UTF_8)
    }
}
