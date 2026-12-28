// WxJava 4.8.7.B, weixin-java-cp — WxCpServiceApacheHttpClientImpl.getAccessToken
// (WxCpServiceApacheHttpClientImpl.java:47-76), the service the cp-multi Spring Boot starter builds for
// http-client-type HTTP_CLIENT. WxCpService.java:47-48 promises "本方法线程安全 且在多线程同时刷新时只刷新一次"
// (thread-safe; when several threads refresh at the same time, the token is refreshed only once). The method checks
// the expiry outside `synchronized (globalAccessTokenRefreshLock)` and not again inside it, so every thread that saw
// the token expired requests a new one in turn.
import me.chanjar.weixin.cp.api.impl.WxCpServiceApacheHttpClientImpl
import me.chanjar.weixin.cp.config.impl.WxCpDefaultConfigImpl
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingCpAccessTokenDoubleRefreshTest {
    private val http = FakeTokenHttpClient("cp-")
    private val service = newService(http)

    /** What every API call of the service does first (BaseWxCpServiceImpl.executeInternal). */
    @Operation fun getAccessToken(): String = service.getAccessToken(false)

    /** Token requests sent to WeChat so far. */
    @Operation fun fetches(): Int = http.fetches

    // A fresh service: no token yet (expiresTime = 0). Two threads need the token.
    // Sequentially the first call fetches "cp-1" and the second returns it: one request.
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
                    thread { actor(FindingCpAccessTokenDoubleRefreshTest::getAccessToken) }
                    thread { actor(FindingCpAccessTokenDoubleRefreshTest::getAccessToken) }
                }
                post { actor(FindingCpAccessTokenDoubleRefreshTest::fetches) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        /** The library's service and default in-memory configuration; only the HTTP client is fake. */
        fun newService(http: FakeTokenHttpClient): WxCpServiceApacheHttpClientImpl {
            val config = WxCpDefaultConfigImpl()
            config.corpId = "corp-id"
            config.corpSecret = "corp-secret"
            config.apacheHttpClientBuilder = FakeHttpClientBuilder(http)
            val service = WxCpServiceApacheHttpClientImpl()
            service.setWxCpConfigStorage(config) // initHttp() takes the client from the builder above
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
