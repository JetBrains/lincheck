// ThingsBoard master @03fddb46 — MqttOrderedAcknowledgementCtx (netty-mqtt): acknowledges received QoS 1/2 PUBLISH
// messages in the order they arrived, whatever order their handlers finish in. The event loop appends a wrapper to a
// ConcurrentLinkedQueue (addMsgId, lines 37-47); a handler's callback marks its wrapper acked (volatile) and then
// drains the acked prefix of the queue under ReentrantLock.tryLock(); a thread that cannot get the lock leaves the
// work to the holder, which re-checks the head after unlocking (tryProcess, lines 60-81). Flag-then-check protocol.
// Callbacks run on arbitrary threads (MqttChannelHandler.java:293-302, 322-334); addMsgId runs on the event loop.
// Three messages are received before the scenario, a fourth by receive(). sendAck = false: the test watches the queue
// instead of a Channel. Checked after the scenario: the queue holds exactly the received messages from the first
// unacknowledged one on (an acknowledged head left in the queue would never be sent).
import io.netty.handler.codec.mqtt.MqttMessageType
import io.netty.handler.codec.mqtt.MqttVersion
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.thingsboard.mqtt.MqttOrderedAcknowledgementCtx
import org.thingsboard.mqtt.MqttOrderedAcknowledgementCtx.MqttMsgWrapper
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicIntegerArray
import java.util.concurrent.atomic.AtomicReferenceArray

@Param(name = "m", gen = IntGen::class, conf = "0:3")
class MqttOrderedAcknowledgementCtxTest {
    companion object {
        init {
            val ctx = MqttOrderedAcknowledgementCtx("warm-up", MqttVersion.MQTT_3_1_1, MqttMessageType.PUBACK)
            ctx.ack(null, ctx.addMsgId(7), 0, false)
        }
    }

    private val ctx = MqttOrderedAcknowledgementCtx("client", MqttVersion.MQTT_3_1_1, MqttMessageType.PUBACK)
    private val received = AtomicReferenceArray<MqttMsgWrapper?>(4)
    private val acked = AtomicIntegerArray(4)
    private val fourthReceived = AtomicBoolean()

    init {
        for (m in 0 until 3) received.set(m, ctx.addMsgId(m + 2)) // packet ids 2, 3, 4
    }

    /** The event loop receives the fourth message (packet id 5). */
    @Operation(nonParallelGroup = "eventLoop") fun receive() {
        if (fourthReceived.compareAndSet(false, true)) received.set(3, ctx.addMsgId(5))
    }

    /** The handler of message [m] finishes: its callback acks it once (MqttChannelHandler.processPubAck). */
    @Operation fun ack(@Param(name = "m") m: Int) {
        val wrapper = received.get(m) ?: return
        if (acked.getAndIncrement(m) == 0) ctx.ack(null, wrapper, 0, false)
    }

    @Validate fun ackedPrefixDrained() {
        val expected = StringBuilder()
        var m = 0
        while (m < 4 && received.get(m) != null && acked.get(m) > 0) m++
        while (m < 4 && received.get(m) != null) { expected.append(m + 2).append(' '); m++ }
        val actual = StringBuilder()
        for (w in ctx.receivedMsgQueue) actual.append(w.id).append(' ')
        check(expected.toString() == actual.toString()) { "queue holds [${actual.toString().trim()}], expected [${expected.toString().trim()}]" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
