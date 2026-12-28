// Magisk @5ac1a111 (an app, not published) — com.topjohnwu.magisk.core.repository.IntDBProperty
// (app/core/src/main/java/com/topjohnwu/magisk/core/repository/DBConfig.kt:25-47), the property delegate behind
// the database-backed settings of Config (zygisk, bootloop, su multiuser mode, su mount namespace, su biometric).
// getValue() loads the value from the database once, under the delegate's monitor; setValue() stores it under the
// monitor and then launches the database write on Config.coroutineScope (GlobalScope).
//
// Collaborators: SettingsDao is an in-memory fake (kotlin-src/.../SettingsDaoFake.kt); the scope runs a launched
// coroutine at once in the calling thread (DirectDispatcher), so the database write starts right after setValue()
// leaves the monitor and has finished when setValue() returns. That is one of the schedules GlobalScope allows.
import com.topjohnwu.magisk.core.data.magiskdb.SettingsDao
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "v", gen = IntGen::class, conf = "2:3")
class IntDBPropertyTest {
    private val db = SettingsDao()
    private val config = TestDbConfig(db)

    /** `Config.zygisk = v` */
    @Operation fun set(@Param(name = "v") v: Int) { config.zygisk = v }

    /** `Config.zygisk`; the first read loads the value from the database (runBlocking under the monitor). */
    @Operation fun get(): Int = config.zygisk

    /**
     * Whenever no operation is running (and, with the direct dispatcher, no database write is pending),
     * the database holds the value the property returns: the value the next start of the app will load.
     */
    @Validate fun storedMatchesCache() {
        val cached = config.zygiskProperty.value ?: return  // nothing loaded or set yet
        val stored = db.stored(TestDbConfig.KEY, 0)
        check(stored == cached) { "the database holds $stored, the property returns $cached" }
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    /** The mature model checker: interleavings over real memory. */
    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)

    /** The experimental (event-structure) checker under sequential consistency. */
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)

    /** The experimental checker under the relaxed Java memory model. */
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
