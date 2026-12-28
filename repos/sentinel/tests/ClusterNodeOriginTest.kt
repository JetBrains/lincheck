// alibaba/Sentinel 1.8.10 — ClusterNode.getOrCreateOriginNode: double-checked locking over the plain
// (non-volatile) field `originCountMap`, a copy-on-write HashMap.
//
//   StatisticNode statisticNode = originCountMap.get(origin);        // ClusterNode.java:102, no lock
//   if (statisticNode == null) {
//       lock.lock();
//       ...
//           statisticNode = new StatisticNode();                     // :109, plain fields curThreadNum, rollingCounterInMinute
//           HashMap<String, StatisticNode> newMap = new HashMap<>(originCountMap.size() + 1);
//           newMap.putAll(originCountMap);
//           newMap.put(origin, statisticNode);
//           originCountMap = newMap;                                 // :113, plain write
//
// The scenario is what two requests of the same origin do on their way through the slot chain:
// ClusterBuilderSlot.entry calls getOrCreateOriginNode(origin) (ClusterBuilderSlot.java:100) and
// StatisticSlot.entry then calls increaseThreadNum() on the node it got (StatisticSlot.java:67).
import com.alibaba.csp.sentinel.node.ClusterNode
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ClusterNodeOriginTest {
    private val cluster = ClusterNode("res")

    @Operation fun enter() {
        val origin = cluster.getOrCreateOriginNode("app")
        origin.increaseThreadNum()
    }

    @Operation fun threads(): Int = cluster.getOrCreateOriginNode("app").curThreadNum()

    // Two requests of the origin "app" enter the resource at the same time; afterwards two threads are inside.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ClusterNodeOriginTest::enter) }
                    thread { actor(ClusterNodeOriginTest::enter) }
                }
                post { actor(ClusterNodeOriginTest::threads) }
            }
        }
    }

    // Runs the class initializers (LongAdder's VarHandles, the property classes) before the checker starts.
    private fun warmUp() { enter(); threads() }

    @Test fun classic() { warmUp(); Lincheck.runConcurrentTest(options(), this::class.java) }
    @Test fun sc() { warmUp(); options().model(Model.SC).checkOrFail(this::class.java) }
    @Test fun jmm() { warmUp(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
