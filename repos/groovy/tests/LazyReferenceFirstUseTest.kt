// Apache Groovy 5.1.4 — LazyReference, first use only (LazyReferenceTest timed out under jmm with its random
// get/clear scenarios). One thread initialises under the lock while the other reads the plain field `reference`
// without it; JLS §17.5 final-field semantics (ManagedReference.ref is final) order the value for the racy reader.
import org.codehaus.groovy.util.ReferenceBundle
import org.codehaus.groovy.util.ReferenceManager
import org.codehaus.groovy.util.ReferenceType
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class LazyReferenceFirstUseTest {
    private val ref = CountingLazy(ReferenceBundle(ReferenceManager.createIdlingManager(null), ReferenceType.HARD))

    @Operation fun get(): Int = ref.get()[0]

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 5000
            addCustomScenario {
                parallel {
                    thread { actor(LazyReferenceFirstUseTest::get) }
                    thread { actor(LazyReferenceFirstUseTest::get) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            val warm = CountingLazy(ReferenceBundle(ReferenceManager.createIdlingManager(null), ReferenceType.HARD))
            check(warm.get()[0] == 1)
        }
    }
}
