// dropwizard/metrics 4.2.40 — shared helper of the tests: a clock that only the test moves.
import com.codahale.metrics.Clock
import java.util.concurrent.atomic.AtomicLong

const val NANOS_PER_SECOND = 1_000_000_000L

/**
 * A manual [Clock]. Reads and advances are atomic (an [AtomicLong]), like a real monotonic time source:
 * the tests are about the races inside the library, not about a racy clock.
 */
class ManualClock(startSeconds: Long) : Clock() {
    private val nanos = AtomicLong(startSeconds * NANOS_PER_SECOND)

    override fun getTick(): Long = nanos.get()

    override fun getTime(): Long = nanos.get() / 1_000_000L

    fun advanceSeconds(seconds: Int) {
        nanos.addAndGet(seconds * NANOS_PER_SECOND)
    }
}
