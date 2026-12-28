// seata-discovery-core 2.6.0 — org.apache.seata.discovery.loadbalance.ConsistentHashLoadBalance:
// select(invokers, xid) returns an address that is not in `invokers` while another thread selects from a
// different address list.
//
// ConsistentHashSelectorWrapper.getSelector (ConsistentHashLoadBalance.java:81-91) rebuilds the cached selector
// under `synchronized (this)` in two volatile writes: `selector = new ConsistentHashSelector(invokers, ...)` (line 85)
// and then `this.invokers = new HashSet<>(invokers)` (line 86). A reader that does not take the lock compares its
// list with `this.invokers` (equals, lines 93-103) and then returns `selector` (line 90). When a rebuild falls between
// that comparison and that read, or the reader runs between lines 85 and 86, it gets the selector of the other list.
//
// Callers pass the current alive server list (AbstractNettyRemotingClient.loadBalance -> doSelect): the lists of two
// threads differ while the cluster membership changes. doSelect calls the balancer only for lists of more than one
// address (AbstractNettyRemotingClient.java:309-314), so both lists here have two servers: A = {1, 2} and, after
// server 2 left and server 3 joined, B = {1, 3}. For the xid "10.0.0.1:8091:9" (Seata xids are "ip:port:id") the
// selector of A gives 10.0.0.1:8091 and the selector of B gives 10.0.0.3:8091, a server that is not in A.
// The addresses are Strings instead of InetSocketAddress: the balancer is generic and only calls toString/equals/hashCode.
//
// The class reads VIRTUAL_NODES_NUM from the global ConfigurationFactory in its static initializer; the companion
// object loads it before the checker starts (tests/resources/registry.conf gives config.type = file).
//
// The selector's constructor runs a loop of 2 x VIRTUAL_NODES_NUM = 20 iterations; the classic checker by default
// forces a thread switch at the 10th loop iteration (GUIDE-RUN3 §6, open part of L24 (b)), which always switches the
// rebuilding thread out before line 85 and hides the race (out/logs/singleton-lists/*.classic.log). options() raises
// the loop heuristics for all checkers.
import org.apache.seata.discovery.loadbalance.ConsistentHashLoadBalance
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

const val CH_XID = "10.0.0.1:8091:9"

class FindingConsistentHashSelectTest {
    private var lb: ConsistentHashLoadBalance? = null
    private var listA: List<String>? = null
    private var listB: List<String>? = null

    @Operation fun setUp() {
        lb = ConsistentHashLoadBalance()
        listA = listOf("10.0.0.1:8091", "10.0.0.2:8091")
        listB = listOf("10.0.0.1:8091", "10.0.0.3:8091")
    }

    /** Select the TC for the transaction from the alive-server list A = {10.0.0.1, 10.0.0.2}. */
    @Operation fun selectA(): String = lb!!.select(listA!!, CH_XID)

    /** Select for the same transaction from the list B = {10.0.0.1, 10.0.0.3} (the membership changed). */
    @Operation fun selectB(): String = lb!!.select(listB!!, CH_XID)

    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 200 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                initial { actor(FindingConsistentHashSelectTest::setUp); actor(FindingConsistentHashSelectTest::selectA) }
                parallel {
                    thread { actor(FindingConsistentHashSelectTest::selectB) }
                    thread { actor(FindingConsistentHashSelectTest::selectA) }
                }
                post { actor(FindingConsistentHashSelectTest::selectA) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = ConsistentHashLoadBalance()
            warm.select(listOf("10.0.0.4:8091", "10.0.0.5:8091"), "10.0.0.4:8091:0")
            warm.select(listOf("10.0.0.4:8091", "10.0.0.6:8091"), "10.0.0.4:8091:0")
        }
    }
}
