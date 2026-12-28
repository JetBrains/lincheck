// KernelSU @fdd2012b — RandomAccessFileInterface (ui/webui/file/RandomAccessFileInterface.kt), the WebUI's registry of
// open random-access files (`ksu.io().RandomAccessFile()` in a module page): a ConcurrentHashMap from a random id to
// the open file (line 14). open() registers (lines 17-26), close(id) removes and closes (lines 188-194), closeAll()
// closes every registered file and then clears the map (lines 196-203); it runs when the WebUI is disposed
// (WebUIState.dispose -> WebViewInterface.destroy -> KsuIO.destroy, KsuIO.kt:43-47).
// Checked: a file that a page opened is either still registered (closable through its id) or closed.
// Collaborator: libsu's SuRandomAccessFile is a fake that only records whether it was closed (FakeSuFiles).
import com.topjohnwu.superuser.io.FakeSuFiles
import me.weishu.kernelsu.ui.webui.file.RandomAccessFileInterface
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class RandomAccessFileInterfaceTest {
    // KsuIO keeps one instance per process (KsuIO.kt:18); a fresh one per invocation here.
    private val raf = RandomAccessFileInterface()

    init {
        FakeSuFiles.reset()
    }

    /** The page opens a file (the JavaBridge thread); true when it got an id. */
    @Operation fun open(): Boolean = raf.open("/data/adb/modules/m/state.bin", "rw").isNotEmpty()

    /** The WebUI is disposed (main thread). */
    @Operation fun closeAll() = raf.closeAll()

    /** After the page is gone: closes what is still registered, then counts the files that stay open. */
    @Operation fun leaked(): Int {
        raf.closeAll()
        return FakeSuFiles.unclosed()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            // open while the WebUI closes
            addCustomScenario {
                parallel {
                    thread { actor(RandomAccessFileInterfaceTest::open) }
                    thread { actor(RandomAccessFileInterfaceTest::closeAll) }
                }
                post { actor(RandomAccessFileInterfaceTest::leaked) }
            }
            // the same, while closeAll() has a file to close
            addCustomScenario {
                initial { actor(RandomAccessFileInterfaceTest::open) }
                parallel {
                    thread { actor(RandomAccessFileInterfaceTest::open) }
                    thread { actor(RandomAccessFileInterfaceTest::closeAll) }
                }
                post { actor(RandomAccessFileInterfaceTest::leaked) }
            }
            // two opens against one closeAll
            addCustomScenario {
                parallel {
                    thread {
                        actor(RandomAccessFileInterfaceTest::open)
                        actor(RandomAccessFileInterfaceTest::open)
                    }
                    thread { actor(RandomAccessFileInterfaceTest::closeAll) }
                }
                post { actor(RandomAccessFileInterfaceTest::leaked) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
