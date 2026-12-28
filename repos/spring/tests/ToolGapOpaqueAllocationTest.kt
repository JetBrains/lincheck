// Tool gap reproducer: an object allocated inside uninstrumented JDK code (java.nio.ByteBuffer.wrap)
// and then stored into a field gets a different object number when the execution is replayed.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.nio.ByteBuffer

class ToolGapOpaqueAllocationTest {
    @Volatile private var buffer: ByteBuffer? = null

    @Operation fun store() { buffer = ByteBuffer.wrap(ByteArray(1)) }
    @Operation fun isStored(): Boolean = buffer != null

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapOpaqueAllocationTest::store) }
                    thread { actor(ToolGapOpaqueAllocationTest::isStored) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
