// Test support (not a test) for glide cronet-integration 5.0.10: ChromiumRequestSerializer is package-private, hence
// this package. A fake Cronet: the request factory hands out fake UrlRequests and remembers the callback (the
// serializer's Job) of each; finishOldest() delivers the one terminal callback Cronet delivers for a request
// (onCanceled after cancel(), else onFailed). The serializer runs its completion work on a GlideExecutor that runs
// tasks inline, so a "finish" operation is the Cronet callback plus the serializer's executor task.
package com.bumptech.glide.integration.cronet

import com.bumptech.glide.Priority
import com.bumptech.glide.load.engine.executor.testGlideExecutor
import com.bumptech.glide.load.model.GlideUrl
import com.bumptech.glide.load.model.Headers
import org.chromium.net.CronetException
import org.chromium.net.UploadDataProvider
import org.chromium.net.UrlRequest
import java.nio.ByteBuffer
import java.util.concurrent.Executor

class FakeUrlRequest(val url: String, val callback: UrlRequest.Callback) : UrlRequest() {
    @Volatile var started = false
    @Volatile var cancelled = false
    @Volatile var finished = false

    override fun start() { started = true }
    override fun followRedirect() {}
    override fun read(buffer: ByteBuffer) {}
    override fun cancel() { cancelled = true }
    override fun isDone(): Boolean = finished
    override fun getStatus(listener: UrlRequest.StatusListener) {}
}

class FakeBuilder(
    private val requests: MutableList<FakeUrlRequest>,
    private val url: String,
    private val callback: UrlRequest.Callback,
) : UrlRequest.Builder() {
    override fun setHttpMethod(method: String): UrlRequest.Builder = this
    override fun addHeader(header: String, value: String): UrlRequest.Builder = this
    override fun disableCache(): UrlRequest.Builder = this
    override fun setPriority(priority: Int): UrlRequest.Builder = this
    override fun setUploadDataProvider(provider: UploadDataProvider, executor: Executor): UrlRequest.Builder = this
    override fun allowDirectExecutor(): UrlRequest.Builder = this
    override fun build(): UrlRequest {
        val request = FakeUrlRequest(url, callback)
        synchronized(requests) { requests.add(request) }
        return request
    }
}

class FakeCronetException : CronetException("network error", null)

/** No headers, with value equality, so that two GlideUrls of the same string are equal map keys. */
class NoHeaders : Headers {
    override fun getHeaders(): Map<String, String> = java.util.Collections.emptyMap()
    override fun hashCode(): Int = 7
    override fun equals(other: Any?): Boolean = other is NoHeaders
}

abstract class SerializerOps(guardActiveJobEviction: Boolean) {
    private val requests = ArrayList<FakeUrlRequest>()
    private val serializer = ChromiumRequestSerializer(
        CronetRequestFactory { url, _, _, callback -> FakeBuilder(requests, url, callback) },
        null,
        testGlideExecutor(true),
        ChromiumUrlLoader.Options.builder().setGuardActiveJobEviction(guardActiveJobEviction).build(),
    )
    private val urls = arrayOf(GlideUrl("https://example.com/a.png", NoHeaders()), GlideUrl("https://example.com/b.png", NoHeaders()))
    private val listeners = arrayOf(RecordingListener(), RecordingListener(), RecordingListener())

    /** A DataFetcher's side of the serializer (ChromiumUrlFetcher.java:52-60): counts what it was told. */
    private class RecordingListener : ChromiumRequestSerializer.Listener {
        @Volatile var completed = 0
        @Volatile var failed = 0
        override fun onRequestComplete(byteBuffer: ByteBuffer) { completed++ }
        override fun onRequestFailed(e: Exception?) { failed++ }
    }

    /** ChromiumUrlFetcher.loadData (line 29): listener [l] asks for url [u]. */
    protected fun doStart(l: Int, u: Int) = serializer.startRequest(Priority.NORMAL, urls[u], listeners[l])

    /** ChromiumUrlFetcher.cancel (line 39), called from the main thread when a load is cancelled. */
    protected fun doCancel(l: Int, u: Int) = serializer.cancelRequest(urls[u], listeners[l])

    /**
     * Cronet ends the oldest unfinished request: onCanceled if it was cancelled, else onFailed.
     * With [logTaskErrors], what the serializer's completion task throws is dropped, as GlideExecutor's default
     * UncaughtThrowableStrategy (LOG) does on a real executor thread (GlideExecutor.java:427-430, 371-372).
     */
    protected fun doFinishOldest(logTaskErrors: Boolean = false): String {
        var request: FakeUrlRequest? = null
        synchronized(requests) {
            for (r in requests) {
                if (r.started && !r.finished) { request = r; break }
            }
        }
        val r = request ?: return "none"
        r.finished = true
        val wasCancelled = r.cancelled
        try {
            if (wasCancelled) r.callback.onCanceled(r, null) else r.callback.onFailed(r, null, FakeCronetException())
        } catch (e: RuntimeException) {
            if (!logTaskErrors) throw e
        }
        return if (wasCancelled) "canceled" else "failed"
    }

    /** What became of the Cronet requests made for url [u], oldest first: "live" or "cancelled". */
    protected fun doRequestState(u: Int): String {
        val sb = StringBuilder()
        synchronized(requests) {
            for (r in requests) if (r.url == urls[u].toStringUrl()) sb.append(if (r.cancelled) "cancelled " else "live ")
        }
        return sb.toString().trim()
    }

    /** What the listeners were told and what became of each Cronet request (url, cancelled). */
    protected fun doOutcome(): String {
        val sb = StringBuilder()
        for (i in listeners.indices) sb.append("L").append(i).append(":c=").append(listeners[i].completed).append(",f=").append(listeners[i].failed).append(' ')
        synchronized(requests) {
            for (r in requests) sb.append(if (r.url.endsWith("a.png")) "reqA" else "reqB").append(if (r.cancelled) ":cancelled " else ":live ")
        }
        return sb.toString().trim()
    }
}
