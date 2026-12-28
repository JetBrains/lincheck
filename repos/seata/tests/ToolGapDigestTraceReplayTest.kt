// Verifier's reduction of G1 (tests/ToolGapScLockCoherenceNpeTest.kt): does a MessageDigest in the parallel part
// alone break the replay that collects the trace of a failing `sc` execution?
//
// inc() is a non-atomic increment of a volatile field, so `inc() || inc()` can return 0 twice: a real race that every
// checker must report as invalid results. The only difference between the two classes is one SHA-256 digest per call
// (java.security / sun.security are not instrumented; the digest's buffers are allocated there and cleared by the
// instrumented java.util.Arrays.fill). The control class must report the invalid results with a trace.
// Verifier's result: ToolGapDigestTraceReplayTest.sc reports the invalid results with a full trace (no crash), so a
// digest alone is not enough; ToolGapDigestMonitorReplayTest below adds the monitor and the shared selector.
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.security.MessageDigest

abstract class DigestRaceBase(private val digest: Boolean) {
    @Volatile private var x = 0

    fun doInc(): Int {
        if (digest) MessageDigest.getInstance("SHA-256").digest(byteArrayOf(1, 2, 3))
        val v = x
        x = v + 1
        return v
    }
}

class ToolGapDigestTraceReplayTest : DigestRaceBase(true) {
    @Operation fun inc(): Int = doInc()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel { thread { actor(ToolGapDigestTraceReplayTest::inc) }; thread { actor(ToolGapDigestTraceReplayTest::inc) } }
                post { actor(ToolGapDigestTraceReplayTest::inc) }
            }
        }
    }

    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
}

/**
 * ScLockDigestTest without the TreeMap ring, the loops, the HashSet and the outer lazily created wrapper: a selector that
 * owns one SHA-256 MessageDigest (reset/update/digest, like seata's SHA256Hash), rebuilt under the monitor and read
 * without it. `selectB() || selectA()` can make selectA() return "b" (the library's race), so `sc` must report invalid
 * results; the question is whether collecting the trace crashes as in ScLockDigestTest.
 */
class DigestSel(private val name: String) {
    private val md: MessageDigest = MessageDigest.getInstance("SHA-256")
    fun pick(key: String): String {
        md.reset()
        md.update(key.toByteArray())
        md.digest(key.toByteArray())
        return name
    }
}

class ToolGapDigestMonitorReplayTest {
    @Volatile private var sel: DigestSel? = null
    @Volatile private var inv: String? = null

    private fun select(list: String): String {
        if (inv != list) {
            synchronized(this) {
                if (inv != list) {
                    sel = DigestSel(list)
                    inv = list
                }
            }
        }
        return sel!!.pick("xid-7")
    }

    @Operation fun setUp() { sel = DigestSel("a"); inv = "a" }
    @Operation fun selectA(): String = select("a")
    @Operation fun selectB(): String = select("b")

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(ToolGapDigestMonitorReplayTest::setUp); actor(ToolGapDigestMonitorReplayTest::selectA) }
                parallel { thread { actor(ToolGapDigestMonitorReplayTest::selectB) }; thread { actor(ToolGapDigestMonitorReplayTest::selectA) } }
                post { actor(ToolGapDigestMonitorReplayTest::selectA) }
            }
        }
    }

    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
}

class ToolGapDigestTraceReplayControlTest : DigestRaceBase(false) {
    @Operation fun inc(): Int = doInc()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel { thread { actor(ToolGapDigestTraceReplayControlTest::inc) }; thread { actor(ToolGapDigestTraceReplayControlTest::inc) } }
                post { actor(ToolGapDigestTraceReplayControlTest::inc) }
            }
        }
    }

    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
}
