// komi-store @19eb7447 — zed.rainxch.core.data.repository.HostTokenRepositoryImpl: the per-host access tokens,
// kept in a MutableStateFlow cache that is loaded lazily from KSafe. The first load is double-checked under the
// Mutex `loadOnce` (`ensureLoaded`, lines 144-150); `set` and `delete` hold another Mutex, `rmwLock`, and call
// `ensureLoadedLocked` (lines 152-164) from inside it (lines 67-68, 84-85).
// Random scenarios over get/delete; KSafe holds a token for h2.org and nothing is loaded yet.
// `set` is left out: it stamps the new token with `Clock.System.now()` (line 69), which sc/jmm cannot replay
// (spotube G1). Suspend operations: Lincheck allows no post part, so operationsAfter = 0.
import kotlinx.coroutines.runBlocking
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test

/** Loads the classes on a plain thread before the checker starts. */
fun warmUpHostTokens() {
    val repo = HostTokens.repository(HostTokens.storeWithOneToken())
    runBlocking {
        val first = repo.get("h2.org")?.token
        repo.delete("h2.org")
        println("warm-up: get(h2)=$first, after delete get(h2)=${repo.get("h2.org")?.token}")
    }
}

@Param(name = "host", gen = IntGen::class, conf = "2:3")
class HostTokenRepositoryTest {
    private val repo = HostTokens.repository(HostTokens.storeWithOneToken())

    @Operation suspend fun get(@Param(name = "host") k: Int): String? = repo.get(HostTokens.host(k))?.token

    @Operation suspend fun delete(@Param(name = "host") k: Int) = repo.delete(HostTokens.host(k))

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 400
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 0
        }
    }

    @Test fun classic() { warmUpHostTokens(); Lincheck.runConcurrentTest(options(), this::class.java) }

    @Test fun sc() { warmUpHostTokens(); options().model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() { warmUpHostTokens(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
