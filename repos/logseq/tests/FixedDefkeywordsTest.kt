// Control for F1: the test-only copy hunt.defkeywords-fixed (tests/resources/hunt/defkeywords_fixed.clj), whose
// registry update is one `swap-vals!` on an atom, under the random scenarios of DefkeywordsTest and the scenarios
// of ToolGapClassicEmptyRegistryTest and of the two finding tests. It shows that the expectations of those tests can
// be met and that their failures come from the upstream macro, not from the harness (global registry, reset per test
// instance).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "file", gen = IntGen::class, conf = "1:3")
@Param(name = "kw", gen = IntGen::class, conf = "1:2")
class FixedDefkeywordsTest {
    companion object { init { Logseq.touch() } }

    init { Logseq.FIXED.reset() }

    @Operation fun define(@Param(name = "file") file: Int, @Param(name = "kw") kw: Int): String =
        Logseq.FIXED.define(file, kw)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            addCustomScenario {
                parallel {
                    thread { actor(FixedDefkeywordsTest::define, 1, 1) }
                    thread { actor(FixedDefkeywordsTest::define, 2, 1) }
                }
            }
            addCustomScenario {
                initial { actor(FixedDefkeywordsTest::define, 3, 3) }
                parallel {
                    thread { actor(FixedDefkeywordsTest::define, 1, 1) }
                    thread { actor(FixedDefkeywordsTest::define, 2, 1) }
                }
            }
            addCustomScenario {
                initial { actor(FixedDefkeywordsTest::define, 3, 3) }
                parallel {
                    thread { actor(FixedDefkeywordsTest::define, 1, 1) }
                    thread { actor(FixedDefkeywordsTest::define, 2, 2) }
                }
                post { actor(FixedDefkeywordsTest::define, 3, 1) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
