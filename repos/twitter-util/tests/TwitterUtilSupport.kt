// Shared helpers of the util-core 24.2.0 tests.
import com.twitter.concurrent.AsyncSemaphore
import com.twitter.io.Utf8Bytes
import com.twitter.util.Memoize
import com.twitter.util.Promise
import com.twitter.util.Return
import com.twitter.util.Try
import java.util.concurrent.atomic.AtomicIntegerArray

/** An interrupt / failure signal without a stack trace; its message is what the tests return. */
class Intr(msg: String) : Exception(msg) {
    override fun fillInStackTrace(): Throwable = this
}

/** `Some(x)` becomes `x`, `None` becomes `null`. */
fun <T> scala.Option<T>.toNullable(): T? = if (isEmpty()) null else get()

/** The value of a satisfied future, or `null` while it is pending (the tests never fail these futures). */
fun scala.Option<Try<Int>>.valueOrNull(): Int? = if (isEmpty()) null else get().get()

/**
 * The memoized function: `f(k) = 10 * k + (number of calls of f with k so far)`,
 * so `f(2)` is 21 the first time and 22 if it is ever computed a second time.
 */
class CountingFunction : scala.runtime.AbstractFunction1<Int, Int>() {
    private val calls = AtomicIntegerArray(8)
    override fun apply(k: Int): Int = 10 * k + calls.incrementAndGet(k)
}

/**
 * Loads and initialises the library classes once, on the plain JVM, before the model checker starts:
 * Scala module objects (Promise's Unsafe offsets, WaitQueue.Empty, Local, the scheduler) are not under test.
 */
object TwitterWarmUp {
    init {
        try {
            val m = Memoize.snappable(CountingFunction())
            m.apply(2); m.apply(3); m.apply(2); m.snap().size()

            Utf8Bytes.apply(byteArrayOf(104, 105)).toString()

            val a = Promise<Int>()
            val b = Promise<Int>()
            a.become(b); b.raise(Intr("w")); b.updateIfEmpty(Return(1)); a.poll(); a.isInterrupted()
            val d = Promise<Int>()
            val p = Promise.interrupts<Int>(Promise<Int>())
            p.raise(Intr("w")); p.become(Promise.interrupts<Int>(d)); d.isInterrupted()

            val s = AsyncSemaphore(1)
            val permit = s.acquire().poll().get().get()
            val w = s.acquire()
            permit.release(); w.isDefined(); s.acquire(); s.fail(Intr("w")); s.acquire().poll()
            s.numPermitsAvailable(); s.numWaiters()
        } catch (e: Throwable) {
            println("HUNT_NOTE warm-up failed: $e")
        }
    }

    fun ensure() {}
}
