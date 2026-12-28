// HdrHistogram 2.2.2 — sequential: after shiftValuesLeft, recordValue of a value just above the trackable range
// is accepted and counted at value 0 (AbstractHistogram.normalizeIndex accepts an index equal to the array length
// once the normalizing offset is non-zero, and wraps it to the first slot).
import org.HdrHistogram.Histogram
import org.junit.Assert.assertEquals
import org.junit.Test

class FindingRecordAboveRangeAfterShiftTest {
    private fun recordSixteen(shiftFirst: Boolean): String {
        val histogram = Histogram(1L, 15L, 0)        // counts for 0, 1, 2-3, 4-7, 8-15; auto-resize off
        histogram.recordValue(1L)
        if (shiftFirst) histogram.shiftValuesLeft(1) // the recorded 1 becomes 2; highestTrackableValue stays 15
        val outcome = try {
            histogram.recordValue(16L)
            "no exception"
        } catch (e: ArrayIndexOutOfBoundsException) {
            "ArrayIndexOutOfBoundsException"
        }
        return "$outcome; total=${histogram.totalCount} countAt0=${histogram.getCountAtValue(0L)}"
    }

    // One thread, no checker: the method names only follow the convention of the kit (bin/hunt-run <class> <method>).
    // Expected to FAIL: the value above the range is counted at 0 instead of being rejected.
    @Test fun classic() = assertEquals("ArrayIndexOutOfBoundsException; total=1 countAt0=0", recordSixteen(shiftFirst = true))

    // Control, expected to PASS: without the shift the same value is rejected.
    @Test fun control() = assertEquals("ArrayIndexOutOfBoundsException; total=1 countAt0=0", recordSixteen(shiftFirst = false))
}
