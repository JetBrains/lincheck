// Shared helper of the Dubbo 3.3.7 tests.
import org.apache.dubbo.metrics.aggregate.SlidingWindow

/**
 * Returns the sliding window of a `TimeWindowQuantile` or `TimeWindowCounter` (their private final field
 * `slidingWindow`), so that a test can call the public `SlidingWindow.currentPane(long)` /
 * `values(long)` with an explicit timestamp instead of `System.currentTimeMillis()`.
 * It is a reflective *read*, done once in the test constructor, before any checked execution starts.
 */
@Suppress("UNCHECKED_CAST")
fun <T> slidingWindowOf(owner: Any): SlidingWindow<T> {
    val field = owner.javaClass.getDeclaredField("slidingWindow")
    field.isAccessible = true
    return field.get(owner) as SlidingWindow<T>
}
