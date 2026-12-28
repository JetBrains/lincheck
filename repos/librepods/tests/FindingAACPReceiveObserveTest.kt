// LibrePods @89356c08 — AACPManager: a screen starts observing the listening mode while the AirPods report one.
// The reader coroutine runs receivePacket (AirPodsService.kt:2792), whose setControlCommandStatusValue iterates the
// listener list of the identifier (AACPManager.kt:221-223, a plain ArrayList inside a plain LinkedHashMap); the main
// thread runs ControlCommandRepository.observe -> registerControlCommandListener (AirPodsViewModel.kt:402,
// AACPManager.kt:270-274), which appends to that list. No lock.
//
// The first listener is registered in the initial part of the scenario, not in the constructor: an enum key put into
// a HashMap outside the analysed code is not found inside it (tool gap G1 in RESULT.md).
import me.kavishdevar.librepods.bluetooth.AACPManager.Companion.ControlCommandIdentifiers.LISTENING_MODE
import me.kavishdevar.librepods.data.ControlCommandRepository
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingAACPReceiveObserveTest {
    private val aacp = connectedAacp()
    private val repo = ControlCommandRepository(aacp)

    @Operation(nonParallelGroup = "reader")
    fun receive(v: Int) = aacp.receivePacket(controlPacket(aacp, LISTENING_MODE, v))

    @Operation(nonParallelGroup = "ui")
    fun observe() {
        repo.observe(LISTENING_MODE) { }
    }

    @Operation(nonParallelGroup = "ui")
    fun mode(): Int? = repo.getValue(LISTENING_MODE)?.get(0)?.toInt()

    // One screen observes the listening mode; the AirPods report mode 3 while a second screen starts observing it.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                initial { actor(FindingAACPReceiveObserveTest::observe) }
                parallel {
                    thread { actor(FindingAACPReceiveObserveTest::receive, 3) }
                    thread { actor(FindingAACPReceiveObserveTest::observe) }
                }
                post { actor(FindingAACPReceiveObserveTest::mode) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val t = FindingAACPReceiveObserveTest()
            t.observe(); t.receive(2); t.mode()
        }
    }
}
