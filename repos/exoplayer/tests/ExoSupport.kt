// ExoPlayer 2.19.1 — shared fakes of the tests: a task for RunnableFutureTask, and the collaborators of
// ProgressiveDownloader (a Cache that holds nothing, an upstream DataSource that counts its calls).
import android.net.Uri
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.upstream.DataSource
import com.google.android.exoplayer2.upstream.DataSpec
import com.google.android.exoplayer2.upstream.TransferListener
import com.google.android.exoplayer2.upstream.cache.Cache
import com.google.android.exoplayer2.upstream.cache.CacheSpan
import com.google.android.exoplayer2.upstream.cache.ContentMetadata
import com.google.android.exoplayer2.upstream.cache.ContentMetadataMutations
import com.google.android.exoplayer2.upstream.cache.DefaultContentMetadata
import com.google.android.exoplayer2.util.RunnableFutureTask
import java.io.File
import java.io.IOException
import java.util.NavigableSet
import java.util.TreeSet
import java.util.concurrent.atomic.AtomicInteger

/** The work of the task is to return 42 (RunnableFutureTask.doWork). */
class AnswerTask : RunnableFutureTask<Int, IOException>() {
    override fun doWork(): Int = 42
}

/**
 * A cache that holds no data: every position is a hole of unbounded length, so CacheDataSource reads everything from
 * upstream (CacheDataSource.openNextSource, the hole-span branch, releases the span at once when there is no cache
 * sink). Only the methods that CacheWriter and CacheDataSource call on this path are implemented.
 */
class EmptyCache : Cache {
    override fun getUid(): Long = 1
    override fun release() {}
    override fun addListener(key: String, listener: Cache.Listener): NavigableSet<CacheSpan> = TreeSet()
    override fun removeListener(key: String, listener: Cache.Listener) {}
    override fun getCachedSpans(key: String): NavigableSet<CacheSpan> = TreeSet()
    override fun getKeys(): MutableSet<String> = HashSet()
    override fun getCacheSpace(): Long = 0
    override fun startReadWrite(key: String, position: Long, length: Long): CacheSpan = CacheSpan(key, position, length)
    override fun startReadWriteNonBlocking(key: String, position: Long, length: Long): CacheSpan =
        CacheSpan(key, position, length)
    override fun startFile(key: String, position: Long, length: Long): File = throw UnsupportedOperationException()
    override fun commitFile(file: File, length: Long) {
        throw UnsupportedOperationException()
    }
    override fun releaseHoleSpan(holeSpan: CacheSpan) {}
    override fun removeResource(key: String) {}
    override fun removeSpan(span: CacheSpan) {}
    override fun isCached(key: String, position: Long, length: Long): Boolean = false
    override fun getCachedLength(key: String, position: Long, length: Long): Long = -length
    override fun getCachedBytes(key: String, position: Long, length: Long): Long = 0
    override fun applyContentMetadataMutations(key: String, mutations: ContentMetadataMutations) {}
    override fun getContentMetadata(key: String): ContentMetadata = DefaultContentMetadata.EMPTY
}

/**
 * The network: a resource of two bytes (two reads of one byte, then end of input). Counts every call (open and read)
 * when it starts, in an atomic counter that the canceling thread reads once, after `downloader.cancel()` and the
 * interrupt of the download thread have returned. Only the download thread calls it.
 */
class CountingUpstream : DataSource {
    val calls = AtomicInteger()
    private var bytesServed = 0
    private var uri: Uri? = null

    override fun addTransferListener(transferListener: TransferListener) {}

    override fun open(dataSpec: DataSpec): Long {
        calls.incrementAndGet()
        uri = dataSpec.uri
        bytesServed = 0
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        calls.incrementAndGet()
        if (bytesServed == 2) return C.RESULT_END_OF_INPUT
        buffer[offset] = 7
        bytesServed++
        return 1
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
    }
}

/** The cache-read source of CacheDataSource: never used, because [EmptyCache] has no cached span. */
class UnusedCacheReadSource : DataSource {
    override fun addTransferListener(transferListener: TransferListener) {}
    override fun open(dataSpec: DataSpec): Long = throw UnsupportedOperationException()
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int = throw UnsupportedOperationException()
    override fun getUri(): Uri? = null
    override fun close() {}
}
