// Two JDK-only companions of FindingEciSharedEncoderTest: a static ArrayList of JDK CharsetEncoders, built before
// Lincheck starts (as the static initialiser of ZXing 3.5.4's ECIEncoderSet builds its ENCODERS list), and read by both
// threads of a two-operation scenario. Each variant is its own class with only a classic method.
//
// ToolGapSharedEncoderSnapshotOneTest — the blind spot. probe() || probe() drives one shared encoder's state machine
//   from two threads through CharsetEncoder.canEncode(CharSequence), the call that fails with IllegalStateException on
//   real threads (FindingEciSharedEncoderTest.stress). Lincheck instruments no java.nio.charset.* or sun.nio.cs.*
//   class (TransformationProfile.shouldTransform), so the whole call is one step and classic finds no failure
//   (exhausted, 142 invocations, run with 200 invocations per scenario before the limit was raised to 3000): a false
//   pass.
// ToolGapSharedEncoderSnapshotAllTest — an attempt to reduce the checker crash of FindingEciSharedEncoderTest
//   (ConcurrentModificationException in SnapshotTracker.restoreValues under classic, sc and jmm): all encoders of
//   ECIEncoderSet.ENCODERS in a static list, iterated as ECIEncoderSet's constructor does. It does not crash and has no
//   slow first invocation (PASS, 3000 invocations in 217 s), so the crash needs more of ECIEncoderSet than its static
//   encoder list; see tests/common/ToolGapEciSnapshotCrashTest.kt.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.nio.charset.Charset
import java.nio.charset.CharsetEncoder

/**
 * The charset names of ZXing 3.5.4's ECIEncoderSet (ECIEncoderSet.java:45-64), in order. ECIEncoderSet also drops the
 * names CharacterSetECI does not know (IBM437 in 3.5.4); this list keeps every name the JDK supports.
 */
private val ECI_NAMES = listOf(
    "IBM437", "ISO-8859-2", "ISO-8859-3", "ISO-8859-4", "ISO-8859-5", "ISO-8859-6", "ISO-8859-7", "ISO-8859-8",
    "ISO-8859-9", "ISO-8859-10", "ISO-8859-11", "ISO-8859-13", "ISO-8859-14", "ISO-8859-15", "ISO-8859-16",
    "windows-1250", "windows-1251", "windows-1252", "windows-1256", "Shift_JIS",
)

private fun encoders(names: List<String>): ArrayList<CharsetEncoder> =
    ArrayList(names.filter { Charset.isSupported(it) }.map { Charset.forName(it).newEncoder() })

private fun twoThreads(op: kotlin.reflect.KFunction<*>) = LincheckSettings {
    modelChecking()
    scenarioGeneration {
        randomScenarios = 0
        invocationsPerScenario = 3000
        minimizeFailedScenario = false
        addCustomScenario {
            parallel {
                thread { actor(op) }
                thread { actor(op) }
            }
        }
    }
}

/** One ISO-8859-4 encoder in a static list; canEncode(CharSequence) drives its state machine. */
class ToolGapSharedEncoderSnapshotOneTest {
    companion object {
        @JvmStatic val LIST: ArrayList<CharsetEncoder> = encoders(listOf("ISO-8859-4"))
    }

    @Operation fun probe(): Boolean = LIST[0].canEncode("\u0100")

    @Test fun classic() = Lincheck.runConcurrentTest(twoThreads(ToolGapSharedEncoderSnapshotOneTest::probe), this::class.java)
}

/** All encoders of ECIEncoderSet.ENCODERS in a static list; the operation iterates it as the constructor does. */
class ToolGapSharedEncoderSnapshotAllTest {
    companion object {
        @JvmStatic val LIST: ArrayList<CharsetEncoder> = encoders(ECI_NAMES)
    }

    @Operation fun probe(): Boolean {
        for (encoder in LIST) {
            if (encoder.canEncode('\u0100')) return encoder.canEncode("\u0100")
        }
        return false
    }

    @Test fun classic() = Lincheck.runConcurrentTest(twoThreads(ToolGapSharedEncoderSnapshotAllTest::probe), this::class.java)
}
