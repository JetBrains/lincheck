// Neo4j 2026.10.2 (neo4j-common) — org.neo4j.dbms.database.readonly.DatabaseReadOnlyChecker.Default,
// the per-database cache in front of DefaultReadOnlyDatabases:
//
//     public boolean isReadOnly() {                       // deliberately not synchronized
//         var globalUpdate = dbmsChecker.updateId();
//         if (lastUpdated != globalUpdate) {
//             readOnly = dbmsChecker.isReadOnly(namedDatabaseId.databaseId());
//             lastUpdated = globalUpdate;
//         }
//         return readOnly;
//     }
//
// The comment above the method calls the race benign ("subsequent checks will fall through to
// dbmsChecker.isReadOnly() when they did not need to"). Suspicion: two concurrent calls can also leave the
// OLDER readOnly value next to the NEWER lastUpdated, and then nothing falls through any more.
//
// This file uses the real DefaultReadOnlyDatabases; ReadOnlyCheckerStubTest.kt is the same scenario with a
// minimal ReadOnlyDatabases that needs no java.util.stream machinery.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.neo4j.dbms.database.readonly.DatabaseReadOnlyChecker
import org.neo4j.dbms.database.readonly.DefaultReadOnlyDatabases
import org.neo4j.dbms.database.readonly.ReadOnlyDatabases
import org.neo4j.kernel.database.DatabaseId
import org.neo4j.kernel.database.DatabaseIdFactory
import java.util.UUID

/** The configuration the lookups are taken from: are all (non-system) databases read-only? */
class ReadOnlyConfig {
    @Volatile @JvmField var readOnly = false
}

/** An immutable snapshot of the configuration, as ReadOnlyDatabases.Lookup requires. */
class ConfigLookup(private val readOnly: Boolean) : ReadOnlyDatabases.Lookup {
    override fun databaseIsReadOnly(databaseId: DatabaseId): Boolean = readOnly
    override fun source(): ReadOnlyDatabases.Lookup.Source = ReadOnlyDatabases.Lookup.Source.CONFIG
}

class ConfigLookupFactory(private val config: ReadOnlyConfig) : ReadOnlyDatabases.LookupFactory {
    override fun lookupReadOnlyDatabases(): ReadOnlyDatabases.Lookup = ConfigLookup(config.readOnly)
}

class FindingReadOnlyCheckerLostUpdateTest {
    private val config = ReadOnlyConfig()
    private val databases = DefaultReadOnlyDatabases(ConfigLookupFactory(config))
    private val checker: DatabaseReadOnlyChecker = databases.forDatabase(DatabaseIdFactory.from("db", UUID(1L, 2L)))

    @Operation fun isReadOnly(): Boolean = checker.isReadOnly()

    /** What a configuration change does: update the source, then DefaultReadOnlyDatabases.refresh(). */
    @Operation(nonParallelGroup = "config") fun makeReadOnly() {
        config.readOnly = true
        databases.refresh()
    }

    // One thread asks; the other one makes the database read-only and then asks itself.
    // After makeReadOnly() has returned, every later isReadOnly() must answer true.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(FindingReadOnlyCheckerLostUpdateTest::isReadOnly) }
                    thread {
                        actor(FindingReadOnlyCheckerLostUpdateTest::makeReadOnly)
                        actor(FindingReadOnlyCheckerLostUpdateTest::isReadOnly)
                    }
                }
                post { actor(FindingReadOnlyCheckerLostUpdateTest::isReadOnly) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
