// druid 1.2.28 — DruidDataSource.shrink(): two shrinks at the same time share the fields evictConnections and
// keepAliveConnections. Each shrink fills evictConnections under the pool lock, releases the lock, and only then
// closes the connections it put there and nulls the array (DruidDataSource.java:3143, 3172, 3175-3183). A second shrink in
// that window overwrites the first one's entries: one evicted connection is closed by nobody (a physical
// connection leak), and the first shrink may read a null slot and throw a NullPointerException.
//
// shrink() is public and part of DruidDataSourceMBean (JMX); the destroy task runs shrink(true, keepAlive) on its
// own thread every timeBetweenEvictionRunsMillis (DruidDataSource.java:2893).
import com.alibaba.druid.mock.MockDriver
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingShrinkSharedArrayTest {
    private val driver = MockDriver()
    private val ds = DruidFixtures.newPool(driver, initial = 2, max = 4)

    // Borrowed by the constructor's thread: one connection in use, one idle in the pool.
    private val borrowed = ds.getConnection()

    /** Evicts every idle connection (minIdle is 0) and closes it; reports an exception instead of throwing. */
    @Operation fun shrink(): String = try {
        ds.shrink()
        "ok"
    } catch (e: Throwable) {
        e.javaClass.simpleName
    }

    /** Returns the borrowed connection to the pool. */
    @Operation fun close() = borrowed.close()

    /** Physical connections that are open but neither idle in the pool nor in use: leaked. */
    @Operation fun leaked(): Int {
        val lock = ds.lock
        lock.lock()
        try {
            return driver.connectionsSize - (ds.poolingCount + ds.activeCount)
        } finally {
            lock.unlock()
        }
    }

    // Sequentially every order gives shrink() = ok and leaked() = 0.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 3000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingShrinkSharedArrayTest::shrink) }
                    thread {
                        actor(FindingShrinkSharedArrayTest::close)
                        actor(FindingShrinkSharedArrayTest::shrink)
                    }
                }
                post { actor(FindingShrinkSharedArrayTest::leaked) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
