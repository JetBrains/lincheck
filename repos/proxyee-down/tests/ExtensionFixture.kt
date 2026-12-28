// proxyee-down-org/proxyee-down @ a8f1709 — shared set-up of the ExtensionContent tests.
//
// ExtensionContent (org.pdown.gui.extension) keeps the installed extensions in static fields: the list
// EXTENSION_INFO_LIST and two sets derived from it, PROXY_WILDCARDS (the domains of the PAC file) and SNIFF_REGEXS
// (the URLs the MITM proxy sniffs for downloads). Its mutators are `synchronized static` (ExtensionContent.java:76-165)
// except load() (line 31); its getters (lines 199-209) hand the live collections to other threads without a lock.
import com.github.monkeywie.proxyee.intercept.HttpProxyIntercept
import com.github.monkeywie.proxyee.intercept.HttpProxyInterceptPipeline
import io.netty.channel.Channel
import io.netty.handler.codec.http.DefaultHttpRequest
import io.netty.handler.codec.http.HttpHeaderNames
import io.netty.handler.codec.http.HttpMethod
import io.netty.handler.codec.http.HttpRequest
import io.netty.handler.codec.http.HttpVersion
import org.pdown.core.entity.HttpRequestInfo
import org.pdown.gui.extension.ExtensionContent
import org.pdown.gui.extension.mitm.intercept.SniffIntercept
import org.pdown.rest.util.PathUtil
import java.io.File
import java.nio.file.Files

object ExtensionFixture {
    /** The sniff pattern and proxy domain of the one installed extension, "sniffer". */
    const val SNIFF_REGEX = "^dl\\.example\\.com/.*\\.zip$"
    const val PROXY_WILDCARD = "*.example.com"

    private var installed = false

    /**
     * Installs one extension, "sniffer", in `<ROOT_PATH>/extensions/sniffer/manifest.json` and loads it with
     * `ExtensionContent.load()`, as `DownApplication.initExtension` does at start-up (DownApplication.java:158).
     * Runs once per JVM, on the JUnit thread, before any Lincheck run: file operations are not supported inside one.
     * Also warms up the classes the operations use (Netty headers, regex, streams), so that no class is loaded
     * for the first time inside an execution.
     */
    @JvmStatic
    fun install() {
        if (installed) return
        installed = true
        val root = Files.createTempDirectory("pdown-hunt").toFile()
        // EXT_DIR (ExtensionContent.java:19) is computed from ROOT_PATH when ExtensionContent is initialised.
        PathUtil.ROOT_PATH = root.path
        val ext = File(root, "extensions" + File.separator + "sniffer")
        check(ext.mkdirs())
        val regexJson = SNIFF_REGEX.replace("\\", "\\\\")
        File(ext, "manifest.json").writeText(
            "{\"title\":\"sniffer\",\"version\":1.0,\"proxyWildcards\":[\"$PROXY_WILDCARD\"]," +
                "\"sniffRegexs\":[\"$regexJson\"]}"
        )
        ExtensionContent.load()
        // The sequential behaviour the specifications below assume.
        repeat(3) {
            check(sniff() == "sniffed") { "set-up: the request is not sniffed" }
            check(pacDomains() == PROXY_WILDCARD) { "set-up: wrong PAC domains" }
            check(extensions() == "sniffer") { "set-up: wrong extension list" }
            ExtensionContent.refresh()
            ExtensionContent.refresh("/sniffer")
            ExtensionContent.load()
        }
        check(sniff() == "sniffed" && pacDomains() == PROXY_WILDCARD && extensions() == "sniffer")
    }

    /**
     * One browser request for `http://dl.example.com/file.zip` through the MITM proxy's [SniffIntercept], wired as
     * `PDownProxyServer.start` wires it (PDownProxyServer.java:44): "sniffed" when SniffIntercept takes the request
     * for a download candidate (it hands an `HttpRequestInfo` copy on, SniffIntercept.java:60), "passed" when it
     * hands the request on unchanged (line 52).
     */
    @JvmStatic
    fun sniff(): String {
        val request = DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.GET, "/file.zip")
        request.headers().set(HttpHeaderNames.HOST, "dl.example.com")
        val next = NextIntercept()
        val pipeline = HttpProxyInterceptPipeline(next)
        pipeline.addLast(SniffIntercept())
        return try {
            pipeline.beforeRequest(null, request)
            if (next.received is HttpRequestInfo) "sniffed" else "passed"
        } catch (e: ConcurrentModificationException) {
            "ConcurrentModificationException"
        }
    }

    /**
     * The domain list of the PAC file, read as `PacController.build` reads it (PacController.java:35-44, a copy:
     * PacController itself needs the JavaFX `DownApplication` for the proxy port).
     */
    @JvmStatic
    fun pacDomains(): String {
        val domains = ExtensionContent.getProxyWildCards()
        val builder = StringBuilder()
        try {
            if (domains != null && domains.size > 0) {
                for (domain in domains) {
                    if (builder.length != 0) builder.append(",")
                    builder.append(domain)
                }
            }
        } catch (e: ConcurrentModificationException) {
            return "ConcurrentModificationException"
        }
        return builder.toString()
    }

    /**
     * The enabled extensions, iterated as the download hooks iterate them (`HttpDownAppCallback.commonHook`,
     * HttpDownAppCallback.java:64-66; also `NativeController.onResolve`, lines 431-433, and `ScriptIntercept`).
     */
    @JvmStatic
    fun extensions(): String {
        val builder = StringBuilder()
        try {
            for (extensionInfo in ExtensionContent.get()) {
                if (extensionInfo.meta.isEnabled) {
                    if (builder.length != 0) builder.append(",")
                    builder.append(extensionInfo.title)
                }
            }
        } catch (e: ConcurrentModificationException) {
            return "ConcurrentModificationException"
        }
        return builder.toString()
    }
}

/** The rest of the proxy's interceptor chain: records what SniffIntercept hands on. */
class NextIntercept : HttpProxyIntercept() {
    var received: HttpRequest? = null

    override fun beforeRequest(clientChannel: Channel?, httpRequest: HttpRequest, pipeline: HttpProxyInterceptPipeline) {
        received = httpRequest
    }
}

/**
 * Sequential specification of the ExtensionContent tests: with the one installed extension, every refresh rebuilds
 * the same list and sets, so a request is always sniffed and the PAC file always lists the extension's domain.
 * Explicit because the default specification (the test class run sequentially) would share ExtensionContent's
 * static state with the executions under test; [ExtensionFixture.install] checks this behaviour sequentially.
 */
class ExtensionContentSpec {
    fun refresh() {}
    fun sniff(): String = "sniffed"
    fun pacDomains(): String = ExtensionFixture.PROXY_WILDCARD
    fun load() {}
    fun install() {}
    fun extensions(): String = "sniffer"
}
