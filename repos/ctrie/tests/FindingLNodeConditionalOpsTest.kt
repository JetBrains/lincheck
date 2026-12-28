// java-concurrent-hash-trie-map 0.2.23 — F3 (verifier): on keys whose hash codes are equal, the conditional
// updates go wrong in one thread. Such keys share a list node (LNode); its lookup ListMap.get returns None, never
// null (ListMap.java:77-79, 184-190), but the LNode branches of rec_insertif and rec_remove test the result
// against null (TrieMap.java:363, 372, 381) or only handle Some (545-557).
// "Aa", "BB" and "C#" all have the String hash code 2112. Plain JUnit, no Lincheck: the test fails on a plain JVM.
import com.romix.scala.collection.concurrent.TrieMap
import org.junit.Test
import java.util.concurrent.ConcurrentMap

class FindingLNodeConditionalOpsTest {
    /** A map holding "Aa" -> 1 and "BB" -> 2 in one LNode; "C#" (same hash code) is absent. */
    private fun lnodeMap(): ConcurrentMap<String, Int> =
        TrieMap<String, Int>().also { it.put("Aa", 1); it.put("BB", 2) }

    @Test fun sequential() {
        val violations = mutableListOf<String>()
        fun observe(name: String, expected: String, block: () -> Any?) {
            val observed = try { block().toString() } catch (e: Throwable) { "threw $e" }
            println("HUNT_OBS name=$name expected=[$expected] observed=[$observed]")
            if (observed != expected) violations += name
        }
        // Control: the same call on a key that does not collide (an SNode) behaves as specified.
        observe("control-putIfAbsent-snode", "null,3") {
            val m = lnodeMap(); val r = m.putIfAbsent("Zz", 3); "$r,${m["Zz"]}"
        }
        // putIfAbsent of an absent key: must insert and return null (TrieMap.java:361-369).
        observe("putIfAbsent", "null,3") {
            val m = lnodeMap(); val r = m.putIfAbsent("C#", 3); "$r,${m["C#"]}"
        }
        // ConcurrentMap.computeIfAbsent (JDK default method) stores through putIfAbsent.
        observe("computeIfAbsent", "3,3") {
            val m = lnodeMap(); val r = m.computeIfAbsent("C#") { 3 }; "$r,${m["C#"]}"
        }
        // replace of an absent key: must not insert (TrieMap.java:370-378).
        observe("replace", "null,null") {
            val m = lnodeMap(); val r = m.replace("C#", 3); "$r,${m["C#"]}"
        }
        // replace with an expected value, absent key: must return false (TrieMap.java:379-382).
        observe("replace3", "false") { lnodeMap().replace("C#", 3, 4) }
        // remove with an expected value, absent key: must return false (TrieMap.java:543-557).
        observe("remove2", "false") { lnodeMap().remove("C#", 3) }
        // remove with an expected value that differs from the present one: must return false (TrieMap.java:545-557).
        observe("remove2-other-value", "false") { lnodeMap().remove("Aa", 9) }
        check(violations.isEmpty()) { "ConcurrentMap contract violated on an LNode: $violations" }
    }
}
