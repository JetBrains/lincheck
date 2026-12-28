// HikariCP 7.1.0 — the second symptom of the statement list shared between a pooled connection's successive
// handles (see FindingStaleCloseStatementLeakTest): when the stale handle's second close() overlaps with the
// current borrower closing one of its statements, FastList.remove runs `elementData[--size] = null`
// (FastList.java:138) after the stale close() has reset `size` to 0 (FastList.java:156) and throws
// ArrayIndexOutOfBoundsException out of Statement.close(). The two handles lock different monitors:
// untrackStatement and closeStatements are synchronized on their own ProxyConnection (ProxyConnection.java:188, :213).
//
// Only the public API is used: HikariConfig, HikariDataSource and java.sql.
import hunt.RawConnection
import hunt.newPool
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.sql.Connection

class FindingStaleCloseFastListTest {
    private val raw = RawConnection()               // the physical connection of the stand-in driver
    private val pool = newPool(raw)                 // one pooled connection, no background threads
    private val stale: Connection = firstOwner()    // owner 1 is done before the scenario starts

    /** Owner 1 borrows the pooled connection, uses it, returns it — and keeps the closed handle. */
    private fun firstOwner(): Connection {
        val c = pool.getConnection()
        c.createStatement().close()
        c.close()
        return c
    }

    /** Owner 1 closes its handle once more. java.sql.Connection.close: "... already closed is a no-op". */
    @Operation fun closeAgain() = stale.close()

    /** Owner 2 borrows the pooled connection, opens a statement, closes the statement, returns the connection. */
    @Operation fun session() {
        val c = pool.getConnection()
        val s = c.createStatement()
        s.close()
        c.close()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            addCustomScenario {
                parallel {
                    thread { actor(FindingStaleCloseFastListTest::closeAgain) }
                    thread { actor(FindingStaleCloseFastListTest::session) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
