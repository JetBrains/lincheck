// Clojure 1.12.6 — clojure.lang.ASeq (base class of PersistentList, Cons, ArraySeq, ...): the hash caches.
//
// Contract: java.lang.Object.hashCode — "Whenever it is invoked on the same object more than once during an
// execution of a Java application, the hashCode method must consistently return the same integer";
// clojure.org/reference/data_structures — "The collections are efficient and inherently thread-safe."
//
// Suspicion (ASeq.java:72-83): hashCode() tests the plain field `_hash` (line 73), fills it (line 80) and then
// reads the field a second time to return it (line 82). hasheq() (lines 85-97) has the same shape.
// Upstream removed exactly this second read from APersistentMap, APersistentSet, APersistentVector and
// PersistentQueue (CLJ-2091, Clojure 1.9: "do only a single read"); ASeq and Symbol.hasheq() kept it.
import clojure.lang.PersistentList
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class ASeqHashCacheTest {
    companion object {
        /** `(.hashCode '("a"))` = 31 * 1 + "a".hashCode() = 128. */
        const val EXPECTED = 128

        init { check(PersistentList("a").hashCode() == EXPECTED) }   // loads the classes outside the checker
    }

    private val list = PersistentList("a")   // a fresh one-element list, its hash not yet cached

    @Operation fun listHashCode(): Int = list.hashCode()

    // Two threads ask the same list for its hash code for the first time.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 10_000
            addCustomScenario {
                parallel {
                    thread { actor(ASeqHashCacheTest::listHashCode) }
                    thread { actor(ASeqHashCacheTest::listHashCode) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
