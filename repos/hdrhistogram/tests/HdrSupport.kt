// HdrHistogram 2.2.2 — helpers shared by the tests: comparable descriptions of a histogram, and a warm-up
// that runs every scenario once on the plain JVM before a model checker is attached.
// The warm-up also prints what the sequential runs produce (HDR_PROBE lines, in every log).
import org.HdrHistogram.AbstractHistogram
import org.HdrHistogram.ConcurrentHistogram
import org.HdrHistogram.Histogram
import org.HdrHistogram.Recorder
import org.HdrHistogram.SingleWriterRecorder
import org.HdrHistogram.packedarray.ConcurrentPackedLongArray
import java.nio.ByteBuffer

/** Total count, counts of the values 0, 1, 2, 4, 8 and the recorded maximum of a histogram that covers 0..15. */
fun describeCounts(h: AbstractHistogram): String = StringBuilder()
    .append("n=").append(h.getTotalCount())
    .append(" c0=").append(h.getCountAtValue(0L))
    .append(" c1=").append(h.getCountAtValue(1L))
    .append(" c2=").append(h.getCountAtValue(2L))
    .append(" c4=").append(h.getCountAtValue(4L))
    .append(" c8=").append(h.getCountAtValue(8L))
    .append(" max=").append(h.getMaxValue())
    .toString()

/** Total count, counts of the values 1, 2, 4 and the recorded maximum of an interval histogram that covers 0..7. */
fun describeInterval(h: AbstractHistogram): String = StringBuilder()
    .append("n=").append(h.getTotalCount())
    .append(" c1=").append(h.getCountAtValue(1L))
    .append(" c2=").append(h.getCountAtValue(2L))
    .append(" c4=").append(h.getCountAtValue(4L))
    .append(" max=").append(h.getMaxValue())
    .toString()

/** Encodes the histogram and decodes the bytes again, as a histogram log writer and a log reader do. */
fun encodeAndDecode(h: AbstractHistogram): String {
    val buffer = ByteBuffer.allocate(h.getNeededByteBufferCapacity())
    h.encodeIntoByteBuffer(buffer)
    buffer.rewind()
    return try {
        val decoded = Histogram.decodeFromByteBuffer(buffer, 0L)
        StringBuilder().append("decoded n=").append(decoded.getTotalCount())
            .append(" max=").append(decoded.getMaxValue()).toString()
    } catch (e: RuntimeException) {
        e.javaClass.simpleName
    }
}

object HdrWarmUp {
    init {
        probe("packed array, publication scenario run sequentially") {
            val a = ConcurrentPackedLongArray(256)
            a.add(0, 257L)
            a.add(128, 1L)
            val initial = a.getPhysicalLength()
            a.increment(0)
            val afterIncrement0 = a.getPhysicalLength()
            a.increment(136)
            "physicalLength " + initial + " -> " + afterIncrement0 + " -> " + a.getPhysicalLength() +
                ", get(0)=" + a.get(0) + " get(128)=" + a.get(128) + " get(136)=" + a.get(136)
        }
        probe("packed array, last-leaf scenario run sequentially") {
            val a = ConcurrentPackedLongArray(256)
            a.add(0, 257L)
            a.add(128, 1L)
            val initial = a.getPhysicalLength()
            a.add(0, 256L)
            val afterAdd = a.getPhysicalLength()
            a.increment(136)
            "physicalLength " + initial + " -> " + afterAdd + " -> " + a.getPhysicalLength() + ", get(0)=" + a.get(0)
        }
        probe("packed array, expand scenario run sequentially") {
            val a = ConcurrentPackedLongArray(64)
            a.increment(0)
            val initial = a.getPhysicalLength()
            a.increment(0)
            a.increment(8)
            "physicalLength " + initial + " -> " + a.getPhysicalLength() + ", get(0)=" + a.get(0) + " get(8)=" + a.get(8)
        }
        probe("packed array, get(1000) of 64") {
            try {
                ConcurrentPackedLongArray(64).get(1000).toString()
            } catch (e: RuntimeException) {
                e.toString()
            }
        }
        probe("ConcurrentHistogram(1,15,0): record(1) x2, record(0), shiftValuesLeft(1)") {
            val h = ConcurrentHistogram(1L, 15L, 0)
            h.recordValue(1L); h.recordValue(1L); h.recordValue(0L); h.shiftValuesLeft(1)
            describeCounts(h)
        }
        probe("ConcurrentHistogram(1,15,0): record(1) x2, shiftValuesLeft(1), record(0)") {
            val h = ConcurrentHistogram(1L, 15L, 0)
            h.recordValue(1L); h.recordValue(1L); h.shiftValuesLeft(1); h.recordValue(0L)
            describeCounts(h)
        }
        probe("ConcurrentHistogram(1,15,0): record(1), record(4), shiftValuesLeft(1)") {
            val h = ConcurrentHistogram(1L, 15L, 0)
            h.recordValue(1L); h.recordValue(4L); h.shiftValuesLeft(1)
            describeCounts(h)
        }
        probe("ConcurrentHistogram(1,15,0): record(1), shiftValuesLeft(1), record(4)") {
            val h = ConcurrentHistogram(1L, 15L, 0)
            h.recordValue(1L); h.shiftValuesLeft(1); h.recordValue(4L)
            describeCounts(h)
        }
        probe("ConcurrentHistogram(0): record(4), record(8)") {
            val h = ConcurrentHistogram(0)
            val initial = h.getHighestTrackableValue()
            h.recordValue(4L)
            val afterFour = h.getHighestTrackableValue()
            h.recordValue(8L)
            "highestTrackableValue " + initial + " -> " + afterFour + " -> " + h.getHighestTrackableValue() +
                ", " + describeCounts(h) + ", " + encodeAndDecode(h)
        }
        probe("ConcurrentHistogram(0): record(8), record(4)") {
            val h = ConcurrentHistogram(0)
            h.recordValue(8L); h.recordValue(4L)
            "highestTrackableValue " + h.getHighestTrackableValue() + ", " + describeCounts(h) + ", " + encodeAndDecode(h)
        }
        probe("Recorder(1,7,0): record(1), record(4), interval, record(2), interval") {
            val recorder = Recorder(1L, 7L, 0)
            var spare = recorder.getIntervalHistogram()
            recorder.recordValue(1L); recorder.recordValue(4L)
            spare = recorder.getIntervalHistogram(spare)
            val first = describeInterval(spare)
            recorder.recordValue(2L)
            spare = recorder.getIntervalHistogram(spare)
            "[" + first + "] [" + describeInterval(spare) + "]"
        }
        probe("SingleWriterRecorder(1,7,0): record(1), record(4), interval, record(2), interval") {
            val recorder = SingleWriterRecorder(1L, 7L, 0)
            var spare = recorder.getIntervalHistogram()
            recorder.recordValue(1L); recorder.recordValue(4L)
            spare = recorder.getIntervalHistogram(spare)
            val first = describeInterval(spare)
            recorder.recordValue(2L)
            spare = recorder.getIntervalHistogram(spare)
            "[" + first + "] [" + describeInterval(spare) + "]"
        }
        // Sequential behaviour seen while reading AbstractHistogram.normalizeIndex (see RESULT.md, Notes).
        probe("Histogram(1,15,0): record(1), recordValue(16)") {
            recordBeyondRange(Histogram(1L, 15L, 0), false, 16L)
        }
        probe("Histogram(1,15,0): record(1), shiftValuesLeft(1), recordValue(16)") {
            recordBeyondRange(Histogram(1L, 15L, 0), true, 16L)
        }
        probe("ConcurrentHistogram(1,15,0): record(1), shiftValuesLeft(1), recordValue(16)") {
            recordBeyondRange(ConcurrentHistogram(1L, 15L, 0), true, 16L)
        }
        probe("Histogram(1,15,0): record(1), shiftValuesLeft(1), recordValue(32)") {
            recordBeyondRange(Histogram(1L, 15L, 0), true, 32L)
        }
        probe("auto-resizing Histogram(0): record(1), shiftValuesLeft(1), recordValue(4)") {
            recordBeyondRange(Histogram(0), true, 4L)
        }
    }

    fun ensure() {}

    private fun recordBeyondRange(h: AbstractHistogram, shiftFirst: Boolean, value: Long): String {
        h.recordValue(1L)
        if (shiftFirst) h.shiftValuesLeft(1)
        val outcome = try {
            h.recordValue(value)
            "no exception"
        } catch (e: RuntimeException) {
            e.javaClass.simpleName
        }
        return outcome + "; n=" + h.getTotalCount() + " c0=" + h.getCountAtValue(0L) + " max=" + h.getMaxValue() +
            " highestTrackableValue=" + h.getHighestTrackableValue()
    }

    private inline fun probe(name: String, body: () -> String) {
        val outcome = try {
            body()
        } catch (t: Throwable) {
            "FAILED: " + t
        }
        println("HDR_PROBE " + name + ": " + outcome)
    }
}
