// HikariCP 7.1.0 — a second close() of a connection handle that was already returned to the pool clears the
// statement tracking of the pooled connection's *next* borrower: the statements that borrower leaves open are
// no longer closed when it returns the connection.
//
// PoolEntry owns one FastList<Statement> (PoolEntry.java:53, :71) and passes it to every ProxyConnection it
// creates (PoolEntry.java:101). ProxyConnection.close() calls closeStatements() (ProxyConnection.java:243) before
// it looks whether the handle is already closed (:245), and closeStatements() ends with openStatements.clear()
// (:230) whenever that shared list is not empty — for a closed handle the loop that closes the statements is
// skipped by its condition (:217), the clear() is not.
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

class FindingStaleCloseStatementLeakTest {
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

    /**
     * Owner 2 borrows the pooled connection, opens a statement and returns the connection without closing the
     * statement. Returns the number of statements that are still open on the physical connection afterwards.
     */
    @Operation fun session(): Int {
        val c = pool.getConnection()
        c.createStatement()
        c.close()
        return raw.openStatements()
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            addCustomScenario {
                parallel {
                    thread { actor(FindingStaleCloseStatementLeakTest::closeAgain) }
                    thread { actor(FindingStaleCloseStatementLeakTest::session) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /** The same calls in one thread and without any checker: plain JUnit on a plain JVM. */
    @Test fun singleThreaded() {
        // Control: an independent pool and the same calls, but owner 1 does not close its handle a second time.
        val controlRaw = RawConnection()
        val controlPool = newPool(controlRaw)
        val first = controlPool.getConnection()
        first.createStatement().close()
        first.close()
        val second = controlPool.getConnection()
        second.createStatement()
        second.close()
        val controlOpen = controlRaw.openStatements()
        println("control, no second close(): statements left open on the physical connection = $controlOpen")

        val c = pool.getConnection()    // owner 2 gets the pooled connection that owner 1 returned
        c.createStatement()             // and opens a statement
        stale.close()                   // owner 1 closes its old handle again
        c.close()                       // owner 2 returns the connection: the pool has to close the statement
        val open = raw.openStatements()
        println("with owner 1's second close(): statements left open on the physical connection = $open")

        check(controlOpen == 0) { "control: expected 0 statements left open, found $controlOpen" }
        check(open == 0) { "expected 0 statements left open on the physical connection, found $open" }
    }
}
