// komi-store @19eb7447 — verifier's re-check of F1, F2 and F3 without real-time order.
// Each class runs only the second custom scenario of the agent's finding test: the thread that deletes, invalidates
// or pauses reads the state back itself, so a stale answer breaks program order, not only real-time order.
// Same fakes and helpers as the agent's tests (KomiSupport.kt, CacheManagerTest.kt, HostTokenRepositoryTest.kt,
// OrchestratorTest.kt); every operation returns a value it computes itself (no Unit-returning tail call).
//
// F1: T1 get(h3) (plays the init coroutine's first load) || T2 delete(h2), get(h2). After its own delete T2 must
//     read null; "t2" means the load T1 started publishes the old list after the delete. (Classic ran out of the
//     120 s without reaching it, as in the agent's first version; VerifyHostTokenPostTest checks the same with a
//     post part instead.)
// F2: T1 get(k2) || T2 invalidate(k2), get(k2). After its own invalidate T2 must read null (nothing puts k2 back).
// F3: T1 enqueue() || T2 cancel(), state(). cancel() = true (the entry was found) orders the enqueue first, so the
//     state T2 reads afterwards must be Paused/idle; cancel() = false allows absent/idle or Downloading/transferring.
import kotlinx.coroutines.runBlocking
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.Model
import org.jetbrains.lincheck.jmmhunt.checkOrFail
import org.jetbrains.lincheck.jmmhunt.model
import org.junit.Test

class VerifyHostTokenOwnThreadTest {
    private val repo = HostTokens.repository(HostTokens.storeWithOneToken())

    @Operation suspend fun get(k: Int): String? = repo.get(HostTokens.host(k))?.token

    @Operation suspend fun delete(k: Int): Boolean {
        repo.delete(HostTokens.host(k))
        return true
    }

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyHostTokenOwnThreadTest::get, 3) }
                    thread {
                        actor(VerifyHostTokenOwnThreadTest::delete, 2)
                        actor(VerifyHostTokenOwnThreadTest::get, 2)
                    }
                }
            }
        }
    }

    @Test fun classic() { warmUpHostTokens(); Lincheck.runConcurrentTest(options(), this::class.java) }

    @Test fun sc() { warmUpHostTokens(); options().model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() { warmUpHostTokens(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

// F1 again, read back in a post part, which runs after both threads have finished: get(h2) there must be null in
// every order. A post part needs non-suspending operations, so each call runs in runBlocking; in this scenario no
// mutex is contended (get takes loadOnce, delete takes rmwLock), so runBlocking never parks. Classic only (runBlocking
// inside an operation breaks sc/jmm, GUIDE-RUN3 §6).
class VerifyHostTokenPostTest {
    private val repo = HostTokens.repository(HostTokens.storeWithOneToken())

    @Operation fun get(k: Int): String? = runBlocking { repo.get(HostTokens.host(k))?.token }

    @Operation fun delete(k: Int): Boolean = runBlocking {
        repo.delete(HostTokens.host(k))
        true
    }

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyHostTokenPostTest::get, 3) }
                    thread { actor(VerifyHostTokenPostTest::delete, 2) }
                }
                post { actor(VerifyHostTokenPostTest::get, 2) }
            }
        }
    }

    @Test fun classic() { warmUpHostTokens(); Lincheck.runConcurrentTest(options(), this::class.java) }
}

class VerifyCacheOwnThreadTest {
    private val cache = cacheWithTwoRows()

    @Operation suspend fun get(k: Int): String? = cache.get<String>("k$k")

    @Operation suspend fun invalidate(k: Int): Boolean {
        cache.invalidate("k$k")
        return true
    }

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyCacheOwnThreadTest::get, 2) }
                    thread {
                        actor(VerifyCacheOwnThreadTest::invalidate, 2)
                        actor(VerifyCacheOwnThreadTest::get, 2)
                    }
                }
            }
        }
    }

    @Test fun classic() { warmUpCache(); Lincheck.runConcurrentTest(options(), this::class.java) }

    @Test fun sc() { warmUpCache(); options().model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() { warmUpCache(); options().model(Model.JMM).checkOrFail(this::class.java) }
}

class VerifyOrchestratorOwnThreadTest {
    private val transfers = Transfers()
    private val orchestrator = orchestrator(transfers)

    @Operation suspend fun enqueue(): Boolean {
        orchestrator.enqueue(spec())
        return true
    }

    /** Pauses the download; true when the orchestrator found the entry (it then called `cancelDownload`). */
    @Operation suspend fun cancel(): Boolean {
        val before = transfers.cancelCalls()
        orchestrator.cancel(PKG)
        return transfers.cancelCalls() > before
    }

    @Operation fun state(): String = describe(orchestrator, transfers)

    private fun options() = LincheckSettings {
        modelChecking()
        invocationTimeoutMs = 90_000
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5_000
            addCustomScenario {
                parallel {
                    thread { actor(VerifyOrchestratorOwnThreadTest::enqueue) }
                    thread {
                        actor(VerifyOrchestratorOwnThreadTest::cancel)
                        actor(VerifyOrchestratorOwnThreadTest::state)
                    }
                }
            }
        }
    }

    @Test fun classic() { warmUpOrchestrator(); Lincheck.runConcurrentTest(options(), this::class.java) }

    @Test fun sc() { warmUpOrchestrator(); options().model(Model.SC).checkOrFail(this::class.java) }

    @Test fun jmm() { warmUpOrchestrator(); options().model(Model.JMM).checkOrFail(this::class.java) }
}
