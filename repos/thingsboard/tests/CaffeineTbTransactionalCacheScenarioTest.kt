// ThingsBoard master @03fddb46 — CaffeineTbTransactionalCache: the first random scenario of
// CaffeineTbTransactionalCacheTest, on which `sc` reported "Invalid interleaving found" and then timed out in the
// minimizer (out/logs/CaffeineTbTransactionalCacheTest.sc.log), while `classic` passed 400 invocations of it.
// Same operations (see CaffeineTbTransactionalCacheTest.kt), minimizer off, to get the report.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

@Param(name = "v", gen = IntGen::class, conf = "1:2")
class CaffeineTbTransactionalCacheScenarioTest {
    companion object {
        init {
            UUID.randomUUID()
            val cache = TestCaffeineCache()
            cache.getAndPutInTransaction("key", { "v0" }, false)
            cache.evict("key")
            cache.get("key")
        }
    }

    private val db = AtomicReference("v0")
    private val cache = TestCaffeineCache()

    @Operation fun read(): String? = cache.getAndPutInTransaction("key", { db.get() }, false)

    @Operation fun update(@Param(name = "v") v: Int) {
        db.set("v$v")
        cache.evict("key")
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            minimizeFailedScenario = false
            randomScenarios = 0
            invocationsPerScenario = 2000
            addCustomScenario {
                initial { actor(CaffeineTbTransactionalCacheScenarioTest::read) }
                parallel {
                    thread { actor(CaffeineTbTransactionalCacheScenarioTest::update, 1); actor(CaffeineTbTransactionalCacheScenarioTest::read) }
                    thread { actor(CaffeineTbTransactionalCacheScenarioTest::read); actor(CaffeineTbTransactionalCacheScenarioTest::update, 1) }
                }
                post { actor(CaffeineTbTransactionalCacheScenarioTest::read) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
