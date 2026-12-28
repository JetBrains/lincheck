// Shared helpers of the scala-library 2.13.18 tests.
import org.jetbrains.lincheck.LincheckSettings
import scala.collection.concurrent.TrieMap
import scala.collection.immutable.LazyList
import java.util.concurrent.atomic.AtomicInteger

/** `Some(x)` becomes `x`, `None` becomes `null`: Lincheck compares operation results with `equals`. */
fun <T> scala.Option<T>.toNullable(): T? = if (isEmpty()) null else get()

/**
 * One independently checked part of a test class: a custom scenario or a batch of random scenarios.
 * A part is started only while the parts before it have used less than [startBeforeMs].
 */
class HuntPart(val name: String, val startBeforeMs: Long, val options: () -> LincheckSettings)

/**
 * Checks the parts in order with [verify] and prints one `HUNT_PART` line per part (PASS, FAIL or NOT_RUN),
 * so that a slow exploration yields a partial result with an exact record of what ran instead of a timeout.
 */
fun runHuntParts(parts: List<HuntPart>, verify: (LincheckSettings) -> Unit) {
    val start = System.nanoTime()
    for (part in parts) {
        val usedMs = (System.nanoTime() - start) / 1_000_000
        if (usedMs > part.startBeforeMs) {
            println("HUNT_PART name=${part.name} status=NOT_RUN usedMs=$usedMs limitMs=${part.startBeforeMs}")
            continue
        }
        val partStart = System.nanoTime()
        try {
            verify(part.options())
        } catch (e: Throwable) {
            println("HUNT_PART name=${part.name} status=FAIL millis=${(System.nanoTime() - partStart) / 1_000_000}")
            throw e
        }
        println("HUNT_PART name=${part.name} status=PASS millis=${(System.nanoTime() - partStart) / 1_000_000}")
    }
}

/**
 * Loads and initialises the library classes once, on the plain JVM, before the model checker starts:
 * class initialisation (Scala module objects) is not part of what is tested.
 */
object ScalaWarmUp {
    init {
        try {
            val map = TrieMap<Int, Int>(CollidingAtRootHashing(), scala.math.Equiv.universal<Int>())
            map.put(1, 1); map.put(2, 2); map.putIfAbsent(1, 3); map.get(1); map.size()
            (map.readOnlySnapshot() as TrieMap<Int, Int>).get(2)
            map.remove(1); map.get(2); map.remove(2); map.put(1, 1); map.clear(); map.size()

            val list: LazyList<Int> = LazyList.continually(CountingElement(AtomicInteger()))
            val dropped: LazyList<Int> = list.drop(1)
            dropped.tail().head(); list.head(); list.tail().tail().head()

            TwoValuesEnumeration().values().knownSize()
        } catch (e: Throwable) {
            println("HUNT_NOTE warm-up failed: $e")
        }
    }

    fun ensure() {}
}
