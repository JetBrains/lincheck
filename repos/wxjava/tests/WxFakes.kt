// Fakes for the network boundary of WxJava 4.8.7.B: the tests build the library's own service classes and replace
// only the HTTP client (through the library's ApacheHttpClientBuilder hook) or the WxOpenService transport.
import me.chanjar.weixin.common.bean.result.WxMinishopImageUploadResult
import me.chanjar.weixin.common.session.StandardSessionManager
import me.chanjar.weixin.common.util.http.apache.ApacheHttpClientBuilder
import me.chanjar.weixin.open.api.WxOpenComponentService
import me.chanjar.weixin.open.api.WxOpenConfigStorage
import me.chanjar.weixin.open.api.WxOpenService
import me.chanjar.weixin.open.api.impl.WxOpenInMemoryConfigStorage
import org.apache.http.HttpHost
import org.apache.http.HttpRequest
import org.apache.http.client.HttpRequestRetryHandler
import org.apache.http.client.ResponseHandler
import org.apache.http.client.methods.CloseableHttpResponse
import org.apache.http.client.methods.HttpUriRequest
import org.apache.http.conn.ClientConnectionManager
import org.apache.http.conn.ConnectionKeepAliveStrategy
import org.apache.http.conn.ssl.SSLConnectionSocketFactory
import org.apache.http.impl.client.CloseableHttpClient
import org.apache.http.params.HttpParams
import org.apache.http.protocol.HttpContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The WeChat token endpoint: every request returns a new access token `<prefix><n>` valid for 7200 s, as
 * `GET /cgi-bin/token` does. [fetches] counts the requests; the services call it only while holding their
 * refresh lock, so the plain counter is never raced.
 */
class FakeTokenHttpClient(private val prefix: String) : CloseableHttpClient() {
    var fetches = 0

    @Suppress("UNCHECKED_CAST")
    override fun <T> execute(request: HttpUriRequest, responseHandler: ResponseHandler<out T>): T {
        fetches++
        return ("{\"access_token\":\"" + prefix + fetches + "\",\"expires_in\":7200}") as T
    }

    override fun doExecute(target: HttpHost?, request: HttpRequest?, context: HttpContext?): CloseableHttpResponse =
        throw UnsupportedOperationException("only execute(request, handler) is used")

    override fun close() {}

    @Deprecated("HttpClient 4 API")
    override fun getParams(): HttpParams = throw UnsupportedOperationException()

    @Deprecated("HttpClient 4 API")
    override fun getConnectionManager(): ClientConnectionManager = throw UnsupportedOperationException()
}

/** The library's HTTP client factory hook (`WxMpConfigStorage`/`WxCpConfigStorage.getApacheHttpClientBuilder`). */
class FakeHttpClientBuilder(private val client: CloseableHttpClient) : ApacheHttpClientBuilder {
    override fun build(): CloseableHttpClient = client
    override fun httpProxyHost(httpProxyHost: String?): ApacheHttpClientBuilder = this
    override fun httpProxyPort(httpProxyPort: Int): ApacheHttpClientBuilder = this
    override fun httpProxyUsername(httpProxyUsername: String?): ApacheHttpClientBuilder = this
    override fun httpProxyPassword(httpProxyPassword: String?): ApacheHttpClientBuilder = this
    override fun httpRequestRetryHandler(httpRequestRetryHandler: HttpRequestRetryHandler?): ApacheHttpClientBuilder = this
    override fun keepAliveStrategy(keepAliveStrategy: ConnectionKeepAliveStrategy?): ApacheHttpClientBuilder = this
    override fun sslConnectionSocketFactory(sslConnectionSocketFactory: SSLConnectionSocketFactory?): ApacheHttpClientBuilder = this
    override fun supportedProtocols(supportedProtocols: Array<String>?): ApacheHttpClientBuilder = this
}

/**
 * The transport of the open platform (`WxOpenService`), holding the default in-memory storage.
 * `post` answers the component token request (`api_component_token`) with a new token `component-<n>` valid for
 * 7200 s; `WxOpenComponentServiceImpl.getComponentAccessToken` calls it only while holding the component lock.
 */
class FakeOpenService : WxOpenService {
    val storage = WxOpenInMemoryConfigStorage().apply {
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

/**
 * Marks the session cleaner of [manager] as already started, so that its first `add` does not start the daemon
 * thread (StandardSessionManager.java:185-200). That thread sleeps 10 s and then only counts invalid sessions
 * (`processExpires`, lines 236-256); it never changes `sessions`, so leaving it out does not change `getSession`.
 */
fun withoutCleanerThread(manager: StandardSessionManager): StandardSessionManager {
    val field = StandardSessionManager::class.java.getDeclaredField("backgroundProcessStarted")
    field.isAccessible = true
    (field.get(manager) as AtomicBoolean).set(true)
    return manager
}
