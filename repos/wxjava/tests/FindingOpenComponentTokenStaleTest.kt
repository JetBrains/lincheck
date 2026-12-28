// WxJava 4.8.7.B, weixin-java-open — WxOpenComponentServiceImpl.getComponentAccessToken over the default
// WxOpenInMemoryConfigStorage. The refresh stores the token and then its expiry time into two plain fields under the
// component lock (WxOpenInMemoryConfigStorage.java:132-135); the fast path reads the expiry time and then the token
// with no lock (WxOpenComponentServiceImpl.java:173-174). Under the Java memory model a caller can see the new expiry
// time with the old token (here: none), and gets null for a token that a concurrent refresh has just stored.
import me.chanjar.weixin.open.api.impl.WxOpenComponentServiceImpl
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingOpenComponentTokenStaleTest {
    private val api = FakeOpenService()
    private val component = WxOpenComponentServiceImpl(api)

    init {
        // getComponentAccessTokenLock() creates its lock lazily with double-checked locking on a plain field
        // (lines 105-114); create it before the threads start, so that only the two token fields race.
        api.storage.componentAccessTokenLock
    }

    /** What every component API call does first (WxOpenComponentServiceImpl.post, line 203). */
    @Operation fun componentToken(): String? = component.getComponentAccessToken(false)

    // A fresh storage: no component token yet (componentExpiresTime = 0). Two threads need the token.
    // Sequentially the first call fetches "component-1" and the second returns it; no call can return null.
    private fun options() = LincheckSettings {
        modelChecking {
            loopDetection { loopBound = 300; loopIterationsBeforeThreadSwitch = 300 }
        }
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                parallel {
                    thread { actor(FindingOpenComponentTokenStaleTest::componentToken) }
                    thread { actor(FindingOpenComponentTokenStaleTest::componentToken) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * Added by the verifier: shows that the small `sc` exploration (5 executions) covers the racy case. With a storage
     * that counts the threads taking the locked path, SC must explore executions in which one thread takes the
     * unlocked fast path after the other's refresh (`lockCalls=1`), and none of them may return null.
     */
    @Test fun scCoverage() {
        val sc = explore(Model.SC) {
            val api = CountingOpenService()
            val component = WxOpenComponentServiceImpl(api)
            api.storage.componentAccessTokenLock
            api.storage.armed = true
            var r1: String? = "unset"
            var r2: String? = "unset"
            val t1 = kotlin.concurrent.thread { r1 = component.getComponentAccessToken(false) }
            val t2 = kotlin.concurrent.thread { r2 = component.getComponentAccessToken(false) }
            t1.join(); t2.join()
            "$r1|$r2|lockCalls=${api.storage.lockCalls.get()}"
        }
        println("SC:\n$sc\n${sc.stats}")
        check(sc.exhausted && sc.failure == null && sc.exceptions.isEmpty()) { "SC exploration incomplete" }
        check(sc.distinctValues.none { it.contains("null") }) { "SC returned null" }
        check(sc.distinctValues.any { it.endsWith("lockCalls=1") }) { "SC never took the fast path after a refresh" }
    }

    companion object {
        init {
            // Class initialisation (WxOpenGsonBuilder, Gson, the component service) outside the analysed executions.
            val warmApi = FakeOpenService()
            val warm = WxOpenComponentServiceImpl(warmApi)
            warm.getComponentAccessToken(false)
            warm.getComponentAccessToken(true)
        }
    }
}
