// Magisk @5ac1a111 — IntDBProperty (DBConfig.kt:25-47): two threads set the same database-backed setting; the
// in-memory value and the database end up with different values.
// setValue() stores the value under the delegate's monitor (lines 40-42) but writes the database after leaving it
// (lines 43-45), so the two database writes can land in the opposite order of the two in-memory stores.
// Collaborators as in IntDBPropertyTest: in-memory SettingsDao fake, DirectDispatcher.
import com.topjohnwu.magisk.core.data.magiskdb.SettingsDao
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingDBPropertyOrderTest {
    private val db = SettingsDao()
    private val config = TestDbConfig(db)

    /** `Config.zygisk = v` */
    @Operation fun set(v: Int) { config.zygisk = v }

    /** `Config.zygisk`: the value the running app uses. */
    @Operation fun get(): Int = config.zygisk

    /** The value in the database: the value the next start of the app loads (0 when there is no row). */
    @Operation fun stored(): Int = db.stored(TestDbConfig.KEY, 0)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(FindingDBPropertyOrderTest::set, 2) }
                    thread { actor(FindingDBPropertyOrderTest::set, 3) }
                }
                post {
                    actor(FindingDBPropertyOrderTest::get)
                    actor(FindingDBPropertyOrderTest::stored)
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
