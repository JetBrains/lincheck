// Bucket4j 8.23.0 — BatchHelper: a combining lock on an AtomicReference stack of waiting tasks; one thread at a time
// executes a task or a batch of the waiting tasks, the others wait on a CompletableFuture. BatchingExecutor relies on it
// to run the plain-field DelayedCommandExecutor/PredictiveCommandExecutor one batch at a time.
// The executor below keeps a plain running sum: a missing mutual exclusion or happens-before edge loses an addition.
import io.github.bucket4j.util.concurrent.batch.BatchHelper
import org.jetbrains.lincheck.Lincheck
import org.jetbrains.lincheck.LincheckSettings
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.jmmhunt.*
import org.junit.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ForkJoinPool
import java.util.function.BiFunction
import java.util.function.Function

/** Not thread-safe on purpose: adds each task to a plain running sum and returns the sums. */
class SumExecutor : Function<List<Int>, List<Int>> {
    private var sum = 0
    override fun apply(tasks: List<Int>): List<Int> {
        val out = java.util.ArrayList<Int>(tasks.size)
        for (i in 0 until tasks.size) {
            sum += tasks[i]
            out.add(sum)
        }
        return out
    }
}

class IdentityCombiner : Function<List<Int>, List<Int>> {
    override fun apply(tasks: List<Int>): List<Int> = tasks
}

class ResultSplitter : BiFunction<List<Int>, List<Int>, List<Int>> {
    override fun apply(tasks: List<Int>, results: List<Int>): List<Int> = results
}

class BatchHelperTest {
    private val helper = BatchHelper.create(IdentityCombiner(), SumExecutor(), ResultSplitter())

    /** Adds [x] to the sum and returns the sum right after the addition. */
    @Operation fun execute(x: Int): Int = helper.execute(x)

    private fun options() = LincheckSettings {
        modelChecking()
        scenarioGeneration {
            randomScenarios = 0
            invocationsPerScenario = 2000
            // Two threads queue behind the first: the woken one executes both waiting tasks as a batch.
            addCustomScenario {
                parallel {
                    thread { actor(BatchHelperTest::execute, 1) }
                    thread { actor(BatchHelperTest::execute, 2) }
                    thread { actor(BatchHelperTest::execute, 4) }
                }
            }
            // Hand-over of the lock between two threads, twice.
            addCustomScenario {
                parallel {
                    thread { actor(BatchHelperTest::execute, 1); actor(BatchHelperTest::execute, 2) }
                    thread { actor(BatchHelperTest::execute, 4); actor(BatchHelperTest::execute, 8) }
                }
            }
        }
    }

    @Test fun classic() = Lincheck.runConcurrentTest(options(), this::class.java)
    @Test fun sc() = options().model(Model.SC).checkOrFail(this::class.java)
    @Test fun jmm() = options().model(Model.JMM).checkOrFail(this::class.java)

    companion object {
        // Initialize CompletableFuture and ForkJoinPool (used by CompletableFuture.get) before Lincheck starts.
        init {
            ForkJoinPool.commonPool()
            CompletableFuture.completedFuture(1).get()
            Class.forName("java.util.concurrent.CompletableFuture\$Signaller")
            BatchHelper.create(IdentityCombiner(), SumExecutor(), ResultSplitter()).execute(1)
        }
    }
}
