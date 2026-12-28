// druid 1.2.28 — com.alibaba.druid.support.http.stat.WebAppStat: the session statistics live in an LRUCache
// (a LinkedHashMap, LRUCache.java:21) guarded by a ReentrantReadWriteLock (WebAppStat.java:64-66). reset() iterates
// the map and clears it while holding only the *read* lock (lines 151-160), so two resets (or a reset and the
// session list of the monitoring page, getSessionStatDataList, lines 501-520) run inside the map at the same time:
// the clear() of one invalidates the other's iterator, which throws ConcurrentModificationException.
// reset() is reached from the StatViewServlet's "/reset-all.json" (DruidStatService.java:85-86 ->
// DruidStatManagerFacade.resetAll -> WebAppStatManager.resetStat).
import com.alibaba.druid.support.http.stat.WebAppStat
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingWebAppStatResetTest {
    private val stat = WebAppStat("/hunt").also {
        it.getSessionStat("s2", true)
        it.getSessionStat("s3", true)
    }

    /** Resets the statistics; reports an exception instead of throwing it. */
    @Operation fun reset(): String = try {
        stat.reset()
        "ok"
    } catch (e: Throwable) {
        e.javaClass.simpleName
    }

    /** Whether the statistics of session s2 are still there. */
    @Operation fun hasSession(): Boolean = stat.getSessionStat("s2") != null

    // Two sessions recorded; two resets at the same time. Sequentially both return ok and the session is gone.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            addCustomScenario {
                parallel {
                    thread { actor(FindingWebAppStatResetTest::reset) }
                    thread { actor(FindingWebAppStatResetTest::reset) }
                }
                post { actor(FindingWebAppStatResetTest::hasSession) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
