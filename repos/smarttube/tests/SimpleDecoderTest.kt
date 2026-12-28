// SmartTube @d0f199ee — vendored ExoPlayer (exoplayer-amzn-2.10.6) com.google.android.exoplayer2.decoder.SimpleDecoder: the
// base class of the decoders "that use their own decode thread" (SimpleDecoder.java:23), among them SimpleSubtitleDecoder and
// so the SubRip, WebVTT, TTML and SSA subtitle decoders. The playback thread dequeues/queues input buffers and dequeues/releases
// output buffers; the decode thread (started in the constructor, lines 64-70) waits on a lock until there is an input to decode
// and an output buffer to decode into (lines 204-215), decodes outside the lock, and queues the output (lines 242-255).
// flush() (lines 134-149) drops what is queued and makes the next decode reset the decoder (flushed, lines 213-214 and 243).
// Under classic both programs poll dequeueOutputBuffer() until an output comes, so a lost wakeup of the decode thread is a
// hang; under sc/jmm they poll a bounded number of times or end with release() (a busy-wait completes no execution there).
import com.google.android.exoplayer2.decoder.DecoderInputBuffer
import com.google.android.exoplayer2.decoder.OutputBuffer
import com.google.android.exoplayer2.decoder.SimpleDecoder
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** An output buffer that returns itself to its decoder, as SimpleSubtitleOutputBuffer and SimpleOutputBuffer do. */
class EchoOutputBuffer(private val owner: EchoDecoder) : OutputBuffer() {
    override fun release() {
        owner.releaseOut(this)
    }
}

/**
 * Two input buffers, one output buffer. "Decoding" writes 10 * the input's timeUs into the output's timeUs, plus 1 when the
 * decoder was told to reset.
 */
@Suppress("UNCHECKED_CAST")
class EchoDecoder : SimpleDecoder<DecoderInputBuffer, EchoOutputBuffer, Exception>(
    arrayOfNulls<DecoderInputBuffer>(2) as Array<DecoderInputBuffer>,
    arrayOfNulls<EchoOutputBuffer>(1) as Array<EchoOutputBuffer>,
) {
    override fun getName(): String = "echo"

    override fun createInputBuffer(): DecoderInputBuffer =
        DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DISABLED)

    override fun createOutputBuffer(): EchoOutputBuffer = EchoOutputBuffer(this)

    override fun createUnexpectedDecodeException(error: Throwable): Exception = Exception(error)

    override fun decode(inputBuffer: DecoderInputBuffer, outputBuffer: EchoOutputBuffer, reset: Boolean): Exception? {
        outputBuffer.timeUs = inputBuffer.timeUs * 10 + (if (reset) 1 else 0)
        return null
    }

    fun releaseOut(buffer: EchoOutputBuffer) = releaseOutputBuffer(buffer)
}

/**
 * Polls dequeueOutputBuffer() at most [attempts] times, as ExoPlayer's renderers poll it on each doSomeWork call.
 * Int.MAX_VALUE: until an output comes, so that a lost wakeup of the decode thread is a hang (classic only: under sc/jmm a
 * busy-wait completes no execution, see out/logs/ProbeTest.decoder.log).
 */
private fun pollOutput(decoder: EchoDecoder, attempts: Int): EchoOutputBuffer? {
    var i = 0
    while (i < attempts) {
        val out = decoder.dequeueOutputBuffer()
        if (out != null) return out
        Thread.yield()
        i++
    }
    return null
}

/**
 * Two samples through the single output buffer: the second can be decoded only after the playback thread released the
 * first output (releaseOutputBuffer notifies the waiting decode loop, lines 126-131 and 181-185).
 * Unbounded polling (classic): exactly "10;20;". Bounded polling (sc/jmm): a prefix of it, "", "10;" or "10;20;".
 */
fun twoSamplesInOrder(attempts: Int): String {
    val decoder = EchoDecoder()
    val a = decoder.dequeueInputBuffer()!!
    a.timeUs = 1
    decoder.queueInputBuffer(a)
    val b = decoder.dequeueInputBuffer()!!
    b.timeUs = 2
    decoder.queueInputBuffer(b)
    val sb = StringBuilder()
    for (i in 0 until 2) {
        val out = pollOutput(decoder, attempts) ?: break
        sb.append(out.timeUs).append(';')
        out.release()
    }
    decoder.release()
    return sb.toString()
}

/**
 * A seek while the decode thread may be decoding: sample 1 is queued, the decoder is flushed, sample 2 is queued. The first
 * output after the flush must be sample 2's, decoded with reset = true: 21. 10 or 11 would be a stale pre-flush output, 20 a
 * missed reset.
 * [poll] (classic): the playback thread polls until the output comes, then releases the decoder: exactly 21.
 * Otherwise (sc/jmm): it releases the decoder (release() joins the decode thread, lines 152-162) and then takes what was
 * queued: 21, or -1 when release() stopped the decode thread before it took sample 2 (line 208).
 */
fun flushDuringDecode(poll: Boolean): Long {
    val decoder = EchoDecoder()
    val a = decoder.dequeueInputBuffer()!!
    a.timeUs = 1
    decoder.queueInputBuffer(a)
    decoder.flush()
    val b = decoder.dequeueInputBuffer()!!
    b.timeUs = 2
    decoder.queueInputBuffer(b)
    val result: Long
    if (poll) {
        val out = pollOutput(decoder, Int.MAX_VALUE)!!
        result = out.timeUs
        out.release()
        decoder.release()
    } else {
        decoder.release()
        result = decoder.dequeueOutputBuffer()?.timeUs ?: -1L
    }
    return result
}

private fun inOrderPrefixOk(o: String) = o == "" || o == "10;" || o == "10;20;"
private fun flushOk(o: Long) = o == 21L || o == -1L

class SimpleDecoderTest {
    // An execution costs about 1 s under sc/jmm (out/logs/ProbeTest.decoder.log): small budgets, see the stats lines.
    private fun checkAll(model: Model) {
        val flush = explore(model, invocations = 40) { flushDuringDecode(poll = false) }
        println("flushDuringDecode: $flush")
        val inOrder = explore(model, invocations = 40) { twoSamplesInOrder(attempts = 2) }
        println("twoSamplesInOrder: $inOrder")
        check(flush.failure == null && flush.exceptions.isEmpty()) { "flushDuringDecode: failure or exception, see above" }
        check(flush.values.isNotEmpty()) { "flushDuringDecode: no execution completed" }
        check(flush.distinctValues.all(::flushOk)) { "flushDuringDecode: unexpected ${flush.distinctValues}" }
        check(inOrder.failure == null && inOrder.exceptions.isEmpty()) { "twoSamplesInOrder: failure or exception, see above" }
        check(inOrder.values.isNotEmpty()) { "twoSamplesInOrder: no execution completed" }
        check(inOrder.distinctValues.all(::inOrderPrefixOk)) { "twoSamplesInOrder: unexpected ${inOrder.distinctValues}" }
    }

    @Test fun classic() {
        Lincheck.runConcurrentTest(200) { val o = flushDuringDecode(poll = true); check(o == 21L) { "$o" } }
        Lincheck.runConcurrentTest(200) { val o = twoSamplesInOrder(attempts = Int.MAX_VALUE); check(o == "10;20;") { o } }
    }

    @Test fun sc() = checkAll(Model.SC)
    @Test fun jmm() = checkAll(Model.JMM)
}
