// Verifier's reduction of tool gap G1: one plain get through a byte-array view VarHandle, in one thread, with no
// other operation, crashes every checker. Lincheck lists the class VarHandleByteArrayAsShorts$ArrayHandle among the
// VarHandle classes (lincheck-src/common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:648-667, 741-744),
// so the call is analysed as an atomic access, but getVarHandleAccessInfo has branches only for arrays, static
// fields and instance fields and ends in `error("Unsupported VarHandle type: ...")` (AtomicMethods.kt:457).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import java.nio.ByteOrder

class ToolGapByteArrayViewVarHandleMinTest {
    private val bytes = ByteArray(2)

    @Operation fun read(): Int = (SHORTS.get(bytes, 0) as Short).toInt()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10
            addCustomScenario {
                parallel { thread { actor(ToolGapByteArrayViewVarHandleMinTest::read) } }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        @JvmField val SHORTS: VarHandle = MethodHandles.byteArrayViewVarHandle(ShortArray::class.java, ByteOrder.BIG_ENDIAN)
    }
}
