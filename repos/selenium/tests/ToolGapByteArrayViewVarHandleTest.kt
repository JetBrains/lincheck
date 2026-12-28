// Reduced shape of the crash of ForwardingListenerHandoffTest under all three checkers before the test switched
// Netty's VarHandle use off (out/logs/org.openqa.selenium.grid.router.ForwardingListenerHandoffTest.*.log):
// "IllegalStateException: Unsupported VarHandle type: java.lang.invoke.VarHandleByteArrayAsShorts$ArrayHandle"
// at org.jetbrains.lincheck.util.AtomicMethodsKt.getVarHandleAccessInfo(AtomicMethods.kt:457).
// Netty 4.2 writes a short into a heap buffer through MethodHandles.byteArrayViewVarHandle when
// PlatformDependent.hasVarHandle() (HeapByteBufUtil.setShort -> VarHandleByteBufferAccess.setShortBE);
// CloseWebSocketFrame's constructor does it for the status code. Lincheck lists the byte-array view classes among
// the VarHandle classes (lincheck-src/common/src/main/org/jetbrains/lincheck/util/AtomicMethods.kt:647-667), so an
// access through one is handled as an atomic method, but getVarHandleAccessInfo has no branch for them and fails.
// No Netty or Selenium code: one thread writes a big-endian short into a byte array through such a VarHandle,
// another reads it; the only outcomes are 0 and 258.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.lang.invoke.MethodHandles
import java.lang.invoke.VarHandle
import java.nio.ByteOrder

class ToolGapByteArrayViewVarHandleTest {
    private val bytes = ByteArray(2)

    @Operation(nonParallelGroup = "writer") fun write() {
        val value: Short = 258
        SHORTS.set(bytes, 0, value)
    }

    @Operation fun read(): Int = (SHORTS.get(bytes, 0) as Short).toInt()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapByteArrayViewVarHandleTest::write) }
                    thread { actor(ToolGapByteArrayViewVarHandleTest::read) }
                }
                post { actor(ToolGapByteArrayViewVarHandleTest::read) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        @JvmField val SHORTS: VarHandle = MethodHandles.byteArrayViewVarHandle(ShortArray::class.java, ByteOrder.BIG_ENDIAN)

        init {
            val warm = ByteArray(2)
            val value: Short = 258
            SHORTS.set(warm, 0, value)
            check((SHORTS.get(warm, 0) as Short).toInt() == 258)
        }
    }
}
