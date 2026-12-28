// Neo4j 2026.10.2 (neo4j-common) — org.neo4j.dbms.database.readonly.DatabaseReadOnlyChecker.Default
// against a minimal ReadOnlyDatabases (see ReadOnlyCheckerTests.kt for the description of the suspicion).
// The test lives in the library's package because the constructor of Default is package-private;
// production code obtains the checker from ReadOnlyDatabases.forDatabase.
package org.neo4j.dbms.database.readonly

import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.neo4j.kernel.database.DatabaseId
import org.neo4j.kernel.database.DatabaseIdFactory
import org.neo4j.kernel.database.NamedDatabaseId
import java.util.UUID

/**
 * The part of the ReadOnlyDatabases contract that DatabaseReadOnlyChecker.Default uses:
 * isReadOnly answers from the current state, and updateId() "increases monotonically with each call to refresh()".
 * As in DefaultReadOnlyDatabases.refresh(), a change stores the new state first and then increments the id,
 * both in volatile fields and under the object's monitor.
 */
class StubReadOnlyDatabases : ReadOnlyDatabases {
    @Volatile private var readOnly = false
    @Volatile private var updates = 0L

    override fun isReadOnly(databaseId: DatabaseId): Boolean = readOnly
    override fun isReadOnlyLocally(databaseId: DatabaseId): Boolean = readOnly
    override fun forDatabase(namedDatabaseId: NamedDatabaseId): DatabaseReadOnlyChecker =
        DatabaseReadOnlyChecker.Default(this, namedDatabaseId)
    override fun refresh() {}
    override fun updateId(): Long = updates

    @Synchronized fun change(newReadOnly: Boolean) {
        readOnly = newReadOnly
        updates = updates + 1
    }
}

class ReadOnlyCheckerStubTest {
    private val databases = StubReadOnlyDatabases()
    private val checker: DatabaseReadOnlyChecker =
        DatabaseReadOnlyChecker.Default(databases, DatabaseIdFactory.from("db", UUID(1L, 2L)))

    @Operation fun isReadOnly(): Boolean = checker.isReadOnly()
    @Operation(nonParallelGroup = "config") fun makeReadOnly() = databases.change(true)

    // One thread asks; the other one makes the database read-only and then asks itself.
    // After makeReadOnly() has returned, every later isReadOnly() must answer true.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ReadOnlyCheckerStubTest::isReadOnly) }
                    thread { actor(ReadOnlyCheckerStubTest::makeReadOnly); actor(ReadOnlyCheckerStubTest::isReadOnly) }
                }
                post { actor(ReadOnlyCheckerStubTest::isReadOnly) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
