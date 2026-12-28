// Tool gap: Lincheck does not instrument `kotlin.*` (TransformationProfile.kt, shouldTransform of the model-checking
// profiles), but the shipped Lazy implementations synchronize inside and call back into instrumented code (the
// initializer lambda). Minimal reproducers, kotlin-stdlib 2.5.0 from lib-first/; the relocated, instrumented copy
// of the same classes passes the same scenarios (RelocatedLazyTest).
//   ToolGapLazyMonitorTest:     lazy {} — the initializer runs inside `synchronized(lock)` of kotlin.SynchronizedLazyImpl
//                               (LazyJVM.kt:81-90), a real JVM monitor the checkers do not see.
//   ToolGapLazyPublicationTest: lazy(PUBLICATION) {} — the value is published by a CAS and read back by a volatile read
//                               inside kotlin.SafePublicationLazyImpl (LazyJVM.kt:116-132), invisible to the checkers.
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation

class ToolGapLazyMonitorTest : ThreeCheckers() {
    private var calls = 0
    private val sync: Lazy<String> = lazy { calls++; "S$calls" }

    @Operation fun syncValue(): String = sync.value

    override fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapLazyMonitorTest::syncValue) }
                    thread { actor(ToolGapLazyMonitorTest::syncValue) }
                }
            }
        }
    }
}

class ToolGapLazyPublicationTest : ThreeCheckers() {
    private val pub: Lazy<Token> = lazy(LazyThreadSafetyMode.PUBLICATION) { Token("P") }

    @Operation fun pubValue(): String = pub.value.name

    override fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 1000
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapLazyPublicationTest::pubValue) }
                    thread { actor(ToolGapLazyPublicationTest::pubValue) }
                }
            }
        }
    }
}
