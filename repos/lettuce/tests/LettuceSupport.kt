// Helpers shared by the Lettuce tests.
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicInteger

/** Runs [block] and names its outcome; `instanceof` checks only (no reflection on the exception class). */
inline fun outcome(block: () -> String): String = try {
    block()
} catch (e: NullPointerException) {
    "NullPointerException"
} catch (e: IndexOutOfBoundsException) {
    "IndexOutOfBoundsException"
} catch (e: IllegalStateException) {
    "IllegalStateException"
} catch (e: RuntimeException) {
    "RuntimeException"
}

/** A connection stand-in that counts how often it was closed. */
@Suppress("DEPRECATION")
class TestConnection : io.lettuce.core.internal.AsyncCloseable {
    val closes = AtomicInteger()
    override fun closeAsync(): CompletableFuture<Void> {
        closes.incrementAndGet()
        return CompletableFuture.completedFuture<Void>(null)
    }
}

/**
 * Connection factory that hands out one pending future, completed by the test.
 * A named class rather than a lambda: a lambda capturing the test instance makes the experimental checker's
 * replay fail (the captured instance changes identity between explored executions).
 */
class PendingConnectionFactory : java.util.function.Function<String, CompletableFuture<TestConnection>> {
    val pending = CompletableFuture<TestConnection>()
    override fun apply(key: String): CompletableFuture<TestConnection> = pending
}
