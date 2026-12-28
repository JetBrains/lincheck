// openapi-generator-core 7.28.0 — ValidationResult.getErrors() runs while addResult() adds to the list:
// addResult locks the Collections.synchronizedList (ValidationResult.java:96), getErrors streams over it without the
// lock (line 70), and the ArrayList spliterator detects the modification.
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

class FindingValidationResultStreamTest {
    private val s = ValidationResultState()

    @Operation fun addError() = s.addError()
    @Operation fun errors(): Int = s.errors()

    // One recorded error; one thread asks for the errors while another records a second one.
    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            minimizeFailedScenario = false
            addCustomScenario {
                initial { actor(FindingValidationResultStreamTest::addError) }
                parallel {
                    thread { actor(FindingValidationResultStreamTest::errors) }
                    thread { actor(FindingValidationResultStreamTest::addError) }
                }
                post { actor(FindingValidationResultStreamTest::errors) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
