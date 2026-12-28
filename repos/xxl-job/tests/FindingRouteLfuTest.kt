// xuxueli/xxl-job @ 693d276 — ExecutorRouteLFU (xxl-job-admin): the first two triggers of a job routed at the same
// time fill one plain HashMap without a lock; one route() can see the map empty and throw
// IndexOutOfBoundsException, so the trigger fails.
//
// The router is the singleton of ExecutorRouteStrategyEnum.LEAST_FREQUENTLY_USED (ExecutorRouteStrategyEnum.java:16),
// called by every thread of the admin's trigger pools (JobTrigger.java:181). Its per-job maps live in a static
// ConcurrentHashMap (ExecutorRouteLFU.java:26), but each per-job map is a plain HashMap (line 40) that route() fills
// (lines 45-49), copies into a list (line 64) and takes the first element of (line 67).
import com.xxl.job.admin.business.scheduler.route.strategy.ExecutorRouteLFU
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingRouteLfuTest {
    private val router = ExecutorRouteLFU()
    // One online executor: the random start count of line 47 is then always 0.
    private val addresses: List<String> = java.util.List.of("e1")

    init { resetLfuRouter() }

    /**
     * A trigger of job 2 is routed over the online executors (JobTrigger.java:181 → ExecutorRouteLFU.java:74, 76 →
     * line 29); `ok` when it gets one of them.
     */
    @Operation
    fun route(): String = try {
        routeOutcome(router.route(JOB_ID, addresses), addresses)
    } catch (e: Throwable) {
        e.javaClass.simpleName
    }

    // The job has no LFU map yet (a new job, or the first trigger after the daily clear of lines 32-35); two of its
    // triggers are routed at the same time. Sequentially every route() returns ok.
    private fun options(): LincheckSettings {
        warmUp()
        return LincheckSettings {
            modelChecking {
                loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 100 }
            }
            scenarioGeneration {
                randomScenarios = 0
                invocationsPerScenario = 10000
                minimizeFailedScenario = false
                addCustomScenario {
                    parallel {
                        thread { actor(FindingRouteLfuTest::route) }
                        thread { actor(FindingRouteLfuTest::route) }
                    }
                    post { actor(FindingRouteLfuTest::route) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
