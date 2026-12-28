// Shared fixtures of the druid tests: a DruidDataSource on a private MockDriver, built without background threads.
import com.alibaba.druid.mock.MockConnection
import com.alibaba.druid.mock.MockDriver
import com.alibaba.druid.pool.DruidDataSource
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.Callable
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.logging.Level
import java.util.logging.Logger

/**
 * A scheduler that never runs anything. Given to the pool as its create and destroy scheduler, it keeps
 * `DruidDataSource.init()` from starting the `CreateConnectionThread` and `DestroyConnectionThread`
 * (`createAndStartCreatorThread`, `createAndStartDestroyThread`), so the test is the only source of activity.
 * The pool would submit a create task only when a borrower finds it empty; the tests never let that happen.
 */
class NoopScheduler : AbstractExecutorService(), ScheduledExecutorService {
    override fun execute(command: Runnable) {}
    override fun shutdown() {}
    override fun shutdownNow(): MutableList<Runnable> = ArrayList()
    override fun isShutdown() = false
    override fun isTerminated() = false
    override fun awaitTermination(timeout: Long, unit: TimeUnit) = true
    override fun schedule(command: Runnable, delay: Long, unit: TimeUnit): ScheduledFuture<*>? = null
    override fun <V : Any?> schedule(callable: Callable<V>, delay: Long, unit: TimeUnit): ScheduledFuture<V>? = null
    override fun scheduleAtFixedRate(command: Runnable, initialDelay: Long, period: Long, unit: TimeUnit): ScheduledFuture<*>? = null
    override fun scheduleWithFixedDelay(command: Runnable, initialDelay: Long, delay: Long, unit: TimeUnit): ScheduledFuture<*>? = null
}

object DruidFixtures {
    // druid logs through java.util.logging when no other backend is on the classpath; the root logger is held by
    // the LogManager, so this level stays in force. Logging is not part of any tested behaviour.
    private val root: Logger = Logger.getLogger("").also { it.level = Level.OFF }

    /**
     * A pool of [initial] physical connections (all idle), at most [max] connections, minIdle 0, created by
     * `init()` with the private [driver]. Runs in the test class constructor, which Lincheck does not analyse.
     */
    fun newPool(driver: MockDriver, initial: Int, max: Int): DruidDataSource {
        check(root.level == Level.OFF)
        val ds = DruidDataSource()
        ds.setDriver(driver)
        ds.setUrl("jdbc:mock:hunt")
        ds.setMaxActive(max)
        ds.setInitialSize(initial)
        ds.setMinIdle(0)
        ds.setTestWhileIdle(false)
        ds.setLoadSpifilterSkip(true)
        ds.setCreateScheduler(NoopScheduler())
        ds.setDestroyScheduler(NoopScheduler())
        ds.init()
        // init() registers one JMX bean per data source; drop it so thousands of invocations do not pile them up.
        ds.unregisterMbean()
        return ds
    }

    /** The raw connections the driver has opened and not yet closed, in the order they were opened. */
    fun rawConnections(driver: MockDriver): Array<MockConnection> = driver.connections.toTypedArray()
}
