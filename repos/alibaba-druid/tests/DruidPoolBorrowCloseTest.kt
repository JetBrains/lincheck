// druid 1.2.28 — DruidDataSource borrow/return protocol: getConnection() pops the newest idle connection under the
// pool lock (pollLast), DruidPooledConnection.close() returns it (owner thread: CAS on `closing`; any other thread:
// syncClose under the holder's lock, DruidPooledConnection.java:236-327) and recycle() pushes it back under the pool
// lock (putLast). Two threads may close the same handle at once: it must go back to the pool exactly once, so the
// counts of idle, active and open physical connections must stay consistent.
//
// Six connections, all idle, maxActive 6: a scenario has at most six operations, so no borrower ever finds the pool
// empty (an empty pool would wait for the create thread, which the test does not run).
//
// v2: borrow() no longer returns which physical connection it got. In v1 (out/logs/v1/) it did, and all three
// checkers failed on the first custom scenario: a close() racing with the owner's close() of the same handle
// returns at once (`closing != 0`, DruidPooledConnection.java:293) while the owner is still returning the
// connection, so a borrow() right after it gets another connection. RESULT.md, F5 (BY-DESIGN).
import com.alibaba.druid.mock.MockConnection
import com.alibaba.druid.mock.MockDriver
import com.alibaba.druid.pool.DruidPooledConnection
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicReferenceArray

// Borrowing pops the newest idle connection first: 5, 4, 3, ...
@Param(name = "slot", gen = IntGen::class, conf = "3:5")
class DruidPoolBorrowCloseTest {
    private val driver = MockDriver()
    private val ds = DruidFixtures.newPool(driver, initial = 6, max = 6)
    private val raws: Array<MockConnection> = DruidFixtures.rawConnections(driver)

    /** The last handle borrowed for each physical connection; a close() may hit a handle that is already closed. */
    private val handles = AtomicReferenceArray<DruidPooledConnection?>(6)

    /** Borrows a connection and records its handle under the index of its physical connection. */
    @Operation fun borrow(): String {
        val c = ds.getConnection()
        val raw = c.unwrap(MockConnection::class.java)
        var i = 0
        while (raws[i] !== raw) i++
        handles.set(i, c)
        return "ok"
    }

    /** Closes the last handle borrowed for physical connection [i], if any (a no-op for a closed handle). */
    @Operation fun close(@Param(name = "slot") i: Int) {
        handles.get(i)?.close()
    }

    /** Idle and active counts, read together under the pool lock, and the open physical connections. */
    @Operation fun state(): String {
        val lock = ds.lock
        lock.lock()
        try {
            return "pooling=" + ds.poolingCount + " active=" + ds.activeCount + " open=" + driver.connectionsSize
        } finally {
            lock.unlock()
        }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 500
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The close path depends on the calling thread (owner or not): keep the failing scenario as it was.
            minimizeFailedScenario = false
            // The owner (the init part's thread) and another thread close the same handle; the connection is
            // borrowed again right away.
            addCustomScenario {
                initial { actor(DruidPoolBorrowCloseTest::borrow) }
                parallel {
                    thread { actor(DruidPoolBorrowCloseTest::close, 5) }
                    thread {
                        actor(DruidPoolBorrowCloseTest::close, 5)
                        actor(DruidPoolBorrowCloseTest::borrow)
                    }
                }
                post { actor(DruidPoolBorrowCloseTest::state) }
            }
            // Two handles returned and borrowed again at the same time.
            addCustomScenario {
                initial {
                    actor(DruidPoolBorrowCloseTest::borrow)
                    actor(DruidPoolBorrowCloseTest::borrow)
                }
                parallel {
                    thread {
                        actor(DruidPoolBorrowCloseTest::close, 5)
                        actor(DruidPoolBorrowCloseTest::borrow)
                    }
                    thread {
                        actor(DruidPoolBorrowCloseTest::close, 4)
                        actor(DruidPoolBorrowCloseTest::borrow)
                    }
                }
                post { actor(DruidPoolBorrowCloseTest::state) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
