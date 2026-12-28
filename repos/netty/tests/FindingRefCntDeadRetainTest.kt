// Netty 4.2.21.Final — RefCnt: refCnt() of a deallocated object reports a live count while another thread's
// retain() is failing on it.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRefCntDeadRetainTest : RefCntTestBase() {
    companion object { init { NettyWarmUp.touch() } }

    @Operation fun retain(i: Int): String = doRetain(i)
    @Operation fun release(i: Int): String = doRelease(i, 1)
    @Operation fun refCnt(i: Int): Int = doRefCnt(i)

    // The only reference is released (the object is deallocated); then one thread tries to retain it,
    // which must fail, while another thread reads the reference count, which must stay 0.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                initial { actor(FindingRefCntDeadRetainTest::release, 0) }
                parallel {
                    thread { actor(FindingRefCntDeadRetainTest::retain, 0) }
                    thread { actor(FindingRefCntDeadRetainTest::refCnt, 0) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
