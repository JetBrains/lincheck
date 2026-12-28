// KernelSU @fdd2012b — RandomAccessFileInterface (ui/webui/file/RandomAccessFileInterface.kt): a file that a WebUI
// page opens while the WebUI is being closed is dropped from the registry without being closed.
// closeAll() first closes the files it iterates over (lines 197-201) and then clears the whole map (line 202). A file
// that open() registers after the iteration has passed (line 24) is removed by clear() but never closed, and its id is
// gone, so the page cannot close it either.
// Collaborator: libsu's SuRandomAccessFile is a fake that only records whether it was closed (FakeSuFiles).
import com.topjohnwu.superuser.io.FakeSuFiles
import me.weishu.kernelsu.ui.webui.file.RandomAccessFileInterface
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRafCloseAllLeakTest {
    private val raf = RandomAccessFileInterface()

    init {
        FakeSuFiles.reset()
    }

    /** `ksu.io().RandomAccessFile().open(path, "rw")` from the page (JavaBridge thread); true when it got an id. */
    @Operation fun open(): Boolean = raf.open("/data/adb/modules/m/state.bin", "rw").isNotEmpty()

    /** `KsuIO.destroy()` when the WebUI is disposed (main thread). */
    @Operation fun closeAll() = raf.closeAll()

    /** Closes what is still registered, then counts the files that stay open. */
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
                    thread { actor(FindingRafCloseAllLeakTest::open) }
                    thread { actor(FindingRafCloseAllLeakTest::closeAll) }
                }
                post { actor(FindingRafCloseAllLeakTest::leaked) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
