// WxJava 4.8.7.B, weixin-java-mp — WxMpServiceImpl.getAccessToken (BaseWxMpServiceImpl.java:260-293).
// WxMpService.java:79-81 promises "本方法线程安全. 且在多线程同时刷新时只刷新一次" (thread-safe; when several threads
// refresh at the same time, the token is refreshed only once). Since upstream commit 8cf85933f0 the expiry check runs
// before tryLock and not again after it, so a thread that saw the old token expired refreshes a second time after
// another thread's refresh: two token requests, and the two calls return different tokens.
import me.chanjar.weixin.mp.api.impl.WxMpServiceImpl
import me.chanjar.weixin.mp.config.impl.WxMpDefaultConfigImpl
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingMpAccessTokenDoubleRefreshTest {
    private val http = FakeTokenHttpClient("mp-")
    private val service = newService(http)

    /** What every API call of the service does first (BaseWxMpServiceImpl.executeInternal, line 472). */
    @Operation fun getAccessToken(): String = service.getAccessToken(false)

    /** Token requests sent to WeChat so far. */
    @Operation fun fetches(): Int = http.fetches

    // A fresh service: no token yet (expiresTime = 0, so isAccessTokenExpired() is true). Two threads need the token.
    // Sequentially the first call fetches "mp-1" and the second returns it: one request.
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
                    thread { actor(FindingMpAccessTokenDoubleRefreshTest::getAccessToken) }
                    thread { actor(FindingMpAccessTokenDoubleRefreshTest::getAccessToken) }
                }
                post { actor(FindingMpAccessTokenDoubleRefreshTest::fetches) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    /**
     * Added by the verifier: the same scenario with two real threads, real time and a token request that takes
     * 20 ms or 150 ms (longer than the 100 ms `tryLock` of line 273). Fails when a round sends two token requests.
     */
    @Test fun realThreads() {
        val rounds = 40
        var doubled = 0
        val outcomes = java.util.TreeMap<String, Int>()
        for (round in 0 until rounds) {
            val delayMs = if (round % 2 == 0) 20L else 150L
            val http = SlowTokenHttpClient("mp-", delayMs)
            val config = WxMpDefaultConfigImpl()
            config.appId = "wx-appid"
            config.secret = "wx-secret"
            config.apacheHttpClientBuilder = FakeHttpClientBuilder(http)
            val service = WxMpServiceImpl()
            service.setWxMpConfigStorage(config)
            val results = arrayOfNulls<String>(2)
            val start = java.util.concurrent.CyclicBarrier(2)
            val threads = (0..1).map { i -> Thread { start.await(); results[i] = service.getAccessToken(false) } }
            threads.forEach { it.start() }
            threads.forEach { it.join() }
            val outcome = "delay=${delayMs}ms fetches=${http.fetches.get()} results=${results.sortedBy { it }}"
            outcomes[outcome] = (outcomes[outcome] ?: 0) + 1
            if (http.fetches.get() > 1) doubled++
        }
        println("real threads: $rounds rounds, outcomes: $outcomes")
        check(doubled == 0) { "two token requests in $doubled of $rounds rounds" }
    }

    companion object {
        /** The default service class with the default in-memory configuration; only the HTTP client is fake. */
        fun newService(http: FakeTokenHttpClient): WxMpServiceImpl {
            val config = WxMpDefaultConfigImpl()
            config.appId = "wx-appid"
            config.secret = "wx-secret"
            config.apacheHttpClientBuilder = FakeHttpClientBuilder(http)
            val service = WxMpServiceImpl()
            service.setWxMpConfigStorage(config) // initHttp() takes the client from the builder above
            return service
        }

        init {
            // Class initialisation (Gson singletons, error enums, URL constants) outside the analysed executions.
            val warm = newService(FakeTokenHttpClient("warm-"))
            warm.getAccessToken(false)
            warm.getAccessToken(true)
        }
    }
}
