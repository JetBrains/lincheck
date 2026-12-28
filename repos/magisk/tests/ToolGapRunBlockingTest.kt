// Tool gap candidate: kotlinx.coroutines.runBlocking inside an operation under the experimental checker.
// IntDBPropertyTest (sc, jmm) logged "Expected to replay event ... Read^req(CombinedContext@28::element) but got
// Read^req(CombinedContext@87::element)" in EventLoopImplBase.processNextEvent <- BlockingCoroutine.joinBlocking
// <- runBlocking <- IntDBProperty.getValue, and ended with "You've caught a bug in Lincheck" on a single-threaded
// scenario. This test keeps only the shape of IntDBProperty.getValue/setValue (DBConfig.kt:32-42): a lazy load
// through runBlocking under a monitor, and a store under the same monitor, without coroutine launches.
import kotlinx.coroutines.runBlocking
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test

@Param(name = "v", gen = IntGen::class, conf = "2:3")
class ToolGapRunBlockingTest {
    private val lock = Any()
    private var value: Int? = null

    @Operation fun get(): Int = synchronized(lock) { value ?: runBlocking { 7 }.also { value = it } }
    @Operation fun set(@Param(name = "v") v: Int) { synchronized(lock) { value = v } }

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 6
            invocationsPerScenario = 1000
            threads = 2
            operationsPerThread = 2
            operationsBefore = 1
            operationsAfter = 1
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)
}
