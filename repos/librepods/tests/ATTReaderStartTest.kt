// LibrePods @89356c08 — ATTManagerv2's reader thread. startReader (bluetooth/ATTManager.kt:51-65) starts a thread whose
// first step reads the global socket field BluetoothConnectionManager.attSocket (line 154, a plain static field,
// BluetoothConnectionManager.kt:29) and stops for good if it is null (lines 154-158). AirPodsService.connectToSocket
// calls startReader (AirPodsService.kt:2666) before it stores the new socket in that field (line 2673), and the field is
// null before the first connection and after every disconnect (AirPodsService.kt:701, 2882).
//
// Litmus: the call order of connectToSocket for the ATT socket (lines 2666 and 2673 copied into the test, since the
// Android service cannot be built). The reader must end up reading the new socket: "reader served the socket".
// "reader stopped" means the ATT reader is gone for this connection: no response or notification is ever read.
import me.kavishdevar.librepods.bluetooth.ATTManagerv2
import me.kavishdevar.librepods.bluetooth.BluetoothConnectionManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

private const val EXPECTED_START = "reader served the socket"

fun connectOrder(): String {
    BluetoothConnectionManager.attSocket = null      // no ATT socket yet (first connection, or after a disconnect)
    val device = FakeAttDevice()
    val socket = device.socket()                     // the connected ATT socket (AirPodsService.kt:2655-2663)
    val att = ATTManagerv2()
    att.startReader()                                // AirPodsService.kt:2666
    BluetoothConnectionManager.attSocket = socket    // AirPodsService.kt:2673
    val reader = readerOf(att)
    device.hangUp()
    reader.join()
    return if (device.reads > 0) EXPECTED_START else "reader stopped before the socket was published"
}

class ATTReaderStartTest {
    private fun verify(label: String, e: Exploration<String>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(e.distinctValues == setOf(EXPECTED_START)) { "$label: outcomes ${e.distinctValues}" }
    }

    private fun litmus(): String {
        val seen = connectOrder()
        check(seen == EXPECTED_START) { "outcome $seen" }
        return seen
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 2000, stopOnException = true) { litmus() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 2000, stopOnException = true) { litmus() })
    @Test fun classic() = Lincheck.runConcurrentTest(1000) { litmus() }

    companion object {
        init {
            connectOrder() // loads every class outside the checker
        }
    }
}
