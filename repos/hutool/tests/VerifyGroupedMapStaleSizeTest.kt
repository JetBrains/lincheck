// Verifier's re-check of the GroupedMap note in RESULT.md, without any concurrency: remove(group, key),
// clear(group) and the inherited clear() never reset the cached count (GroupedMap.java:29, 123-135, 215-227), so
// size() keeps returning the old count after the pairs are gone; only put() marks it stale (line 95).
// `classic` first runs the three sequences on the calling thread with no Lincheck at all and prints them (VERIFY
// lines), then runs a Lincheck scenario with a single thread against GroupedPairsSpec, a plain LinkedHashMap of the
// pairs of one group.
import cn.hutool.setting.GroupedMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

/** Sequential specification: the pairs of group "g" in a plain map; size() counts them. */
class GroupedPairsSpec {
    private val pairs = java.util.LinkedHashMap<String, String>()

    fun put(k: Int, v: Int): String? = pairs.put(k.toString(), v.toString())
    fun remove(k: Int): String? = pairs.remove(k.toString())
    fun size(): Int = pairs.size
}

class VerifyGroupedMapStaleSizeTest {
    private val map = GroupedMap()

    @Operation fun put(k: Int, v: Int): String? = map.put("g", k.toString(), v.toString())
    @Operation fun remove(k: Int): String? = map.remove("g", k.toString())
    @Operation fun size(): Int = map.size

    private fun plainSequences() {
        val a = GroupedMap()
        a.put("g", "2", "1")
        val a1 = a.size
        val removed = a.remove("g", "2")
        val a2 = a.size
        val b = GroupedMap()
        b.put("g", "2", "1")
        val b1 = b.size
        b.clear("g")
        val b2 = b.size
        val c = GroupedMap()
        c.put("g", "2", "1")
        val c1 = c.size
        c.clear()
        val c2 = c.size
        val c3 = c.isEmpty()
        println("VERIFY put(g,2,1); size()=$a1; remove(g,2)=$removed; size()=$a2 (pairs left: ${a.get("g")})")
        println("VERIFY put(g,2,1); size()=$b1; clear(g); size()=$b2 (pairs left: ${b.get("g")})")
        println("VERIFY put(g,2,1); size()=$c1; clear(); size()=$c2, isEmpty()=$c3 (groups left: ${c.keys})")
    }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            sequentialSpecification = GroupedPairsSpec::class.java
            addCustomScenario {
                parallel {
                    thread {
                        actor(VerifyGroupedMapStaleSizeTest::put, 2, 1)
                        actor(VerifyGroupedMapStaleSizeTest::size)
                        actor(VerifyGroupedMapStaleSizeTest::remove, 2)
                        actor(VerifyGroupedMapStaleSizeTest::size)
                    }
                }
            }
        }
    }

    @Test fun classic() {
        plainSequences()
        Lincheck.runConcurrentTest(options(), this::class.java)
    }

    companion object { init { HutoolWarmUp.ensure() } }
}
