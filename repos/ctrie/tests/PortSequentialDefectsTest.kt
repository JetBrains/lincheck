// java-concurrent-hash-trie-map 0.2.23 — sequential defects of the port, found while reading the sources.
// Not a Lincheck test: one thread, plain JUnit. With the default sequential specification (the class itself)
// Lincheck cannot see a deterministic defect, so these are recorded by direct observation (RESULT.md, Notes).
// "Aa", "BB" and "C#" all have the String hash code 2112: they collide on all 32 bits and share a list node (LNode).
import com.romix.scala.collection.concurrent.TrieMap
import org.junit.Test
import java.util.concurrent.ConcurrentMap

class PortSequentialDefectsTest {
    /** A fresh String equal to [s] but not identical to the literal. */
    private fun fresh(s: String): String = String(s.toCharArray())

    private fun observe(name: String, expected: String, block: () -> Any?) {
        val observed = try { block().toString() } catch (e: Throwable) { "threw $e" }
        val verdict = if (observed == expected) "AS-EXPECTED" else "DEFECT"
        println("HUNT_OBS name=$name verdict=$verdict expected=[$expected] observed=[$observed]")
    }

    private fun lnodeMap(): ConcurrentMap<String, Int> =
        TrieMap<String, Int>().also { it.put("Aa", 1); it.put("BB", 2) }

    @Test fun sequential() {
        // rec_insertif, KEY_ABSENT on an LNode: ListMap.get never returns null (TrieMap.java:362-369).
        observe("putIfAbsent-on-lnode", "null,3") {
            val m = lnodeMap(); val r = m.putIfAbsent("C#", 3); "$r,${m["C#"]}"
        }
        // rec_insertif, KEY_PRESENT on an LNode: `t != null` is always true (TrieMap.java:370-378).
        observe("replace-absent-on-lnode", "null,null") {
            val m = lnodeMap(); val r = m.replace("C#", 3); "$r,${m["C#"]}"
        }
        // rec_insertif with an expected value on an LNode: None is cast to Some (TrieMap.java:380-382).
        observe("replace3-absent-on-lnode", "false") { lnodeMap().replace("C#", 3, 4) }
        // rec_remove with a value on an LNode: an absent key falls through to "Should not happen" (TrieMap.java:543-557).
        observe("remove2-absent-on-lnode", "false") { lnodeMap().remove("C#", 3) }
        // rec_insertif with an expected value on an SNode: `sn.v == cond` compares by reference (TrieMap.java:328).
        observe("replace3-equal-value", "true,w") {
            val m: ConcurrentMap<Int, String> = TrieMap<Int, String>()
            m.put(2, fresh("v")); val r = m.replace(2, fresh("v"), "w"); "$r,${m[2]}"
        }
        // cleanReadOnly compares keys by reference (TrieMap.java:465); after the removal of one of two keys of an
        // LNode the other one sits in a TNode (LNode.removed, TrieMap.java:742-751) until the next update.
        observe("snapshot-get-after-lnode-remove", "1,1") {
            val t = TrieMap<String, Int>(); val m: ConcurrentMap<String, Int> = t
            m.put("Aa", 1); m.put("BB", 2); m.remove("BB")
            val view: Map<String, Int> = t.readOnlySnapshot()
            "${view[fresh("Aa")]},${m[fresh("Aa")]}"
        }
        // TrieMap.empty() returns one shared, mutable instance (TrieMap.java:37, 57-59).
        observe("empty-is-shared", "0") {
            val first: ConcurrentMap<String, Int> = TrieMap.empty()
            first.put("x", 1)
            val second: ConcurrentMap<String, Int> = TrieMap.empty()
            val size = second.size
            first.remove("x")
            size
        }
    }
}
