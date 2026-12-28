// ExoPlayer 2.19.1 (exoplayer-core) — com.google.android.exoplayer2.source.SampleQueue with its SampleDataQueue and a
// DefaultAllocator: the hand-off of media samples from the loading thread (extractor output) to the consuming thread
// (the renderer's read). The source marks the methods of each side: "Called by the loading thread"
// (SampleQueue.java:556: format, sampleData, sampleMetadata) and "Called by the consuming thread" (line 289: read,
// discardToRead), so the two sides run at the same time.
// The sample metadata is guarded by the queue's monitor (commitSample, line 800; peekSampleMetadata, line 693). The
// sample bytes are not: the loading thread writes them into allocations and links the allocation nodes with plain
// stores (SampleDataQueue.sampleData/preAppend/postAppend), and the consuming thread copies them out with plain loads
// after peekSampleMetadata (SampleQueue.read, lines 425-450). discardToRead() gives fully read allocations back to the
// allocator (SampleDataQueue.discardDownstreamTo), which can hand them to the loading thread again.
// Allocations of 4 bytes: a sample of 6 bytes spans two allocation nodes, and with two samples the allocation freed by
// the consumer is reused for the third node.
// The consumer reads a bounded number of times; each read appends one letter:
//   N nothing read, F the format, A sample 1 (time 1000, bytes 1..6), B sample 2 (time 2000, bytes 7..12),
//   G a wrong format, X(...) a buffer with wrong time or bytes.
// Correct: no G or X, and the letters other than N are a prefix of "FA" (one sample) or "FAB" (two samples).
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.Format
import com.google.android.exoplayer2.FormatHolder
import com.google.android.exoplayer2.decoder.DecoderInputBuffer
import com.google.android.exoplayer2.source.SampleQueue
import com.google.android.exoplayer2.upstream.DefaultAllocator
import com.google.android.exoplayer2.util.MimeTypes
import com.google.android.exoplayer2.util.ParsableByteArray
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import kotlin.concurrent.thread

private fun writeSample(queue: SampleQueue, timeUs: Long, firstByte: Int) {
    val bytes = ByteArray(6)
    for (i in 0 until 6) bytes[i] = (firstByte + i).toByte()
    queue.sampleData(ParsableByteArray(bytes), 6)
    queue.sampleMetadata(timeUs, C.BUFFER_FLAG_KEY_FRAME, 6, 0, null)
}

/** Appends the letter of one read (see the file header); returns whether a sample was read. */
private fun readOnce(queue: SampleQueue, holder: FormatHolder, buffer: DecoderInputBuffer, sb: StringBuilder): Boolean {
    buffer.clear()
    when (queue.read(holder, buffer, 0, false)) {
        C.RESULT_NOTHING_READ -> sb.append('N')
        C.RESULT_FORMAT_READ -> sb.append(if (holder.format?.sampleMimeType == MimeTypes.AUDIO_RAW) 'F' else 'G')
        C.RESULT_BUFFER_READ -> {
            buffer.flip()
            val data = buffer.data!!
            val first = if (buffer.timeUs == 1000L) 1 else if (buffer.timeUs == 2000L) 7 else -100
            var ok = data.remaining() == 6
            for (i in 0 until data.remaining()) if (data.get(i).toInt() != first + i) ok = false
            if (ok) {
                sb.append(if (first == 1) 'A' else 'B')
            } else {
                sb.append("X(").append(buffer.timeUs).append(':')
                for (i in 0 until data.remaining()) sb.append(data.get(i).toInt()).append(',')
                sb.append(')')
            }
            return true
        }
        else -> sb.append('?')
    }
    return false
}

/** The loading thread queues [samples] samples while the consuming thread reads [reads] times. */
fun handoff(samples: Int, reads: Int): String {
    val queue = SampleQueue.createWithoutDrm(DefaultAllocator(true, 4))
    val format = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_RAW).build()
    val sb = StringBuilder()
    val loader = thread {
        queue.format(format)
        writeSample(queue, 1000L, 1)
        if (samples == 2) writeSample(queue, 2000L, 7)
    }
    val consumer = thread {
        val holder = FormatHolder()
        val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        for (i in 0 until reads) {
            if (readOnce(queue, holder, buffer, sb)) queue.discardToRead()
        }
    }
    loader.join()
    consumer.join()
    return sb.toString()
}

/** Whether [o] is a correct outcome: no G/X and the non-N letters are a prefix of [expected]. */
fun handoffOk(o: String, expected: String): Boolean {
    var k = 0
    for (i in 0 until o.length) {
        val c = o[i]
        if (c == 'N') continue
        if (k >= expected.length || expected[k] != c) return false
        k++
    }
    return true
}

class SampleQueueHandoffTest {
    private fun checkModel(model: Model) {
        val one = explore(model, invocations = 150) { handoff(samples = 1, reads = 3) }
        println("one sample, 3 reads: $one")
        println(one.stats)
        val two = explore(model, invocations = 150) { handoff(samples = 2, reads = 4) }
        println("two samples, 4 reads: $two")
        println(two.stats)
        for ((name, e, expected) in listOf(Triple("one", one, "FA"), Triple("two", two, "FAB"))) {
            check(e.failure == null && e.exceptions.isEmpty()) { "$name: failure or exception, see above" }
            check(e.values.isNotEmpty()) { "$name: no execution completed" }
            check(e.distinctValues.all { handoffOk(it, expected) }) { "$name: unexpected ${e.distinctValues}" }
        }
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(1000) { val o = handoff(samples = 1, reads = 3); check(handoffOk(o, "FA")) { o } }
        Lincheck.runConcurrentTest(1000) { val o = handoff(samples = 2, reads = 4); check(handoffOk(o, "FAB")) { o } }
    }

    @Test fun sc() = checkModel(Model.SC)
    @Test fun jmm() = checkModel(Model.JMM)
}
