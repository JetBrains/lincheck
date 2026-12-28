// LibrePods @89356c08 — AACPManager: the AirPods report a listening mode while the user picks another one.
// The reader coroutine runs receivePacket (AirPodsService.kt:2792) while the main thread runs
// ControlCommandRepository.setValue -> AACPManager.sendControlCommand (AirPodsViewModel.kt:373). Both run
// setControlCommandStatusValue (AACPManager.kt:214-229) on the same plain ArrayList: one iterates it in find (line 211)
// while the other appends to it (line 224).
import me.kavishdevar.librepods.bluetooth.AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE
import me.kavishdevar.librepods.data.ControlCommandRepository
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAACPReceiveSendTest {
    private val aacp = connectedAacp()
    private val repo = ControlCommandRepository(aacp)

    @Operation(nonParallelGroup = "reader")
    fun receive(v: Int) = aacp.receivePacket(controlPacket(aacp, LISTENING_MODE, v))

    @Operation(nonParallelGroup = "ui")
    fun send(v: Int) = repo.setValue(LISTENING_MODE, byteArrayOf(v.toByte()))

    @Operation(nonParallelGroup = "ui")
    fun mode(): Int? = repo.getValue(LISTENING_MODE)?.get(0)?.toInt()

    // The status list holds the ear-detection entry; the AirPods report mode 3 while the user picks mode 4.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingAACPReceiveSendTest::receive, 3) }
                    thread { actor(FindingAACPReceiveSendTest::send, 4) }
                }
                post { actor(FindingAACPReceiveSendTest::mode) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val t = FindingAACPReceiveSendTest()
            t.receive(2); t.send(3); t.mode()
        }
    }
}
