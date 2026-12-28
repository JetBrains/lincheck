// Netty 4.2.21.Final — io.netty.util.concurrent.MpscIntQueue (MpscAtomicIntegerArrayQueue, new in 4.2).
// Contract (interface Javadoc): "A multi-producer (concurrent and thread-safe offer and fill),
// single-consumer (single-threaded poll and drain) queue of primitive integers."
// The producer limit, the elements and the consumer index are all published with lazySet.
// Left out: size()/isEmpty() ("inherently racy and the result may be out of date"), weakPeekReduce
// ("weakly consistent"), and fill() together with drain(): fill claims its slots with one CAS and stores them
// one by one, and drain is only documented to remove "up to the given limit of elements".
import io.netty.util.concurrent.MpscIntQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "v", gen = IntGen::class, conf = "1:3")
class MpscIntQueueTest {
    companion object { init { NettyWarmUp.touch() } }

    // Capacity 2, "empty" value -1.
    private val q = MpscIntQueue.create(2, -1)

    @Operation fun offer(@Param(name = "v") v: Int): Boolean = q.offer(v)
    @Operation(nonParallelGroup = "consumer") fun poll(): Int = q.poll()
    @Operation(nonParallelGroup = "consumer") fun drain(): List<Int> {
        val out = ArrayList<Int>(2)
        q.drain(2) { out.add(it) }
        return out
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 30
            invocationsPerScenario = 3000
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

// fill() with poll(): the producer side of fill is one CAS on the producer index followed by lazySet stores.
@Param(name = "v", gen = IntGen::class, conf = "1:3")
class MpscIntQueueFillTest {
    companion object { init { NettyWarmUp.touch() } }

    private val q = MpscIntQueue.create(2, -1)

    @Operation fun offer(@Param(name = "v") v: Int): Boolean = q.offer(v)
    @Operation fun fill(@Param(name = "v") v: Int): Int = q.fill(2) { v }
    @Operation(nonParallelGroup = "consumer") fun poll(): Int = q.poll()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 20
            invocationsPerScenario = 3000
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
