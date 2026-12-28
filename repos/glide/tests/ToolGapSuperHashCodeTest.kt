// Lincheck defect, no library involved: a hashCode() override that calls super.hashCode() recurses until the stack
// overflows. ConstantHashCodeTransformer replaces every call of hashCode()I in analysed code by
// Injections.hashCodeDeterministic(obj) (jvm-agent/.../transformers/ConstantHashCodeTransformer.kt:42-46), also the
// invokespecial of super.hashCode(); hashCodeDeterministic calls obj.hashCode() virtually (Injections.java:1058-1059),
// so the override calls itself. Found with glide's CachedHashCodeArrayMap (the map inside every Options, hashed by
// every Engine.load through EngineKey.hashCode): FindingEngineReleaseRaceTest reports "Wow! You've caught a bug in
// Lincheck" with a StackOverflowError under classic, sc and jmm.
// Expected: hash() = 43. Observed: see out/logs/ToolGapSuperHashCodeTest.*.log.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

open class SuperHashBase {
    override fun hashCode(): Int = 42
}

class SuperHashDerived : SuperHashBase() {
    override fun hashCode(): Int = super.hashCode() + 1
}

class ToolGapSuperHashCodeTest {
    @Operation fun hash(): Int = SuperHashDerived().hashCode()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 100
            addCustomScenario {
                parallel {
                    thread { actor(ToolGapSuperHashCodeTest::hash) }
                    thread { actor(ToolGapSuperHashCodeTest::hash) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
