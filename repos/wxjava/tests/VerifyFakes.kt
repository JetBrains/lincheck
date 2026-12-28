// Fakes added by the verifier: a token endpoint that takes real time (real-thread runs of F1) and an open-platform
// storage that counts the threads taking the locked refresh path (SC coverage check of F4).
import me.chanjar.weixin.common.bean.result.WxMinishopImageUploadResult
import me.chanjar.weixin.open.api.WxOpenComponentService
import me.chanjar.weixin.open.api.WxOpenConfigStorage
import me.chanjar.weixin.open.api.WxOpenService
import me.chanjar.weixin.open.api.impl.WxOpenInMemoryConfigStorage
import org.apache.http.HttpHost
import org.apache.http.HttpRequest
import org.apache.http.client.ResponseHandler
import org.apache.http.client.methods.CloseableHttpResponse
import org.apache.http.client.methods.HttpUriRequest
import org.apache.http.conn.ClientConnectionManager
import org.apache.http.impl.client.CloseableHttpClient
import org.apache.http.params.HttpParams
import org.apache.http.protocol.HttpContext
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.Lock

/** Like [FakeTokenHttpClient], but every token request takes [delayMs] of real time, as a request to WeChat does. */
class SlowTokenHttpClient(private val prefix: String, private val delayMs: Long) : CloseableHttpClient() {
    val fetches = AtomicInteger()

    @Suppress("UNCHECKED_CAST")
    override fun <T> execute(request: HttpUriRequest, responseHandler: ResponseHandler<out T>): T {
        val n = fetches.incrementAndGet()
        Thread.sleep(delayMs)
        return ("{\"access_token\":\"" + prefix + n + "\",\"expires_in\":7200}") as T
    }

    override fun doExecute(target: HttpHost?, request: HttpRequest?, context: HttpContext?): CloseableHttpResponse =
        throw UnsupportedOperationException("only execute(request, handler) is used")

    override fun close() {}

    @Deprecated("HttpClient 4 API")
    override fun getParams(): HttpParams = throw UnsupportedOperationException()

    @Deprecated("HttpClient 4 API")
    override fun getConnectionManager(): ClientConnectionManager = throw UnsupportedOperationException()
}

/**
 * The default in-memory storage, unchanged except that it counts the calls of `getComponentAccessTokenLock` once
 * [armed]: `getComponentAccessToken` calls it only on the locked path (WxOpenComponentServiceImpl.java:176).
 */
class CountingOpenStorage : WxOpenInMemoryConfigStorage() {
    var armed = false
    val lockCalls = AtomicInteger()

    override fun getComponentAccessTokenLock(): Lock {
        if (armed) lockCalls.incrementAndGet()
        return super.getComponentAccessTokenLock()
    }
}

/** [FakeOpenService] over a [CountingOpenStorage]. */
class CountingOpenService : WxOpenService {
    val storage = CountingOpenStorage().apply {
        componentAppId = "component-appid"
        componentAppSecret = "component-secret"
        componentVerifyTicket = "verify-ticket"
    }
    var fetches = 0

    override fun getWxOpenComponentService(): WxOpenComponentService = throw UnsupportedOperationException()
    override fun getWxOpenConfigStorage(): WxOpenConfigStorage = storage
    override fun setWxOpenConfigStorage(wxOpenConfigStorage: WxOpenConfigStorage?) {}
    override fun get(url: String?, queryParam: String?): String = throw UnsupportedOperationException()

    override fun post(url: String?, postData: String?): String {
        fetches++
        return "{\"component_access_token\":\"component-" + fetches + "\",\"expires_in\":7200}"
    }

    override fun uploadMinishopMediaFile(url: String?, file: File?): WxMinishopImageUploadResult =
        throw UnsupportedOperationException()
}
