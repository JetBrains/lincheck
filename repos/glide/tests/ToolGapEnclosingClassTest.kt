// Verifier's reduction of tool gap G3: Lincheck loads a class the program never loads.
// The test instance holds an object of the nested interface Glide.RequestOptionsFactory. Loading the nested interface
// does not load its enclosing class com.bumptech.glide.Glide, which implements android.content.ComponentCallbacks2,
// a class that is not on the classpath (Glide.java:57). Before the run, Lincheck walks the object graph of the test
// instance (LincheckInstrumentation.ensureObjectIsTransformed) and, for every class it reaches, calls
// Class.getEnclosingClass (ensureClassHierarchyIsTransformed, LincheckInstrumentation.kt:735), which loads Glide.
// plainRun() does what the test does without Lincheck: create the instance and call the operation.
// Expected: classic passes (one() = 1). Observed: see out/verify-logs/ToolGapEnclosingClassTest.classic.log.
import com.bumptech.glide.Glide
import com.bumptech.glide.request.RequestOptions
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.junit.Test

class UnusedOptionsFactory : Glide.RequestOptionsFactory {
    override fun build(): RequestOptions = throw UnsupportedOperationException("never called")
}

class ToolGapEnclosingClassTest {
    private val factory: Glide.RequestOptionsFactory = UnusedOptionsFactory()

    @Operation fun one(): Int = 1

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapEnclosingClassTest::one) }
                    thread { actor(ToolGapEnclosingClassTest::one) }
                }
            }
        }
    }

    @Test fun plainRun() {
        val t = ToolGapEnclosingClassTest()
        println("plain run: one() = ${t.one()}, factory class ${t.factory.javaClass.name}")
    }

    @Test fun classic() {
        plainRun()
        Lincheck.runConcurrentTest(options(), this::class.java)
    }
}
