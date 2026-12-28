// ThingsBoard master @03fddb46 — CaffeineTbTransactionalCache (common/cache), the local cache in front of the DAOs.
// A reader that misses opens a transaction for the key before it reads the database and commits the value with
// putIfAbsent; a writer evicts the key after its database write, and evict() fails every open transaction for the key
// (CaffeineTbTransactionalCache.java:67-76, 136-174, 200-207), so a value read before the write is never cached after
// it ("evict will cancel concurrent transaction used to 'get' the missing value from cache", line 93).
// One ReentrantLock guards the transaction maps. Tested through a minimal subclass (the production subclasses only
// add the constructor) over a real unbounded Caffeine cache; the "database" is an AtomicReference.
// read() is getAndPutInTransaction (TbTransactionalCache.java:58-79), the call the DAOs make through getOrFetchFromDB;
// update(v) is a database write followed by evict(key), what the DAOs' cache-evict event listeners do for Caffeine
// (evictOrPut, line 92-95). Checked for linearizability against the database.
import com.github.benmanes.caffeine.cache.Caffeine
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.springframework.cache.caffeine.CaffeineCache
import org.thingsboard.server.cache.CaffeineTbTransactionalCache
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class TestCaffeineCache : CaffeineTbTransactionalCache<String, String>("test", CaffeineCache("test", Caffeine.newBuilder().build()))

@Param(name = "v", gen = IntGen::class, conf = "1:2")
class CaffeineTbTransactionalCacheTest {
    companion object {
        init {
            UUID.randomUUID() // initialises UUID's SecureRandom outside the checkers (transaction ids)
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

    @Operation fun cached(): String? = cache.get("key")?.get()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            // Added after the first `sc` run found an invalid interleaving and timed out in the minimizer
            // (out/logs/first-run/CaffeineTbTransactionalCacheTest.sc.log); the classic and jmm logs are of the
            // version without it, which differs only on failure.
            minimizeFailedScenario = false
            randomScenarios = 6
            invocationsPerScenario = 400
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
