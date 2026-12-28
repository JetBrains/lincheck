// Undertow 2.4.4.Final — the Undertow-specific direct-removal API of io.undertow.util.FastConcurrentDirectDeque
// (offerLastAndReturnToken / removeToken), used the way Undertow uses it (LRUCache, DirectBufferCache,
// InMemorySessionManager): a FIFO queue, offers at the tail, polls at the head, removals by token anywhere.
// removeToken nulls the item with a CAS loop and then always unlinks the node, also when a poll took the item
// first (FastConcurrentDirectDeque.java:858-866), so a node can be unlinked twice concurrently.
// The deque starts as [2, 3, 4]; the tokens of these three nodes are taken in the constructor, so every
// removeToken(i) names the same node in the concurrent run and in the sequential specification.
// Queue mode only (no addFirst): with offers at one end the old peekFirst/pollFirst are linearizable,
// so a failure here would come from the token code.
import io.undertow.util.FastConcurrentDirectDeque
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "token", gen = IntGen::class, conf = "0:2")
@Param(name = "value", gen = IntGen::class, conf = "5:6")
class DirectDequeTokenTest {
    private val deque = FastConcurrentDirectDeque<Int>()
    private val token0: Any = deque.offerLastAndReturnToken(2)
    private val token1: Any = deque.offerLastAndReturnToken(3)
    private val token2: Any = deque.offerLastAndReturnToken(4)

    @Operation fun offer(@Param(name = "value") x: Int): Boolean = deque.offer(x)
    @Operation fun poll(): Int? = deque.poll()
    @Operation fun peek(): Int? = deque.peek()
    @Operation fun removeToken(@Param(name = "token") i: Int) =
        deque.removeToken(if (i == 0) token0 else if (i == 1) token1 else token2)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // An interior removal (node 3) racing with two polls that unlink the nodes around it.
            addCustomScenario {
                parallel {
                    thread { actor(DirectDequeTokenTest::removeToken, 1); actor(DirectDequeTokenTest::peek) }
                    thread { actor(DirectDequeTokenTest::poll); actor(DirectDequeTokenTest::poll) }
                }
                post { actor(DirectDequeTokenTest::poll) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
