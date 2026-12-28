// LibrePods @89356c08 (an Android app, not published) — shared fakes of the tests.
//
// The tested files are copied unmodified under kotlin-src/ (AACPManager.kt, ATTManager.kt, BluetoothConnectionManager.kt,
// ControlCommandRepository.kt, AirPods.kt, CustomEq.kt). The Android classes they touch are stubs under java-src/:
// android.util.Log (prints nothing) and android.bluetooth.BluetoothSocket (a connected socket over the streams below).
import android.bluetooth.BluetoothSocket
import me.kavishdevar.librepods.bluetooth.AACPManager
import me.kavishdevar.librepods.bluetooth.AACPManager.Companion.ControlCommandIdentifiers
import me.kavishdevar.librepods.bluetooth.ATTManagerv2
import me.kavishdevar.librepods.bluetooth.BluetoothConnectionManager
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.Field
import java.util.concurrent.LinkedBlockingQueue

/**
 * The AirPods' ATT server behind a fake L2CAP socket.
 *
 * It answers every request at the moment the phone writes it, so responses leave in the order the requests reached the
 * wire (ATTManagerv2 writes each PDU inside `synchronized(output)`, ATTManager.kt:93 and :124). Each `read` returns one
 * packet, as reads of an L2CAP (SEQPACKET) socket do. Handles: 0x18 TRANSPARENCY = 11, 0x2A HEARING_AID = 22.
 */
class FakeAttDevice {
    private val toPhone = LinkedBlockingQueue<ByteArray>()

    /** Characteristic values stored on the AirPods, by handle. Written only inside the phone's output lock. */
    val values = HashMap<Int, ByteArray>()

    /** Number of `read` calls made on the socket's input stream (only ATTManagerv2's reader thread reads). */
    var reads = 0

    init {
        values[0x18] = byteArrayOf(0x11)
        values[0x2A] = byteArrayOf(0x22)
    }

    private val input: InputStream = object : InputStream() {
        override fun read(): Int = throw UnsupportedOperationException("ATTManagerv2 reads whole packets")
        override fun read(b: ByteArray): Int {
            reads++
            val packet = toPhone.take()
            if (packet.size == 0) return -1 // the link went down
            System.arraycopy(packet, 0, b, 0, packet.size)
            return packet.size
        }
    }

    private val output: OutputStream = object : OutputStream() {
        override fun write(b: Int): Unit = throw UnsupportedOperationException("ATTManagerv2 writes whole PDUs")
        override fun write(b: ByteArray) {
            val handle = b[1].toInt() and 0xFF
            when (b[0].toInt()) {
                0x0A -> { // Read Request -> Read Response (0x0B) with the stored value
                    val value = values[handle]!!
                    val rsp = ByteArray(1 + value.size)
                    rsp[0] = 0x0B
                    System.arraycopy(value, 0, rsp, 1, value.size)
                    toPhone.offer(rsp)
                }
                0x12 -> { // Write Request -> store the value, Write Response (0x13)
                    val value = ByteArray(b.size - 3)
                    System.arraycopy(b, 3, value, 0, value.size)
                    values[handle] = value
                    toPhone.offer(byteArrayOf(0x13))
                }
            }
        }
    }

    fun socket(): BluetoothSocket = BluetoothSocket(input, output)

    /** The link goes down: the reader's next `read` returns -1 and its loop ends (ATTManager.kt:166-168). */
    fun hangUp() {
        toPhone.offer(ByteArray(0))
    }
}

private val READER_THREAD: Field =
    ATTManagerv2::class.java.getDeclaredField("readerThread").apply { isAccessible = true }

/** The reader thread that [ATTManagerv2.startReader] stored in its private field (ATTManager.kt:54). */
fun readerOf(att: ATTManagerv2): Thread = READER_THREAD.get(att) as Thread

fun hex(b: ByteArray?): String {
    if (b == null) return "null"
    val digits = "0123456789ABCDEF"
    val sb = StringBuilder()
    for (x in b) {
        val v = x.toInt() and 0xFF
        sb.append(digits[v shr 4]).append(digits[v and 15])
    }
    return sb.toString()
}

/** A control-command report as the AirPods send it: 04 00 04 00 09 00 <id> <value> 00 00 00. */
fun controlPacket(aacp: AACPManager, id: ControlCommandIdentifiers, value: Int): ByteArray =
    aacp.createDataPacket(aacp.createControlCommandPacket(id.value, byteArrayOf(value.toByte())))

/**
 * An AACPManager in the state of a live connection: the AACP socket is connected (writes go nowhere), the AirPods have
 * reported their ear-detection setting, and the UI observes the listening mode (AirPodsViewModel.observeAACP).
 */
fun connectedAacp(): AACPManager {
    BluetoothConnectionManager.aacpSocket = BluetoothSocket(InputStream.nullInputStream(), OutputStream.nullOutputStream())
    val aacp = AACPManager()
    aacp.receivePacket(controlPacket(aacp, ControlCommandIdentifiers.EAR_DETECTION_CONFIG, 1))
    aacp.registerControlCommandListener(ControlCommandIdentifiers.LISTENING_MODE, object : AACPManager.ControlCommandListener {
        override fun onControlCommandReceived(controlCommand: AACPManager.ControlCommand) {}
    })
    return aacp
}
