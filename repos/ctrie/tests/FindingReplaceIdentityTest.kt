// java-concurrent-hash-trie-map 0.2.23 — F4 (verifier): replace(key, oldValue, newValue) compares the current value
// with oldValue by identity (`sn.v == cond`, TrieMap.java:328; LNode branch `... get () == cond`, line 382), so an
// equal value that is another object never matches. remove(key, value) on the same node uses equals (line 509).
// Plain JUnit, one thread, no Lincheck. Keys and values avoid the hash code 1.
// Values are typed Any so that Kotlin keeps the exact java.lang.Long / String objects (a Kotlin `Long` would be
// unboxed and re-boxed into a new object at every call).
import com.romix.scala.collection.concurrent.TrieMap
import org.junit.Test
import java.util.concurrent.ConcurrentMap

class FindingReplaceIdentityTest {
    @Test fun sequential() {
        val violations = mutableListOf<String>()
        fun observe(name: String, expected: String, block: () -> Any?) {
            val observed = try { block().toString() } catch (e: Throwable) { "threw $e" }
            println("HUNT_OBS name=$name expected=[$expected] observed=[$observed]")
            if (observed != expected) violations += name
        }
        // Two equal Longs outside the boxing cache, and two equal Strings: equal, but not the same object.
        val stored: Any = java.lang.Long.valueOf(1000L)
        val equalCopy: Any = java.lang.Long.valueOf(1000L)
        val newValue: Any = java.lang.Long.valueOf(2000L)
        val storedText: Any = String(charArrayOf('a', 'b', 'c'))
        val equalText: Any = String(charArrayOf('a', 'b', 'c'))
        observe("precondition", "true,false,true,false") {
            "${stored == equalCopy},${stored === equalCopy},${storedText == equalText},${storedText === equalText}"
        }
        // Control: the identical object as oldValue is replaced.
        observe("control-same-object", "true,2000") {
            val m: ConcurrentMap<Int, Any> = TrieMap()
            m.put(2, stored); val r = m.replace(2, stored, newValue); "$r,${m[2]}"
        }
        // An equal Long as oldValue: ConcurrentMap.replace must replace (TrieMap.java:328).
        observe("replace-equal-long", "true,2000") {
            val m: ConcurrentMap<Int, Any> = TrieMap()
            m.put(2, stored); val r = m.replace(2, equalCopy, newValue); "$r,${m[2]}"
        }
        // An equal String as oldValue (TrieMap.java:328).
        observe("replace-equal-string", "true,w") {
            val m: ConcurrentMap<Int, Any> = TrieMap()
            m.put(3, storedText); val r = m.replace(3, equalText, "w"); "$r,${m[3]}"
        }
        // Same comparison in a list node ("Aa" and "BB" share the hash code 2112): identity again (TrieMap.java:382).
        observe("replace-equal-long-lnode", "true,2000") {
            val m: ConcurrentMap<String, Any> = TrieMap()
            m.put("Aa", stored); m.put("BB", newValue); val r = m.replace("Aa", equalCopy, newValue); "$r,${m["Aa"]}"
        }
        // Contrast: remove(key, value) on the same kind of node compares with equals (TrieMap.java:509).
        observe("contrast-remove-equal-long", "true,null") {
            val m: ConcurrentMap<Int, Any> = TrieMap()
            m.put(2, stored); val r = m.remove(2, equalCopy); "$r,${m[2]}"
        }
        check(violations.isEmpty()) { "ConcurrentMap.replace(K, V, V) contract violated: $violations" }
    }
}
