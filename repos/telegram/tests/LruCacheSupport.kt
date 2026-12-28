// Helpers shared by the org.telegram.messenger.LruCache tests.
import org.telegram.messenger.LruCache

/** ImageLoader's memory cache shape: keys "<image>" or "<image>@<filter>"; values are strings here. */
class LruCacheFixture(maxSize: Int) {
    val cache = LruCache<String>(maxSize)

    /** getFilterKeys(image) as an order-free string: "null", "", "1", "2" or "1,2". */
    fun filters(image: String): String {
        val list = cache.getFilterKeys(image) ?: return "null"
        val one = list.contains("1")
        val two = list.contains("2")
        return if (one && two) "1,2" else if (one) "1" else if (two) "2" else ""
    }

    companion object {
        val KEYS = arrayOf("a", "b", "a@1", "a@2")
    }
}
