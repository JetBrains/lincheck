// util-core 24.2.0 — com.twitter.io.Utf8Bytes.toString: a lazily decoded, racily cached String.
//
// Contract (Utf8Bytes.scala:36-41): "An immutable representation of a UTF-8 encoded string. The representation
// is lazily converted to a [[String]] when operations require it. @note This class is thread-safe."
//
// Suspicion (§3a item 2, racy single check): `str` is a plain field (Utf8Bytes.scala:46), and `toString`
// (lines 53-59) reads it twice without a local copy:
//     if (str == null) { str = Buf.decodeString(buf, UTF_8) }; str
// A thread whose first read sees another thread's string may get the default `null` from the second read.
// String's fields are final, so a non-null result is always the complete string "hi".
import com.twitter.io.Utf8Bytes
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class Utf8BytesTest {
    private val text: Utf8Bytes = Utf8Bytes.apply(byteArrayOf(104, 105)) // "hi"

    @Operation fun string(): String? = text.toString()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(Utf8BytesTest::string) }
                    thread { actor(Utf8BytesTest::string) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { TwitterWarmUp.ensure() } }
}
