// VERIFIER contrast for F2: the scenario, options and fake of FindingRafCloseAllLeakTest, run against
// RandomAccessFileInterfaceFixed (tests/FixedRandomAccessFileInterfaceCopy.kt: RandomAccessFileInterface.kt whose
// closeAll() is the remove(id, value) loop of FileInputStreamInterface.closeAll). The static FakeSuFiles record is
// reset in the constructor as in the original test, so a pass here shows that the reset does not produce the failure.
import com.topjohnwu.superuser.io.FakeSuFiles
import me.weishu.kernelsu.ui.webui.file.RandomAccessFileInterfaceFixed
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRafCloseAllLeakFixedTest {
    private val raf = RandomAccessFileInterfaceFixed()

    init {
        FakeSuFiles.reset()
    }

    @Operation fun open(): Boolean = raf.open("/data/adb/modules/m/state.bin", "rw").isNotEmpty()

    @Operation fun closeAll() = raf.closeAll()

    @Operation fun leaked(): Int {
        raf.closeAll()
        return FakeSuFiles.unclosed()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            addCustomScenario {
                parallel {
                    thread { actor(FindingRafCloseAllLeakFixedTest::open) }
                    thread { actor(FindingRafCloseAllLeakFixedTest::closeAll) }
                }
                post { actor(FindingRafCloseAllLeakFixedTest::leaked) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
