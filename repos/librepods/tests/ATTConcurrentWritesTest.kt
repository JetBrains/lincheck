// LibrePods @89356c08 — ATTManagerv2.writeCharacteristic(handle, data) (bluetooth/ATTManager.kt:114-117) stores the
// value in its cache `characteristicList` (a plain LinkedHashMap, line 42) at line 115, and only then sends it
// (lines 119-127, the PDU written under `synchronized(output)`). getCharacteristic answers from that cache whenever it
// holds a value (lines 81-86), and the UI loads its state from it (AirPodsViewModel.loadATT, lines 665-679).
// The app writes from a new Dispatchers.IO coroutine per change (AirPodsViewModel.setATTCharacteristicValue, 656-662).
//
// Litmus: the transparency settings hold 01 (cache and AirPods); two writes of the same characteristic overlap.
// Afterwards the cache must hold what the AirPods hold: "cache=02 device=02" or "cache=03 device=03".
import me.kavishdevar.librepods.bluetooth.ATTHandles
import me.kavishdevar.librepods.bluetooth.ATTManagerv2
import me.kavishdevar.librepods.bluetooth.BluetoothConnectionManager
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

private val EXPECTED_WRITES = setOf("cache=02 device=02", "cache=03 device=03")

fun concurrentWrites(): String {
    val device = FakeAttDevice()
    device.values[0x18] = byteArrayOf(0x01)
    BluetoothConnectionManager.attSocket = device.socket()
    val att = ATTManagerv2()
    // The state writeCharacteristic(TRANSPARENCY, 01) leaves behind (line 115), without its round trip.
    att.characteristicList[ATTHandles.TRANSPARENCY] = byteArrayOf(0x01)
    att.startReader()
    val reader = readerOf(att)
    val other = thread { att.writeCharacteristic(ATTHandles.TRANSPARENCY, byteArrayOf(0x03)) }
    att.writeCharacteristic(ATTHandles.TRANSPARENCY, byteArrayOf(0x02))
    other.join()
    device.hangUp()
    reader.join()
    return "cache=${hex(att.characteristicList[ATTHandles.TRANSPARENCY])} device=${hex(device.values[0x18])}"
}

class ATTConcurrentWritesTest {
    private fun verify(label: String, e: Exploration<String>) {
        println("$label: $e")
        println(e.stats)
        check(e.failure == null && e.exceptions.isEmpty()) { "$label: failure or exception" }
        check(EXPECTED_WRITES.containsAll(e.distinctValues)) { "$label: outcomes ${e.distinctValues}" }
    }

    private fun litmus(): String {
        val seen = concurrentWrites()
        check(seen in EXPECTED_WRITES) { "outcome $seen" }
        return seen
    }

    @Test fun sc() = verify("sc", explore(Model.SC, invocations = 2000, stopOnException = true) { litmus() })
    @Test fun jmm() = verify("jmm", explore(Model.JMM, invocations = 2000, stopOnException = true) { litmus() })
    @Test fun classic() = Lincheck.runConcurrentTest(1000) { litmus() }

    companion object {
        init {
            concurrentWrites() // loads every class outside the checker
        }
    }
}
