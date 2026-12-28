// Apache Groovy 5.1.4 — org.codehaus.groovy.util.LazyReference ("Soft reference with lazy initialization under lock"),
// the lazy holder behind CachedClass's fields/methods/constructors and ClassInfo's cached class.
// get() reads the plain field `reference` without the lock; getLocked() initialises under the LockableObject lock and
// publishes `new ManagedReference(bundle, value)` through that plain field. The value is reached through the final
// field ManagedReference.ref and the non-final field HardRef.ref, so only final-field semantics order it.
// A HARD bundle with an idling manager keeps the garbage collector out of the test.
import org.codehaus.groovy.util.LazyReference
import org.codehaus.groovy.util.ReferenceBundle
import org.codehaus.groovy.util.ReferenceManager
import org.codehaus.groovy.util.ReferenceType
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

/** Returns a fresh one-element array holding the number of initialisations so far. */
class CountingLazy(bundle: ReferenceBundle) : LazyReference<IntArray>(bundle) {
    private var inits = 0 // written only under the LazyReference lock

    override fun initValue(): IntArray {
        inits++
        return intArrayOf(inits)
    }
}

class LazyReferenceTest {
    private val ref = CountingLazy(ReferenceBundle(ReferenceManager.createIdlingManager(null), ReferenceType.HARD))

    /** The initialisation number of the value seen; 0 would mean the array was seen before its element. */
    @Operation fun get(): Int = ref.get()[0]
    @Operation fun clear() = ref.clear()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // First use: one thread initialises while the other reads the plain field without the lock.
            addCustomScenario {
                parallel {
                    thread { actor(LazyReferenceTest::get) }
                    thread { actor(LazyReferenceTest::get); actor(LazyReferenceTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Loads and initialises LazyReference (static INIT / NULL_REFERENCE), ManagedReference and ReferenceType once,
        // outside the model checker.
        init {
            val warm = CountingLazy(ReferenceBundle(ReferenceManager.createIdlingManager(null), ReferenceType.HARD))
            check(warm.get()[0] == 1 && warm.get()[0] == 1)
            warm.clear()
            check(warm.get()[0] == 2)
        }
    }
}
