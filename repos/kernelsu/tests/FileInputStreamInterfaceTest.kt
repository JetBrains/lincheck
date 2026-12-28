// KernelSU @fdd2012b — FileInputStreamInterface (ui/webui/file/FileInputStreamInterface.kt), the WebUI's input streams
// (`ksu.io().FileInputStream()`), registered in the static ConcurrentHashMap KsuIO.openInputStreams (KsuIO.kt:13).
// Unlike RandomAccessFileInterface, its closeAll() never clears the map: it takes one entry at a time, removes it with
// remove(id, stream) and closes it, until the map is empty (lines 63-75). FileOutputStreamInterface.closeAll is the
// same loop (FileOutputStreamInterface.kt:59-71); it is not run: its open() builds a java.io.File (SuFile), and Lincheck
// answers calls into java.io.FileSystem with "File operations are not supported" (DeterministicFileMethodDescriptor.kt).
// Checked, as for RandomAccessFileInterface: a stream that a page opened is either still registered or closed.
// Collaborator: libsu's SuFileInputStream hands out fake streams that only record whether they were closed.
import com.topjohnwu.superuser.io.FakeSuFiles
import me.weishu.kernelsu.ui.webui.file.FileInputStreamInterface
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FileInputStreamInterfaceTest {
    // Stateless; the streams live in the static KsuIO.openInputStreams, which leaked() empties at the end.
    private val fis = FileInputStreamInterface()

    init {
        KsuIOWarmUp.ensure()
        FakeSuFiles.reset()
    }

    /** The page opens a stream (the JavaBridge thread); true when it got an id. */
    @Operation fun open(): Boolean = fis.open("/data/adb/modules/m/config.json").isNotEmpty()

    /** The WebUI is disposed: KsuIO.destroy (main thread). */
    @Operation fun closeAll() = fis.closeAll()

    /** After the page is gone: closes what is still registered, then counts the streams that stay open. */
    @Operation fun leaked(): Int {
        fis.closeAll()
        return FakeSuFiles.unclosed()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 500
            addCustomScenario {
                parallel {
                    thread { actor(FileInputStreamInterfaceTest::open) }
                    thread { actor(FileInputStreamInterfaceTest::closeAll) }
                }
                post { actor(FileInputStreamInterfaceTest::leaked) }
            }
            addCustomScenario {
                initial { actor(FileInputStreamInterfaceTest::open) }
                parallel {
                    thread { actor(FileInputStreamInterfaceTest::open) }
                    thread { actor(FileInputStreamInterfaceTest::closeAll) }
                }
                post { actor(FileInputStreamInterfaceTest::leaked) }
            }
            addCustomScenario {
                parallel {
                    thread {
                        actor(FileInputStreamInterfaceTest::open)
                        actor(FileInputStreamInterfaceTest::open)
                    }
                    thread { actor(FileInputStreamInterfaceTest::closeAll) }
                }
                post { actor(FileInputStreamInterfaceTest::leaked) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
