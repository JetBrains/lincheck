// Verifier's variant of F1 (FindingShrinkSharedArrayTest): the first shrink is the pool's own DestroyTask, the job that
// DestroyConnectionThread runs every timeBetweenEvictionRunsMillis (DruidDataSource.java:2878, 2893), and the second is
// the public shrink() (JMX operation DruidDataSourceMBean.shrink, application code). The test asserts only that
// DestroyTask.run() returns normally: DestroyConnectionThread.run catches nothing but InterruptedException
// (lines 2860-2881), so an exception out of DestroyTask.run() ends the destroy thread for good.
//
// Pool: two physical connections, minIdle 0. The constructor's thread borrows one (`borrowed`) and returns the other
// with a last-active time far in the past, so the destroy task's shrink(true, false) evicts it on its idle time
// (lines 3114-3124). Inside the analysed code System.currentTimeMillis() is the constant 1337, outside it the real
// clock; the idle time is above minEvictableIdleTimeMillis (30 minutes) under both.
import com.alibaba.druid.mock.MockDriver
import com.alibaba.druid.pool.DruidDataSource
import com.alibaba.druid.pool.DruidPooledConnection
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingShrinkDestroyTaskTest {
    private val driver = MockDriver()
    private val ds = DruidFixtures.newPool(driver, initial = 2, max = 4)
    private val borrowed: DruidPooledConnection
    private val destroyTask: DruidDataSource.DestroyTask

    init {
        val idle = ds.getConnection()
        borrowed = ds.getConnection()
        val idleHolder = idle.connectionHolder
        idle.close()
        idleHolder.setLastActiveTimeMillis(-1_000_000_000_000L)
        destroyTask = ds.DestroyTask()
    }

    /** One run of the destroy thread's job; reports an exception instead of throwing it. */
    @Operation fun destroyTask(): String = try {
        destroyTask.run()
        "ok"
    } catch (e: Throwable) {
        e.javaClass.simpleName
    }

    /** Returns the borrowed connection to the pool. */
    @Operation fun close() = borrowed.close()

    /** The public shrink(); its own outcome is checked by FindingShrinkSharedArrayTest, so it is not reported here. */
    @Operation fun shrink() {
        try {
            ds.shrink()
        } catch (e: Throwable) {
        }
    }

    // Sequentially destroyTask() = ok in every order.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingShrinkDestroyTaskTest::destroyTask) }
                    thread {
                        actor(FindingShrinkDestroyTaskTest::close)
                        actor(FindingShrinkDestroyTaskTest::shrink)
                    }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
