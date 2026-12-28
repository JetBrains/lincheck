// Helpers shared by the airlift tests (io.airlift:concurrent:305, io.airlift:stats:305, JDK 21).
import com.google.common.base.Ticker
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import java.util.function.ToLongFunction

/** A ticker the test sets by hand; an atomic, so the test itself adds no data race. */
class ManualTicker : Ticker() {
    private val nanos = AtomicLong()
    override fun read(): Long = nanos.get()
    fun advanceSeconds(seconds: Long) {
        nanos.addAndGet(seconds * 1_000_000_000L)
    }
}

/** Runs every task in the calling thread: the test controls all threads. */
class DirectExecutor : Executor {
    override fun execute(command: Runnable) = command.run()
}

/** Element size function of the DynamicSizeBoundQueue tests: an element weighs its own value. */
class IntSize : ToLongFunction<Int> {
    override fun applyAsLong(value: Int): Long = value.toLong()
}
