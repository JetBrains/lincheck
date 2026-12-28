// Conversant Disruptor 1.2.21 — MultithreadConcurrentQueue.poll(): a consumer that trusts the plain `tailCache`
// written by another consumer can claim a slot whose element it cannot see yet.
import com.conversantmedia.util.concurrent.MultithreadConcurrentQueue
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingTailCacheRelayTest {
    private val q = MultithreadConcurrentQueue<Int>(2)

    @Operation fun offer(x: Int): Boolean = q.offer(x)
    @Operation fun poll(): Int? = q.poll()

    // One producer and two consumers; the post part polls once more. The offered element must come out exactly once.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingTailCacheRelayTest::offer, 1) }
                    thread { actor(FindingTailCacheRelayTest::poll) }
                    thread { actor(FindingTailCacheRelayTest::poll) }
                }
                post { actor(FindingTailCacheRelayTest::poll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object { init { ConversantWarmUp.ensure() } }
}
