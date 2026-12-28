// SkyWalking OAP 10.1.0 — DataCarrier.produce -> Channels.save -> ArrayBlockingQueueBuffer.save (IF_POSSIBLE: offer),
// drained by a manual consumer through QueueBuffer.obtain (ArrayBlockingQueue.drainTo).
// Since 9.7.0 this is the only buffer implementation of the OAP; it replaced the hand-written ring `Buffer`.
import org.apache.skywalking.oap.server.library.datacarrier.DataCarrier
import org.apache.skywalking.oap.server.library.datacarrier.buffer.BufferStrategy
import org.apache.skywalking.oap.server.library.datacarrier.buffer.Channels
import org.apache.skywalking.oap.server.library.datacarrier.consumer.ConsumerPool
import org.apache.skywalking.oap.server.library.datacarrier.consumer.IConsumer
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** An element with a non-final field: the queue has to hand it over to the consumer thread safely. */
class Payload { @JvmField var v: Int = 0 }

/**
 * A consumer pool without threads. DataCarrier keeps its channels private and hands them only to its driver,
 * so this is the public way for a test to drain them itself instead of starting the spinning consumer threads.
 */
class ManualPool<T> : ConsumerPool {
    @JvmField var channels: Channels<T>? = null

    @Suppress("UNCHECKED_CAST")
    override fun add(name: String?, channels: Channels<*>?, consumer: IConsumer<*>?) { this.channels = channels as Channels<T> }
    override fun isRunning(channels: Channels<*>?): Boolean = true
    override fun close(channels: Channels<*>?) {}
    override fun begin(channels: Channels<*>?) {}
}

class NoopConsumer<T> : IConsumer<T> {
    override fun consume(data: MutableList<T>?) {}
    override fun onError(data: MutableList<T>?, t: Throwable?) {}
}

// 30 x 3000 did not finish under the experimental checker within 400 s and 10 x 1000 not within 300 s
// (every offer/drainTo goes through the modelled ReentrantLock of the ArrayBlockingQueue), hence the small budget.
private fun carrierOptions() = LincheckSettings {
    modelChecking()
    scenarioGeneration {
        randomScenarios = 6
        invocationsPerScenario = 200
        threads = 2
        operationsPerThread = 2
        operationsBefore = 1
        operationsAfter = 1
    }
}

/** One channel of capacity 2: any thread produces, one consumer drains. */
@Param(name = "x", gen = IntGen::class, conf = "1:5")
class OapDataCarrierTest {
    private val pool = ManualPool<Payload>()
    private val carrier = DataCarrier<Payload>(1, 2, BufferStrategy.IF_POSSIBLE).also { it.consume(pool, NoopConsumer<Payload>()) }

    @Operation fun produce(@Param(name = "x") x: Int): Boolean {
        val p = Payload()
        p.v = x
        return carrier.produce(p)
    }

    @Operation(nonParallelGroup = "consumer") fun obtain(): List<Int?> {
        val drained = ArrayList<Payload?>()
        pool.channels!!.getBuffer(0).obtain(drained)
        return drained.map { it?.v }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(carrierOptions(), this::class.java)
    @Test fun sc() = carrierOptions().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = carrierOptions().model(Model.JMM).checkOrFail(this::class.java)
}
