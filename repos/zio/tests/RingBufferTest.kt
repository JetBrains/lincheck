// ZIO 2.1.27 — zio.internal.RingBuffer (RingBufferPow2, capacity 2), the bounded MPMC queue behind
// zio.Queue.bounded: `head`/`tail` are volatile longs, the elements live in a plain array and are published
// through an AtomicLongArray of sequence numbers written with lazySet.
// `offerAll` is left out here: it has its own tests (FindingRingBufferOfferAll*Test).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.*
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import zio.internal.MutableConcurrentQueue

@Param(name = "x", gen = IntGen::class, conf = "1:3")
class RingBufferTest {
    private val q = MutableConcurrentQueue.bounded<Int>(2)

    @Operation fun offer(@Param(name = "x") x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll(-1)
    @Operation fun pollUpTo2(): List<Int?> = chunkToList(q.pollUpTo(2))

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }
        // The store-buffering shape: the consumer's lazySet of a sequence number followed by its emptiness
        // check, against the producer's lazySet followed by its fullness check.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(RingBufferTest::offer, 1) }
                    parallel {
                        thread { actor(RingBufferTest::poll); actor(RingBufferTest::poll) }
                        thread { actor(RingBufferTest::offer, 2); actor(RingBufferTest::offer, 3) }
                    }
                }
            }
        }
        // The ring-buffer counterpart of FindingBoundedHubPollUpToTest: a bulk poll that meets a slot
        // which is still being published has to wait for it, not give up.
        .apply {
            scenarioGeneration {
                addCustomScenario {
                    initial { actor(RingBufferTest::offer, 1) }
                    parallel {
                        thread { actor(RingBufferTest::offer, 2) }
                        thread { actor(RingBufferTest::pollUpTo2) }
                    }
                }
            }
        }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
