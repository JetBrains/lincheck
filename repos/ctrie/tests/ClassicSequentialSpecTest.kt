// java-concurrent-hash-trie-map 0.2.23 — F3 and F4 (single-thread bugs) under the classic model checker.
// The plain JUnit tests FindingLNodeConditionalOpsTest and FindingReplaceIdentityTest show both bugs in one thread;
// here Lincheck's classic checker compares the same calls against a ConcurrentHashMap, the specification that
// ConcurrentMap's Javadoc describes. "Aa", "BB" and "C#" all have the String hash code 2112, so they share an LNode.
import com.romix.scala.collection.concurrent.TrieMap
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentMap

/** F3: conditional updates of an absent key that collides with two present keys (one LNode). */
open class LNodeConditionalOps(private val map: ConcurrentMap<String, Int>) {
    init { map.put("Aa", 1); map.put("BB", 2) }
    @Operation fun putIfAbsentC(): Int? = map.putIfAbsent("C#", 3)
    @Operation fun replaceC(): Int? = map.replace("C#", 4)
    @Operation fun removeA9(): Boolean = map.remove("Aa", 9)
    @Operation fun getC(): Int? = map["C#"]
}

class LNodeConditionalOpsSpec : LNodeConditionalOps(ConcurrentHashMap())

class FindingLNodeConditionalOpsClassicTest : LNodeConditionalOps(TrieMap()) {
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            sequentialSpecification = LNodeConditionalOpsSpec::class.java
            addCustomScenario {
                parallel {
                    thread { actor(LNodeConditionalOps::putIfAbsentC) }
                    thread { actor(LNodeConditionalOps::removeA9) }
                }
                post { actor(LNodeConditionalOps::getC) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
}

/** F4: replace(key, oldValue, newValue) with an oldValue that is equal to the stored value but another object. */
open class ReplaceEqualValue(private val map: ConcurrentMap<Int, Any>) {
    // java.lang.Long.valueOf(1000) returns a new object on every call (outside the boxing cache).
    @Operation fun put(): Any? = map.put(2, java.lang.Long.valueOf(1000L))
    @Operation fun replaceEqual(): Boolean = map.replace(2, java.lang.Long.valueOf(1000L), java.lang.Long.valueOf(2000L))
    @Operation fun get(): Any? = map[2]
}

class ReplaceEqualValueSpec : ReplaceEqualValue(ConcurrentHashMap())

class FindingReplaceIdentityClassicTest : ReplaceEqualValue(TrieMap()) {
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            sequentialSpecification = ReplaceEqualValueSpec::class.java
            addCustomScenario {
                initial { actor(ReplaceEqualValue::put) }
                parallel {
                    thread { actor(ReplaceEqualValue::replaceEqual) }
                    thread { actor(ReplaceEqualValue::get) }
                }
                post { actor(ReplaceEqualValue::get) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
}
