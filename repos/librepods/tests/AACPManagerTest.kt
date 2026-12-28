// LibrePods @89356c08 — me.kavishdevar.librepods.bluetooth.AACPManager (bluetooth/AACPManager.kt), the state the app
// keeps for the AirPods' control commands: `controlCommandStatusList`, a plain ArrayList (lines 179-180), and
// `controlCommandListeners`, a plain LinkedHashMap of plain ArrayLists (lines 181-182).
//
// Two threads use them in the app. The AACP reader coroutine on Dispatchers.IO calls receivePacket for every packet
// (AirPodsService.kt:2744, 2792); receivePacket -> setControlCommandStatusValue iterates the status list (find, line 211)
// and the listener list (forEach, lines 221-223 and 460-463) and appends to the status list (line 224). The UI calls
// ControlCommandRepository (data/ControlCommandRepository.kt) from the view model: setValue -> sendControlCommand ->
// setControlCommandStatusValue (AirPodsViewModel.kt:373), observe -> registerControlCommandListener (line 402), getValue
// -> find over the status list (line 468). No lock, no concurrent collection, no thread confinement.
//
// Threading contract: none documented. One reader coroutine ("reader") and the main thread ("ui"), as in the app.
import me.kavishdevar.librepods.bluetooth.AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE
import me.kavishdevar.librepods.data.ControlCommandRepository
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "v", gen = IntGen::class, conf = "2:4")
class AACPManagerTest {
    private val aacp = connectedAacp()
    private val repo = ControlCommandRepository(aacp)

    /** The reader coroutine handles a LISTENING_MODE report from the AirPods (AirPodsService.kt:2792). */
    @Operation(nonParallelGroup = "reader")
    fun receive(@Param(name = "v") v: Int) = aacp.receivePacket(controlPacket(aacp, LISTENING_MODE, v))

    /** The user picks a listening mode (AirPodsViewModel.setControlCommandValue, line 373). */
    @Operation(nonParallelGroup = "ui")
    fun send(@Param(name = "v") v: Int) = repo.setValue(LISTENING_MODE, byteArrayOf(v.toByte()))

    /** A screen starts observing the listening mode (AirPodsViewModel.observeControl, line 402). */
    @Operation(nonParallelGroup = "ui")
    fun observe() {
        repo.observe(LISTENING_MODE) { }
    }

    /** The UI reads the listening mode (AirPodsViewModel.loadCurrentStatus, line 468). */
    @Operation(nonParallelGroup = "ui")
    fun mode(): Int? = repo.getValue(LISTENING_MODE)?.get(0)?.toInt()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(AACPManagerTest::receive, 3) }
                    thread { actor(AACPManagerTest::observe) }
                }
                post { actor(AACPManagerTest::mode) }
            }
            addCustomScenario {
                parallel {
                    thread { actor(AACPManagerTest::receive, 3) }
                    thread { actor(AACPManagerTest::mode) }
                }
                post { actor(AACPManagerTest::mode) }
            }
        }
    }

    /** The mature model checker: interleavings over real memory. */
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    /** The experimental (event-structure) checker under sequential consistency. */
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)

    /** The experimental checker under the relaxed Java memory model. */
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            // Loads every class the operations use (HexFormat, Formatter, the enums) outside the checker.
            val t = AACPManagerTest()
            t.receive(2); t.send(3); t.observe(); t.mode()
        }
    }
}
