// xuxueli/xxl-job @ 693d276 — ExecutorRouteLRU (xxl-job-admin): two triggers of the same job routed at the same time
// share one access-ordered LinkedHashMap without a lock; one route() can throw ConcurrentModificationException
// (or return null), so the trigger fails.
//
// The router is the singleton of ExecutorRouteStrategyEnum.LEAST_RECENTLY_USED (ExecutorRouteStrategyEnum.java:17),
// called by every thread of the admin's trigger pools (JobTrigger.java:181). Its per-job maps live in a static
// ConcurrentHashMap (ExecutorRouteLRU.java:28), but each per-job map is a plain LinkedHashMap with accessOrder = true
// (line 47) that route() reads, iterates and changes (lines 52-72); with access order, the get() of line 72 moves
// the entry to the end of the map.
import com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLRU
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRouteLruTest {
    private val router = ExecutorRouteLRU()
    private val addresses: List<String> = java.util.List.of("e1", "e2")

    init { resetLruRouter() }

    /**
     * A trigger of job 2 is routed over the two online executors (JobTrigger.java:181 → ExecutorRouteLRU.java:76, 78 → line 31);
     * `ok` when it gets one of them.
     */
    @Operation
    fun route(): String = try {
        routeOutcome(router.route(JOB_ID, addresses), addresses)
    } catch (e: Throwable) {
        e.javaClass.simpleName
    }

    // The job was routed once before; then two of its triggers are routed at the same time.
    // Sequentially every route() returns ok.
    private fun options(): LincheckSettings {
        warmUp()
        return LincheckSettings {
            modelChecking {
                loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
            }
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 5000
                minimizeFailedScenario = false
                addCustomScenario {
                    initial { actor(FindingRouteLruTest::route) }
                    parallel {
                        thread { actor(FindingRouteLruTest::route) }
                        thread { actor(FindingRouteLruTest::route) }
                    }
                    post { actor(FindingRouteLruTest::route) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
