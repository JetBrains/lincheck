// java-concurrent-hash-trie-map 0.2.23 — shared test support.
import com.romix.scala.collection.concurrent.TrieMap
import org.jetbrains.lincheck.LincheckSettings
import java.util.concurrent.ConcurrentMap

/**
 * A key whose `hashCode()` is its id. Every call of an operation creates a fresh instance, so keys are equal
 * but never identical, as `String`, `Long` or any user key usually are (unlike `Integer`s from the boxing cache).
 *
 * `TrieMap.Default.hash` (TrieMap.java:1007-1014) leaves small hash codes almost unchanged: ids 2 and 32 hash to
 * 2 and 34, so both keys share root slot 2 and split at level 5 (slots 0 and 1) — they live in a second-level node.
 */
class Key(val id: Int) {
    override fun equals(other: Any?): Boolean = other is Key && other.id == id
    override fun hashCode(): Int = id
    override fun toString(): String = "Key($id)"
}

/**
 * A key whose `hashCode()` is the same (42) for every id: two such keys collide on all 32 hash bits and end in a
 * list node (`LNode`, a `ListMap` chain) at the bottom of the trie.
 */
class CollidingKey(val id: Int) {
    override fun equals(other: Any?): Boolean = other is CollidingKey && other.id == id
    override fun hashCode(): Int = 42
    override fun toString(): String = "CollidingKey($id)"
}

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
    // -Dhunt.parts=a,b runs only the named parts (to finish the parts a time-boxed earlier run did not start).
    val selected = System.getProperty("hunt.parts")?.split(",")?.toSet()
    val start = System.nanoTime()
    for (part in parts.filter { selected == null || it.name in selected }) {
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
 * `TrieMap.<clinit>` uses reflection (`getDeclaredField("readOnly")`, TrieMap.java:39-50) and builds the static
 * `EMPTY` map; `Option.none`, `Equiv.universal`, `INode.KEY_ABSENT/KEY_PRESENT` and `INodeBase.RESTART` are statics.
 */
object CtrieWarmUp {
    init {
        try {
            val tm = TrieMap<Any, Int>()
            val map: ConcurrentMap<Any, Int> = tm
            map.put(2, 1); map.put(32, 2); map.putIfAbsent(2, 3); map.replace(32, 4); map.replace(32, 4, 5)
            map.get(2); map.size
            val snapshot: Map<Any, Int> = tm.readOnlySnapshot()
            snapshot.get(32)
            map.remove(2); map.get(32); map.remove(32, 5); map.put(2, 1); map.clear(); map.size
            map.put(CollidingKey(2), 1); map.put(CollidingKey(3), 2); map.get(CollidingKey(3))
            map.remove(CollidingKey(3)); map.get(CollidingKey(2)); map.put(Key(2), 1); map.remove(Key(2))
        } catch (e: Throwable) {
            println("HUNT_NOTE warm-up failed: $e")
        }
    }

    fun ensure() {}
}
