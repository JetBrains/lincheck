// openapi-generator-core 7.28.0 — ValidationResult: addResult and consume lock the Collections.synchronizedList
// that holds the results (ValidationResult.java:36, 96, 105); getErrors/getWarnings stream over it (lines 69-88).
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import org.openapitools.codegen.validation.ValidationResult
import org.openapitools.codegen.validation.ValidationRule
import org.openapitools.codegen.validation.Validated

/** One ValidationResult and the two rules whose failures the operations record; one instance per invocation. */
class ValidationResultState {
    private val errorRule: ValidationRule = ValidationRule.error<Any>("an error") { ValidationRule.Fail.empty() }
    private val warningRule: ValidationRule =
        ValidationRule.warn<Any>("a warning", "a warning message") { ValidationRule.Fail.empty() }
    private val result = ValidationResult()

    /** What GenericValidator.validate records for a failed error rule (GenericValidator.java:53). */
    fun addError() = result.addResult(Validated.invalid(errorRule, "error"))

    fun addWarning() = result.addResult(Validated.invalid(warningRule, "warning"))

    /** What OpenApiEvaluator does with each validator's result (OpenApiEvaluator.java:56). */
    fun consumeError() {
        val other = ValidationResult()
        other.addResult(Validated.invalid(errorRule, "consumed error"))
        result.consume(other)
    }

    fun errors(): Int = result.errors.size
    fun warnings(): Int = result.warnings.size
}

class ValidationResultTest {
    private val s = ValidationResultState()

    @Operation fun addError() = s.addError()
    @Operation fun addWarning() = s.addWarning()
    @Operation fun consumeError() = s.consumeError()
    @Operation fun errors(): Int = s.errors()
    @Operation fun warnings(): Int = s.warnings()

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 8
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
            // The suspected interleaving: a reader streams over the list while a writer adds to it.
            addCustomScenario {
                initial { actor(ValidationResultTest::addError) }
                parallel {
                    thread { actor(ValidationResultTest::errors) }
                    thread { actor(ValidationResultTest::addError) }
                }
                post { actor(ValidationResultTest::errors) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
