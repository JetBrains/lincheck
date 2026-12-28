// LibrePods @89356c08 — me.kavishdevar.librepods.bluetooth.ATTManagerv2 (bluetooth/ATTManager.kt), the client of the
// AirPods' ATT server (hearing aid, transparency and loud-sound-reduction settings). A request writes its PDU under
// `synchronized(output)` (lines 93-96, 124-127) and then waits for the response in a LinkedBlockingQueue chosen by the
// response opcode alone (waitForResponse, lines 202-210); the reader thread puts every PDU it reads into the queue of
// its opcode (lines 176-177). Nothing ties a response to the request that caused it.
//
// Litmus: two threads read two different characteristics at the same time. Each must get its own value:
// "TRANSPARENCY=11 HEARING_AID=22". The fake AirPods (FakeAttDevice) answer in wire order, as an ATT server does.
import me.kavishdevar.librepods.bluetooth.ATTHandles
import me.kavishdevar.librepods.bluetooth.ATTManagerv2
import me.kavishdevar.librepods.bluetooth.BluetoothConnectionManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

private const val EXPECTED_READS = "TRANSPARENCY=11 HEARING_AID=22"

fun concurrentReads(): String {
    val device = FakeAttDevice()
    BluetoothConnectionManager.attSocket = device.socket()
    val att = ATTManagerv2()
    att.startReader()
    val reader = readerOf(att)
    var hearing: ByteArray? = null
    val other = thread { hearing = att.readCharacteristic(ATTHandles.HEARING_AID) }
    val transparency = att.readCharacteristic(ATTHandles.TRANSPARENCY)
    other.join()
    device.hangUp()
    reader.join()
    return "TRANSPARENCY=${hex(transparency)} HEARING_AID=${hex(hearing)}"
}

class ATTConcurrentReadsTest {
    private fun verify(label: String, e: Exploration<String>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.distinctValues == setOf(EXPECTED_READS)) { "$label: outcomes ${e.distinctValues}" }
    }

    private fun litmus(): String {
        val seen = concurrentReads()
        check(seen == EXPECTED_READS) { "outcome $seen" }
        return seen
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 2000, stopOnException = true) { litmus() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 2000, stopOnException = true) { litmus() })
    @Test fun classic() = Lincheck.runConcurrentTest(1000) { litmus() }

    companion object {
        init {
            concurrentReads() // loads every class outside the checker
        }
    }
}
