// Bucket4j 8.23.0 — BatchHelper, the smallest hand-over: BatchHelperTest's three-thread scenario timed out under
// sc/jmm, so this class checks one hand-over only. The second thread either takes the free lock (CAS on headReference)
// or queues and is woken through its CompletableFuture (BatchHelper.java:182) to run its task itself; either way it must
// see the first thread's plain write of the running sum. The operation after the parallel part reads the final sum.
import io.github.bucket4j.util.concurrent.batch.BatchHelper
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ForkJoinPool

class BatchHelperHandOverTest {
    private val helper = BatchHelper.create(IdentityCombiner(), SumExecutor(), ResultSplitter())

    @Operation fun execute(x: Int): Int = helper.execute(x)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            addCustomScenario {
                parallel {
                    thread { actor(BatchHelperHandOverTest::execute, 1) }
                    thread { actor(BatchHelperHandOverTest::execute, 2) }
                }
                post { actor(BatchHelperHandOverTest::execute, 4) }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        init {
            ForkJoinPool.commonPool()
            CompletableFuture.completedFuture(1).get()
            Class.forName("java.util.concurrent.CompletableFuture\$Signaller")
            BatchHelper.create(IdentityCombiner(), SumExecutor(), ResultSplitter()).execute(1)
        }
    }
}
